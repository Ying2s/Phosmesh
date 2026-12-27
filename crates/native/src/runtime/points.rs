use super::*;
use crate::present_option;
use dian_core::{
    EdgeId, EventDate, NodeGeometry, OccurrenceId, PointOptions, PointProposal, SegmentId,
};

#[derive(Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case", deny_unknown_fields)]
pub(super) enum PointCommand {
    Prepare {
        canvas: CanvasId,
        #[serde(deserialize_with = "required_option")]
        parent: Option<OccurrenceId>,
        x: f64,
        y: f64,
        geometry: NodeGeometry,
        color: Color,
        #[serde(deserialize_with = "required_option")]
        date: Option<EventDate>,
        #[serde(default, deserialize_with = "present_option")]
        track: Option<dian_core::TrackId>,
        #[serde(default, deserialize_with = "present_option")]
        new_track: Option<dian_core::TrackSpec>,
        #[serde(default, deserialize_with = "present_option")]
        schedule: Option<dian_core::ScheduleStatus>,
    },
    Place {
        prepared: OperationId,
        #[serde(default)]
        layout: Vec<dian_core::NodeLayout>,
    },
    Link {
        #[serde(default, deserialize_with = "present_option")]
        preset: Option<dian_core::RelationPreset>,
        from: OccurrenceId,
        to: OccurrenceId,
    },
    Disconnect {
        connection: Connection,
    },
}

#[derive(Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case", deny_unknown_fields)]
pub(super) enum Connection {
    Relation {
        edge: EdgeId,
    },
    Parent {
        from: OccurrenceId,
        to: OccurrenceId,
    },
    Time {
        from: OccurrenceId,
        to: OccurrenceId,
    },
}

pub(super) struct PreparedPoint {
    token: OperationId,
    baseline: String,
    proposal: PointProposal,
    result: Option<Value>,
    transaction: Option<GraphTransaction>,
    document: String,
    creation: Option<OperationId>,
    retired: bool,
}

impl State {
    pub(super) fn point_document_attempt(
        &mut self,
        module: ModuleId,
        operation: OperationId,
        source: &str,
    ) -> Result<bool, NativeFailure> {
        let Some(point) = self
            .point
            .as_mut()
            .filter(|p| p.proposal.node.module == module)
        else {
            return Ok(false);
        };
        if point.document != source {
            return Err(NativeFailure::Input(
                "prepared point document fields changed".into(),
            ));
        }
        if point.creation.is_some_and(|id| id != operation) {
            return Err(NativeFailure::Input(
                "point retry must retain its document operation".into(),
            ));
        }
        point.creation = Some(operation);
        Ok(!point.retired)
    }

    pub(super) fn retire_point_creation(&mut self, module: ModuleId) {
        if let Some(point) = self
            .point
            .as_mut()
            .filter(|p| p.proposal.node.module == module)
        {
            point.retired = true;
        }
    }

    pub(super) fn observe_point_document(&mut self, view: &GraphWorkspace) {
        if let Some(point) = &mut self.point
            && view
                .documents()
                .get(point.proposal.node.module)
                .is_some_and(|doc| doc.source() != point.document)
        {
            point.retired = true;
        }
    }

    pub(super) fn execute_points(
        &mut self,
        operation: OperationId,
        token: Option<OperationId>,
        command: PointCommand,
    ) -> Result<Value, NativeFailure> {
        let view = self.displayed(token)?;
        let session = view.session().ok_or(ProtocolError::MissingGraph)?;
        match command {
            PointCommand::Prepare {
                canvas,
                parent,
                x,
                y,
                geometry,
                mut color,
                date,
                track,
                new_track,
                schedule,
            } => {
                let proposal = session.state().propose_point(PointOptions {
                    canvas,
                    parent,
                    center: (x, y),
                    geometry,
                    date,
                    track,
                    new_track,
                    schedule,
                })?;
                if let Some(id) = parent {
                    let module = session.state().graph().node(id)?.module;
                    color = view
                        .documents()
                        .documents()
                        .get(&module)
                        .ok_or(ProtocolError::MissingModule(module))?
                        .document()
                        .front
                        .dian
                        .color
                        .clone();
                }
                let token = OperationId::new();
                let mut document = Document::new(String::new(), color.clone());
                document.front.dian.id = proposal.node.module;
                let assigned_track = proposal
                    .created_track
                    .as_ref()
                    .map(|t| t.id)
                    .or(proposal.node.track);
                let payload = json!({
                    "kind":"point_prepared",
                    "prepared":token,
                    "module":proposal.node.module,
                    "occurrence":proposal.node.id,
                    "color":color,
                    "track":assigned_track
                });
                self.point = Some(PreparedPoint {
                    token,
                    baseline: session.baseline().into(),
                    proposal,
                    result: None,
                    transaction: None,
                    document: document.render()?,
                    creation: None,
                    retired: false,
                });
                Ok(payload)
            }
            PointCommand::Place { prepared, layout } => {
                if layout.len() > 4096 {
                    return Err(NativeFailure::Input(
                        "native graph edit count limit exceeded".into(),
                    ));
                }
                let (
                    node_id,
                    module,
                    expected_doc,
                    expected_creation,
                    retired,
                    cached_result,
                    cached_tx,
                    baseline,
                ) = {
                    let point = self
                        .point
                        .as_ref()
                        .filter(|p| p.token == prepared)
                        .ok_or(NativeFailure::StaleSession)?;
                    (
                        point.proposal.node.id,
                        point.proposal.node.module,
                        point.document.clone(),
                        point.creation,
                        point.retired,
                        point.result.clone(),
                        point.transaction.clone(),
                        point.baseline.clone(),
                    )
                };
                if let Some(result) = cached_result {
                    return Ok(result);
                }
                if cached_tx.is_none() && session.baseline() != baseline {
                    return Err(NativeFailure::StaleSession);
                }
                if layout.iter().any(|item| item.occurrence == node_id) {
                    return Err(NativeFailure::Input(
                        "prepared point cannot appear in collision layout".into(),
                    ));
                }
                let proof = self.created.get(&module);
                if retired
                    || !proof.is_some_and(|(operation, source)| {
                        expected_creation == Some(*operation) && *source == expected_doc
                    })
                {
                    return Err(NativeFailure::Input(
                        "point document has no matching creation receipt".into(),
                    ));
                }
                let tx = match cached_tx {
                    Some(tx) => tx,
                    None => {
                        let mut edits = self
                            .point
                            .as_ref()
                            .filter(|p| p.token == prepared)
                            .ok_or(NativeFailure::StaleSession)?
                            .proposal
                            .edits
                            .clone();
                        if !layout.is_empty() {
                            edits.push(GraphEdit::UpdateLayout(layout));
                        }
                        view.prepare(operation, edits)?
                    }
                };
                self.point
                    .as_mut()
                    .ok_or(NativeFailure::StaleSession)?
                    .transaction = Some(tx.clone());
                let result = self.commit_graph(tx)?;
                if result["kind"] == "committed" {
                    self.point
                        .as_mut()
                        .ok_or(NativeFailure::StaleSession)?
                        .result = Some(result.clone());
                }
                Ok(result)
            }
            PointCommand::Link { from, to, preset } => {
                if session.state().graph().node(from)?.canvas
                    != self.canvas.ok_or(NativeFailure::StaleSession)?
                {
                    return Err(NativeFailure::StaleSession);
                }
                let edge = match session.state().propose_preset(from, to, preset.as_ref())? {
                    dian_core::RelationProposal::Existing(edge) => {
                        return Ok(json!({"kind":"existing_relation","edge":edge}));
                    }
                    dian_core::RelationProposal::New(edge) => edge,
                };
                let edit = match preset {
                    Some(preset) => GraphEdit::AddSemanticRelation {
                        display: edge.clone(),
                        preset,
                    },
                    None => GraphEdit::AddRelationship(edge.clone()),
                };
                let tx = view.prepare(operation, vec![edit])?;
                let result = self.commit_graph(tx)?;
                Ok(json!({"kind":"point_linked","edge":edge.id,"result":result}))
            }
            PointCommand::Disconnect { connection } => {
                let edit = match connection {
                    Connection::Relation { edge } => GraphEdit::RemoveRelationship { edge },
                    Connection::Parent { from, to } => {
                        if session.state().graph().node(to)?.parent != Some(from) {
                            return Err(NativeFailure::StaleSession);
                        }
                        GraphEdit::Reparent {
                            occurrence: to,
                            parent: None,
                        }
                    }
                    Connection::Time { from, to } => GraphEdit::SplitTimeline {
                        from,
                        to,
                        segment: SegmentId::new(),
                    },
                };
                let tx = view.prepare(operation, vec![edit])?;
                self.commit_graph(tx)
            }
        }
    }
}

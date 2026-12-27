use super::*;
use dian_core::{OccurrenceId, RecycleTarget, RestorePlacement};
use std::collections::BTreeMap;

#[derive(Deserialize)]
#[serde(
    tag = "kind",
    content = "id",
    rename_all = "snake_case",
    deny_unknown_fields
)]
pub(super) enum RemovalTarget {
    Relation(dian_core::RelationId),
    Occurrence(OccurrenceId),
    Point(OccurrenceId),
    CreatedPoint {
        occurrence: OccurrenceId,
        module: ModuleId,
    },
    Module(ModuleId),
    Points(Vec<OccurrenceId>),
}

#[derive(Deserialize)]
#[serde(
    tag = "kind",
    content = "value",
    rename_all = "snake_case",
    deny_unknown_fields
)]
pub(super) enum RecycleCommand {
    PreviewCanvasDeletion {
        canvas: CanvasId,
    },
    DeleteCanvas {
        review: OperationId,
    },
    PreviewRemoval {
        target: RemovalTarget,
    },
    List,
    PreviewRestoration {
        trash: OperationId,
        entry: OperationId,
        placements: Vec<Placement>,
        #[serde(default, deserialize_with = "present_choices")]
        geometry: Option<Vec<GeometryChoice>>,
        #[serde(default, deserialize_with = "present_choices")]
        tracks: Option<Vec<TrackChoice>>,
        #[serde(default, deserialize_with = "present_choices")]
        canvas_tracks: Option<Vec<CanvasTrackChoice>>,
        #[serde(deserialize_with = "required_option")]
        content_path: Option<String>,
    },
    PurgeTrash {
        trash: OperationId,
    },
    Commit {
        review: OperationId,
    },
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Placement {
    occurrence: OccurrenceId,
    canvas: CanvasId,
    #[serde(deserialize_with = "required_option")]
    parent: Option<OccurrenceId>,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct GeometryChoice {
    occurrence: OccurrenceId,
    geometry: dian_core::NodeGeometry,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct TrackChoice {
    occurrence: OccurrenceId,
    track: dian_core::TrackId,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct CanvasTrackChoice {
    canvas: CanvasId,
    upgrade: dian_core::TimelineCanvasUpgrade,
}
fn present_choices<'de, D: serde::Deserializer<'de>, T: Deserialize<'de>>(
    d: D,
) -> Result<Option<Vec<T>>, D::Error> {
    Vec::<T>::deserialize(d).map(Some)
}
pub(super) fn checked_geometry(
    choices: Vec<GeometryChoice>,
) -> Result<BTreeMap<OccurrenceId, dian_core::NodeGeometry>, NativeFailure> {
    let mut result = BTreeMap::new();
    for choice in choices {
        if result.insert(choice.occurrence, choice.geometry).is_some() {
            return Err(NativeFailure::Input("duplicate occurrence geometry".into()));
        }
    }
    Ok(result)
}
pub(super) fn checked_tracks(
    choices: Vec<TrackChoice>,
) -> Result<BTreeMap<OccurrenceId, dian_core::TrackId>, NativeFailure> {
    let mut result = BTreeMap::new();
    for choice in choices {
        if result.insert(choice.occurrence, choice.track).is_some() {
            return Err(NativeFailure::Input("duplicate occurrence track".into()));
        }
    }
    Ok(result)
}
pub(super) fn checked_canvas_tracks(
    choices: Vec<CanvasTrackChoice>,
) -> Result<BTreeMap<CanvasId, dian_core::TimelineCanvasUpgrade>, NativeFailure> {
    let mut result = BTreeMap::new();
    for choice in choices {
        if result.insert(choice.canvas, choice.upgrade).is_some() {
            return Err(NativeFailure::Input(
                "duplicate timeline canvas upgrade".into(),
            ));
        }
    }
    Ok(result)
}
fn archive_summary(archive: &RecycleArchive) -> Result<Value, NativeFailure> {
    let plan = archive.plan();
    let impact = plan.impact();
    let target = match plan.target() {
        RecycleTarget::CreatedPoint { occurrence, .. } => json!({"kind":"point","id":occurrence}),
        other => serde_json::to_value(other)?,
    };
    let mut locations = BTreeMap::<CanvasId, usize>::new();
    for id in &impact.occurrences {
        *locations
            .entry(plan.original().graph().occurrences[id].canvas)
            .or_default() += 1;
    }
    let relation_name = if let RecycleTarget::Relation(id) = plan.target() {
        let graph = plan.original().graph();
        for edge in &impact.relationships {
            let display = &graph.relationships[edge];
            *locations
                .entry(graph.node(display.from)?.canvas)
                .or_default() += 1;
        }
        graph.shared_relations[&id].name.as_deref()
    } else {
        None
    };
    let locations: Vec<_> = locations
        .into_iter()
        .map(|(canvas, count)| {
            json!({"canvas_title":plan.original().graph().canvases[&canvas].title,"count":count})
        })
        .collect();
    let modules: Vec<_> = archive
        .documents()
        .iter()
        .map(|(id, doc)| {
            Document::parse(doc.source())
                .map(|document| json!({"id":id,"title":document.front.dian.title}))
        })
        .collect::<Result<_, _>>()?;
    Ok(json!({
        "target": target,
        "relation_name": relation_name,
        "occurrences": impact.occurrences,
        "canvases": impact.canvases,
        "relationships": impact.relationships,
        "free_line_count": impact.free_lines.len(),
        "archived_relations": plan.archived_relations().count(),
        "shared_modules": impact.shared_modules,
        "content_target": impact.content_target,
        "modules": modules,
        "missing_modules": archive.missing_modules(),
        "locations": locations,
        "selected_count": impact.selected.len(),
        "closure_count": impact.occurrences.len(),
        "distinct_module_count": impact.modules.len(),
        "subcanvas_count": impact.canvases.len(),
        "reparented_count": impact.reparented.len(),
        "promoted_count": impact.promoted.len(),
        "parent_edge_count": impact.parent_edges.len(),
        "timechain_count": impact.timechain_links.len(),
    }))
}
fn batch_history_bytes(
    tx: &RecycleTransaction,
    archive: &RecycleArchive,
    effects: &[RecycleEffect],
) -> Result<usize, NativeFailure> {
    let delta = if tx.is_restoration() {
        let before = effects
            .iter()
            .find(|e| *e.resource() == RecycleResource::Graph)
            .and_then(|e| e.expected())
            .ok_or_else(|| NativeFailure::Protocol("missing restoration baseline".into()))?;
        let after = effects
            .iter()
            .find(|e| *e.resource() == RecycleResource::Graph)
            .and_then(|e| e.proposed())
            .ok_or_else(|| NativeFailure::Protocol("missing restoration graph".into()))?;
        dian_core::GraphDelta::between(&GraphState::parse(before)?, &GraphState::parse(after)?)?
    } else {
        dian_core::GraphDelta::between(archive.plan().original(), archive.plan().remaining())?
    };
    let delta_bytes = delta.evidence_bytes()?;
    let target_bytes = serde_json::to_vec(&archive.plan().target())?.len();
    Ok(delta_bytes.max(target_bytes).max(64))
}
pub(super) fn preflight_recycle_action(
    view: &GraphWorkspace,
    tx: &RecycleTransaction,
) -> Result<usize, NativeFailure> {
    let journal = tx.render_journal()?;
    journal_budget(&journal)?;
    let archive = tx.archive()?;
    if !matches!(archive.plan().target(), RecycleTarget::Points(_)) {
        return Ok(journal.len());
    }
    let effects = tx.effects()?;
    let history_bytes = batch_history_bytes(tx, &archive, &effects)?;
    if history_bytes > dian_application::MAX_HISTORY_BYTES {
        return Err(NativeFailure::Input(
            "recycle history evidence exceeds limit".into(),
        ));
    }
    if !tx.is_restoration() && tx.preflight_inverse_restore_bytes(view)? > MAX_NATIVE_SOURCE_BYTES {
        return Err(NativeFailure::Input(
            "transaction exceeds the native recovery source limit".into(),
        ));
    }
    Ok(history_bytes)
}
pub(super) fn preflight_explicit_recycle_action(
    view: &GraphWorkspace,
    tx: &RecycleTransaction,
) -> Result<usize, NativeFailure> {
    let history_bytes = preflight_recycle_action(view, tx)?;
    if tx.is_restoration() && matches!(tx.archive()?.plan().target(), RecycleTarget::Points(_)) {
        let (next_view, inverse_remove) = tx.prepare_inverse_removal(view, OperationId::new())?;
        preflight_recycle_action(&next_view, &inverse_remove)?;
    }
    Ok(history_bytes)
}
fn restoration_destinations(tx: &RecycleTransaction) -> Result<Vec<Value>, NativeFailure> {
    if !tx.is_restoration() {
        return Ok(Vec::new());
    }
    let effects = tx.effects()?;
    let source = effects
        .iter()
        .find(|e| *e.resource() == RecycleResource::Graph)
        .and_then(|e| e.proposed())
        .ok_or_else(|| NativeFailure::Protocol("missing restoration graph".into()))?;
    let graph = GraphState::parse(source)?;
    Ok(tx.archive()?.plan().roots().iter().map(|id| {
        let node = &graph.graph().occurrences[id];
        json!({"occurrence":id,"canvas_title":graph.graph().canvases[&node.canvas].title,"parent":node.parent})
    }).collect())
}
fn resolve_removal_target(
    view: &GraphWorkspace,
    target: RemovalTarget,
) -> Result<RecycleTarget, NativeFailure> {
    Ok(match target {
        RemovalTarget::Occurrence(id) => RecycleTarget::Occurrence(id),
        RemovalTarget::Point(id) => RecycleTarget::Point(id),
        RemovalTarget::CreatedPoint { occurrence, module } => {
            RecycleTarget::CreatedPoint { occurrence, module }
        }
        RemovalTarget::Relation(id) => RecycleTarget::Relation(id),
        RemovalTarget::Module(id) => RecycleTarget::Module(id),
        RemovalTarget::Points(ids) => {
            let session = view.session().ok_or(ProtocolError::MissingGraph)?;
            RecycleTarget::points(session.state(), ids)
                .map_err(|e| NativeFailure::Input(e.to_string()))?
        }
    })
}

impl State {
    pub(super) fn execute_recycle_action(
        &mut self,
        operation: OperationId,
        view_token: Option<OperationId>,
        command: RecycleCommand,
    ) -> Result<Value, NativeFailure> {
        match command {
            RecycleCommand::PreviewCanvasDeletion { canvas } => {
                let view = self.displayed(view_token)?;
                let (tx, canvases, shared) = CanvasDeletion::review(&view, operation, canvas)?;
                let reply = json!({"kind":"canvas_deletion","title":view.session().ok_or(ProtocolError::MissingGraph)?.state().graph().canvases[&canvas].title,"review":operation,"canvases":canvases,"shared":shared,"exclusive":tx.exclusive_count()});
                self.canvas_deletion = Some(tx);
                Ok(reply)
            }
            RecycleCommand::DeleteCanvas { review } => {
                self.displayed(view_token)?;
                let tx = self
                    .canvas_deletion
                    .take()
                    .filter(|tx| tx.operation() == review)
                    .ok_or(NativeFailure::StaleSession)?
                    .for_operation(operation);
                self.coordinator.commit_canvas_deletion(&tx)?;
                self.clear_history(false);
                Ok(
                    json!({"kind":"committed","operation":tx.operation(),"replayed":false,"target":"canvas_deletion"}),
                )
            }
            RecycleCommand::List => self.trash_payload(),
            RecycleCommand::PreviewRemoval { target } => {
                let view = self.displayed(view_token)?;
                let target = resolve_removal_target(&view, target)?;
                let review = self.removal_review(&view, target)?;
                self.action_payload(review)
            }
            RecycleCommand::PreviewRestoration {
                trash,
                entry,
                placements,
                geometry,
                tracks,
                canvas_tracks,
                content_path,
            } => {
                let view = self.displayed(view_token)?;
                let listing = match &self.trash {
                    Some((token, listing)) if *token == trash => listing,
                    _ => return Err(NativeFailure::StaleSession),
                };
                let mut choices = BTreeMap::new();
                for placement in placements {
                    if choices
                        .insert(
                            placement.occurrence,
                            RestorePlacement {
                                canvas: placement.canvas,
                                parent: placement.parent,
                            },
                        )
                        .is_some()
                    {
                        return Err(NativeFailure::Input(
                            "duplicate restoration placement".into(),
                        ));
                    }
                }
                let path = content_path.map(|p| DocumentPath::new(&p)).transpose()?;
                let options = dian_core::RestoreOptions {
                    placements: choices,
                    geometry: geometry
                        .map(checked_geometry)
                        .transpose()?
                        .unwrap_or_default(),
                    tracks: tracks.map(checked_tracks).transpose()?.unwrap_or_default(),
                    canvas_tracks: canvas_tracks
                        .map(checked_canvas_tracks)
                        .transpose()?
                        .unwrap_or_default(),
                };
                let review = listing.restoration_with_options(&view, entry, options, path)?;
                self.action_payload(review)
            }
            RecycleCommand::PurgeTrash { trash } => {
                self.displayed(view_token)?;
                let listing = match &self.trash {
                    Some((token, listing)) if *token == trash => listing.clone(),
                    _ => return Err(NativeFailure::StaleSession),
                };
                let receipt = self.coordinator.purge_trash(&listing)?;
                self.trash = None;
                self.recycle_action = None;
                self.orphan_review = None;
                self.clear_history(false);
                Ok(json!({
                    "kind": "trash_purged",
                    "purged_entries": receipt.purged_entries,
                    "deleted_archives": receipt.deleted_archives,
                    "skipped_archives": receipt.skipped_archives,
                    "freed_bytes": receipt.freed_bytes,
                }))
            }
            RecycleCommand::Commit { review } => {
                self.displayed(view_token)?;
                let action = match &self.recycle_action {
                    Some((token, action)) if *token == review => action,
                    _ => return Err(NativeFailure::StaleSession),
                };
                let tx = action.prepare(operation)?;
                let history_bytes = preflight_explicit_recycle_action(action.view(), &tx)?;
                let effects = tx.effects()?;
                let source = effects
                    .iter()
                    .find(|e| *e.resource() == RecycleResource::Graph)
                    .and_then(|e| e.expected())
                    .map(str::to_owned);
                if let Some(before) = &source {
                    self.check_history_guard(before);
                }
                let archive = tx.archive()?;
                let action = CanvasAction::Recycle {
                    archive: archive.operation(),
                    target: archive.plan().target(),
                    removal: !tx.is_restoration(),
                    companion: None,
                };
                let after = effects
                    .iter()
                    .find(|e| *e.resource() == RecycleResource::Graph)
                    .and_then(|e| e.proposed())
                    .map(str::to_owned);
                let outcome = match self.coordinator.commit_recycle(&tx) {
                    Ok(outcome) => outcome,
                    Err(error) => {
                        self.clear_history(false);
                        return Err(error.into());
                    }
                };
                if matches!(&outcome, RecycleOutcome::Committed(receipt) if !receipt.replayed()) {
                    self.history.record(action, self.canvas, history_bytes);
                    self.history_guard = after;
                    self.history_invalidated = false;
                } else {
                    self.clear_history(false);
                }
                self.recycle_action = None;
                self.trash = None;
                Ok(recycle_result(outcome))
            }
        }
    }
    pub(super) fn removal_review(
        &mut self,
        view: &GraphWorkspace,
        target: RecycleTarget,
    ) -> Result<RecycleActionReview, NativeFailure> {
        let id = match target {
            RecycleTarget::Point(id) | RecycleTarget::CreatedPoint { occurrence: id, .. } => {
                Some(id)
            }
            _ => None,
        };
        if let Some(id) = id {
            let session = view.session().ok_or(ProtocolError::MissingGraph)?;
            let node = session.state().graph().node(id)?;
            if let RecycleTarget::CreatedPoint { module, .. } = target
                && module != node.module
            {
                return Err(NativeFailure::Input(
                    "creation target module mismatch".into(),
                ));
            }
            if let Some((operation, created_source)) = self.created.get(&node.module).cloned()
                && session
                    .state()
                    .graph()
                    .occurrences
                    .values()
                    .filter(|n| n.module == node.module)
                    .count()
                    == 1
                && let Some(receipt) = self.coordinator.creation_receipt(operation)?
            {
                let tx = Transaction::parse_journal(&receipt)?;
                if let Some(doc) = view.documents().get(node.module)
                    && created_source == doc.source()
                    && tx.plan().proposed() == doc.source()
                    && doc.document().front.dian.title.is_empty()
                    && doc.document().body.is_empty()
                {
                    return Ok(self.coordinator.review_removal_with_creation(
                        view,
                        RecycleTarget::CreatedPoint {
                            occurrence: id,
                            module: node.module,
                        },
                        Some(receipt),
                    )?);
                }
            }
            return Ok(self
                .coordinator
                .review_removal(view, RecycleTarget::Point(id))?);
        }
        Ok(self.coordinator.review_removal(view, target)?)
    }
    fn action_payload(&mut self, review: RecycleActionReview) -> Result<Value, NativeFailure> {
        let tx = review.prepare(OperationId::new())?;
        preflight_explicit_recycle_action(review.view(), &tx)?;
        let token = OperationId::new();
        let effects: Vec<_> = tx
            .effects()?
            .into_iter()
            .filter(|e| e.expected() != e.proposed())
            .map(|e| json!({"path":e.resource().path(),"deleted":e.proposed().is_none()}))
            .collect();
        let content_paths: Vec<_> = tx
            .effects()?
            .into_iter()
            .filter_map(|e| match e.resource() {
                RecycleResource::Document(path)
                    if e.expected() != e.proposed() && e.proposed().is_some() =>
                {
                    Some(path.as_str().to_owned())
                }
                _ => None,
            })
            .collect();
        let payload = json!({"kind":"recycle_action","review":token,"restoration":tx.is_restoration(),
            "summary":archive_summary(&tx.archive()?)?,"changes":effects,"content_paths":content_paths,
            "destinations":restoration_destinations(&tx)?});
        payload_budget(&payload)?;
        self.recycle_action = Some((token, review));
        Ok(payload)
    }
    fn trash_payload(&mut self) -> Result<Value, NativeFailure> {
        let listing = self.coordinator.review_trash()?;
        let token = OperationId::new();
        let mut entries = Vec::new();
        for item in listing.catalog().items().values() {
            let archive = RecycleArchive::parse(&listing.archives()[&item.operation])
                .map_err(|e| NativeFailure::Protocol(e.to_string()))?;
            let orig = archive.plan().original().graph();
            let roots: Vec<_> = archive
                .plan()
                .roots()
                .iter()
                .map(|id| {
                    let node = &orig.occurrences[id];
                    json!({"occurrence":id,"canvas":node.canvas,"parent":node.parent,
                    "narrative":orig.canvases[&node.canvas].narrative})
                })
                .collect();
            let timeline_occurrences: Vec<_> = archive
                .plan()
                .impact()
                .occurrences
                .iter()
                .filter_map(|id| {
                    let node = &orig.occurrences[id];
                    let canvas = &orig.canvases[&node.canvas];
                    (canvas.narrative == dian_core::Narrative::Timeline).then(|| {
                        json!({
                            "occurrence": id,
                            "canvas": node.canvas,
                            "parent": node.parent,
                            "track": node.track,
                            "in_deleted_canvas": archive.plan().impact().canvases.contains(&node.canvas),
                        })
                    })
                })
                .collect();
            let timeline_subcanvases: Vec<_> = archive
                .plan()
                .impact()
                .canvases
                .iter()
                .copied()
                .filter(|id| orig.canvases[id].narrative == dian_core::Narrative::Timeline)
                .collect();
            let content_path = archive
                .plan()
                .impact()
                .content_target
                .and_then(|id| archive.documents().get(&id))
                .map(|d| d.path().as_str());
            entries.push(json!({
                "graph_schema":orig.schema,
                "entry":item.operation,
                "restored":matches!(item.status, TrashStatus::Restored { .. }),
                "summary":archive_summary(&archive)?,
                "roots":roots,
                "timeline_occurrences":timeline_occurrences,
                "timeline_subcanvases":timeline_subcanvases,
                "content_path":content_path
            }));
        }
        let payload = json!({"kind":"trash","trash":token,"entries":entries});
        payload_budget(&payload)?;
        self.trash = Some((token, listing));
        self.recycle_action = None;
        Ok(payload)
    }
}

#[cfg(test)]
mod tests {
    use super::preflight_recycle_action;
    use dian_application::{
        Coordinator, DocumentPath, GraphTransaction, GraphWorkspace, RecycleTransaction,
        Replacement, ResourceIo, ResourceWorkspace, Transaction, WorkspaceSnapshot,
    };
    use dian_core::{
        Canvas, CanvasId, Document, Graph, GraphEdit, GraphState, Narrative, Occurrence,
        OccurrenceId, OperationId, RecycleTarget, WritePlan,
    };
    use std::collections::BTreeMap;
    use std::io;

    #[derive(Default)]
    struct MemIo(BTreeMap<String, String>);

    impl ResourceIo for MemIo {
        type Error = io::Error;
        fn read_resource(&mut self, path: &str, limit: usize) -> io::Result<Option<String>> {
            Ok(self.0.get(path).filter(|s| s.len() <= limit).cloned())
        }
        fn create_resource(&mut self, path: &str, source: &str) -> io::Result<()> {
            if self.0.contains_key(path) {
                return Err(io::Error::new(io::ErrorKind::AlreadyExists, path));
            }
            self.0.insert(path.into(), source.into());
            Ok(())
        }
        fn replace_resource(
            &mut self,
            path: &str,
            expected: Option<&str>,
            proposed: &str,
        ) -> io::Result<Replacement> {
            if self.0.get(path).map(String::as_str) != expected {
                return Ok(Replacement::Changed {
                    observed: self.0.get(path).cloned(),
                });
            }
            self.0.insert(path.into(), proposed.into());
            Ok(Replacement::Written)
        }
        fn sync_resource(&mut self, _path: &str) -> io::Result<()> {
            Ok(())
        }
        fn sync_absent_resource(&mut self, _path: &str) -> io::Result<()> {
            Ok(())
        }
        fn remove_resource(&mut self, path: &str, expected: &str) -> io::Result<()> {
            if self.0.get(path).map(String::as_str) != Some(expected) {
                return Err(io::Error::other(path));
            }
            self.0.remove(path);
            Ok(())
        }
        fn list_documents(&mut self) -> io::Result<Vec<DocumentPath>> {
            self.0
                .keys()
                .filter(|k| !k.starts_with(".dian/"))
                .map(|k| DocumentPath::new(k).map_err(|e| io::Error::other(e.to_string())))
                .collect()
        }
        fn list_metadata(&mut self) -> io::Result<Vec<String>> {
            Ok(self
                .0
                .keys()
                .filter(|k| k.starts_with(".dian/"))
                .cloned()
                .collect())
        }
        fn list_assets(&mut self) -> io::Result<Vec<dian_application::AssetEntry>> {
            Ok(Vec::new())
        }
        fn read_asset_chunk(
            &mut self,
            _path: &str,
            _offset: usize,
            _limit: usize,
        ) -> io::Result<Option<Vec<u8>>> {
            Ok(None)
        }
        fn write_asset_stage(
            &mut self,
            _token: &str,
            _path: &str,
            _offset: usize,
            _bytes: &[u8],
        ) -> io::Result<()> {
            Ok(())
        }
        fn publish_asset_stage(
            &mut self,
            _token: &str,
            _path: &str,
            _expected_len: usize,
            _expected_sha256: &str,
        ) -> io::Result<()> {
            Ok(())
        }
        fn replace_asset_stage(
            &mut self,
            _token: &str,
            _path: &str,
            _expected_sha256: &str,
            _expected_len: usize,
            _proposed_len: usize,
            _proposed_sha256: &str,
        ) -> io::Result<bool> {
            Ok(false)
        }
        fn discard_asset_stage(&mut self, _token: &str, _path: &str) -> io::Result<()> {
            Ok(())
        }
        fn remove_asset(
            &mut self,
            _path: &str,
            _expected_sha256: &str,
            _expected_len: usize,
        ) -> io::Result<bool> {
            Ok(false)
        }
    }

    fn workspace_with_body(
        body: &str,
    ) -> Result<(GraphWorkspace, OccurrenceId), Box<dyn std::error::Error>> {
        let mut c = Coordinator::new(ResourceWorkspace::create(MemIo::default())?);
        let mut doc = Document::new("Note".into(), "#123456".parse()?);
        doc.body = body.into();
        c.commit(&Transaction::new(
            c.workspace_id(),
            DocumentPath::new("note.md")?,
            WritePlan::new(OperationId::new(), None, doc.render()?)?,
        ))?;
        let canvas = CanvasId::new();
        let occ = OccurrenceId::new();
        let graph = GraphState::new(Graph::default())?
            .apply(GraphEdit::CreateCanvas(Canvas {
                id: canvas,
                title: "Main".into(),
                narrative: Narrative::Mindmap,
                owner: None,
                direction: None,
            }))?
            .apply(GraphEdit::AddOccurrence(Occurrence {
                id: occ,
                module: doc.id(),
                canvas,
                parent: None,
                x: 0.0,
                y: 0.0,
                pinned: true,
                collapsed: false,
                hide_subcanvas: false,
                date: None,
                segment: None,
                order: 0,
                shape: None,
                width: None,
                height: None,
                track: None,
                schedule: None,
            }))?;
        c.commit_graph(&GraphTransaction::create(
            c.workspace_id(),
            OperationId::new(),
            &graph,
        )?)?;
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        Ok((view, occ))
    }

    #[test]
    fn batch_history_bytes_ignore_document_size_while_single_point_keeps_journal_len()
    -> Result<(), Box<dyn std::error::Error>> {
        let (small_view, small_occ) = workspace_with_body("tiny\n")?;
        let large_body = format!("{}\n", "m".repeat(512 * 1024));
        let (large_view, large_occ) = workspace_with_body(&large_body)?;

        let small_target =
            RecycleTarget::points(small_view.session().ok_or("s")?.state(), [small_occ])?;
        let large_target =
            RecycleTarget::points(large_view.session().ok_or("s")?.state(), [large_occ])?;
        let small_tx = RecycleTransaction::prepare_removal(
            &small_view,
            OperationId::new(),
            small_target,
            None,
        )?;
        let large_tx = RecycleTransaction::prepare_removal(
            &large_view,
            OperationId::new(),
            large_target,
            None,
        )?;

        let small_bytes = preflight_recycle_action(&small_view, &small_tx)?;
        let large_bytes = preflight_recycle_action(&large_view, &large_tx)?;
        assert_eq!(small_bytes, large_bytes);
        assert!(large_bytes < 4096);

        // Non-batch single-point preflight preserves journal length accounting.
        let single_tx = RecycleTransaction::prepare_removal(
            &large_view,
            OperationId::new(),
            RecycleTarget::Point(large_occ),
            None,
        )?;
        assert_eq!(
            preflight_recycle_action(&large_view, &single_tx)?,
            single_tx.render_journal()?.len()
        );
        Ok(())
    }
}

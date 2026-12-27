//! Checked quick-create proposals. Document publication and graph attachment remain separate.
use crate::{
    CanvasId, Error, EventDate, GraphEdit, GraphState, MULTITRACK_GRAPH_SCHEMA, ModuleId,
    Narrative, NodeGeometry, NodeShape, Occurrence, OccurrenceId, Result, ScheduleStatus, Track,
    TrackId, TrackSpec,
};

pub struct PointOptions {
    pub canvas: CanvasId,
    pub parent: Option<OccurrenceId>,
    pub center: (f64, f64),
    pub geometry: NodeGeometry,
    pub date: Option<EventDate>,
    pub track: Option<TrackId>,
    pub new_track: Option<TrackSpec>,
    pub schedule: Option<ScheduleStatus>,
}

pub struct PointProposal {
    pub node: Occurrence,
    pub edits: Vec<GraphEdit>,
    pub created_track: Option<Track>,
}

pub enum RelationProposal {
    Existing(crate::EdgeId),
    New(crate::Relationship),
}

impl GraphState {
    pub fn propose_relation(
        &self,
        from: OccurrenceId,
        to: OccurrenceId,
    ) -> Result<RelationProposal> {
        self.propose_preset(from, to, None)
    }

    pub fn propose_preset(
        &self,
        from: OccurrenceId,
        to: OccurrenceId,
        preset: Option<&crate::RelationPreset>,
    ) -> Result<RelationProposal> {
        if preset.is_some() && self.graph().schema != crate::SEMANTIC_GRAPH_SCHEMA {
            return Err(Error::Schema(self.graph().schema));
        }
        if let Some(crate::RelationPreset::Custom(name)) = preset {
            crate::graph::check_label(name, "invalid custom preset")?;
        }
        if from == to {
            return Err(Error::Graph("self connection is not allowed".into()));
        }
        if let Some(id) = self.matching_relation(from, to, preset) {
            return Ok(RelationProposal::Existing(id));
        }
        let edge = crate::Relationship {
            id: crate::EdgeId::new(),
            from,
            to,
        };
        self.apply(GraphEdit::AddRelationship(edge.clone()))?;
        Ok(RelationProposal::New(edge))
    }

    pub(crate) fn matching_relation(
        &self,
        from: OccurrenceId,
        to: OccurrenceId,
        preset: Option<&crate::RelationPreset>,
    ) -> Option<crate::EdgeId> {
        let graph = self.graph();
        graph
            .relationships
            .values()
            .find(|e| {
                e.from == from
                    && e.to == to
                    && preset.is_none_or(|kind| {
                        graph
                            .relation_bindings
                            .get(&e.id)
                            .and_then(|id| graph.shared_relations.get(id))
                            .and_then(|r| r.preset.as_ref())
                            == Some(kind)
                    })
            })
            .map(|e| e.id)
    }

    pub fn propose_point(&self, options: PointOptions) -> Result<PointProposal> {
        let graph = self.graph();
        let canvas = graph
            .canvases
            .get(&options.canvas)
            .ok_or_else(|| Error::Missing(options.canvas.to_string()))?;
        let multitrack = graph.schema >= MULTITRACK_GRAPH_SCHEMA;
        if !multitrack
            && (options.track.is_some()
                || options.new_track.is_some()
                || options.schedule.is_some())
        {
            return Err(Error::Graph(
                "multitrack options require graph schema 3".into(),
            ));
        }
        let schedule = multitrack.then(|| options.schedule.unwrap_or(ScheduleStatus::Normal));
        let mut geometry = options.geometry;
        let mut edits = Vec::new();
        let (node_track, created_track, order, free_child) = match canvas.narrative {
            Narrative::Mindmap => {
                if options.track.is_some() || options.new_track.is_some() {
                    return Err(Error::Graph(
                        "tracks belong only to timeline canvases".into(),
                    ));
                }
                if options.date.is_some() {
                    return Err(Error::Graph(
                        "event date must match the canvas narrative".into(),
                    ));
                }
                if let Some(id) = options.parent {
                    let parent = graph.node(id)?;
                    if parent.canvas != canvas.id {
                        return Err(Error::Graph(
                            "child requires a parent on this mindmap".into(),
                        ));
                    }
                    geometry = NodeGeometry::new(
                        parent.geometry()?.map_or(NodeShape::Circle, |g| g.shape()),
                        crate::MEDIUM_NODE_SIZE,
                        crate::MEDIUM_NODE_SIZE,
                    )?;
                    if parent.collapsed {
                        edits.push(GraphEdit::SetCollapsed {
                            occurrence: id,
                            collapsed: false,
                        });
                    }
                }
                (None, None, 0, false)
            }
            Narrative::Timeline if !multitrack => {
                if options.parent.is_some() {
                    return Err(Error::Graph(
                        "child requires a parent on this mindmap".into(),
                    ));
                }
                let Some(date) = &options.date else {
                    return Err(Error::Graph(
                        "event date must match the canvas narrative".into(),
                    ));
                };
                let order = next_order_in(
                    graph
                        .occurrences
                        .values()
                        .filter(|n| n.canvas == canvas.id && n.date.as_ref() == Some(date)),
                )?;
                (None, None, order, false)
            }
            Narrative::Timeline => {
                if let Some(id) = options.parent {
                    if options.track.is_some() || options.new_track.is_some() {
                        return Err(Error::Graph(
                            "timeline free child derives its track from its ancestor".into(),
                        ));
                    }
                    let parent = graph.node(id)?;
                    if parent.canvas != canvas.id {
                        return Err(Error::Graph("parent belongs to another canvas".into()));
                    }
                    if parent.collapsed {
                        edits.push(GraphEdit::SetCollapsed {
                            occurrence: id,
                            collapsed: false,
                        });
                    }
                    (None, None, 0, true)
                } else {
                    if options.track.is_some() && options.new_track.is_some() {
                        return Err(Error::Graph(
                            "specify either an existing track or a new track, not both".into(),
                        ));
                    }
                    let Some(date) = &options.date else {
                        return Err(Error::Graph(
                            "event date must match the canvas narrative".into(),
                        ));
                    };
                    if let Some(spec) = options.new_track {
                        let track = Track {
                            id: spec.id,
                            canvas: canvas.id,
                            name: spec.name,
                            color: spec.color,
                            position: spec.position,
                        };
                        (Some(track.id), Some(track), 0, false)
                    } else if let Some(track_id) = options.track {
                        let owner = graph.track(track_id)?;
                        if owner.canvas != canvas.id {
                            return Err(Error::Graph(
                                "occurrence track belongs to another canvas".into(),
                            ));
                        }
                        let order = next_order_in(graph.occurrences.values().filter(|n| {
                            n.canvas == canvas.id
                                && n.parent.is_none()
                                && n.track == Some(track_id)
                                && n.date.as_ref() == Some(date)
                        }))?;
                        (Some(track_id), None, order, false)
                    } else {
                        return Err(Error::Graph("timeline main event requires a track".into()));
                    }
                }
            }
        };
        let modern = graph.schema >= crate::GEOMETRY_GRAPH_SCHEMA;
        let (width, height) = if modern {
            (geometry.width(), geometry.height())
        } else {
            (140.0, 76.0)
        };
        let mut node = Occurrence {
            id: OccurrenceId::new(),
            module: ModuleId::new(),
            canvas: canvas.id,
            parent: options.parent,
            x: options.center.0 - width / 2.0,
            y: options.center.1 - height / 2.0,
            pinned: false,
            collapsed: false,
            hide_subcanvas: false,
            date: options.date,
            segment: None,
            order,
            shape: None,
            width: None,
            height: None,
            track: node_track,
            schedule,
        };
        if modern {
            node.set_geometry(geometry);
        }
        let main_edit = if let Some(track) = &created_track {
            GraphEdit::CreateTrackWithEvent {
                track: track.clone(),
                event: node.clone(),
            }
        } else if free_child {
            GraphEdit::AddFreeChild(node.clone())
        } else if canvas.narrative == Narrative::Timeline {
            GraphEdit::InsertTimeline(node.clone())
        } else {
            GraphEdit::AddOccurrence(node.clone())
        };
        edits.push(main_edit);
        let mut candidate = self.clone();
        for edit in &edits {
            candidate = candidate.apply(edit.clone())?;
        }
        Ok(PointProposal {
            node,
            edits,
            created_track,
        })
    }
}

fn next_order_in<'a>(nodes: impl Iterator<Item = &'a Occurrence>) -> Result<u64> {
    nodes.map(|n| n.order).max().map_or(Ok(0), |n| {
        n.checked_add(1)
            .ok_or_else(|| Error::Graph("timeline order exhausted; reorder required".into()))
    })
}

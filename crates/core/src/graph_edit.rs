use crate::{
    Canvas, CanvasId, Color, EdgeId, EventDate, Graph, Narrative, Occurrence, OccurrenceId,
    Relationship, Result, ScheduleStatus, SegmentId, TimelineDirection, Track, TrackId,
};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, btree_map::Entry};
use std::fmt::Display;

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct TrackSpec {
    pub id: TrackId,
    pub name: String,
    pub color: Color,
    pub position: f64,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct TimelineCanvasUpgrade {
    pub direction: TimelineDirection,
    pub tracks: Vec<TrackSpec>,
}

/// Validated immutable graph state. DTOs can be inspected, but edits always pass validation
/// before a replacement state is returned. This type authorizes no filesystem writes.
#[derive(Clone, Debug, PartialEq)]
pub struct GraphState {
    graph: Graph,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct NodeLayout {
    pub occurrence: OccurrenceId,
    pub x: f64,
    pub y: f64,
    pub pinned: bool,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(
    tag = "kind",
    content = "value",
    rename_all = "snake_case",
    deny_unknown_fields
)]
pub enum GraphEdit {
    CreateTag(crate::Tag),
    UpdateTag {
        id: crate::TagId,
        title: String,
        color: crate::Color,
    },
    CreateCanvas(Canvas),
    AddOccurrence(Occurrence),
    AddRelationship(Relationship),
    AddSemanticRelation {
        display: Relationship,
        preset: crate::RelationPreset,
    },
    RenameRelation {
        edge: EdgeId,
        name: String,
    },
    ShowRelation {
        relation: crate::RelationId,
        display: Relationship,
    },
    ReconnectRelation(Relationship),
    ReferenceGroup {
        canvas: CanvasId,
        #[serde(deserialize_with = "crate::graph_store::unique_map")]
        placements: std::collections::BTreeMap<OccurrenceId, NodeLayout>,
    },
    Line(crate::LineEdit),
    RenameCanvas {
        canvas: CanvasId,
        title: String,
    },
    RemoveRelationship {
        edge: EdgeId,
    },
    InsertTimeline(Occurrence),
    SetEvent {
        occurrence: OccurrenceId,
        date: EventDate,
        order: u64,
    },
    SetEventDate {
        occurrence: OccurrenceId,
        date: EventDate,
    },
    ReorderTimelineGroup {
        canvas: CanvasId,
        #[serde(
            default,
            skip_serializing_if = "Option::is_none",
            deserialize_with = "crate::graph_store::present_field"
        )]
        track: Option<TrackId>,
        date: EventDate,
        occurrences: Vec<OccurrenceId>,
    },
    SplitTimeline {
        from: OccurrenceId,
        to: OccurrenceId,
        segment: SegmentId,
    },
    JoinTimeline {
        from: OccurrenceId,
        to: OccurrenceId,
    },
    CreateTrackWithEvent {
        track: Track,
        event: Occurrence,
    },
    AddFreeChild(Occurrence),
    ChangeTimelineDirection {
        canvas: CanvasId,
        direction: crate::TimelineDirection,
    },
    SetTrackPosition {
        track: TrackId,
        position: f64,
    },
    SetSchedule {
        occurrence: OccurrenceId,
        schedule: ScheduleStatus,
    },
    SetFreeChildDate {
        occurrence: OccurrenceId,
        date: Option<EventDate>,
    },
    Reparent {
        occurrence: OccurrenceId,
        parent: Option<OccurrenceId>,
    },
    UpdateLayout(Vec<NodeLayout>),
    SetGeometry {
        occurrence: OccurrenceId,
        geometry: crate::NodeGeometry,
    },
    SetCollapsed {
        occurrence: OccurrenceId,
        collapsed: bool,
    },
    SetSubcanvasHidden {
        occurrence: OccurrenceId,
        hidden: bool,
    },
}

impl GraphState {
    pub fn new(graph: Graph) -> Result<Self> {
        graph.validate()?;
        Ok(Self { graph })
    }

    pub fn graph(&self) -> &Graph {
        &self.graph
    }

    /// Explicit schema1 migration proposal. Every occurrence needs a reviewed size;
    /// the original bytes remain the transaction guard, never a rewritten archive.
    pub fn with_geometry(
        &self,
        choices: &BTreeMap<OccurrenceId, crate::NodeGeometry>,
    ) -> Result<Self> {
        if self.graph.schema != crate::GRAPH_SCHEMA {
            return Err(crate::Error::Schema(self.graph.schema));
        }
        if !self.graph.occurrences.keys().eq(choices.keys()) {
            return Err(crate::Error::Geometry(
                "migration requires exact occurrence coverage",
            ));
        }
        let mut graph = self.graph.clone();
        graph.schema = crate::GEOMETRY_GRAPH_SCHEMA;
        for (id, geometry) in choices {
            node_mut(&mut graph, *id)?.set_geometry(*geometry);
        }
        Self::new(graph)
    }

    /// Explicit schema 2 -> 3 migration proposal. Legacy geometry and segment breaks are preserved.
    pub fn with_multitrack(
        &self,
        canvases: &BTreeMap<CanvasId, TimelineCanvasUpgrade>,
        occurrence_tracks: &BTreeMap<OccurrenceId, TrackId>,
    ) -> Result<Self> {
        if self.graph.schema != crate::GEOMETRY_GRAPH_SCHEMA {
            return Err(crate::Error::Schema(self.graph.schema));
        }
        let timeline_canvases: BTreeSet<CanvasId> = self
            .graph
            .canvases
            .iter()
            .filter(|(_, c)| c.narrative == Narrative::Timeline)
            .map(|(id, _)| *id)
            .collect();
        let upgrade_keys: BTreeSet<CanvasId> = canvases.keys().copied().collect();
        if upgrade_keys != timeline_canvases {
            return Err(crate::Error::Graph(
                "multitrack migration requires exact timeline canvas coverage".into(),
            ));
        }
        let timeline_occurrences: BTreeSet<OccurrenceId> = self
            .graph
            .occurrences
            .iter()
            .filter(|(_, n)| timeline_canvases.contains(&n.canvas))
            .map(|(id, _)| *id)
            .collect();
        let track_keys: BTreeSet<OccurrenceId> = occurrence_tracks.keys().copied().collect();
        if track_keys != timeline_occurrences {
            return Err(crate::Error::Graph(
                "multitrack migration requires exact timeline occurrence track assignment".into(),
            ));
        }
        let mut graph = self.graph.clone();
        graph.schema = crate::MULTITRACK_GRAPH_SCHEMA;
        for (canvas_id, upgrade) in canvases {
            let canvas = graph
                .canvases
                .get_mut(canvas_id)
                .ok_or_else(|| crate::Error::Missing(canvas_id.to_string()))?;
            canvas.direction = Some(upgrade.direction);
            for spec in &upgrade.tracks {
                let track = Track {
                    id: spec.id,
                    canvas: *canvas_id,
                    name: spec.name.clone(),
                    color: spec.color.clone(),
                    position: spec.position,
                };
                insert_new(&mut graph.tracks, spec.id, track)?;
            }
        }
        let mut per_canvas_tracks: BTreeMap<(CanvasId, SegmentId), TrackId> = BTreeMap::new();
        let mut used_segments: BTreeSet<SegmentId> = self
            .graph
            .occurrences
            .values()
            .filter_map(|n| n.segment)
            .collect();
        let mut claimed_segments: BTreeMap<SegmentId, (CanvasId, TrackId)> = BTreeMap::new();
        let mut remapped_segments: BTreeMap<(SegmentId, CanvasId, TrackId), SegmentId> =
            BTreeMap::new();
        let mut sorted_ids: Vec<(CanvasId, OccurrenceId)> = self
            .graph
            .occurrences
            .values()
            .filter(|n| timeline_canvases.contains(&n.canvas))
            .map(|n| (n.canvas, n.id))
            .collect();
        sorted_ids.sort();
        for (_, id) in &sorted_ids {
            let track = occurrence_tracks[id];
            if let Some(seg) = self.graph.occurrences[id].segment {
                let key = (self.graph.occurrences[id].canvas, seg);
                if let Some(&prev) = per_canvas_tracks.get(&key)
                    && prev != track
                {
                    return Err(crate::Error::Graph(
                        "cannot split a single legacy segment across multiple tracks".into(),
                    ));
                }
                per_canvas_tracks.insert(key, track);
            }
        }
        for node in graph.occurrences.values_mut() {
            node.schedule = Some(ScheduleStatus::Normal);
            if let Some(&track) = occurrence_tracks.get(&node.id) {
                node.track = Some(track);
            }
        }
        for (canvas_id, id) in sorted_ids {
            let track = occurrence_tracks[&id];
            let node = node_mut(&mut graph, id)?;
            let Some(orig_seg) = node.segment else {
                continue;
            };
            match claimed_segments.get(&orig_seg).copied() {
                None => {
                    claimed_segments.insert(orig_seg, (canvas_id, track));
                }
                Some(owner) if owner == (canvas_id, track) => {}
                Some(_) => {
                    let replacement = match remapped_segments.get(&(orig_seg, canvas_id, track)) {
                        Some(&existing_seg) => existing_seg,
                        None => {
                            let next = crate::graph::deterministic_segment(
                                &used_segments,
                                orig_seg,
                                canvas_id,
                                track,
                            );
                            used_segments.insert(next);
                            remapped_segments.insert((orig_seg, canvas_id, track), next);
                            next
                        }
                    };
                    node.segment = Some(replacement);
                }
            }
        }
        Self::new(graph)
    }

    /// All-or-nothing domain edit. Errors preserve this state, including when a later item
    /// in a layout batch fails. Modules remain shared content references, never cloned here.
    pub fn apply(&self, edit: GraphEdit) -> Result<Self> {
        let mut graph = self.graph.clone();
        match edit {
            GraphEdit::CreateTag(tag) => insert_new(&mut graph.tags, tag.id, tag)?,
            GraphEdit::UpdateTag { id, title, color } => {
                let tag = graph
                    .tags
                    .get_mut(&id)
                    .ok_or_else(|| crate::Error::Missing(id.to_string()))?;
                tag.title = title;
                tag.color = color;
            }
            GraphEdit::CreateCanvas(canvas) => insert_new(&mut graph.canvases, canvas.id, canvas)?,
            GraphEdit::AddOccurrence(node) => {
                crate::graph_geometry::check_node_coordinates(node.x, node.y)?;
                insert_new(&mut graph.occurrences, node.id, node)?;
            }
            GraphEdit::AddRelationship(edge) => {
                if graph.schema >= crate::SHARED_GRAPH_SCHEMA {
                    graph.bind_new_relation(&edge)?;
                }
                insert_new(&mut graph.relationships, edge.id, edge)?
            }
            GraphEdit::AddSemanticRelation { display, preset } => {
                if graph.schema != crate::SEMANTIC_GRAPH_SCHEMA {
                    return Err(crate::Error::Schema(graph.schema));
                }
                if let Some(id) = self.matching_relation(display.from, display.to, Some(&preset)) {
                    return Err(crate::Error::Duplicate(id.to_string()));
                }
                graph.bind_new_relation(&display)?;
                let id = graph.binding(display.id)?;
                graph
                    .shared_relations
                    .get_mut(&id)
                    .ok_or_else(|| crate::Error::Missing(id.to_string()))?
                    .preset = Some(preset);
                insert_new(&mut graph.relationships, display.id, display)?;
            }
            GraphEdit::RenameRelation { edge, name } => {
                let id = graph.binding(edge)?;
                let relation = graph
                    .shared_relations
                    .get_mut(&id)
                    .ok_or_else(|| crate::Error::Missing(id.to_string()))?;
                relation.name = (!name.is_empty()).then_some(name);
            }
            GraphEdit::ShowRelation { relation, display } => {
                graph.show_relation(relation, display)?;
            }
            GraphEdit::ReconnectRelation(display) => graph.reconnect_relation(display)?,
            GraphEdit::ReferenceGroup { canvas, placements } => {
                if graph.schema < crate::SHARED_GRAPH_SCHEMA {
                    return Err(crate::Error::Schema(graph.schema));
                }
                let mut bindings = std::mem::take(&mut graph.relation_bindings);
                crate::relation_preview::group::place_group(
                    self.graph(),
                    &self.graph().relation_bindings,
                    &mut graph,
                    &mut bindings,
                    canvas,
                    &placements,
                )?;
                graph.relation_bindings = bindings;
            }
            GraphEdit::Line(edit) => graph.edit_line(edit)?,
            GraphEdit::RenameCanvas { canvas, title } => {
                graph
                    .canvases
                    .get_mut(&canvas)
                    .ok_or_else(|| crate::Error::Missing(canvas.to_string()))?
                    .title = title
            }
            GraphEdit::RemoveRelationship { edge } => {
                graph
                    .relationships
                    .remove(&edge)
                    .ok_or_else(|| crate::Error::Missing(edge.to_string()))?;
                graph.relation_bindings.remove(&edge);
                graph.relationship_anchors.remove(&edge);
                graph.relationship_curves.remove(&edge);
            }
            GraphEdit::InsertTimeline(node) => {
                crate::graph_geometry::check_node_coordinates(node.x, node.y)?;
                crate::graph_narrative::insert_timeline(&mut graph, node)?
            }
            GraphEdit::SetEvent {
                occurrence,
                date,
                order,
            } => crate::graph_narrative::set_event(&mut graph, occurrence, date, order)?,
            GraphEdit::SetEventDate { occurrence, date } => {
                crate::graph_narrative::set_event_date(&mut graph, occurrence, date)?
            }
            GraphEdit::ReorderTimelineGroup {
                canvas,
                track,
                date,
                occurrences,
            } => crate::graph_narrative::reorder_timeline_group(
                &mut graph,
                canvas,
                track,
                &date,
                &occurrences,
            )?,
            GraphEdit::SplitTimeline { from, to, segment } => {
                crate::graph_narrative::split_timeline(&mut graph, from, to, segment)?
            }
            GraphEdit::JoinTimeline { from, to } => {
                crate::graph_narrative::join_timeline(&mut graph, from, to)?
            }
            GraphEdit::CreateTrackWithEvent { track, event } => {
                crate::graph_narrative::create_track_with_event(&mut graph, track, event)?
            }
            GraphEdit::AddFreeChild(node) => {
                crate::graph_narrative::add_free_child(&mut graph, node)?
            }
            GraphEdit::ChangeTimelineDirection { canvas, direction } => {
                crate::graph_narrative::change_timeline_direction(&mut graph, canvas, direction)?
            }
            GraphEdit::SetTrackPosition { track, position } => {
                crate::graph_narrative::set_track_position(&mut graph, track, position)?
            }
            GraphEdit::SetSchedule {
                occurrence,
                schedule,
            } => crate::graph_narrative::set_schedule(&mut graph, occurrence, schedule)?,
            GraphEdit::SetFreeChildDate { occurrence, date } => {
                crate::graph_narrative::set_free_child_date(&mut graph, occurrence, date)?
            }
            GraphEdit::Reparent { occurrence, parent } => {
                node_mut(&mut graph, occurrence)?.parent = parent
            }
            GraphEdit::UpdateLayout(layouts) => {
                let mut seen = BTreeSet::new();
                for layout in layouts {
                    crate::graph_geometry::check_node_coordinates(layout.x, layout.y)?;
                    if !seen.insert(layout.occurrence) {
                        return Err(crate::Error::Duplicate(layout.occurrence.to_string()));
                    }
                    let node = node_mut(&mut graph, layout.occurrence)?;
                    node.x = layout.x;
                    node.y = layout.y;
                    node.pinned = layout.pinned;
                }
            }
            GraphEdit::SetGeometry {
                occurrence,
                geometry,
            } => {
                let node = node_mut(&mut graph, occurrence)?;
                let old = node
                    .geometry()?
                    .ok_or(crate::Error::Geometry("upgrade required before resize"))?;
                node.x += (old.width() - geometry.width()) / 2.0;
                node.y += (old.height() - geometry.height()) / 2.0;
                node.set_geometry(geometry);
            }
            GraphEdit::SetCollapsed {
                occurrence,
                collapsed,
            } => node_mut(&mut graph, occurrence)?.collapsed = collapsed,
            GraphEdit::SetSubcanvasHidden { occurrence, hidden } => {
                node_mut(&mut graph, occurrence)?.hide_subcanvas = hidden
            }
        }
        Self::new(graph)
    }
}

fn node_mut(graph: &mut Graph, id: OccurrenceId) -> Result<&mut Occurrence> {
    graph
        .occurrences
        .get_mut(&id)
        .ok_or_else(|| crate::Error::Missing(id.to_string()))
}

fn insert_new<K: Ord + Display, V>(map: &mut BTreeMap<K, V>, id: K, value: V) -> Result<()> {
    match map.entry(id) {
        Entry::Vacant(entry) => {
            entry.insert(value);
            Ok(())
        }
        Entry::Occupied(entry) => Err(crate::Error::Duplicate(entry.key().to_string())),
    }
}

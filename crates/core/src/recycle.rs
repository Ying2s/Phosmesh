//! Immutable graph removal evidence. Platforms must archive it before publishing removal.
use crate::{
    CanvasId, EdgeId, Graph, GraphState, MAX_GRAPH_BYTES, ModuleId, Narrative, OccurrenceId,
    ScheduleStatus, SegmentId, TimelineCanvasUpgrade, Track, TrackId,
};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, VecDeque};

pub const MAX_RECYCLE_BYTES: usize = MAX_GRAPH_BYTES;
pub const MAX_RECYCLE_BATCH_POINTS: usize = 4096;

/// Canonical, single-canvas, non-empty set of occurrences checked against one original graph.
#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
#[serde(transparent)]
pub struct PointBatch(BTreeSet<OccurrenceId>);

impl PointBatch {
    pub fn new(original: &GraphState, ids: impl IntoIterator<Item = OccurrenceId>) -> Result<Self> {
        let mut iter = ids.into_iter();
        check_batch_ids(original, &mut iter).map(Self)
    }

    pub fn ids(&self) -> &BTreeSet<OccurrenceId> {
        &self.0
    }

    pub(crate) fn validate_against(&self, graph: &Graph) -> Result<()> {
        let mut canvas = None;
        for id in &self.0 {
            let node_canvas = graph.node(*id)?.canvas;
            match canvas {
                None => canvas = Some(node_canvas),
                Some(expected) if expected != node_canvas => {
                    return Err(RecycleError::CrossCanvasBatch);
                }
                Some(_) => {}
            }
        }
        Ok(())
    }
}

fn check_batch_ids(
    original: &GraphState,
    ids: &mut dyn Iterator<Item = OccurrenceId>,
) -> Result<BTreeSet<OccurrenceId>> {
    let mut set = BTreeSet::new();
    let mut canvas = None;
    for id in ids {
        if set.len() >= MAX_RECYCLE_BATCH_POINTS {
            return Err(RecycleError::BatchLimit(MAX_RECYCLE_BATCH_POINTS));
        }
        if !set.insert(id) {
            return Err(crate::Error::Duplicate(id.to_string()).into());
        }
        let node_canvas = original.graph().node(id)?.canvas;
        match canvas {
            None => canvas = Some(node_canvas),
            Some(expected) if expected != node_canvas => {
                return Err(RecycleError::CrossCanvasBatch);
            }
            Some(_) => {}
        }
    }
    if set.is_empty() {
        return Err(RecycleError::EmptyBatch);
    }
    Ok(set)
}

impl<'de> Deserialize<'de> for PointBatch {
    fn deserialize<D>(deserializer: D) -> std::result::Result<Self, D::Error>
    where
        D: serde::Deserializer<'de>,
    {
        struct BatchVisitor;
        impl<'de> serde::de::Visitor<'de> for BatchVisitor {
            type Value = PointBatch;
            fn expecting(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
                formatter.write_str("a canonical non-empty batch of occurrence identities")
            }
            fn visit_seq<A>(self, mut seq: A) -> std::result::Result<Self::Value, A::Error>
            where
                A: serde::de::SeqAccess<'de>,
            {
                let mut set = BTreeSet::new();
                let mut previous = None;
                while let Some(id) = seq.next_element::<OccurrenceId>()? {
                    if set.len() >= MAX_RECYCLE_BATCH_POINTS {
                        return Err(serde::de::Error::custom(format!(
                            "recycle batch exceeds {MAX_RECYCLE_BATCH_POINTS} points"
                        )));
                    }
                    if let Some(prev) = previous {
                        match id.cmp(&prev) {
                            std::cmp::Ordering::Equal => {
                                return Err(serde::de::Error::custom(format!(
                                    "duplicate identity: {id}"
                                )));
                            }
                            std::cmp::Ordering::Less => {
                                return Err(serde::de::Error::custom(
                                    "recycle batch target must be in canonical order",
                                ));
                            }
                            std::cmp::Ordering::Greater => {}
                        }
                    }
                    set.insert(id);
                    previous = Some(id);
                }
                if set.is_empty() {
                    return Err(serde::de::Error::custom(
                        "recycle batch target cannot be empty",
                    ));
                }
                Ok(PointBatch(set))
            }
        }
        deserializer.deserialize_seq(BatchVisitor)
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(
    tag = "kind",
    content = "id",
    rename_all = "snake_case",
    deny_unknown_fields
)]
pub enum RecycleTarget {
    Relation(crate::RelationId),
    Occurrence(OccurrenceId),
    Point(OccurrenceId),
    CreatedPoint {
        occurrence: OccurrenceId,
        module: ModuleId,
    },
    Module(ModuleId),
    Points(PointBatch),
}

impl RecycleTarget {
    pub fn points(
        original: &GraphState,
        ids: impl IntoIterator<Item = OccurrenceId>,
    ) -> Result<Self> {
        PointBatch::new(original, ids).map(Self::Points)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct RemovalImpact {
    pub selected: BTreeSet<OccurrenceId>,
    pub occurrences: BTreeSet<OccurrenceId>,
    pub canvases: BTreeSet<CanvasId>,
    pub tracks: BTreeSet<TrackId>,
    pub relationships: BTreeSet<EdgeId>,
    pub free_lines: BTreeSet<crate::FreeLineId>,
    pub parent_edges: BTreeSet<(OccurrenceId, OccurrenceId)>,
    pub timechain_links: BTreeSet<(OccurrenceId, OccurrenceId)>,
    pub reparented: BTreeSet<OccurrenceId>,
    pub promoted: BTreeSet<OccurrenceId>,
    pub modules: BTreeSet<ModuleId>,
    /// Content referenced by the removed structure and still referenced elsewhere.
    pub shared_modules: BTreeSet<ModuleId>,
    /// Only an explicit global target authorizes a later application-level content removal.
    pub content_target: Option<ModuleId>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct RestorePlacement {
    pub canvas: CanvasId,
    pub parent: Option<OccurrenceId>,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct RestoreOptions {
    pub placements: BTreeMap<OccurrenceId, RestorePlacement>,
    pub geometry: BTreeMap<OccurrenceId, crate::NodeGeometry>,
    pub tracks: BTreeMap<OccurrenceId, TrackId>,
    pub canvas_tracks: BTreeMap<CanvasId, TimelineCanvasUpgrade>,
}

#[derive(Debug, thiserror::Error)]
pub enum RecycleError {
    #[error(transparent)]
    Core(#[from] crate::Error),
    #[error("invalid recycle record: {0}")]
    Record(String),
    #[error("recycle batch target cannot be empty")]
    EmptyBatch,
    #[error("recycle batch exceeds {0} points")]
    BatchLimit(usize),
    #[error("recycle batch points must belong to one canvas")]
    CrossCanvasBatch,
    #[error("restore would overwrite {kind} {id}")]
    Occupied { kind: &'static str, id: String },
    #[error("restore requires an explicit destination for occurrence {occurrence}")]
    DestinationRequired { occurrence: OccurrenceId },
    #[error("restore destination does not belong to a removed branch root: {0}")]
    UnexpectedPlacement(OccurrenceId),
    #[error("restoration child attachment changed: {0}")]
    ReparentConflict(OccurrenceId),
    #[error("restoration requires reviewed geometry for occurrence {0}")]
    GeometryRequired(OccurrenceId),
    #[error("unexpected restoration geometry for occurrence {0}")]
    UnexpectedGeometry(OccurrenceId),
    #[error("restoration requires an explicit track for timeline event {0}")]
    TrackRequired(OccurrenceId),
    #[error("unexpected restoration track for occurrence {0}")]
    UnexpectedTrack(OccurrenceId),
    #[error("restoration requires track setup for deleted timeline subcanvas {0}")]
    TimelineCanvasRequired(CanvasId),
    #[error("unexpected timeline canvas track setup for canvas {0}")]
    UnexpectedTimelineCanvas(CanvasId),
    #[error("restoration track {track} does not belong to destination canvas {canvas}")]
    InvalidTrack { track: TrackId, canvas: CanvasId },
    #[error("cannot restore graph schema {archive} into schema {current}")]
    GraphVersion { archive: u32, current: u32 },
}
type Result<T> = std::result::Result<T, RecycleError>;

/// A checked graph-only plan, not a receipt or permission to delete Markdown. Global module
/// existence/content must be admitted against the application's coherent document snapshot.
#[derive(Clone, Debug, PartialEq)]
pub struct GraphRecyclePlan {
    original: GraphState,
    remaining: GraphState,
    target: RecycleTarget,
    impact: RemovalImpact,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Record {
    schema: u32,
    target: RecycleTarget,
    original: Graph,
}

impl GraphRecyclePlan {
    pub fn new(original: &GraphState, target: RecycleTarget) -> Result<Self> {
        original.render()?;
        let selected = match &target {
            RecycleTarget::Relation(id) => {
                if !original.graph().shared_relations.contains_key(id) {
                    return Err(crate::Error::Missing(id.to_string()).into());
                }
                BTreeSet::new()
            }
            RecycleTarget::Occurrence(id)
            | RecycleTarget::Point(id)
            | RecycleTarget::CreatedPoint { occurrence: id, .. } => {
                original.graph().node(*id)?;
                BTreeSet::from([*id])
            }
            RecycleTarget::Points(batch) => {
                batch.validate_against(original.graph())?;
                batch.ids().clone()
            }
            RecycleTarget::Module(module) => original
                .graph()
                .occurrences
                .values()
                .filter(|node| node.module == *module)
                .map(|node| node.id)
                .collect(),
        };
        let point_only = matches!(
            target,
            RecycleTarget::Point(_) | RecycleTarget::CreatedPoint { .. } | RecycleTarget::Points(_)
        );
        let (occurrences, canvases) =
            removal_closure(original.graph(), selected.clone(), point_only);
        let relationships: BTreeSet<_> = original
            .graph()
            .relationships
            .values()
            .filter(|edge| match &target {
                RecycleTarget::Relation(id) => {
                    original.graph().relation_bindings.get(&edge.id) == Some(id)
                }
                _ => occurrences.contains(&edge.from) || occurrences.contains(&edge.to),
            })
            .map(|edge| edge.id)
            .collect();
        let parent_edges = affected_parent_edges(original.graph(), &occurrences);
        let timechain_links = affected_timechain_links(original.graph(), &occurrences);
        let mut remaining = original.graph().clone();
        remaining
            .shared_relations
            .retain(|id, relation| match &target {
                RecycleTarget::Relation(selected) => id != selected,
                RecycleTarget::Module(module) => relation.from != *module && relation.to != *module,
                _ => true,
            });
        remaining
            .occurrences
            .retain(|id, _| !occurrences.contains(id));
        remaining.canvases.retain(|id, _| !canvases.contains(id));
        let tracks: BTreeSet<TrackId> = original
            .graph()
            .tracks
            .iter()
            .filter_map(|(id, t)| canvases.contains(&t.canvas).then_some(*id))
            .collect();
        remaining.tracks.retain(|id, _| !tracks.contains(id));
        remaining
            .relationships
            .retain(|id, _| !relationships.contains(id));
        remaining
            .relation_bindings
            .retain(|id, _| !relationships.contains(id));
        remaining
            .relationship_anchors
            .retain(|id, _| !relationships.contains(id));
        remaining
            .relationship_curves
            .retain(|id, _| !relationships.contains(id));
        let free_lines: BTreeSet<_> = remaining
            .free_lines
            .values()
            .filter(|line| canvases.contains(&line.canvas))
            .map(|line| line.id)
            .collect();
        remaining
            .free_lines
            .retain(|id, _| !free_lines.contains(id));
        if let RecycleTarget::CreatedPoint { occurrence, module } = &target
            && (original.graph().node(*occurrence)?.module != *module
                || original
                    .graph()
                    .occurrences
                    .values()
                    .filter(|n| n.module == *module)
                    .count()
                    != 1)
        {
            return Err(crate::Error::Graph(
                "created-point cleanup requires one exact reference".into(),
            )
            .into());
        }
        let mut reparented = BTreeSet::new();
        let mut promoted = BTreeSet::new();
        let mut ancestor_cache = BTreeMap::new();
        if point_only {
            let mut orphans = Vec::new();
            let surviving_ids: Vec<_> = remaining.occurrences.keys().copied().collect();
            for id in surviving_ids {
                let (node_parent, node_canvas, had_date) = {
                    let node = &remaining.occurrences[&id];
                    (node.parent, node.canvas, node.date.is_some())
                };
                if !node_parent.is_some_and(|p| occurrences.contains(&p)) {
                    continue;
                }
                let surviving = nearest_surviving_ancestor(
                    original.graph(),
                    &occurrences,
                    node_parent,
                    &mut ancestor_cache,
                )?;
                if surviving.is_none()
                    && remaining
                        .canvases
                        .get(&node_canvas)
                        .is_some_and(|c| c.narrative == Narrative::Timeline)
                {
                    let root_id = timeline_root_ancestor(original.graph(), id)?;
                    orphans.push((!had_date, id, root_id));
                } else {
                    reparented.insert(id);
                    if let Some(node) = remaining.occurrences.get_mut(&id) {
                        node.parent = surviving;
                    }
                }
            }
            // Existing dates take earlier order slots than children inheriting the removed root's date.
            orphans.sort();
            for (_, orphan_id, root_id) in orphans {
                let root = original.graph().node(root_id)?;
                let orig_track = root.track.ok_or_else(|| {
                    crate::Error::Graph("timeline ancestor lacks track during promotion".into())
                })?;
                let existing_date = remaining.occurrences[&orphan_id].date.clone();
                let target_date = existing_date.or_else(|| root.date.clone());
                let max_order = remaining
                    .occurrences
                    .values()
                    .filter(|n| {
                        n.canvas == root.canvas
                            && n.parent.is_none()
                            && n.track == Some(orig_track)
                            && n.date.as_ref() == target_date.as_ref()
                    })
                    .map(|n| n.order)
                    .max();
                let next_order = match max_order {
                    None => 0,
                    Some(m) => m.checked_add(1).ok_or_else(|| {
                        crate::Error::Graph(
                            "timeline order exhausted during child promotion".into(),
                        )
                    })?,
                };
                let promoted_node = remaining
                    .occurrences
                    .get_mut(&orphan_id)
                    .ok_or_else(|| crate::Error::Missing(orphan_id.to_string()))?;
                promoted_node.parent = None;
                promoted_node.track = Some(orig_track);
                promoted_node.date = target_date;
                promoted_node.segment = root.segment;
                promoted_node.order = next_order;
                reparented.insert(orphan_id);
                promoted.insert(orphan_id);
            }
        }
        let kept_modules: BTreeSet<_> = remaining
            .occurrences
            .values()
            .map(|n| n.module)
            .chain(remaining.relation_modules())
            .collect();
        let content_target = match &target {
            RecycleTarget::Module(id) | RecycleTarget::CreatedPoint { module: id, .. } => Some(*id),
            _ => None,
        };
        if let Some(module) = content_target
            && remaining.relation_modules().any(|id| id == module)
        {
            return Err(RecycleError::Record(
                "module is still referenced by a shared relation".into(),
            ));
        }
        let modules = occurrences
            .iter()
            .map(|id| original.graph().occurrences[id].module)
            .chain(content_target)
            .collect();
        let shared_modules = occurrences
            .iter()
            .map(|id| original.graph().occurrences[id].module)
            .filter(|id| kept_modules.contains(id))
            .collect();
        Ok(Self {
            original: original.clone(),
            remaining: GraphState::new(remaining)?,
            target,
            impact: RemovalImpact {
                selected,
                occurrences,
                canvases,
                tracks,
                relationships,
                free_lines,
                parent_edges,
                timechain_links,
                reparented,
                promoted,
                modules,
                shared_modules,
                content_target,
            },
        })
    }
    pub fn target(&self) -> RecycleTarget {
        self.target.clone()
    }
    /// Includes definitions with no display. The archive already retains the complete original graph.
    pub fn archived_relations(
        &self,
    ) -> impl Iterator<Item = (&crate::RelationId, &crate::SharedRelation)> {
        self.original
            .graph()
            .shared_relations
            .iter()
            .filter(|(id, _)| !self.remaining.graph().shared_relations.contains_key(id))
    }
    pub fn original(&self) -> &GraphState {
        &self.original
    }
    pub fn remaining(&self) -> &GraphState {
        &self.remaining
    }
    pub fn impact(&self) -> &RemovalImpact {
        &self.impact
    }

    pub fn render(&self) -> Result<String> {
        let source = serde_json::to_string(&Record {
            schema: expected_schema(self.original.graph().schema, &self.target)?,
            target: self.target.clone(),
            original: self.original.graph().clone(),
        })
        .map_err(|e| RecycleError::Record(e.to_string()))?;
        if source.len() > MAX_RECYCLE_BYTES {
            return Err(crate::Error::Limit(MAX_RECYCLE_BYTES).into());
        }
        Ok(source)
    }
    pub fn parse(source: &str) -> Result<Self> {
        if source.len() > MAX_RECYCLE_BYTES {
            return Err(crate::Error::Limit(MAX_RECYCLE_BYTES).into());
        }
        let record: Record =
            serde_json::from_str(source).map_err(|e| RecycleError::Record(e.to_string()))?;
        if !matches!(record.schema, 1..=8) {
            return Err(crate::Error::Schema(record.schema).into());
        }
        let original = GraphState::new(record.original)?;
        if record.schema != expected_schema(original.graph().schema, &record.target)? {
            return Err(crate::Error::Schema(record.schema).into());
        }
        Self::new(&original, record.target)
    }

    pub fn roots(&self) -> BTreeSet<OccurrenceId> {
        self.impact
            .occurrences
            .iter()
            .copied()
            .filter(|id| {
                let node = &self.original.graph().occurrences[id];
                !self.impact.canvases.contains(&node.canvas)
                    && node
                        .parent
                        .is_none_or(|parent| !self.impact.occurrences.contains(&parent))
            })
            .collect()
    }

    /// Merge only the removed structure. Existing identities are never overwritten, even
    /// when their bytes match. Missing original attachments require an explicit choice.
    pub fn restore_into(
        &self,
        current: &GraphState,
        placements: &BTreeMap<OccurrenceId, RestorePlacement>,
    ) -> Result<GraphState> {
        self.restore_into_with_geometry(current, placements, &BTreeMap::new())
    }

    /// Geometry choices convert only the restored legacy occurrences. The archive and
    /// all current occurrences remain unchanged; newer geometry is never downgraded.
    pub fn restore_into_with_geometry(
        &self,
        current: &GraphState,
        placements: &BTreeMap<OccurrenceId, RestorePlacement>,
        geometry: &BTreeMap<OccurrenceId, crate::NodeGeometry>,
    ) -> Result<GraphState> {
        self.restore_into_with_options(
            current,
            &RestoreOptions {
                placements: placements.clone(),
                geometry: geometry.clone(),
                tracks: BTreeMap::new(),
                canvas_tracks: BTreeMap::new(),
            },
        )
    }

    /// Schema-3 restoration admits explicit geometry (from schema 1), track assignments,
    /// deleted timeline subcanvas setups, and branch placements while preserving legacy breaks.
    pub fn restore_into_with_options(
        &self,
        current: &GraphState,
        options: &RestoreOptions,
    ) -> Result<GraphState> {
        let orig_schema = self.original.graph().schema;
        let cur_schema = current.graph().schema;
        let needs_geometry =
            orig_schema == crate::GRAPH_SCHEMA && cur_schema >= crate::GEOMETRY_GRAPH_SCHEMA;
        let upgrading_multitrack = orig_schema < crate::MULTITRACK_GRAPH_SCHEMA
            && cur_schema >= crate::MULTITRACK_GRAPH_SCHEMA;
        let compatible = orig_schema <= cur_schema;
        if !compatible {
            return Err(RecycleError::GraphVersion {
                archive: orig_schema,
                current: cur_schema,
            });
        }
        self.check_geometry_options(needs_geometry, &options.geometry)?;
        self.check_canvas_track_options(cur_schema, upgrading_multitrack, &options.canvas_tracks)?;
        let roots = self.roots();
        if let Some(id) = options.placements.keys().find(|id| !roots.contains(id)) {
            return Err(RecycleError::UnexpectedPlacement(*id));
        }
        let mut graph = current.graph().clone();
        self.insert_archived_items(&mut graph, cur_schema, options)?;
        self.apply_restored_placements(&mut graph, &roots, &options.placements)?;
        if cur_schema >= crate::MULTITRACK_GRAPH_SCHEMA {
            self.resolve_multitrack_restoration(current.graph(), &mut graph, &options.tracks)?;
        } else if let Some((id, _)) = options.tracks.iter().next() {
            return Err(RecycleError::UnexpectedTrack(*id));
        }
        if matches!(
            self.target,
            RecycleTarget::Point(_) | RecycleTarget::CreatedPoint { .. } | RecycleTarget::Points(_)
        ) {
            self.restore_reparented(&mut graph)?;
        }
        if let RecycleTarget::Points(batch) = &self.target {
            batch.validate_against(&graph)?;
        }
        Ok(GraphState::new(graph)?)
    }

    fn check_geometry_options(
        &self,
        needs_geometry: bool,
        geometry: &BTreeMap<OccurrenceId, crate::NodeGeometry>,
    ) -> Result<()> {
        for id in geometry.keys() {
            if !needs_geometry || !self.impact.occurrences.contains(id) {
                return Err(RecycleError::UnexpectedGeometry(*id));
            }
        }
        if needs_geometry {
            for id in &self.impact.occurrences {
                if !geometry.contains_key(id) {
                    return Err(RecycleError::GeometryRequired(*id));
                }
            }
        }
        Ok(())
    }

    fn check_canvas_track_options(
        &self,
        cur_schema: u32,
        upgrading_multitrack: bool,
        canvas_tracks: &BTreeMap<CanvasId, TimelineCanvasUpgrade>,
    ) -> Result<()> {
        if cur_schema < crate::MULTITRACK_GRAPH_SCHEMA || !upgrading_multitrack {
            if let Some((id, _)) = canvas_tracks.iter().next() {
                return Err(RecycleError::UnexpectedTimelineCanvas(*id));
            }
            return Ok(());
        }
        let expected: BTreeSet<CanvasId> = self
            .impact
            .canvases
            .iter()
            .copied()
            .filter(|id| self.original.graph().canvases[id].narrative == Narrative::Timeline)
            .collect();
        for id in canvas_tracks.keys() {
            if !expected.contains(id) {
                return Err(RecycleError::UnexpectedTimelineCanvas(*id));
            }
        }
        for id in expected {
            if !canvas_tracks.contains_key(&id) {
                return Err(RecycleError::TimelineCanvasRequired(id));
            }
        }
        Ok(())
    }

    fn insert_archived_items(
        &self,
        graph: &mut Graph,
        cur_schema: u32,
        options: &RestoreOptions,
    ) -> Result<()> {
        for id in &self.impact.canvases {
            require_vacant(graph.canvases.contains_key(id), "canvas", id)?;
            let mut canvas = self.original.graph().canvases[id].clone();
            if let Some(upgrade) = options.canvas_tracks.get(id) {
                canvas.direction = Some(upgrade.direction);
                for spec in &upgrade.tracks {
                    require_vacant(graph.tracks.contains_key(&spec.id), "track", &spec.id)?;
                    graph.tracks.insert(
                        spec.id,
                        Track {
                            id: spec.id,
                            canvas: *id,
                            name: spec.name.clone(),
                            color: spec.color.clone(),
                            position: spec.position,
                        },
                    );
                }
            }
            graph.canvases.insert(*id, canvas);
        }
        for id in &self.impact.tracks {
            require_vacant(graph.tracks.contains_key(id), "track", id)?;
            graph
                .tracks
                .insert(*id, self.original.graph().tracks[id].clone());
        }
        for id in &self.impact.occurrences {
            require_vacant(graph.occurrences.contains_key(id), "occurrence", id)?;
            let mut node = self.original.graph().occurrences[id].clone();
            if let Some(size) = options.geometry.get(id) {
                node.set_geometry(*size);
            }
            if cur_schema >= crate::MULTITRACK_GRAPH_SCHEMA && node.schedule.is_none() {
                node.schedule = Some(ScheduleStatus::Normal);
            }
            graph.occurrences.insert(*id, node);
        }
        for (id, relation) in self.archived_relations() {
            require_vacant(
                graph.shared_relations.contains_key(id),
                "shared relation",
                id,
            )?;
            graph.shared_relations.insert(*id, relation.clone());
        }
        for id in &self.impact.relationships {
            require_vacant(graph.relationships.contains_key(id), "relationship", id)?;
            graph
                .relationships
                .insert(*id, self.original.graph().relationships[id].clone());
            if graph.schema >= crate::SHARED_GRAPH_SCHEMA {
                if let Some(binding) = self.original.graph().relation_bindings.get(id) {
                    let prior = &self.original.graph().shared_relations[binding];
                    let current = graph
                        .shared_relations
                        .get(binding)
                        .ok_or_else(|| crate::Error::Missing(binding.to_string()))?;
                    if (prior.source, prior.from, prior.to)
                        != (current.source, current.from, current.to)
                    {
                        return Err(RecycleError::Record(
                            "shared relation endpoints or source changed".into(),
                        ));
                    }
                    graph.relation_bindings.insert(*id, *binding);
                } else {
                    graph.bind_new_relation(&self.original.graph().relationships[id])?;
                }
            }
            if let Some(pair) = self.original.graph().relationship_anchors.get(id) {
                graph.relationship_anchors.insert(*id, *pair);
            }
            if let Some(points) = self.original.graph().relationship_curves.get(id) {
                graph.relationship_curves.insert(*id, points.clone());
            }
        }
        for id in &self.impact.free_lines {
            require_vacant(graph.free_lines.contains_key(id), "free line", id)?;
            graph
                .free_lines
                .insert(*id, self.original.graph().free_lines[id]);
        }
        Ok(())
    }

    fn apply_restored_placements(
        &self,
        graph: &mut Graph,
        roots: &BTreeSet<OccurrenceId>,
        placements: &BTreeMap<OccurrenceId, RestorePlacement>,
    ) -> Result<()> {
        for &root in roots {
            let node = &self.original.graph().occurrences[&root];
            let orig_narrative = self.original.graph().canvases[&node.canvas].narrative;
            if let Some(placement) = placements.get(&root) {
                let destination = graph
                    .canvases
                    .get(&placement.canvas)
                    .ok_or(RecycleError::DestinationRequired { occurrence: root })?;
                if destination.narrative != orig_narrative {
                    return Err(RecycleError::DestinationRequired { occurrence: root });
                }
                if destination.narrative == Narrative::Timeline
                    && ((node.parent.is_none() && placement.parent.is_some())
                        || (node.parent.is_some() && placement.parent.is_none()))
                {
                    return Err(RecycleError::DestinationRequired { occurrence: root });
                }
                self.place_branch(graph, root, *placement)?;
            } else if !graph.canvases.contains_key(&node.canvas)
                || node.parent.is_some_and(|parent| {
                    graph
                        .occurrences
                        .get(&parent)
                        .is_none_or(|p| p.canvas != node.canvas)
                })
                || graph.canvases[&node.canvas].narrative != orig_narrative
            {
                return Err(RecycleError::DestinationRequired { occurrence: root });
            }
        }
        Ok(())
    }

    fn resolve_multitrack_restoration(
        &self,
        existing: &Graph,
        graph: &mut Graph,
        tracks: &BTreeMap<OccurrenceId, TrackId>,
    ) -> Result<()> {
        for id in tracks.keys() {
            if !self.impact.occurrences.contains(id) {
                return Err(RecycleError::UnexpectedTrack(*id));
            }
            let node = &graph.occurrences[id];
            if graph.canvases[&node.canvas].narrative != Narrative::Timeline
                || node.parent.is_some()
            {
                return Err(RecycleError::UnexpectedTrack(*id));
            }
        }
        let mut segment_owners: BTreeMap<SegmentId, (CanvasId, Option<TrackId>)> = BTreeMap::new();
        for node in existing.occurrences.values() {
            if let Some(segment) = node.segment {
                segment_owners.insert(segment, (node.canvas, node.track));
            }
        }
        let mut segment_targets: BTreeMap<SegmentId, BTreeSet<(CanvasId, TrackId)>> =
            BTreeMap::new();
        for id in &self.impact.occurrences {
            let dest_canvas = graph.occurrences[id].canvas;
            let is_timeline_main = graph.canvases[&dest_canvas].narrative == Narrative::Timeline
                && graph.occurrences[id].parent.is_none();
            if !is_timeline_main {
                continue;
            }
            let target_track = if let Some(&chosen) = tracks.get(id) {
                if !graph
                    .tracks
                    .get(&chosen)
                    .is_some_and(|t| t.canvas == dest_canvas)
                {
                    return Err(RecycleError::InvalidTrack {
                        track: chosen,
                        canvas: dest_canvas,
                    });
                }
                chosen
            } else {
                let orig = &self.original.graph().occurrences[id];
                let Some(orig_track) = orig.track else {
                    return Err(RecycleError::TrackRequired(*id));
                };
                if !graph
                    .tracks
                    .get(&orig_track)
                    .is_some_and(|t| t.canvas == dest_canvas)
                {
                    return Err(RecycleError::TrackRequired(*id));
                }
                orig_track
            };
            let node = graph
                .occurrences
                .get_mut(id)
                .ok_or_else(|| crate::Error::Missing(id.to_string()))?;
            node.track = Some(target_track);
            if let Some(segment) = node.segment {
                segment_targets
                    .entry(segment)
                    .or_default()
                    .insert((dest_canvas, target_track));
            }
        }
        let mut used_segments: BTreeSet<SegmentId> = segment_owners
            .keys()
            .copied()
            .chain(
                self.original
                    .graph()
                    .occurrences
                    .values()
                    .filter_map(|n| n.segment),
            )
            .collect();
        let mut remapped: BTreeMap<(SegmentId, CanvasId, TrackId), SegmentId> = BTreeMap::new();
        for id in &self.impact.occurrences {
            let node = graph
                .occurrences
                .get_mut(id)
                .ok_or_else(|| crate::Error::Missing(id.to_string()))?;
            let Some(segment) = node.segment else {
                continue;
            };
            let Some(track) = node.track else {
                continue;
            };
            let target = (node.canvas, track);
            let split_across_tracks = segment_targets
                .get(&segment)
                .is_some_and(|set| set.len() > 1);
            let occupied_elsewhere =
                segment_owners
                    .get(&segment)
                    .is_some_and(|&(owner_canvas, owner_track)| {
                        (owner_canvas, owner_track) != (node.canvas, Some(track))
                    });
            if split_across_tracks || occupied_elsewhere {
                let replacement = match remapped.get(&(segment, target.0, target.1)) {
                    Some(&existing_seg) => existing_seg,
                    None => {
                        let next = crate::graph::deterministic_segment(
                            &used_segments,
                            segment,
                            target.0,
                            target.1,
                        );
                        used_segments.insert(next);
                        remapped.insert((segment, target.0, target.1), next);
                        next
                    }
                };
                node.segment = Some(replacement);
            }
        }
        Ok(())
    }

    fn restore_reparented(&self, graph: &mut Graph) -> Result<()> {
        for (old, parent) in self.original.graph().occurrences.values().filter_map(|n| {
            (!self.impact.occurrences.contains(&n.id))
                .then_some(())
                .and(n.parent)
                .filter(|p| self.impact.occurrences.contains(p))
                .map(|p| (n, p))
        }) {
            let expected = self.remaining.graph().node(old.id)?;
            let restored_canvas = graph.node(parent)?.canvas;
            let child = graph
                .occurrences
                .get_mut(&old.id)
                .ok_or(RecycleError::ReparentConflict(old.id))?;
            let promoted_modified = self.impact.promoted.contains(&old.id)
                && (child.track != expected.track
                    || child.date != expected.date
                    || child.segment != expected.segment
                    || child.order != expected.order);
            if child.parent != expected.parent
                || child.canvas != expected.canvas
                || child.canvas != restored_canvas
                || child.module != old.module
                || promoted_modified
            {
                return Err(RecycleError::ReparentConflict(old.id));
            }
            child.parent = Some(parent);
            if self.impact.promoted.contains(&old.id) {
                child.track = old.track;
                child.date = old.date.clone();
                child.segment = old.segment;
                child.order = old.order;
            }
        }
        Ok(())
    }

    fn place_branch(
        &self,
        graph: &mut Graph,
        root: OccurrenceId,
        placement: RestorePlacement,
    ) -> Result<()> {
        let children = node_children(self.original.graph());
        let mut pending = VecDeque::from([root]);
        while let Some(id) = pending.pop_front() {
            let node = graph
                .occurrences
                .get_mut(&id)
                .ok_or_else(|| crate::Error::Missing(id.to_string()))?;
            node.canvas = placement.canvas;
            if id == root {
                node.parent = placement.parent;
            }
            for child in children.get(&id).into_iter().flatten().copied() {
                if self.impact.occurrences.contains(&child) {
                    pending.push_back(child);
                }
            }
        }
        Ok(())
    }
}
fn expected_schema(original_schema: u32, target: &RecycleTarget) -> Result<u32> {
    match original_schema {
        crate::GRAPH_SCHEMA | crate::GEOMETRY_GRAPH_SCHEMA => Ok(match target {
            RecycleTarget::Relation(_) => return Err(crate::Error::Schema(original_schema).into()),
            RecycleTarget::Occurrence(_) | RecycleTarget::Module(_) => 1,
            RecycleTarget::Point(_) | RecycleTarget::CreatedPoint { .. } => 2,
            RecycleTarget::Points(_) => 3,
        }),
        crate::MULTITRACK_GRAPH_SCHEMA => Ok(4),
        crate::LINE_GRAPH_SCHEMA => Ok(5),
        crate::ANCHOR_GRAPH_SCHEMA => Ok(6),
        crate::SHARED_GRAPH_SCHEMA => Ok(7),
        crate::SEMANTIC_GRAPH_SCHEMA => Ok(8),
        other => Err(crate::Error::Schema(other).into()),
    }
}
fn nearest_surviving_ancestor(
    graph: &Graph,
    removed: &BTreeSet<OccurrenceId>,
    mut ancestor: Option<OccurrenceId>,
    cache: &mut BTreeMap<OccurrenceId, Option<OccurrenceId>>,
) -> Result<Option<OccurrenceId>> {
    let mut chain = Vec::new();
    let surviving = loop {
        let Some(id) = ancestor else {
            break None;
        };
        if !removed.contains(&id) {
            break Some(id);
        }
        if let Some(&cached) = cache.get(&id) {
            break cached;
        }
        chain.push(id);
        ancestor = graph.node(id)?.parent;
    };
    for id in chain {
        cache.insert(id, surviving);
    }
    Ok(surviving)
}
fn timeline_root_ancestor(graph: &Graph, start: OccurrenceId) -> Result<OccurrenceId> {
    let mut seen = BTreeSet::new();
    let mut cur = start;
    loop {
        if !seen.insert(cur) {
            return Err(crate::Error::Graph("theme tree cycle".into()).into());
        }
        let node = graph.node(cur)?;
        match node.parent {
            Some(parent) => cur = parent,
            None => return Ok(cur),
        }
    }
}
fn affected_parent_edges(
    graph: &Graph,
    removed: &BTreeSet<OccurrenceId>,
) -> BTreeSet<(OccurrenceId, OccurrenceId)> {
    graph
        .occurrences
        .values()
        .filter_map(|node| node.parent.map(|parent| (parent, node.id)))
        .filter(|(parent, child)| removed.contains(parent) || removed.contains(child))
        .collect()
}
fn affected_timechain_links(
    graph: &Graph,
    removed: &BTreeSet<OccurrenceId>,
) -> BTreeSet<(OccurrenceId, OccurrenceId)> {
    let mut groups: BTreeMap<_, Vec<_>> = BTreeMap::new();
    for n in graph.occurrences.values() {
        if n.parent.is_none()
            && n.date.is_some()
            && let Some(segment) = n.segment
        {
            groups
                .entry((n.canvas, n.track, segment))
                .or_default()
                .push(n);
        }
    }
    Graph::group_timechain_edges(groups)
        .into_iter()
        .filter(|(from, to)| removed.contains(from) || removed.contains(to))
        .collect()
}
fn require_vacant(occupied: bool, kind: &'static str, id: &impl std::fmt::Display) -> Result<()> {
    if occupied {
        Err(RecycleError::Occupied {
            kind,
            id: id.to_string(),
        })
    } else {
        Ok(())
    }
}

fn node_children(graph: &Graph) -> BTreeMap<OccurrenceId, Vec<OccurrenceId>> {
    let mut children: BTreeMap<_, Vec<_>> = BTreeMap::new();
    for node in graph.occurrences.values() {
        if let Some(parent) = node.parent {
            children.entry(parent).or_default().push(node.id);
        }
    }
    children
}
fn removal_closure(
    graph: &Graph,
    mut occurrences: BTreeSet<OccurrenceId>,
    point_only: bool,
) -> (BTreeSet<OccurrenceId>, BTreeSet<CanvasId>) {
    let children = node_children(graph);
    let owned: BTreeMap<_, _> = graph
        .canvases
        .values()
        .filter_map(|c| c.owner.map(|owner| (owner, c.id)))
        .collect();
    let mut nodes: BTreeMap<_, Vec<_>> = BTreeMap::new();
    for node in graph.occurrences.values() {
        nodes.entry(node.canvas).or_default().push(node.id);
    }
    let mut pending: VecDeque<_> = occurrences.iter().copied().collect();
    let mut canvases = BTreeSet::new();
    let initial = occurrences.clone();
    while let Some(id) = pending.pop_front() {
        let child_canvas = owned.get(&id);
        if let Some(canvas) = child_canvas {
            canvases.insert(*canvas);
        }
        let ordinary = children
            .get(&id)
            .filter(|_| !(point_only && initial.contains(&id)));
        for child in ordinary.into_iter().flatten().chain(
            child_canvas
                .and_then(|canvas| nodes.get(canvas))
                .into_iter()
                .flatten(),
        ) {
            if occurrences.insert(*child) {
                pending.push_back(*child);
            }
        }
    }
    (occurrences, canvases)
}

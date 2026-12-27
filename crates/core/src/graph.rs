use crate::{
    ANCHOR_GRAPH_SCHEMA, CanvasId, Color, CurvePoint, EdgeAnchors, EdgeId, Error, FreeLine,
    FreeLineId, LINE_GRAPH_SCHEMA, ModuleId, OccurrenceId, RelationId, Result, SHARED_GRAPH_SCHEMA,
    SegmentId, SharedRelation, TagId, TrackId,
};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

pub const GRAPH_SCHEMA: u32 = 1;
pub const MULTITRACK_GRAPH_SCHEMA: u32 = 3;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Narrative {
    Timeline,
    Mindmap,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TimelineDirection {
    Vertical,
    Horizontal,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ScheduleStatus {
    Normal,
    TodoIncomplete,
    TodoComplete,
    AppointmentIncomplete,
    AppointmentComplete,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Canvas {
    pub id: CanvasId,
    pub title: String,
    pub narrative: Narrative,
    pub owner: Option<OccurrenceId>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "crate::graph_store::present_field"
    )]
    pub direction: Option<TimelineDirection>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Track {
    pub id: TrackId,
    pub canvas: CanvasId,
    pub name: String,
    pub color: Color,
    pub position: f64,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Occurrence {
    pub id: OccurrenceId,
    pub module: ModuleId,
    pub canvas: CanvasId,
    pub parent: Option<OccurrenceId>,
    pub x: f64,
    pub y: f64,
    pub pinned: bool,
    pub collapsed: bool,
    pub hide_subcanvas: bool,
    pub date: Option<EventDate>,
    pub segment: Option<SegmentId>,
    pub order: u64,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "crate::graph_geometry::present_geometry"
    )]
    pub shape: Option<crate::NodeShape>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "crate::graph_geometry::present_geometry"
    )]
    pub width: Option<f64>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "crate::graph_geometry::present_geometry"
    )]
    pub height: Option<f64>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "crate::graph_store::present_field"
    )]
    pub track: Option<TrackId>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "crate::graph_store::present_field"
    )]
    pub schedule: Option<ScheduleStatus>,
}
impl Occurrence {
    pub fn geometry(&self) -> Result<Option<crate::NodeGeometry>> {
        match (self.shape, self.width, self.height) {
            (None, None, None) => Ok(None),
            (Some(shape), Some(width), Some(height)) => {
                crate::NodeGeometry::new(shape, width, height).map(Some)
            }
            _ => Err(Error::Geometry("incomplete occurrence geometry")),
        }
    }
    pub(crate) fn set_geometry(&mut self, geometry: crate::NodeGeometry) {
        self.shape = Some(geometry.shape());
        self.width = Some(geometry.width());
        self.height = Some(geometry.height());
    }
}
#[derive(Clone, Debug, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(try_from = "DateFields", into = "DateFields")]
pub struct EventDate {
    day: String,
    time: Option<String>,
}
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct DateFields {
    pub day: String,
    pub time: Option<String>,
}
impl EventDate {
    pub fn new(day: &str, time: Option<&str>) -> Result<Self> {
        Self::try_from(DateFields {
            day: day.into(),
            time: time.map(str::to_owned),
        })
    }
    pub fn day(&self) -> &str {
        &self.day
    }
    pub fn time(&self) -> Option<&str> {
        self.time.as_deref()
    }
}
impl TryFrom<DateFields> for EventDate {
    type Error = Error;
    fn try_from(value: DateFields) -> Result<Self> {
        let date: jiff::civil::Date = value.day.parse().map_err(|_| Error::Date)?;
        if date.year() < 1 || date.year() > 9999 || date.to_string() != value.day {
            return Err(Error::Date);
        }
        if let Some(time) = &value.time {
            let parsed: jiff::civil::Time =
                format!("{time}:00").parse().map_err(|_| Error::Date)?;
            if time.len() != 5 || parsed.second() != 0 {
                return Err(Error::Date);
            }
        }
        Ok(Self {
            day: value.day,
            time: value.time,
        })
    }
}
impl From<EventDate> for DateFields {
    fn from(value: EventDate) -> Self {
        Self {
            day: value.day,
            time: value.time,
        }
    }
}
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Relationship {
    pub id: EdgeId,
    pub from: OccurrenceId,
    pub to: OccurrenceId,
}
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Tag {
    pub id: TagId,
    pub title: String,
    pub color: Color,
}
#[derive(Clone, Debug, PartialEq)]
pub struct Graph {
    pub schema: u32,
    pub canvases: BTreeMap<CanvasId, Canvas>,
    pub occurrences: BTreeMap<OccurrenceId, Occurrence>,
    pub relationships: BTreeMap<EdgeId, Relationship>,
    pub tags: BTreeMap<TagId, Tag>,
    pub tracks: BTreeMap<TrackId, Track>,
    pub shared_relations: BTreeMap<RelationId, SharedRelation>,
    pub relation_bindings: BTreeMap<EdgeId, RelationId>,
    pub relationship_anchors: BTreeMap<EdgeId, EdgeAnchors>,
    pub relationship_curves: BTreeMap<EdgeId, Vec<CurvePoint>>,
    pub free_lines: BTreeMap<FreeLineId, FreeLine>,
}

impl Serialize for Graph {
    fn serialize<S>(&self, serializer: S) -> std::result::Result<S::Ok, S::Error>
    where
        S: serde::Serializer,
    {
        #[derive(Serialize)]
        struct LegacyGraphRef<'a> {
            schema: u32,
            canvases: &'a BTreeMap<CanvasId, Canvas>,
            occurrences: &'a BTreeMap<OccurrenceId, Occurrence>,
            relationships: &'a BTreeMap<EdgeId, Relationship>,
            tags: &'a BTreeMap<TagId, Tag>,
        }
        #[derive(Serialize)]
        struct MultitrackGraphRef<'a> {
            schema: u32,
            canvases: &'a BTreeMap<CanvasId, Canvas>,
            occurrences: &'a BTreeMap<OccurrenceId, Occurrence>,
            relationships: &'a BTreeMap<EdgeId, Relationship>,
            tags: &'a BTreeMap<TagId, Tag>,
            tracks: &'a BTreeMap<TrackId, Track>,
            #[serde(skip_serializing_if = "Option::is_none")]
            shared_relations: Option<&'a BTreeMap<RelationId, SharedRelation>>,
            #[serde(skip_serializing_if = "Option::is_none")]
            relation_bindings: Option<&'a BTreeMap<EdgeId, RelationId>>,
            #[serde(skip_serializing_if = "Option::is_none")]
            relationship_anchors: Option<&'a BTreeMap<EdgeId, EdgeAnchors>>,
            #[serde(skip_serializing_if = "Option::is_none")]
            relationship_curves: Option<&'a BTreeMap<EdgeId, Vec<CurvePoint>>>,
            #[serde(skip_serializing_if = "Option::is_none")]
            free_lines: Option<&'a BTreeMap<FreeLineId, FreeLine>>,
        }
        if self.schema >= MULTITRACK_GRAPH_SCHEMA || !self.tracks.is_empty() {
            MultitrackGraphRef {
                schema: self.schema,
                canvases: &self.canvases,
                occurrences: &self.occurrences,
                relationships: &self.relationships,
                tags: &self.tags,
                tracks: &self.tracks,
                shared_relations: (self.schema >= SHARED_GRAPH_SCHEMA)
                    .then_some(&self.shared_relations),
                relation_bindings: (self.schema >= SHARED_GRAPH_SCHEMA)
                    .then_some(&self.relation_bindings),
                relationship_anchors: (self.schema >= ANCHOR_GRAPH_SCHEMA)
                    .then_some(&self.relationship_anchors),
                relationship_curves: (self.schema >= LINE_GRAPH_SCHEMA)
                    .then_some(&self.relationship_curves),
                free_lines: (self.schema >= LINE_GRAPH_SCHEMA).then_some(&self.free_lines),
            }
            .serialize(serializer)
        } else {
            LegacyGraphRef {
                schema: self.schema,
                canvases: &self.canvases,
                occurrences: &self.occurrences,
                relationships: &self.relationships,
                tags: &self.tags,
            }
            .serialize(serializer)
        }
    }
}

impl<'de> Deserialize<'de> for Graph {
    fn deserialize<D>(deserializer: D) -> std::result::Result<Self, D::Error>
    where
        D: serde::Deserializer<'de>,
    {
        #[derive(Deserialize)]
        #[serde(deny_unknown_fields)]
        struct RawGraph {
            schema: u32,
            #[serde(deserialize_with = "crate::graph_store::unique_map")]
            canvases: BTreeMap<CanvasId, Canvas>,
            #[serde(deserialize_with = "crate::graph_store::unique_map")]
            occurrences: BTreeMap<OccurrenceId, Occurrence>,
            #[serde(deserialize_with = "crate::graph_store::unique_map")]
            relationships: BTreeMap<EdgeId, Relationship>,
            #[serde(deserialize_with = "crate::graph_store::unique_map")]
            tags: BTreeMap<TagId, Tag>,
            #[serde(default, deserialize_with = "crate::graph_store::present_unique_map")]
            tracks: Option<BTreeMap<TrackId, Track>>,
            #[serde(default, deserialize_with = "crate::graph_store::present_unique_map")]
            shared_relations: Option<BTreeMap<RelationId, SharedRelation>>,
            #[serde(default, deserialize_with = "crate::graph_store::present_unique_map")]
            relation_bindings: Option<BTreeMap<EdgeId, RelationId>>,
            #[serde(default, deserialize_with = "crate::graph_store::present_unique_map")]
            relationship_anchors: Option<BTreeMap<EdgeId, EdgeAnchors>>,
            #[serde(default, deserialize_with = "crate::graph_store::present_unique_map")]
            relationship_curves: Option<BTreeMap<EdgeId, Vec<CurvePoint>>>,
            #[serde(default, deserialize_with = "crate::graph_store::present_unique_map")]
            free_lines: Option<BTreeMap<FreeLineId, FreeLine>>,
        }
        let raw = RawGraph::deserialize(deserializer)?;
        let (shared_relations, relation_bindings) =
            match (raw.schema, raw.shared_relations, raw.relation_bindings) {
                (
                    SHARED_GRAPH_SCHEMA | crate::SEMANTIC_GRAPH_SCHEMA,
                    Some(relations),
                    Some(bindings),
                ) => (relations, bindings),
                (SHARED_GRAPH_SCHEMA | crate::SEMANTIC_GRAPH_SCHEMA, _, _)
                | (_, Some(_), _)
                | (_, _, Some(_)) => {
                    return Err(serde::de::Error::custom(
                        "relation maps do not match graph version",
                    ));
                }
                _ => (BTreeMap::new(), BTreeMap::new()),
            };
        let relationship_anchors = match (raw.schema, raw.relationship_anchors) {
            (
                ANCHOR_GRAPH_SCHEMA | SHARED_GRAPH_SCHEMA | crate::SEMANTIC_GRAPH_SCHEMA,
                Some(map),
            ) => map,
            (ANCHOR_GRAPH_SCHEMA | SHARED_GRAPH_SCHEMA | crate::SEMANTIC_GRAPH_SCHEMA, None)
            | (_, Some(_)) => {
                return Err(serde::de::Error::custom(
                    "anchors map does not match graph version",
                ));
            }
            (_, None) => BTreeMap::new(),
        };
        let tracks = match raw.schema {
            GRAPH_SCHEMA | crate::GEOMETRY_GRAPH_SCHEMA => {
                if raw.tracks.is_some() {
                    return Err(serde::de::Error::custom(
                        "legacy graph schema cannot define tracks",
                    ));
                }
                BTreeMap::new()
            }
            MULTITRACK_GRAPH_SCHEMA
            | LINE_GRAPH_SCHEMA
            | ANCHOR_GRAPH_SCHEMA
            | SHARED_GRAPH_SCHEMA
            | crate::SEMANTIC_GRAPH_SCHEMA => raw
                .tracks
                .ok_or_else(|| serde::de::Error::custom("multitrack graph requires tracks map"))?,
            _ => raw.tracks.unwrap_or_default(),
        };
        let (relationship_curves, free_lines) =
            match (raw.schema, raw.relationship_curves, raw.free_lines) {
                (
                    LINE_GRAPH_SCHEMA
                    | ANCHOR_GRAPH_SCHEMA
                    | SHARED_GRAPH_SCHEMA
                    | crate::SEMANTIC_GRAPH_SCHEMA,
                    Some(curves),
                    Some(lines),
                ) => (curves, lines),
                (
                    LINE_GRAPH_SCHEMA
                    | ANCHOR_GRAPH_SCHEMA
                    | SHARED_GRAPH_SCHEMA
                    | crate::SEMANTIC_GRAPH_SCHEMA,
                    _,
                    _,
                ) => {
                    return Err(serde::de::Error::custom(
                        "line graph requires both line maps",
                    ));
                }
                (_, None, None) => (BTreeMap::new(), BTreeMap::new()),
                _ => {
                    return Err(serde::de::Error::custom(
                        "legacy graph cannot define line maps",
                    ));
                }
            };
        Ok(Self {
            schema: raw.schema,
            canvases: raw.canvases,
            occurrences: raw.occurrences,
            relationships: raw.relationships,
            tags: raw.tags,
            tracks,
            shared_relations,
            relation_bindings,
            relationship_anchors,
            relationship_curves,
            free_lines,
        })
    }
}

impl Default for Graph {
    fn default() -> Self {
        Self {
            schema: GRAPH_SCHEMA,
            canvases: BTreeMap::new(),
            occurrences: BTreeMap::new(),
            relationships: BTreeMap::new(),
            tags: BTreeMap::new(),
            tracks: BTreeMap::new(),
            shared_relations: BTreeMap::new(),
            relation_bindings: BTreeMap::new(),
            relationship_anchors: BTreeMap::new(),
            relationship_curves: BTreeMap::new(),
            free_lines: BTreeMap::new(),
        }
    }
}
impl Graph {
    /// Checks structural facts. Missing Markdown modules are reported by the mount, not erased here.
    pub fn validate(&self) -> Result<()> {
        if !matches!(
            self.schema,
            GRAPH_SCHEMA
                | crate::GEOMETRY_GRAPH_SCHEMA
                | MULTITRACK_GRAPH_SCHEMA
                | LINE_GRAPH_SCHEMA
                | ANCHOR_GRAPH_SCHEMA
                | SHARED_GRAPH_SCHEMA
                | crate::SEMANTIC_GRAPH_SCHEMA
        ) {
            return Err(Error::Schema(self.schema));
        }
        self.validate_canvases()?;
        self.validate_tracks()?;
        self.validate_occurrences()?;
        acyclic(
            self.occurrences.keys().copied(),
            |id| Ok(self.node(id)?.parent),
            "theme tree",
        )?;
        acyclic(
            self.canvases.keys().copied(),
            |id| {
                let canvas = self
                    .canvases
                    .get(&id)
                    .ok_or_else(|| Error::Missing(id.to_string()))?;
                canvas
                    .owner
                    .map(|owner| self.node(owner).map(|n| n.canvas))
                    .transpose()
            },
            "canvas containment",
        )?;
        for (id, edge) in &self.relationships {
            if id != &edge.id {
                return Err(Error::Duplicate(id.to_string()));
            }
            if edge.from == edge.to || self.node(edge.from)?.canvas != self.node(edge.to)?.canvas {
                return Err(Error::Graph("invalid relationship endpoints".into()));
            }
        }
        for (id, tag) in &self.tags {
            if id != &tag.id {
                return Err(Error::Duplicate(id.to_string()));
            }
            check_label(&tag.title, "invalid tag title")?;
        }
        self.validate_shared_relations()?;
        self.validate_lines()
    }

    fn validate_canvases(&self) -> Result<()> {
        let mut owners = BTreeSet::new();
        for (id, canvas) in &self.canvases {
            if id != &canvas.id {
                return Err(Error::Duplicate(id.to_string()));
            }
            if let Some(owner) = canvas.owner {
                self.node(owner)?;
                if !owners.insert(owner) {
                    return Err(Error::Graph(
                        "occurrence owns multiple child canvases".into(),
                    ));
                }
            }
            match (
                self.schema >= MULTITRACK_GRAPH_SCHEMA,
                canvas.narrative,
                canvas.direction,
            ) {
                (false, _, Some(_)) => {
                    return Err(Error::Graph(
                        "timeline direction requires graph schema 3".into(),
                    ));
                }
                (true, Narrative::Timeline, None) => {
                    return Err(Error::Graph(
                        "schema 3 timeline canvas requires direction".into(),
                    ));
                }
                (true, Narrative::Mindmap, Some(_)) => {
                    return Err(Error::Graph(
                        "mindmap canvas cannot have timeline direction".into(),
                    ));
                }
                _ => {}
            }
        }
        Ok(())
    }

    fn validate_tracks(&self) -> Result<()> {
        if self.schema < MULTITRACK_GRAPH_SCHEMA && !self.tracks.is_empty() {
            return Err(Error::Graph("tracks require graph schema 3".into()));
        }
        for (id, track) in &self.tracks {
            if id != &track.id {
                return Err(Error::Duplicate(id.to_string()));
            }
            let canvas = self
                .canvases
                .get(&track.canvas)
                .ok_or_else(|| Error::Missing(track.canvas.to_string()))?;
            if canvas.narrative != Narrative::Timeline {
                return Err(Error::Graph("track requires a timeline canvas".into()));
            }
            check_label(&track.name, "invalid track name")?;
            crate::graph_geometry::check_node_coordinates(track.position, 0.0)?;
        }
        Ok(())
    }

    fn validate_occurrences(&self) -> Result<()> {
        let mut segments: BTreeMap<SegmentId, (CanvasId, Option<TrackId>)> = BTreeMap::new();
        for (id, node) in &self.occurrences {
            match (self.schema, node.geometry()?) {
                (GRAPH_SCHEMA, None) => {}
                (
                    crate::GEOMETRY_GRAPH_SCHEMA
                    | MULTITRACK_GRAPH_SCHEMA
                    | LINE_GRAPH_SCHEMA
                    | ANCHOR_GRAPH_SCHEMA
                    | SHARED_GRAPH_SCHEMA
                    | crate::SEMANTIC_GRAPH_SCHEMA,
                    Some(_),
                ) => crate::graph_geometry::check_node_coordinates(node.x, node.y)?,
                _ => return Err(Error::Geometry("geometry fields do not match graph schema")),
            }
            if id != &node.id {
                return Err(Error::Duplicate(id.to_string()));
            }
            if self.schema < MULTITRACK_GRAPH_SCHEMA {
                if node.track.is_some() {
                    return Err(Error::Graph(
                        "occurrence track requires graph schema 3".into(),
                    ));
                }
                if node.schedule.is_some() {
                    return Err(Error::Graph(
                        "occurrence schedule requires graph schema 3".into(),
                    ));
                }
            } else if node.schedule.is_none() {
                return Err(Error::Graph(
                    "schema 3 occurrence requires schedule status".into(),
                ));
            }
            let canvas = self
                .canvases
                .get(&node.canvas)
                .ok_or_else(|| Error::Missing(node.canvas.to_string()))?;
            self.validate_node_narrative(canvas, node, &mut segments)?;
            if !node.x.is_finite() || !node.y.is_finite() {
                return Err(Error::Graph("non-finite coordinate".into()));
            }
            if let Some(parent) = node.parent
                && self.node(parent)?.canvas != node.canvas
            {
                return Err(Error::Graph("parent belongs to another canvas".into()));
            }
        }
        Ok(())
    }

    fn validate_node_narrative(
        &self,
        canvas: &Canvas,
        node: &Occurrence,
        segments: &mut BTreeMap<SegmentId, (CanvasId, Option<TrackId>)>,
    ) -> Result<()> {
        match (
            self.schema >= MULTITRACK_GRAPH_SCHEMA,
            canvas.narrative,
            node.parent,
        ) {
            (false, Narrative::Timeline, _)
                if node.date.is_none() || node.segment.is_none() || node.parent.is_some() =>
            {
                return Err(Error::Graph(
                    "timeline occurrence requires date/segment and has no tree parent".into(),
                ));
            }
            (true, Narrative::Timeline, None) => {
                let Some(track_id) = node.track else {
                    return Err(Error::Graph(
                        "timeline main occurrence requires a track".into(),
                    ));
                };
                let track = self.track(track_id)?;
                if track.canvas != node.canvas {
                    return Err(Error::Graph(
                        "occurrence track belongs to another canvas".into(),
                    ));
                }
                if node.date.is_none() || node.segment.is_none() {
                    return Err(Error::Graph(
                        "timeline main occurrence requires date and segment".into(),
                    ));
                }
            }
            (true, Narrative::Timeline, Some(_)) => {
                if node.track.is_some() || node.segment.is_some() {
                    return Err(Error::Graph(
                        "timeline free child derives track from ancestor and has no segment".into(),
                    ));
                }
            }
            (_, Narrative::Mindmap, _)
                if node.date.is_some() || node.segment.is_some() || node.track.is_some() =>
            {
                return Err(Error::Graph(
                    "mindmap occurrence has timeline fields".into(),
                ));
            }
            _ => {}
        }
        if self.schema >= MULTITRACK_GRAPH_SCHEMA
            && let Some(segment) = node.segment
        {
            let owner = (node.canvas, node.track);
            if let Some(&prev) = segments.get(&segment)
                && prev != owner
            {
                return Err(Error::Graph(
                    "timeline segment cannot span canvases or tracks".into(),
                ));
            }
            segments.insert(segment, owner);
        }
        Ok(())
    }

    pub fn node(&self, id: OccurrenceId) -> Result<&Occurrence> {
        self.occurrences
            .get(&id)
            .ok_or_else(|| Error::Missing(id.to_string()))
    }
    pub fn track(&self, id: TrackId) -> Result<&Track> {
        self.tracks
            .get(&id)
            .ok_or_else(|| Error::Missing(id.to_string()))
    }
    pub fn derived_track(&self, id: OccurrenceId) -> Result<Option<TrackId>> {
        let mut seen = BTreeSet::new();
        let mut at = Some(id);
        while let Some(cur) = at {
            if !seen.insert(cur) {
                return Err(Error::Graph("theme tree cycle".into()));
            }
            let node = self.node(cur)?;
            if let Some(track) = node.track {
                return Ok(Some(track));
            }
            at = node.parent;
        }
        Ok(None)
    }
    pub fn track_main_events(&self, canvas: CanvasId, track: TrackId) -> Result<Vec<&Occurrence>> {
        let target = self
            .canvases
            .get(&canvas)
            .ok_or_else(|| Error::Missing(canvas.to_string()))?;
        if target.narrative != Narrative::Timeline {
            return Err(Error::Graph("operation requires a timeline".into()));
        }
        if self.track(track)?.canvas != canvas {
            return Err(Error::Graph("track belongs to another canvas".into()));
        }
        let mut nodes: Vec<_> = self
            .occurrences
            .values()
            .filter(|n| n.canvas == canvas && n.parent.is_none() && n.track == Some(track))
            .collect();
        nodes.sort_by_key(|n| (&n.date, n.order, n.id));
        Ok(nodes)
    }
    pub fn descendant_canvases(&self, root: CanvasId) -> Result<BTreeSet<CanvasId>> {
        if !self.canvases.contains_key(&root) {
            return Err(Error::Missing(root.to_string()));
        }
        let mut result = BTreeSet::from([root]);
        loop {
            let old = result.len();
            for c in self.canvases.values() {
                if let Some(owner) = c.owner
                    && result.contains(&self.node(owner)?.canvas)
                {
                    result.insert(c.id);
                }
            }
            if old == result.len() {
                return Ok(result);
            }
        }
    }
    pub(crate) fn group_timechain_edges<K: Ord>(
        groups: BTreeMap<K, Vec<&Occurrence>>,
    ) -> Vec<(OccurrenceId, OccurrenceId)> {
        let mut edges = Vec::new();
        for mut nodes in groups.into_values() {
            nodes.sort_by_key(|n| (&n.date, n.order, n.id));
            edges.extend(nodes.windows(2).map(|pair| (pair[0].id, pair[1].id)));
        }
        edges
    }

    pub fn timechain(&self, canvas: CanvasId) -> Vec<(OccurrenceId, OccurrenceId)> {
        let mut groups: BTreeMap<(Option<TrackId>, SegmentId), Vec<&Occurrence>> = BTreeMap::new();
        for n in self
            .occurrences
            .values()
            .filter(|n| n.canvas == canvas && n.parent.is_none() && n.date.is_some())
        {
            if let Some(segment) = n.segment {
                groups.entry((n.track, segment)).or_default().push(n);
            }
        }
        Self::group_timechain_edges(groups)
    }
}

pub(crate) fn check_label(value: &str, message: &'static str) -> Result<()> {
    if value.trim().is_empty() || value.len() > 256 || value.chars().any(char::is_control) {
        return Err(Error::Graph(message.into()));
    }
    Ok(())
}

pub(crate) fn deterministic_segment(
    used: &BTreeSet<SegmentId>,
    original: SegmentId,
    canvas: CanvasId,
    track: TrackId,
) -> SegmentId {
    use sha2::{Digest, Sha256};
    let limit = u64::try_from(used.len())
        .unwrap_or(u64::MAX)
        .saturating_add(16);
    for counter in 0u64..limit {
        let mut hasher = Sha256::new();
        hasher.update(b"phosmesh:segment:v1");
        hasher.update(uuid::Uuid::from(original).as_bytes());
        hasher.update(uuid::Uuid::from(canvas).as_bytes());
        hasher.update(uuid::Uuid::from(track).as_bytes());
        hasher.update(counter.to_le_bytes());
        let digest = hasher.finalize();
        let mut bytes = [0u8; 16];
        bytes.copy_from_slice(&digest[..16]);
        let candidate_uuid = uuid::Builder::from_random_bytes(bytes).into_uuid();
        if let Ok(candidate) = SegmentId::try_from(candidate_uuid)
            && !used.contains(&candidate)
        {
            return candidate;
        }
    }
    SegmentId::new()
}

fn acyclic<K: Copy + Ord>(
    roots: impl Iterator<Item = K>,
    next: impl Fn(K) -> Result<Option<K>>,
    kind: &str,
) -> Result<()> {
    let mut done = BTreeSet::new();
    for root in roots {
        let mut path = BTreeSet::new();
        let mut at = Some(root);
        while let Some(id) = at {
            if done.contains(&id) {
                break;
            }
            if !path.insert(id) {
                return Err(Error::Graph(format!("{kind} cycle")));
            }
            at = next(id)?;
        }
        done.extend(path);
    }
    Ok(())
}

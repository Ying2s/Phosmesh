use crate::{CanvasId, EdgeId, Error, FreeLineId, Graph, GraphState, Result};
use serde::{Deserialize, Serialize};

pub const ANCHOR_GRAPH_SCHEMA: u32 = 5;
/// Clockwise degrees from the positive X axis. Missing ends use automatic routing.
pub type EdgeAnchors = [Option<u16>; 2];
pub const LINE_GRAPH_SCHEMA: u32 = 4;
pub const MAX_CURVE_POINTS: usize = 16;

#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct CurvePoint {
    pub ratio: f64,
    pub perpendicular_offset: f64,
}

#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct LinePoint {
    pub x: f64,
    pub y: f64,
}

#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct FreeLine {
    pub id: FreeLineId,
    pub canvas: CanvasId,
    pub start: LinePoint,
    pub end: LinePoint,
}

#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum LineEnd {
    Start,
    End,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(
    tag = "kind",
    content = "value",
    rename_all = "snake_case",
    deny_unknown_fields
)]
pub enum LineEdit {
    SetAnchors {
        canvas: CanvasId,
        edge: EdgeId,
        anchors: EdgeAnchors,
    },
    SetCurve {
        canvas: CanvasId,
        edge: EdgeId,
        points: Vec<CurvePoint>,
    },
    AddFree(FreeLine),
    MoveFree {
        canvas: CanvasId,
        id: FreeLineId,
        end: LineEnd,
        point: LinePoint,
    },
    RemoveFree {
        canvas: CanvasId,
        id: FreeLineId,
    },
}

impl LineEdit {
    pub fn canvas(&self) -> CanvasId {
        match self {
            Self::SetAnchors { canvas, .. }
            | Self::SetCurve { canvas, .. }
            | Self::MoveFree { canvas, .. }
            | Self::RemoveFree { canvas, .. } => *canvas,
            Self::AddFree(line) => line.canvas,
        }
    }
}

impl GraphState {
    pub fn with_edge_anchors(&self) -> Result<Self> {
        let mut graph = self.graph().clone();
        if !matches!(
            graph.schema,
            crate::MULTITRACK_GRAPH_SCHEMA | LINE_GRAPH_SCHEMA
        ) {
            return Err(Error::Schema(graph.schema));
        }
        graph.schema = ANCHOR_GRAPH_SCHEMA;
        let next = Self::new(graph)?;
        next.render()?;
        Ok(next)
    }

    /// Preserve all existing geometry, track assignments, dates, and segments.
    pub fn with_line_tools(&self) -> Result<Self> {
        let mut graph = self.graph().clone();
        if graph.schema != crate::MULTITRACK_GRAPH_SCHEMA {
            return Err(Error::Schema(graph.schema));
        }
        graph.schema = LINE_GRAPH_SCHEMA;
        let next = Self::new(graph)?;
        next.render()?;
        Ok(next)
    }
}

impl Graph {
    pub(crate) fn validate_lines(&self) -> Result<()> {
        if self.schema < LINE_GRAPH_SCHEMA
            && (!self.relationship_curves.is_empty() || !self.free_lines.is_empty())
        {
            return Err(Error::Graph("line geometry requires graph schema 4".into()));
        }
        for (edge, anchors) in &self.relationship_anchors {
            if self.schema < ANCHOR_GRAPH_SCHEMA || !self.relationships.contains_key(edge) {
                return Err(Error::Graph(
                    "anchor requires a current graph relationship".into(),
                ));
            }
            if anchors == &[None, None] || anchors.iter().flatten().any(|angle| *angle >= 360) {
                return Err(Error::Graph("invalid relationship anchor angles".into()));
            }
        }
        for (edge, points) in &self.relationship_curves {
            self.relationships
                .get(edge)
                .ok_or_else(|| Error::Missing(edge.to_string()))?;
            validate_curve(points)?;
        }
        for (id, line) in &self.free_lines {
            if id != &line.id {
                return Err(Error::Duplicate(id.to_string()));
            }
            if !self.canvases.contains_key(&line.canvas) {
                return Err(Error::Missing(line.canvas.to_string()));
            }
            if line.start == line.end {
                return Err(Error::Graph("free line needs distinct endpoints".into()));
            }
            for point in [line.start, line.end] {
                crate::graph_geometry::check_node_coordinates(point.x, point.y)?;
            }
        }
        Ok(())
    }

    pub(crate) fn edit_line(&mut self, edit: LineEdit) -> Result<()> {
        if self.schema < LINE_GRAPH_SCHEMA {
            return Err(Error::Graph("upgrade required before line edit".into()));
        }
        match edit {
            LineEdit::SetAnchors {
                canvas,
                edge,
                anchors,
            } => {
                if self.schema < ANCHOR_GRAPH_SCHEMA {
                    return Err(Error::Schema(self.schema));
                }
                let link = self
                    .relationships
                    .get(&edge)
                    .ok_or_else(|| Error::Missing(edge.to_string()))?;
                require_canvas(canvas, self.node(link.from)?.canvas)?;
                if anchors == [None, None] {
                    self.relationship_anchors.remove(&edge);
                } else {
                    self.relationship_anchors.insert(edge, anchors);
                }
            }
            LineEdit::SetCurve {
                canvas,
                edge,
                points,
            } => {
                let relationship = self
                    .relationships
                    .get(&edge)
                    .ok_or_else(|| Error::Missing(edge.to_string()))?;
                require_canvas(canvas, self.node(relationship.from)?.canvas)?;
                if points.is_empty() {
                    self.relationship_curves.remove(&edge);
                } else {
                    validate_curve(&points)?;
                    self.relationship_curves.insert(edge, points);
                }
            }
            LineEdit::AddFree(line) => match self.free_lines.entry(line.id) {
                std::collections::btree_map::Entry::Vacant(slot) => {
                    slot.insert(line);
                }
                std::collections::btree_map::Entry::Occupied(_) => {
                    return Err(Error::Duplicate(line.id.to_string()));
                }
            },
            LineEdit::MoveFree {
                canvas,
                id,
                end,
                point,
            } => {
                let line = self.free_line_mut(id, canvas)?;
                match end {
                    LineEnd::Start => line.start = point,
                    LineEnd::End => line.end = point,
                }
            }
            LineEdit::RemoveFree { canvas, id } => {
                self.free_line_mut(id, canvas)?;
                self.free_lines.remove(&id);
            }
        }
        Ok(())
    }

    fn free_line_mut(&mut self, id: FreeLineId, canvas: CanvasId) -> Result<&mut FreeLine> {
        let line = self
            .free_lines
            .get_mut(&id)
            .ok_or_else(|| Error::Missing(id.to_string()))?;
        require_canvas(canvas, line.canvas)?;
        Ok(line)
    }
}

fn validate_curve(points: &[CurvePoint]) -> Result<()> {
    if points.is_empty() || points.len() > MAX_CURVE_POINTS {
        return Err(Error::Graph("invalid number of curve points".into()));
    }
    let mut previous = 0.0;
    for point in points {
        if !point.ratio.is_finite() || point.ratio <= previous || point.ratio >= 1.0 {
            return Err(Error::Graph(
                "curve points must be strictly ordered between endpoints".into(),
            ));
        }
        crate::graph_geometry::check_node_coordinates(point.perpendicular_offset, 0.0)?;
        previous = point.ratio;
    }
    Ok(())
}

fn require_canvas(expected: CanvasId, actual: CanvasId) -> Result<()> {
    if expected != actual {
        return Err(Error::Graph("line belongs to another canvas".into()));
    }
    Ok(())
}

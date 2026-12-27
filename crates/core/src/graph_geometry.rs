//! Checked durable dimensions. Screen-space hit testing and collision proposals belong to Kotlin.
use crate::{Error, Result};
use serde::{Deserialize, Serialize};

pub const GEOMETRY_GRAPH_SCHEMA: u32 = 2;
pub const MIN_NODE_SIZE: f64 = 96.0;
pub const MAX_NODE_SIZE: f64 = 480.0;
pub const SMALL_NODE_SIZE: f64 = 96.0;
pub const MEDIUM_NODE_SIZE: f64 = 160.0;
pub const LARGE_NODE_SIZE: f64 = 240.0;
pub const MAX_NODE_COORDINATE: f64 = 1_000_000.0;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum NodeShape {
    Circle,
    RoundedRectangle,
    Capsule,
}

#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(try_from = "GeometryFields", into = "GeometryFields")]
pub struct NodeGeometry {
    shape: NodeShape,
    width: f64,
    height: f64,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct GeometryFields {
    shape: NodeShape,
    width: f64,
    height: f64,
}

impl NodeGeometry {
    pub fn new(shape: NodeShape, width: f64, height: f64) -> Result<Self> {
        if !width.is_finite()
            || !height.is_finite()
            || !(MIN_NODE_SIZE..=MAX_NODE_SIZE).contains(&width)
            || !(MIN_NODE_SIZE..=MAX_NODE_SIZE).contains(&height)
        {
            return Err(Error::Geometry("size outside supported finite range"));
        }
        if shape == NodeShape::Circle && width != height {
            return Err(Error::Geometry("circle requires equal width and height"));
        }
        Ok(Self {
            shape,
            width,
            height,
        })
    }
    pub fn shape(self) -> NodeShape {
        self.shape
    }
    pub fn width(self) -> f64 {
        self.width
    }
    pub fn height(self) -> f64 {
        self.height
    }
}

impl TryFrom<GeometryFields> for NodeGeometry {
    type Error = Error;
    fn try_from(value: GeometryFields) -> Result<Self> {
        Self::new(value.shape, value.width, value.height)
    }
}
impl From<NodeGeometry> for GeometryFields {
    fn from(value: NodeGeometry) -> Self {
        Self {
            shape: value.shape,
            width: value.width,
            height: value.height,
        }
    }
}

pub(crate) fn check_node_coordinates(x: f64, y: f64) -> Result<()> {
    if !x.is_finite()
        || !y.is_finite()
        || x.abs() > MAX_NODE_COORDINATE
        || y.abs() > MAX_NODE_COORDINATE
    {
        return Err(Error::Geometry("coordinate outside supported finite range"));
    }
    Ok(())
}

/// Missing legacy fields are admitted; explicit nulls are never valid geometry.
pub(crate) fn present_geometry<'de, D, T>(
    deserializer: D,
) -> std::result::Result<Option<T>, D::Error>
where
    D: serde::Deserializer<'de>,
    T: Deserialize<'de>,
{
    T::deserialize(deserializer).map(Some)
}

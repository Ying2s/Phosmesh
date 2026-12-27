use crate::{Error, Result};
use serde::{Deserialize, Serialize};
use std::{fmt, str::FromStr};
use uuid::Uuid;

macro_rules! identity {
    ($($name:ident),+ $(,)?) => { $(
        #[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
        #[serde(try_from = "Uuid", into = "Uuid")]
        pub struct $name(Uuid);

        impl $name {
            pub fn new() -> Self { Self(Uuid::new_v4()) }
        }
        impl Default for $name { fn default() -> Self { Self::new() } }
        impl TryFrom<Uuid> for $name {
            type Error = Error;
            fn try_from(value: Uuid) -> Result<Self> {
                if value.is_nil() { return Err(Error::Identity { kind: stringify!($name) }); }
                Ok(Self(value))
            }
        }
        impl From<$name> for Uuid { fn from(value: $name) -> Self { value.0 } }
        impl FromStr for $name {
            type Err = Error;
            fn from_str(value: &str) -> Result<Self> {
                Self::try_from(Uuid::parse_str(value).map_err(|_| Error::Identity { kind: stringify!($name) })?)
            }
        }
        impl fmt::Display for $name {
            fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result { self.0.fmt(f) }
        }
    )+ };
}
identity!(
    WorkspaceId,
    ModuleId,
    OccurrenceId,
    CanvasId,
    TrackId,
    TagId,
    BlockId,
    EdgeId,
    RelationId,
    FreeLineId,
    SegmentId,
    OperationId
);

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(try_from = "String", into = "String")]
pub struct Color(String);
impl Color {
    pub fn hex(&self) -> &str {
        &self.0
    }
}
impl TryFrom<String> for Color {
    type Error = Error;
    fn try_from(value: String) -> Result<Self> {
        if value.len() != 7
            || !value.starts_with('#')
            || !value.as_bytes()[1..].iter().all(u8::is_ascii_hexdigit)
        {
            return Err(Error::Document("color must be #RRGGBB".into()));
        }
        Ok(Self(value.to_ascii_lowercase()))
    }
}
impl From<Color> for String {
    fn from(value: Color) -> Self {
        value.0
    }
}
impl FromStr for Color {
    type Err = Error;
    fn from_str(s: &str) -> Result<Self> {
        Self::try_from(s.to_owned())
    }
}

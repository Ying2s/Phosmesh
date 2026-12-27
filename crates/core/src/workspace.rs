use crate::{Error, Result, WorkspaceId};
use serde::{Deserialize, Serialize};

pub const WORKSPACE_SCHEMA: u32 = 1;
pub const MAX_WORKSPACE_BYTES: usize = 4096;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WorkspaceManifest {
    id: WorkspaceId,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Fields {
    schema: u32,
    id: WorkspaceId,
}

impl Default for WorkspaceManifest {
    fn default() -> Self {
        Self::new()
    }
}

impl WorkspaceManifest {
    /// Explicit creation only. Parsing never supplies a new identity on failure.
    pub fn new() -> Self {
        Self {
            id: WorkspaceId::new(),
        }
    }
    pub fn id(&self) -> WorkspaceId {
        self.id
    }
    pub fn schema(&self) -> u32 {
        WORKSPACE_SCHEMA
    }

    pub fn parse(source: &str) -> Result<Self> {
        if source.len() > MAX_WORKSPACE_BYTES {
            return Err(Error::Limit(MAX_WORKSPACE_BYTES));
        }
        let fields: Fields =
            serde_json::from_str(source).map_err(|error| Error::Workspace(error.to_string()))?;
        if fields.schema != WORKSPACE_SCHEMA {
            return Err(Error::Schema(fields.schema));
        }
        Ok(Self { id: fields.id })
    }

    pub fn render(&self) -> Result<String> {
        serde_json::to_string(&Fields {
            schema: WORKSPACE_SCHEMA,
            id: self.id,
        })
        .map_err(|error| Error::Workspace(error.to_string()))
    }
}

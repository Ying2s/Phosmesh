//! Workspace-bound removal evidence. No archive publication or destructive I/O is authorized here.
use crate::{DocumentPath, GraphWorkspace, ProtocolError};
use dian_core::{
    Document, GraphRecyclePlan, GraphState, ModuleId, OperationId, RecycleTarget, WorkspaceId,
};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

pub const MAX_RECYCLE_ARCHIVE_BYTES: usize = 16 * 1024 * 1024;
pub const MAX_RECYCLE_CONTENT_BYTES: usize = 8 * 1024 * 1024;
#[derive(Debug, thiserror::Error)]
pub enum RecycleArchiveError {
    #[error(transparent)]
    Core(#[from] dian_core::Error),
    #[error(transparent)]
    Plan(#[from] dian_core::RecycleError),
    #[error(transparent)]
    Protocol(#[from] ProtocolError),
    #[error("invalid recycle archive: {0}")]
    Record(String),
    #[error("global recycle target has no admitted Markdown module: {0}")]
    MissingModule(ModuleId),
    #[error("recycle archive workspace mismatch: expected {expected}, found {actual}")]
    Workspace {
        expected: WorkspaceId,
        actual: WorkspaceId,
    },
}
type Result<T> = std::result::Result<T, RecycleArchiveError>;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct RecycleDocument {
    path: DocumentPath,
    source: String,
}
impl RecycleDocument {
    pub fn path(&self) -> &DocumentPath {
        &self.path
    }
    pub fn source(&self) -> &str {
        &self.source
    }
}
#[derive(Clone, Debug, PartialEq)]
pub struct RecycleArchive {
    workspace: WorkspaceId,
    operation: OperationId,
    baseline: String,
    plan: GraphRecyclePlan,
    documents: BTreeMap<ModuleId, RecycleDocument>,
    missing: BTreeSet<ModuleId>,
    creation: Option<String>,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct DocumentWire {
    module: ModuleId,
    path: String,
    source: String,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Wire {
    schema: u32,
    workspace: WorkspaceId,
    operation: OperationId,
    graph_baseline: String,
    target: RecycleTarget,
    documents: Vec<DocumentWire>,
    missing: Vec<ModuleId>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "creation_receipt"
    )]
    creation: Option<String>,
}
fn creation_receipt<'de, D: serde::Deserializer<'de>>(
    d: D,
) -> std::result::Result<Option<String>, D::Error> {
    String::deserialize(d).map(Some)
}
impl GraphWorkspace {
    /// Capture the displayed graph guard and original Markdown bytes. Later disk changes
    /// must be checked by the eventual transaction executor, not refreshed into this review.
    pub fn review_recycle(
        &self,
        operation: OperationId,
        target: RecycleTarget,
    ) -> Result<RecycleArchive> {
        self.review_recycle_created(operation, target, None)
    }
    pub fn review_recycle_created(
        &self,
        operation: OperationId,
        target: RecycleTarget,
        creation: Option<String>,
    ) -> Result<RecycleArchive> {
        let session = self.session().ok_or(ProtocolError::MissingGraph)?;
        let plan = GraphRecyclePlan::new(session.state(), target)?;
        let mut documents = BTreeMap::new();
        let mut missing = BTreeSet::new();
        for module in affected_modules(&plan) {
            if let Some(document) = self.documents().get(module) {
                documents.insert(
                    module,
                    RecycleDocument {
                        path: document.path().clone(),
                        source: document.source().into(),
                    },
                );
            } else {
                missing.insert(module);
            }
        }
        let archive = RecycleArchive {
            workspace: self.documents().workspace_id(),
            operation,
            baseline: session.baseline().into(),
            plan,
            documents,
            missing,
            creation,
        };
        archive.validate()?;
        archive.render()?;
        Ok(archive)
    }
}
impl RecycleArchive {
    pub fn workspace_id(&self) -> WorkspaceId {
        self.workspace
    }
    pub fn operation(&self) -> OperationId {
        self.operation
    }
    pub fn graph_baseline(&self) -> &str {
        &self.baseline
    }
    pub fn plan(&self) -> &GraphRecyclePlan {
        &self.plan
    }
    pub fn documents(&self) -> &BTreeMap<ModuleId, RecycleDocument> {
        &self.documents
    }
    pub fn missing_modules(&self) -> &BTreeSet<ModuleId> {
        &self.missing
    }
    pub fn require_workspace(&self, expected: WorkspaceId) -> Result<()> {
        if self.workspace != expected {
            return Err(RecycleArchiveError::Workspace {
                expected,
                actual: self.workspace,
            });
        }
        Ok(())
    }
    pub fn creation_receipt(&self) -> Option<&str> {
        self.creation.as_deref()
    }
    fn validate(&self) -> Result<()> {
        if let RecycleTarget::Module(module) | RecycleTarget::CreatedPoint { module, .. } =
            self.plan.target()
            && !self.documents.contains_key(&module)
        {
            return Err(RecycleArchiveError::MissingModule(module));
        }
        match (self.plan.target(), self.creation.as_deref()) {
            (RecycleTarget::CreatedPoint { module, .. }, Some(receipt)) => {
                let tx = crate::Transaction::parse_journal(receipt)?;
                let document = self
                    .documents
                    .get(&module)
                    .ok_or(RecycleArchiveError::MissingModule(module))?;
                let doc = Document::parse(&document.source)?;
                if tx.workspace_id() != self.workspace
                    || tx.target() != document.path()
                    || tx.plan().baseline().is_some()
                    || tx.plan().proposed() != document.source
                    || !doc.front.dian.title.is_empty()
                    || !doc.body.is_empty()
                    || !doc.front.dian.tags.is_empty()
                    || !doc.front.dian.paragraph_tags.is_empty()
                {
                    return Err(RecycleArchiveError::Record(
                        "empty cleanup creation evidence mismatch".into(),
                    ));
                }
            }
            (RecycleTarget::CreatedPoint { .. }, None) => {
                return Err(RecycleArchiveError::Record(
                    "missing creation receipt".into(),
                ));
            }
            (_, Some(_)) => {
                return Err(RecycleArchiveError::Record(
                    "unexpected creation receipt".into(),
                ));
            }
            _ => {}
        }
        let mut actual = self.missing.clone();
        let mut paths = BTreeSet::new();
        let mut bytes = 0usize;
        for (module, document) in &self.documents {
            if !actual.insert(*module) || !paths.insert(document.path.clone()) {
                return Err(RecycleArchiveError::Record(
                    "duplicate content identity/path".into(),
                ));
            }
            bytes = bytes
                .checked_add(document.source.len())
                .filter(|n| *n <= MAX_RECYCLE_CONTENT_BYTES)
                .ok_or(dian_core::Error::Limit(MAX_RECYCLE_CONTENT_BYTES))?;
            if Document::parse(&document.source)?.id() != *module {
                return Err(RecycleArchiveError::Record(
                    "content identity does not match archive route".into(),
                ));
            }
        }
        if actual != affected_modules(&self.plan) {
            return Err(RecycleArchiveError::Record(
                "content set differs from affected graph".into(),
            ));
        }
        Ok(())
    }
    pub fn render(&self) -> Result<String> {
        let target = self.plan.target();
        let source = serde_json::to_string(&Wire {
            schema: expected_archive_schema(self.plan.original().graph().schema, &target)?,
            workspace: self.workspace,
            operation: self.operation,
            graph_baseline: self.baseline.clone(),
            target,
            documents: self
                .documents
                .iter()
                .map(|(module, document)| DocumentWire {
                    module: *module,
                    path: document.path.as_str().into(),
                    source: document.source.clone(),
                })
                .collect(),
            missing: self.missing.iter().copied().collect(),
            creation: self.creation.clone(),
        })
        .map_err(|e| RecycleArchiveError::Record(e.to_string()))?;
        if source.len() > MAX_RECYCLE_ARCHIVE_BYTES {
            return Err(dian_core::Error::Limit(MAX_RECYCLE_ARCHIVE_BYTES).into());
        }
        Ok(source)
    }
    pub fn parse(source: &str) -> Result<Self> {
        if source.len() > MAX_RECYCLE_ARCHIVE_BYTES {
            return Err(dian_core::Error::Limit(MAX_RECYCLE_ARCHIVE_BYTES).into());
        }
        let wire: Wire =
            serde_json::from_str(source).map_err(|e| RecycleArchiveError::Record(e.to_string()))?;
        if !matches!(wire.schema, 1..=8) {
            return Err(dian_core::Error::Schema(wire.schema).into());
        }
        let plan = GraphRecyclePlan::new(&GraphState::parse(&wire.graph_baseline)?, wire.target)?;
        if wire.schema != expected_archive_schema(plan.original().graph().schema, &plan.target())? {
            return Err(dian_core::Error::Schema(wire.schema).into());
        }
        let mut documents = BTreeMap::new();
        for document in wire.documents {
            let entry = RecycleDocument {
                path: DocumentPath::new(&document.path)?,
                source: document.source,
            };
            if documents.insert(document.module, entry).is_some() {
                return Err(RecycleArchiveError::Record("duplicate module".into()));
            }
        }
        let mut missing = BTreeSet::new();
        for module in wire.missing {
            if !missing.insert(module) {
                return Err(RecycleArchiveError::Record(
                    "duplicate missing module".into(),
                ));
            }
        }
        let archive = Self {
            workspace: wire.workspace,
            operation: wire.operation,
            baseline: wire.graph_baseline,
            plan,
            documents,
            missing,
            creation: wire.creation,
        };
        archive.validate()?;
        Ok(archive)
    }
}
fn expected_archive_schema(original_schema: u32, target: &RecycleTarget) -> Result<u32> {
    match original_schema {
        dian_core::GRAPH_SCHEMA | dian_core::GEOMETRY_GRAPH_SCHEMA => Ok(match target {
            RecycleTarget::Relation(_) => {
                return Err(RecycleArchiveError::Record(
                    "legacy archive cannot target a relation".into(),
                ));
            }
            RecycleTarget::Occurrence(_) | RecycleTarget::Module(_) => 1,
            RecycleTarget::Point(_) | RecycleTarget::CreatedPoint { .. } => 2,
            RecycleTarget::Points(_) => 3,
        }),
        dian_core::MULTITRACK_GRAPH_SCHEMA => Ok(4),
        dian_core::LINE_GRAPH_SCHEMA => Ok(5),
        dian_core::ANCHOR_GRAPH_SCHEMA => Ok(6),
        dian_core::SHARED_GRAPH_SCHEMA => Ok(7),
        dian_core::SEMANTIC_GRAPH_SCHEMA => Ok(8),
        other => Err(dian_core::Error::Schema(other).into()),
    }
}
fn affected_modules(plan: &GraphRecyclePlan) -> BTreeSet<ModuleId> {
    plan.impact().modules.clone()
}

#[cfg(test)]
#[path = "recycle_tests.rs"]
mod tests;

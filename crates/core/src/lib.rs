//! Portable owners of Dian identities, graph invariants and Markdown documents.
mod backup;
mod document;
mod document_edit;
mod document_links;
mod document_merge;
mod document_tags;
mod editor;
mod graph;
mod graph_delta;
mod graph_edit;
mod graph_geometry;
mod graph_lines;
mod graph_narrative;
mod graph_store;
mod graph_view;
mod hex;
mod identity;
mod media;
mod merge;
mod point_creation;
mod preview;
mod recycle;
mod relation_preview;
mod shared_relations;
mod workspace;
mod write;

pub use backup::*;
pub use document::*;
pub use document_edit::*;
pub use document_links::*;
pub use document_merge::*;
pub use document_tags::*;
pub use editor::*;
pub use graph::*;
pub use graph_delta::*;
pub use graph_edit::*;
pub use graph_geometry::*;
pub use graph_lines::*;
pub use graph_store::*;
pub use graph_view::*;
pub use identity::*;
pub use media::*;
pub use merge::*;
pub use point_creation::*;
pub use preview::*;
pub use recycle::*;
pub use relation_preview::*;
pub use shared_relations::*;
pub use workspace::*;
pub use write::*;

#[derive(Debug, thiserror::Error)]
pub enum Error {
    #[error("invalid {kind} identity")]
    Identity { kind: &'static str },
    #[error("unsupported schema version: {0}")]
    Schema(u32),
    #[error("missing reference: {0}")]
    Missing(String),
    #[error("duplicate identity: {0}")]
    Duplicate(String),
    #[error("invalid graph: {0}")]
    Graph(String),
    #[error("invalid node geometry: {0}")]
    Geometry(&'static str),
    #[error("invalid document: {0}")]
    Document(String),
    #[error("input exceeds the {0} byte limit")]
    Limit(usize),
    #[error("document exceeds the {0} link limit")]
    LinkLimit(usize),
    #[error("document link reference expansion exceeds the {0} byte limit")]
    LinkProjectionLimit(usize),
    #[error("invalid date or time")]
    Date,
    #[error("invalid recovery journal: {0}")]
    Journal(String),
    #[error("document body is not damaged")]
    NotDamaged,
    #[error("write readback does not match operation {0}")]
    WriteVerification(OperationId),
    #[error("invalid workspace manifest: {0}")]
    Workspace(String),
    #[error("operation is not conflicted: {0}")]
    NotConflict(OperationId),
    #[error("resolution must use a new operation identity: {0}")]
    OperationReuse(OperationId),
}

pub type Result<T> = std::result::Result<T, Error>;

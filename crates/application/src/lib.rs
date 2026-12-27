//! Portable transaction orchestration; platform resources belong to executors.
mod backup;
pub use backup::*;
mod search;
pub use search::*;

mod history;
pub use history::*;
mod media;
pub use media::*;
mod canvas_delete;
pub use canvas_delete::*;
mod graph_store;
pub use graph_store::*;
mod graph_resolution;
pub use graph_resolution::*;
mod recycle_transaction;
pub use recycle_transaction::*;
mod recycle_store;
pub use recycle_store::*;
mod recycle_resolution;
pub use recycle_resolution::*;
mod recycle;
pub use recycle::*;
mod recycle_actions;
pub use recycle_actions::*;
mod graph_workspace;
pub use graph_workspace::*;
mod resource_io;
pub use resource_io::*;
mod scan;
pub use scan::*;
mod editor;
pub use editor::*;
mod draft;
pub use draft::*;
mod resolution;
pub use resolution::*;

use dian_core::{
    Document, ModuleId, OperationId, WorkspaceId, WriteDecision, WritePlan, fingerprint,
};
use serde::{Deserialize, Serialize};
use std::error::Error as StdError;

const TRANSACTION_SCHEMA: u32 = 2;
const RESOLUTION_SCHEMA: u32 = 3;
const MAX_HEADER_BYTES: usize = 4096;
pub const MAX_TRANSACTION_BYTES: usize = dian_core::MAX_JOURNAL_BYTES + MAX_HEADER_BYTES + 1;

#[derive(Debug, thiserror::Error)]
pub enum ProtocolError {
    #[error("unsupported editor draft schema: {0}")]
    DraftSchema(u32),
    #[error("invalid editor draft: {0}")]
    Draft(String),
    #[error("invalid tag query or edit: {0}")]
    Search(String),
    #[error("invalid recycle transaction: {0}")]
    Recycle(String),
    #[error("invalid workspace media: {0}")]
    Media(String),
    #[error("referenced Markdown module is missing: {0}")]
    MissingModule(ModuleId),
    #[error("graph does not exist; creation must be explicit")]
    MissingGraph,
    #[error("graph already exists")]
    GraphExists,
    #[error(transparent)]
    Core(#[from] dian_core::Error),
    #[error("invalid workspace document path: {0}")]
    Path(String),
    #[error("unsupported transaction schema: {0}")]
    Schema(u32),
    #[error("invalid transaction journal: {0}")]
    Journal(String),
    #[error("resolution history exceeds {0} predecessors")]
    ResolutionLimit(usize),
}

#[derive(Clone, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub struct DocumentPath(String);

impl DocumentPath {
    pub fn new(value: &str) -> Result<Self, ProtocolError> {
        if value.is_empty()
            || value.len() > 1024
            || value
                .chars()
                .any(|c| c.is_control() || matches!(c, '\\' | ':'))
            || value
                .split('/')
                .any(|part| part.is_empty() || matches!(part, "." | ".."))
            || value
                .split('/')
                .next()
                .is_some_and(|part| part.eq_ignore_ascii_case(".dian"))
        {
            return Err(ProtocolError::Path(value.into()));
        }
        Ok(Self(value.into()))
    }

    pub fn as_str(&self) -> &str {
        &self.0
    }
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Header {
    schema: u32,
    workspace: WorkspaceId,
    target: String,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Supersession {
    operation: OperationId,
    fingerprint: String,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct ResolutionHeader {
    schema: u32,
    workspace: WorkspaceId,
    target: String,
    supersedes: Supersession,
}

#[derive(Deserialize)]
struct Version {
    schema: u32,
}

/// Two JSON lines: a checked location envelope followed by the unchanged core journal.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Transaction {
    workspace: WorkspaceId,
    target: DocumentPath,
    plan: WritePlan,
    supersession: Option<Box<Supersession>>,
}

impl Transaction {
    pub fn new(workspace: WorkspaceId, target: DocumentPath, plan: WritePlan) -> Self {
        Self {
            workspace,
            target,
            plan,
            supersession: None,
        }
    }

    pub fn workspace_id(&self) -> WorkspaceId {
        self.workspace
    }

    pub fn target(&self) -> &DocumentPath {
        &self.target
    }

    pub fn plan(&self) -> &WritePlan {
        &self.plan
    }

    pub fn render_journal(&self) -> Result<String, ProtocolError> {
        let header = if let Some(supersedes) = &self.supersession {
            serde_json::to_string(&ResolutionHeader {
                schema: RESOLUTION_SCHEMA,
                workspace: self.workspace,
                target: self.target.0.clone(),
                supersedes: supersedes.as_ref().clone(),
            })
        } else {
            serde_json::to_string(&Header {
                schema: TRANSACTION_SCHEMA,
                workspace: self.workspace,
                target: self.target.0.clone(),
            })
        }
        .map_err(|error| ProtocolError::Journal(error.to_string()))?;
        Ok(format!("{header}\n{}", self.plan.render_journal()?))
    }

    pub fn parse_journal(source: &str) -> Result<Self, ProtocolError> {
        if source.len() > MAX_TRANSACTION_BYTES {
            return Err(dian_core::Error::Limit(MAX_TRANSACTION_BYTES).into());
        }
        let (header, plan) = source
            .split_once('\n')
            .ok_or_else(|| ProtocolError::Journal("missing envelope separator".into()))?;
        if header.len() > MAX_HEADER_BYTES {
            return Err(dian_core::Error::Limit(MAX_HEADER_BYTES).into());
        }
        let version: Version = serde_json::from_str(header)
            .map_err(|error| ProtocolError::Journal(error.to_string()))?;
        if version.schema == RESOLUTION_SCHEMA {
            let header: ResolutionHeader = serde_json::from_str(header)
                .map_err(|error| ProtocolError::Journal(error.to_string()))?;
            let mut transaction = Self::new(
                header.workspace,
                DocumentPath::new(&header.target)?,
                WritePlan::parse_journal(plan)?,
            );
            if header.supersedes.operation == transaction.plan.operation()
                || header.supersedes.fingerprint.len() != 64
                || !header
                    .supersedes
                    .fingerprint
                    .bytes()
                    .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
            {
                return Err(ProtocolError::Journal(
                    "invalid resolution predecessor".into(),
                ));
            }
            transaction.supersession = Some(Box::new(header.supersedes));
            return Ok(transaction);
        }
        if version.schema != TRANSACTION_SCHEMA {
            return Err(ProtocolError::Schema(version.schema));
        }
        let header: Header = serde_json::from_str(header)
            .map_err(|error| ProtocolError::Journal(error.to_string()))?;
        Ok(Self::new(
            header.workspace,
            DocumentPath::new(&header.target)?,
            WritePlan::parse_journal(plan)?,
        ))
    }
}

/// Implementations serialize workspace access and return actual platform failures.
/// Missing is distinct from failed/invalid reads. Journal/receipt writes include file and
/// namespace durability. `replace` rechecks expected bytes immediately before replacement;
/// its concurrency guarantees must be stated by each executor (it is not universal atomic CAS).
pub trait WorkspaceIo {
    type Error: StdError + 'static;
    fn workspace_id(&self) -> WorkspaceId;
    /// Read published or staged pending evidence without modifying either slot.
    fn pending_for_read(&mut self) -> Result<Option<String>, Self::Error>;
    /// Resume interrupted publication when needed by transaction execution or review.
    fn pending(&mut self) -> Result<Option<String>, Self::Error>;
    fn completed(&mut self, operation: OperationId) -> Result<Option<String>, Self::Error>;
    fn stage(&mut self, journal: &str) -> Result<(), Self::Error>;
    /// Exact predecessor journal retained durably before a successor can be published.
    fn superseded(&mut self, operation: OperationId) -> Result<Option<String>, Self::Error>;
    /// Never leave observers without an old or new pending journal. A fully prepared successor
    /// may be published by `pending` after interruption; mismatches preserve all records.
    fn supersede_pending(&mut self, expected: &str, successor: &str) -> Result<(), Self::Error>;
    fn read(&mut self, target: &DocumentPath) -> Result<Option<String>, Self::Error>;
    fn replace(
        &mut self,
        target: &DocumentPath,
        expected: Option<&str>,
        proposed: &str,
    ) -> Result<Replacement, Self::Error>;
    fn sync_document(&mut self, target: &DocumentPath) -> Result<(), Self::Error>;
    fn record_completed(
        &mut self,
        operation: OperationId,
        journal: &str,
    ) -> Result<(), Self::Error>;
    fn clear_pending(&mut self, expected_journal: &str) -> Result<(), Self::Error>;
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Replacement {
    Written,
    Changed { observed: Option<String> },
}

#[derive(Debug, thiserror::Error)]
pub enum Error<E: StdError + 'static> {
    #[error("module at the observed path changed from {expected} to {actual}")]
    ModuleIdentityChanged {
        expected: ModuleId,
        actual: ModuleId,
    },
    #[error("graph changed while pairing workspace resources")]
    GraphChanged,
    #[error("workspace document scan was rejected")]
    ScanRejected { issues: Vec<ScanIssue<E>> },
    #[error(transparent)]
    Protocol(#[from] ProtocolError),
    #[error("storage failed during {step}: {source}")]
    Storage {
        step: &'static str,
        #[source]
        source: E,
    },
    #[error("workspace has a pending operation: {0}")]
    Pending(OperationId),
    #[error("operation identity was reused with different input: {0}")]
    OperationReuse(OperationId),
    #[error("operation was superseded: {0}")]
    Superseded(OperationId),
    #[error("no conflict is available for review")]
    NoConflict,
    #[error("recycle resources changed while reviewing; review again")]
    ReviewChanged,
    #[error("document is missing: {0:?}")]
    MissingDocument(DocumentPath),
    #[error("staged journal readback does not match operation {0}")]
    JournalVerification(OperationId),
    #[error("workspace mismatch: expected {expected}, received {actual}")]
    WorkspaceMismatch {
        expected: WorkspaceId,
        actual: WorkspaceId,
    },
    #[error("scan {kind} exceeds limit {limit}")]
    ScanLimit { kind: &'static str, limit: usize },
}

/// A durable historical acknowledgement. Replayed receipts do not describe current file bytes.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Receipt {
    operation: OperationId,
    module: ModuleId,
    fingerprint: String,
    replayed: bool,
}

impl Receipt {
    fn new(plan: &WritePlan, replayed: bool) -> Self {
        Self {
            operation: plan.operation(),
            module: plan.module(),
            fingerprint: fingerprint(plan.proposed().as_bytes()),
            replayed,
        }
    }
    pub fn operation(&self) -> OperationId {
        self.operation
    }
    pub fn module(&self) -> ModuleId {
        self.module
    }
    pub fn fingerprint(&self) -> &str {
        &self.fingerprint
    }
    pub fn replayed(&self) -> bool {
        self.replayed
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Outcome {
    Committed(Receipt),
    Conflict {
        transaction: Transaction,
        observed: Option<String>,
    },
}

pub struct Coordinator<S: WorkspaceIo> {
    io: S,
}

fn storage<T, E: StdError + 'static>(
    result: Result<T, E>,
    step: &'static str,
) -> Result<T, Error<E>> {
    result.map_err(|source| Error::Storage { step, source })
}

impl<S: WorkspaceIo> Coordinator<S> {
    pub fn new(io: S) -> Self {
        Self { io }
    }
    pub fn into_io(self) -> S {
        self.io
    }

    pub fn workspace_id(&self) -> WorkspaceId {
        self.io.workspace_id()
    }

    fn check_workspace(&self, transaction: &Transaction) -> Result<(), Error<S::Error>> {
        if transaction.workspace != self.io.workspace_id() {
            return Err(Error::WorkspaceMismatch {
                expected: self.io.workspace_id(),
                actual: transaction.workspace,
            });
        }
        Ok(())
    }

    /// Observers use this entry point. Errors leave the caller's last valid snapshot intact.
    pub fn read(&mut self, target: &DocumentPath) -> Result<Option<String>, Error<S::Error>> {
        self.ensure_no_pending()?;
        let source = storage(self.io.read(target), "read document")?;
        if let Some(source) = &source {
            Document::parse(source).map_err(ProtocolError::from)?;
        }
        self.ensure_no_pending()?;
        Ok(source)
    }

    /// Check that a reader may use a snapshot without advancing interrupted publication.
    pub fn ensure_no_pending(&mut self) -> Result<(), Error<S::Error>> {
        if let Some(journal) = storage(self.io.pending_for_read(), "read pending journal")? {
            let record = TransactionRecord::parse_journal(&journal)?;
            if record.workspace_id() != self.workspace_id() {
                return Err(Error::WorkspaceMismatch {
                    expected: self.workspace_id(),
                    actual: record.workspace_id(),
                });
            }
            return Err(Error::Pending(record.operation()));
        }
        Ok(())
    }

    pub fn commit(&mut self, transaction: &Transaction) -> Result<Outcome, Error<S::Error>> {
        self.check_workspace(transaction)?;
        let pending = storage(self.io.pending(), "read pending journal")?;
        let mut replacing = false;
        if let Some(journal) = &pending {
            let record = TransactionRecord::parse_journal(journal)?;
            if record.workspace_id() != self.workspace_id() {
                return Err(Error::WorkspaceMismatch {
                    expected: self.workspace_id(),
                    actual: record.workspace_id(),
                });
            }
            let TransactionRecord::Document(previous) = record else {
                return Err(if record.operation() == transaction.plan.operation() {
                    Error::OperationReuse(record.operation())
                } else {
                    Error::Pending(record.operation())
                });
            };
            if previous != *transaction {
                if transaction.supersedes() == Some(previous.plan.operation()) {
                    if self.check_provenance(&previous)? >= MAX_RESOLUTION_DEPTH {
                        return Err(ProtocolError::ResolutionLimit(MAX_RESOLUTION_DEPTH).into());
                    }
                    transaction.verify_predecessor(journal)?;
                    if self.was_completed(&previous)? {
                        return Err(Error::NoConflict);
                    }
                    if self.was_completed(transaction)? {
                        return Err(Error::OperationReuse(transaction.plan.operation()));
                    }
                    replacing = true;
                } else {
                    return Err(
                        if previous.plan.operation() == transaction.plan.operation() {
                            Error::OperationReuse(previous.plan.operation())
                        } else {
                            Error::Pending(previous.plan.operation())
                        },
                    );
                }
            }
        }
        if !replacing {
            self.check_provenance(transaction)?;
            if self.was_completed(transaction)? {
                if let Some(journal) = &pending {
                    storage(self.io.clear_pending(journal), "clear completed journal")?;
                }
                return Ok(Outcome::Committed(Receipt::new(&transaction.plan, true)));
            }
        }
        if let Some(archive) = storage(
            self.io.superseded(transaction.plan.operation()),
            "read superseded operation",
        )? {
            let archived = Transaction::parse_journal(&archive)?;
            self.check_workspace(&archived)?;
            if archived != *transaction {
                return Err(Error::OperationReuse(transaction.plan.operation()));
            }
            // An archive can precede successor staging. While this exact operation is still
            // pending, recovery/retry must remain possible; an absent/replaced operation is retired.
            if replacing || pending.is_none() {
                return Err(Error::Superseded(transaction.plan.operation()));
            }
        }
        let journal = if replacing {
            let journal = transaction.render_journal()?;
            let previous = pending.as_deref().ok_or(Error::NoConflict)?;
            storage(
                self.io.supersede_pending(previous, &journal),
                "supersede pending journal",
            )?;
            self.check_provenance(transaction)?;
            journal
        } else {
            match pending {
                Some(journal) => journal,
                None => {
                    if transaction.supersedes().is_some() {
                        return Err(Error::NoConflict);
                    }
                    let journal = transaction.render_journal()?;
                    storage(self.io.stage(&journal), "stage journal")?;
                    journal
                }
            }
        };
        if storage(self.io.pending(), "verify staged journal")?.as_deref() != Some(&journal) {
            return Err(Error::JournalVerification(transaction.plan.operation()));
        }
        self.execute(transaction, &journal)
    }

    pub fn recover(&mut self) -> Result<Option<Outcome>, Error<S::Error>> {
        let Some(journal) = storage(self.io.pending(), "read pending journal")? else {
            return Ok(None);
        };
        let record = TransactionRecord::parse_journal(&journal)?;
        if record.workspace_id() != self.workspace_id() {
            return Err(Error::WorkspaceMismatch {
                expected: self.workspace_id(),
                actual: record.workspace_id(),
            });
        }
        let TransactionRecord::Document(transaction) = record else {
            return Err(Error::Pending(record.operation()));
        };
        self.check_provenance(&transaction)?;
        if self.was_completed(&transaction)? {
            storage(self.io.clear_pending(&journal), "clear completed journal")?;
            return Ok(Some(Outcome::Committed(Receipt::new(
                &transaction.plan,
                true,
            ))));
        }
        self.execute(&transaction, &journal).map(Some)
    }

    fn was_completed(&mut self, transaction: &Transaction) -> Result<bool, Error<S::Error>> {
        let operation = transaction.plan.operation();
        let Some(journal) = storage(self.io.completed(operation), "read completion record")? else {
            return Ok(false);
        };
        let completed = TransactionRecord::parse_journal(&journal)?;
        if completed.workspace_id() != self.workspace_id() {
            return Err(Error::WorkspaceMismatch {
                expected: self.workspace_id(),
                actual: completed.workspace_id(),
            });
        }
        if completed != TransactionRecord::Document(transaction.clone()) {
            return Err(Error::OperationReuse(operation));
        }
        Ok(true)
    }

    fn execute(
        &mut self,
        transaction: &Transaction,
        journal: &str,
    ) -> Result<Outcome, Error<S::Error>> {
        let plan = &transaction.plan;
        let observed = storage(self.io.read(&transaction.target), "read current document")?;
        match plan.reconcile(observed.as_deref()) {
            WriteDecision::Conflict { .. } => {
                return Ok(Outcome::Conflict {
                    transaction: transaction.clone(),
                    observed,
                });
            }
            WriteDecision::Apply => {
                if let Replacement::Changed { observed } = storage(
                    self.io
                        .replace(&transaction.target, plan.baseline(), plan.proposed()),
                    "replace document",
                )? {
                    return Ok(Outcome::Conflict {
                        transaction: transaction.clone(),
                        observed,
                    });
                }
            }
            WriteDecision::AlreadyApplied => {}
        }
        storage(self.io.sync_document(&transaction.target), "sync document")?;
        let readback = storage(self.io.read(&transaction.target), "verify document")?;
        plan.verify(readback.as_deref())
            .map_err(ProtocolError::from)?;
        storage(
            self.io.record_completed(plan.operation(), journal),
            "record completion",
        )?;
        storage(self.io.clear_pending(journal), "clear completed journal")?;
        Ok(Outcome::Committed(Receipt::new(plan, false)))
    }
}

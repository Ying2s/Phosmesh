use crate::{
    Coordinator, Error, ProtocolError, Replacement, Supersession, Transaction, WorkspaceIo, storage,
};
use dian_core::{
    GraphEdit, GraphState, GraphWritePlan, OperationId, WorkspaceId, WriteDecision, fingerprint,
};
use serde::{Deserialize, Serialize};

pub const MAX_GRAPH_TRANSACTION_BYTES: usize = dian_core::MAX_GRAPH_JOURNAL_BYTES + 4097;

/// Graph bytes live at the platform's reserved graph resource, never a caller-supplied path.
/// Journal/receipt methods are inherited so document and graph writes share one pending slot.
pub trait GraphIo: WorkspaceIo {
    fn read_graph(&mut self) -> Result<Option<String>, Self::Error>;
    fn replace_graph(
        &mut self,
        expected: Option<&str>,
        proposed: &str,
    ) -> Result<Replacement, Self::Error>;
    fn sync_graph(&mut self) -> Result<(), Self::Error>;
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct GraphTransaction {
    pub(super) workspace: WorkspaceId,
    pub(super) plan: GraphWritePlan,
    pub(super) supersession: Option<Box<Supersession>>,
}
#[derive(Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
enum Target {
    Graph,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Header {
    schema: u32,
    workspace: WorkspaceId,
    target: Target,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct ResolutionHeader {
    schema: u32,
    workspace: WorkspaceId,
    target: Target,
    supersedes: Supersession,
}
impl GraphTransaction {
    pub fn new(workspace: WorkspaceId, plan: GraphWritePlan) -> Self {
        Self {
            workspace,
            plan,
            supersession: None,
        }
    }
    /// Creation is explicit; a missing graph is never silently replaced by an empty state.
    pub fn create(
        workspace: WorkspaceId,
        operation: OperationId,
        state: &GraphState,
    ) -> Result<Self, ProtocolError> {
        Ok(Self::new(
            workspace,
            GraphWritePlan::new(operation, None, state.render()?)?,
        ))
    }
    pub fn workspace_id(&self) -> WorkspaceId {
        self.workspace
    }
    pub fn plan(&self) -> &GraphWritePlan {
        &self.plan
    }
    pub fn render_journal(&self) -> Result<String, ProtocolError> {
        let header = if let Some(link) = &self.supersession {
            serde_json::to_string(&ResolutionHeader {
                schema: 5,
                workspace: self.workspace,
                target: Target::Graph,
                supersedes: *link.clone(),
            })
        } else {
            serde_json::to_string(&Header {
                schema: 4,
                workspace: self.workspace,
                target: Target::Graph,
            })
        }
        .map_err(|e| ProtocolError::Journal(e.to_string()))?;
        Ok(format!("{header}\n{}", self.plan.render_journal()?))
    }
    pub fn parse_journal(source: &str) -> Result<Self, ProtocolError> {
        if source.len() > MAX_GRAPH_TRANSACTION_BYTES {
            return Err(dian_core::Error::Limit(MAX_GRAPH_TRANSACTION_BYTES).into());
        }
        let (header, plan) = source
            .split_once('\n')
            .ok_or_else(|| ProtocolError::Journal("missing graph envelope separator".into()))?;
        if header.len() > 4096 {
            return Err(dian_core::Error::Limit(4096).into());
        }
        let version: crate::Version =
            serde_json::from_str(header).map_err(|e| ProtocolError::Journal(e.to_string()))?;
        if version.schema == 5 {
            let header: ResolutionHeader =
                serde_json::from_str(header).map_err(|e| ProtocolError::Journal(e.to_string()))?;
            let mut tx = Self::new(header.workspace, GraphWritePlan::parse_journal(plan)?);
            if header.supersedes.operation == tx.plan.operation()
                || header.supersedes.fingerprint.len() != 64
                || !header
                    .supersedes
                    .fingerprint
                    .bytes()
                    .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
            {
                return Err(ProtocolError::Journal(
                    "invalid graph resolution predecessor".into(),
                ));
            }
            tx.supersession = Some(Box::new(header.supersedes));
            return Ok(tx);
        }
        if version.schema != 4 {
            return Err(ProtocolError::Schema(version.schema));
        }
        let header: Header =
            serde_json::from_str(header).map_err(|e| ProtocolError::Journal(e.to_string()))?;
        Ok(Self::new(
            header.workspace,
            GraphWritePlan::parse_journal(plan)?,
        ))
    }
}

/// Shared checked record routing. Resource formats remain owned by their specific parser.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum TransactionRecord {
    Document(Transaction),
    Graph(GraphTransaction),
    Recycle(crate::RecycleTransaction),
    CanvasDeletion(crate::CanvasDeletion),
}
impl TransactionRecord {
    pub fn parse_journal(source: &str) -> Result<Self, ProtocolError> {
        if source.len() > crate::MAX_TRANSACTION_BYTES {
            return Err(dian_core::Error::Limit(crate::MAX_TRANSACTION_BYTES).into());
        }
        let (header, body) = source
            .split_once('\n')
            .ok_or_else(|| ProtocolError::Journal("missing envelope separator".into()))?;
        if header.len() > 4096 {
            return Err(dian_core::Error::Limit(4096).into());
        }
        let version: crate::Version =
            serde_json::from_str(header).map_err(|e| ProtocolError::Journal(e.to_string()))?;
        if version.schema == 16 {
            crate::CanvasDeletion::parse(header, body).map(Self::CanvasDeletion)
        } else if matches!(version.schema, 6..=15) {
            crate::RecycleTransaction::parse_journal(source).map(Self::Recycle)
        } else if matches!(version.schema, 4 | 5) {
            GraphTransaction::parse_journal(source).map(Self::Graph)
        } else {
            Transaction::parse_journal(source).map(Self::Document)
        }
    }
    pub fn workspace_id(&self) -> WorkspaceId {
        match self {
            Self::Document(tx) => tx.workspace_id(),
            Self::Graph(tx) => tx.workspace_id(),
            Self::Recycle(tx) => tx.workspace_id(),
            Self::CanvasDeletion(tx) => tx.workspace_id(),
        }
    }
    pub fn operation(&self) -> OperationId {
        match self {
            Self::Document(tx) => tx.plan().operation(),
            Self::Graph(tx) => tx.plan().operation(),
            Self::Recycle(tx) => tx.operation(),
            Self::CanvasDeletion(tx) => tx.operation(),
        }
    }
    pub fn supersedes(&self) -> Option<OperationId> {
        match self {
            Self::Document(tx) => tx.supersedes(),
            Self::Graph(tx) => tx.supersedes(),
            Self::Recycle(tx) => tx.supersedes(),
            Self::CanvasDeletion(_) => None,
        }
    }
    pub fn verify_predecessor(&self, journal: &str) -> Result<(), ProtocolError> {
        match self {
            Self::Document(tx) => tx.verify_predecessor(journal),
            Self::Graph(tx) => tx.verify_predecessor(journal),
            Self::Recycle(tx) => tx.verify_predecessor(journal),
            Self::CanvasDeletion(_) => Err(ProtocolError::Journal(
                "canvas deletion cannot supersede another operation".into(),
            )),
        }
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct GraphSession {
    workspace: WorkspaceId,
    baseline: String,
    state: GraphState,
}
impl GraphSession {
    /// A format transition owns its own journal and retains the exact displayed legacy guard.
    pub fn prepare_line_upgrade(
        &self,
        operation: OperationId,
    ) -> Result<GraphTransaction, ProtocolError> {
        let state = self.state.with_line_tools()?;
        Ok(GraphTransaction::new(
            self.workspace,
            GraphWritePlan::new(operation, Some(self.baseline.clone()), state.render()?)?,
        ))
    }

    pub fn prepare_preset_upgrade(
        &self,
        operation: OperationId,
    ) -> Result<GraphTransaction, ProtocolError> {
        let state = self.state.with_relation_presets()?;
        Ok(GraphTransaction::new(
            self.workspace,
            GraphWritePlan::new(operation, Some(self.baseline.clone()), state.render()?)?,
        ))
    }

    pub fn prepare_relation_upgrade(
        &self,
        operation: OperationId,
    ) -> Result<GraphTransaction, ProtocolError> {
        let state = self.state.with_shared_relations()?;
        Ok(GraphTransaction::new(
            self.workspace,
            GraphWritePlan::new(operation, Some(self.baseline.clone()), state.render()?)?,
        ))
    }

    pub fn prepare_anchor_upgrade(
        &self,
        operation: OperationId,
    ) -> Result<GraphTransaction, ProtocolError> {
        let state = self.state.with_edge_anchors()?;
        Ok(GraphTransaction::new(
            self.workspace,
            GraphWritePlan::new(operation, Some(self.baseline.clone()), state.render()?)?,
        ))
    }

    pub(crate) fn from_baseline(
        workspace: WorkspaceId,
        baseline: String,
    ) -> Result<Self, ProtocolError> {
        let state = GraphState::parse(&baseline)?;
        Ok(Self {
            workspace,
            baseline,
            state,
        })
    }
    /// Prepare an explicit geometry migration through the shared pending protocol.
    /// Loading a graph never upgrades it, and this retains the exact legacy guard.
    pub fn prepare_geometry_upgrade(
        &self,
        operation: OperationId,
        choices: &std::collections::BTreeMap<dian_core::OccurrenceId, dian_core::NodeGeometry>,
    ) -> Result<GraphTransaction, ProtocolError> {
        let state = self.state.with_geometry(choices)?;
        Ok(GraphTransaction::new(
            self.workspace,
            GraphWritePlan::new(operation, Some(self.baseline.clone()), state.render()?)?,
        ))
    }
    /// Prepare an explicit schema 2 -> 3 multitrack migration through the shared pending
    /// protocol. Loading a graph never upgrades it, and this retains the exact legacy guard.
    pub fn prepare_multitrack_upgrade(
        &self,
        operation: OperationId,
        canvases: &std::collections::BTreeMap<
            dian_core::CanvasId,
            dian_core::TimelineCanvasUpgrade,
        >,
        occurrence_tracks: &std::collections::BTreeMap<dian_core::OccurrenceId, dian_core::TrackId>,
    ) -> Result<GraphTransaction, ProtocolError> {
        let state = self.state.with_multitrack(canvases, occurrence_tracks)?;
        Ok(GraphTransaction::new(
            self.workspace,
            GraphWritePlan::new(operation, Some(self.baseline.clone()), state.render()?)?,
        ))
    }
    pub fn workspace_id(&self) -> WorkspaceId {
        self.workspace
    }
    pub fn baseline(&self) -> &str {
        &self.baseline
    }
    pub fn state(&self) -> &GraphState {
        &self.state
    }
    pub fn prepare(
        &self,
        operation: OperationId,
        edits: impl IntoIterator<Item = GraphEdit>,
    ) -> Result<GraphTransaction, ProtocolError> {
        let mut state = self.state.clone();
        for edit in edits {
            state = state.apply(edit)?;
        }
        Ok(GraphTransaction::new(
            self.workspace,
            GraphWritePlan::new(operation, Some(self.baseline.clone()), state.render()?)?,
        ))
    }
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct GraphReceipt {
    operation: OperationId,
    fingerprint: String,
    replayed: bool,
}
impl GraphReceipt {
    pub fn operation(&self) -> OperationId {
        self.operation
    }
    pub fn fingerprint(&self) -> &str {
        &self.fingerprint
    }
    pub fn replayed(&self) -> bool {
        self.replayed
    }
    fn new(tx: &GraphTransaction, replayed: bool) -> Self {
        Self {
            operation: tx.plan.operation(),
            fingerprint: fingerprint(tx.plan.proposed().as_bytes()),
            replayed,
        }
    }
}
#[derive(Debug)]
pub enum GraphOutcome {
    Committed(GraphReceipt),
    Conflict {
        transaction: GraphTransaction,
        observed: Option<String>,
    },
}

#[derive(Debug)]
pub enum RecoveryOutcome {
    Document(crate::Outcome),
    Graph(GraphOutcome),
    Recycle(crate::RecycleOutcome),
    CanvasDeleted(OperationId),
}

impl<S: GraphIo> Coordinator<S> {
    pub fn recover_any(&mut self) -> Result<Option<RecoveryOutcome>, Error<S::Error>>
    where
        S: crate::RecycleIo,
    {
        let Some(source) = storage(self.io.pending(), "route pending recovery")? else {
            return Ok(None);
        };
        let record = TransactionRecord::parse_journal(&source)?;
        self.check_graph_workspace(record.workspace_id())?;
        match record {
            TransactionRecord::CanvasDeletion(tx) => {
                self.commit_canvas_deletion(&tx)?;
                Ok(Some(RecoveryOutcome::CanvasDeleted(tx.operation())))
            }
            TransactionRecord::Document(_) => self
                .recover()
                .map(|outcome| outcome.map(RecoveryOutcome::Document)),
            TransactionRecord::Graph(_) => self
                .recover_graph()
                .map(|outcome| outcome.map(RecoveryOutcome::Graph)),
            TransactionRecord::Recycle(_) => self
                .recover_recycle()
                .map(|outcome| outcome.map(RecoveryOutcome::Recycle)),
        }
    }
    pub fn load_graph(&mut self) -> Result<Option<GraphSession>, Error<S::Error>> {
        self.ensure_no_pending()?;
        let source = storage(self.io.read_graph(), "read graph")?;
        let session = source
            .map(|baseline| GraphSession::from_baseline(self.workspace_id(), baseline))
            .transpose()?;
        self.ensure_no_pending()?;
        Ok(session)
    }
    /// Rehearse against the reviewed source, then recheck its exact bytes and the shared slot.
    /// The candidate is deliberately ineligible for commit_graph.
    pub fn preview_relations(
        &mut self,
        session: &GraphSession,
    ) -> Result<dian_core::RelationPreview, Error<S::Error>> {
        self.check_graph_workspace(session.workspace)?;
        self.ensure_no_pending()?;
        let preview = dian_core::RelationPreview::migrate(session.workspace, session.state())
            .map_err(ProtocolError::from)?;
        let current = storage(self.io.read_graph(), "verify relation preview baseline")?;
        self.ensure_no_pending()?;
        if current.as_deref() != Some(session.baseline()) {
            return Err(Error::GraphChanged);
        }
        Ok(preview)
    }
    pub fn commit_graph(&mut self, tx: &GraphTransaction) -> Result<GraphOutcome, Error<S::Error>> {
        self.check_graph_workspace(tx.workspace)?;
        let pending = storage(self.io.pending(), "read pending journal")?;
        let mut replacing = false;
        if let Some(source) = &pending {
            let record = TransactionRecord::parse_journal(source)?;
            self.check_graph_workspace(record.workspace_id())?;
            let TransactionRecord::Graph(previous) = record else {
                return Err(if record.operation() == tx.plan.operation() {
                    Error::OperationReuse(record.operation())
                } else {
                    Error::Pending(record.operation())
                });
            };
            if previous != *tx {
                if tx.supersedes() == Some(previous.plan.operation()) {
                    if self.check_graph_provenance(&previous)? >= crate::MAX_RESOLUTION_DEPTH {
                        return Err(
                            ProtocolError::ResolutionLimit(crate::MAX_RESOLUTION_DEPTH).into()
                        );
                    }
                    tx.verify_predecessor(source)?;
                    if self.graph_completed(&previous)? {
                        return Err(Error::NoConflict);
                    }
                    if self.graph_completed(tx)? {
                        return Err(Error::OperationReuse(tx.plan.operation()));
                    }
                    replacing = true;
                } else {
                    return Err(if previous.plan.operation() == tx.plan.operation() {
                        Error::OperationReuse(previous.plan.operation())
                    } else {
                        Error::Pending(previous.plan.operation())
                    });
                }
            }
        }
        if !replacing {
            self.check_graph_provenance(tx)?;
            if self.graph_completed(tx)? {
                if let Some(source) = &pending {
                    storage(
                        self.io.clear_pending(source),
                        "clear completed graph journal",
                    )?;
                }
                return Ok(GraphOutcome::Committed(GraphReceipt::new(tx, true)));
            }
        }
        if let Some(source) = storage(
            self.io.superseded(tx.plan.operation()),
            "check retired operation identity",
        )? {
            let archived = TransactionRecord::parse_journal(&source)?;
            self.check_graph_workspace(archived.workspace_id())?;
            if archived != TransactionRecord::Graph(tx.clone()) {
                return Err(Error::OperationReuse(tx.plan.operation()));
            }
            if replacing || pending.is_none() {
                return Err(Error::Superseded(tx.plan.operation()));
            }
        }
        let journal = if replacing {
            let source = tx.render_journal()?;
            storage(
                self.io
                    .supersede_pending(pending.as_deref().ok_or(Error::NoConflict)?, &source),
                "supersede pending graph journal",
            )?;
            self.check_graph_provenance(tx)?;
            source
        } else {
            match pending {
                Some(source) => source,
                None => {
                    if tx.supersedes().is_some() {
                        return Err(Error::NoConflict);
                    }
                    let source = tx.render_journal()?;
                    storage(self.io.stage(&source), "stage graph journal")?;
                    source
                }
            }
        };
        if storage(self.io.pending(), "verify graph journal")?.as_deref() != Some(&journal) {
            return Err(Error::JournalVerification(tx.plan.operation()));
        }
        self.execute_graph(tx, &journal)
    }
    pub fn recover_graph(&mut self) -> Result<Option<GraphOutcome>, Error<S::Error>> {
        let Some(journal) = storage(self.io.pending(), "read pending journal")? else {
            return Ok(None);
        };
        let record = TransactionRecord::parse_journal(&journal)?;
        self.check_graph_workspace(record.workspace_id())?;
        let TransactionRecord::Graph(tx) = record else {
            return Err(Error::Pending(record.operation()));
        };
        self.check_graph_provenance(&tx)?;
        if self.graph_completed(&tx)? {
            storage(
                self.io.clear_pending(&journal),
                "clear completed graph journal",
            )?;
            return Ok(Some(GraphOutcome::Committed(GraphReceipt::new(&tx, true))));
        }
        self.execute_graph(&tx, &journal).map(Some)
    }
    pub(super) fn check_graph_workspace(&self, actual: WorkspaceId) -> Result<(), Error<S::Error>> {
        if actual != self.workspace_id() {
            return Err(Error::WorkspaceMismatch {
                expected: self.workspace_id(),
                actual,
            });
        }
        Ok(())
    }
    pub(super) fn graph_completed(
        &mut self,
        tx: &GraphTransaction,
    ) -> Result<bool, Error<S::Error>> {
        let Some(source) = storage(
            self.io.completed(tx.plan.operation()),
            "read graph completion",
        )?
        else {
            return Ok(false);
        };
        let record = TransactionRecord::parse_journal(&source)?;
        self.check_graph_workspace(record.workspace_id())?;
        if record != TransactionRecord::Graph(tx.clone()) {
            return Err(Error::OperationReuse(tx.plan.operation()));
        }
        Ok(true)
    }
    fn execute_graph(
        &mut self,
        tx: &GraphTransaction,
        journal: &str,
    ) -> Result<GraphOutcome, Error<S::Error>> {
        let observed = storage(self.io.read_graph(), "read current graph")?;
        match tx.plan.reconcile(observed.as_deref()) {
            WriteDecision::Conflict { .. } => {
                return Ok(GraphOutcome::Conflict {
                    transaction: tx.clone(),
                    observed,
                });
            }
            WriteDecision::Apply => {
                if let Replacement::Changed { observed } = storage(
                    self.io
                        .replace_graph(tx.plan.baseline(), tx.plan.proposed()),
                    "replace graph",
                )? {
                    return Ok(GraphOutcome::Conflict {
                        transaction: tx.clone(),
                        observed,
                    });
                }
            }
            WriteDecision::AlreadyApplied => {}
        }
        storage(self.io.sync_graph(), "sync graph")?;
        let readback = storage(self.io.read_graph(), "verify graph")?;
        tx.plan
            .verify(readback.as_deref())
            .map_err(ProtocolError::from)?;
        storage(
            self.io.record_completed(tx.plan.operation(), journal),
            "record graph completion",
        )?;
        storage(
            self.io.clear_pending(journal),
            "clear completed graph journal",
        )?;
        Ok(GraphOutcome::Committed(GraphReceipt::new(tx, false)))
    }
}

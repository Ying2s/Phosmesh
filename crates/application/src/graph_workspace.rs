use crate::{
    Coordinator, Error, GraphIo, GraphReceipt, GraphSession, GraphTransaction, ProtocolError,
    ScanIo, ScanResult, WorkspaceSnapshot, storage,
};
use dian_core::{GraphEdit, GraphState, ModuleId, OccurrenceId, OperationId, fingerprint};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::Arc;

/// An immutable graph paired with checked Markdown sources. Missing references are
/// diagnostics, not permission to erase occurrences or invent successful empty documents.
#[derive(Clone, Debug)]
pub struct GraphWorkspace {
    session: Option<Arc<GraphSession>>,
    documents: WorkspaceSnapshot,
}
impl GraphWorkspace {
    pub(crate) fn new(
        session: Option<Arc<GraphSession>>,
        documents: WorkspaceSnapshot,
    ) -> Result<Self, ProtocolError> {
        if session
            .as_ref()
            .is_some_and(|s| s.workspace_id() != documents.workspace_id())
        {
            return Err(ProtocolError::Journal(
                "graph and documents belong to different workspaces".into(),
            ));
        }
        Ok(Self { session, documents })
    }
    pub fn session(&self) -> Option<&GraphSession> {
        self.session.as_deref()
    }
    pub fn documents(&self) -> &WorkspaceSnapshot {
        &self.documents
    }
    /// New document observations never replace the displayed graph's original guard.
    pub fn with_documents(&self, documents: WorkspaceSnapshot) -> Result<Self, ProtocolError> {
        if documents.workspace_id() != self.documents.workspace_id() {
            return Err(ProtocolError::Journal(
                "document refresh belongs to another workspace".into(),
            ));
        }
        Self::new(self.session.clone(), documents)
    }
    pub fn missing_modules(&self) -> BTreeMap<ModuleId, Vec<OccurrenceId>> {
        let mut missing = BTreeMap::<_, Vec<_>>::new();
        if let Some(session) = &self.session {
            for module in session.state().graph().relation_modules() {
                if self.documents.get(module).is_none() {
                    missing.entry(module).or_default();
                }
            }
            for node in session.state().graph().occurrences.values() {
                if self.documents.get(node.module).is_none() {
                    missing.entry(node.module).or_default().push(node.id);
                }
            }
        }
        missing
    }
    pub fn unreferenced_modules(&self) -> BTreeSet<ModuleId> {
        let referenced: BTreeSet<_> = self
            .session
            .iter()
            .flat_map(|s| {
                let graph = s.state().graph();
                graph
                    .occurrences
                    .values()
                    .map(|n| n.module)
                    .chain(graph.relation_modules())
            })
            .collect();
        self.documents
            .documents()
            .keys()
            .filter(|id| !referenced.contains(id))
            .copied()
            .collect()
    }
    pub fn prepare(
        &self,
        operation: OperationId,
        edits: impl IntoIterator<Item = GraphEdit>,
    ) -> Result<GraphTransaction, ProtocolError> {
        let session = self.session.as_ref().ok_or(ProtocolError::MissingGraph)?;
        let tx = session.prepare(operation, edits)?;
        let proposed = GraphState::parse(tx.plan().proposed())?;
        for node in proposed.graph().occurrences.values() {
            let introduced = session
                .state()
                .graph()
                .occurrences
                .get(&node.id)
                .is_none_or(|old| old.module != node.module);
            if introduced && self.documents.get(node.module).is_none() {
                return Err(ProtocolError::MissingModule(node.module));
            }
        }
        Ok(tx)
    }
    pub fn prepare_create(
        &self,
        operation: OperationId,
        state: &GraphState,
    ) -> Result<GraphTransaction, ProtocolError> {
        if self.session.is_some() {
            return Err(ProtocolError::GraphExists);
        }
        for node in state.graph().occurrences.values() {
            if self.documents.get(node.module).is_none() {
                return Err(ProtocolError::MissingModule(node.module));
            }
        }
        GraphTransaction::create(self.documents.workspace_id(), operation, state)
    }
}
impl GraphSession {
    /// Refresh document observations explicitly while retaining the original graph guard.
    pub fn with_documents(
        &self,
        documents: WorkspaceSnapshot,
    ) -> Result<GraphWorkspace, ProtocolError> {
        GraphWorkspace::new(Some(Arc::new(self.clone())), documents)
    }
}
impl<S: GraphIo + ScanIo> Coordinator<S> {
    pub fn load_graph_workspace(
        &mut self,
        previous: &WorkspaceSnapshot,
    ) -> Result<GraphWorkspace, Error<S::Error>> {
        self.pair_graph_workspace(previous, None)
    }

    /// Reuse the checked graph only when a fresh read matches its exact baseline.
    pub fn refresh_graph_workspace(
        &mut self,
        previous: &GraphWorkspace,
    ) -> Result<GraphWorkspace, Error<S::Error>> {
        self.pair_graph_workspace(previous.documents(), previous.session.as_ref())
    }

    /// Project a fresh graph-only commit with the previously admitted Markdown snapshot.
    pub fn load_committed_graph(
        &mut self,
        previous: &GraphWorkspace,
        transaction: &GraphTransaction,
        receipt: &GraphReceipt,
    ) -> Result<GraphWorkspace, Error<S::Error>> {
        self.check_graph_workspace(transaction.workspace_id())?;
        self.check_graph_workspace(previous.documents().workspace_id())?;
        let plan = transaction.plan();
        if receipt.replayed()
            || receipt.operation() != plan.operation()
            || receipt.fingerprint() != fingerprint(plan.proposed().as_bytes())
        {
            return Err(Error::OperationReuse(plan.operation()));
        }
        if plan.baseline() != previous.session().map(GraphSession::baseline) {
            return Err(Error::GraphChanged);
        }
        let observed = self.load_graph()?;
        let session = observed
            .filter(|session| session.baseline() == plan.proposed())
            .ok_or(Error::GraphChanged)?;
        Ok(GraphWorkspace::new(
            Some(Arc::new(session)),
            previous.documents().clone(),
        )?)
    }

    fn pair_graph_workspace(
        &mut self,
        previous: &WorkspaceSnapshot,
        graph: Option<&Arc<GraphSession>>,
    ) -> Result<GraphWorkspace, Error<S::Error>> {
        if previous.workspace_id() != self.workspace_id() {
            return Err(Error::WorkspaceMismatch {
                expected: self.workspace_id(),
                actual: previous.workspace_id(),
            });
        }
        self.ensure_no_pending()?;
        let source = storage(self.io.read_graph(), "read graph")?;
        let session = match (source, graph) {
            (None, _) => None,
            (Some(source), Some(old)) if source == old.baseline() => Some(Arc::clone(old)),
            (Some(source), _) => Some(Arc::new(GraphSession::from_baseline(
                self.workspace_id(),
                source,
            )?)),
        };
        self.ensure_no_pending()?;
        let documents = match self.scan(previous)? {
            ScanResult::Published { snapshot, .. } => snapshot,
            ScanResult::Rejected { issues, .. } => return Err(Error::ScanRejected { issues }),
        };
        self.ensure_no_pending()?;
        let observed = storage(
            self.io.read_graph(),
            "recheck graph during workspace pairing",
        )?;
        if observed.as_deref() != session.as_ref().map(|s| s.baseline()) {
            return Err(Error::GraphChanged);
        }
        self.ensure_no_pending()?;
        Ok(GraphWorkspace::new(session, documents)?)
    }
}

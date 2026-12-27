//! Permanent canvas deletion shares the workspace journal slot. Receipts contain document
//! fingerprints, so resuming a removal never requires archiving the removed Markdown.
use crate::{
    Coordinator, DocumentPath, Error, GraphWorkspace, ProtocolError, RecycleIo, RecycleResource,
    Replacement, TransactionRecord, storage,
};
use dian_core::{CanvasId, Document, GraphState, ModuleId, OperationId, WorkspaceId, fingerprint};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

fn invalid(message: impl ToString) -> ProtocolError {
    ProtocolError::Journal(message.to_string())
}

struct Scope {
    after: String,
    canvases: usize,
    exclusive: BTreeSet<ModuleId>,
    shared: usize,
}

fn deletion_scope(source: &str, root: CanvasId) -> Result<Scope, ProtocolError> {
    let state = GraphState::parse(source)?;
    let mut graph = state.graph().clone();
    if !graph.canvases.get(&root).is_some_and(|c| c.owner.is_none()) {
        return Err(invalid("delete requires a top-level canvas"));
    }
    let mut children = BTreeMap::<CanvasId, Vec<CanvasId>>::new();
    for canvas in graph.canvases.values() {
        if let Some(owner) = canvas.owner {
            children
                .entry(graph.occurrences[&owner].canvas)
                .or_default()
                .push(canvas.id);
        }
    }
    let mut removed = BTreeSet::new();
    let mut stack = vec![root];
    while let Some(id) = stack.pop() {
        removed.insert(id);
        stack.extend(children.remove(&id).unwrap_or_default());
    }
    let mut inside = BTreeSet::new();
    graph.occurrences.retain(|_, node| {
        if removed.contains(&node.canvas) {
            inside.insert(node.module);
            false
        } else {
            true
        }
    });
    let kept: BTreeSet<_> = graph
        .occurrences
        .values()
        .map(|n| n.module)
        .chain(graph.relation_modules())
        .collect();
    graph.canvases.retain(|id, _| !removed.contains(id));
    graph.tracks.retain(|_, t| !removed.contains(&t.canvas));
    graph.free_lines.retain(|_, l| !removed.contains(&l.canvas));
    graph.relationships.retain(|_, r| {
        graph.occurrences.contains_key(&r.from) && graph.occurrences.contains_key(&r.to)
    });
    graph
        .relation_bindings
        .retain(|id, _| graph.relationships.contains_key(id));
    graph
        .relationship_anchors
        .retain(|id, _| graph.relationships.contains_key(id));
    graph
        .relationship_curves
        .retain(|id, _| graph.relationships.contains_key(id));
    Ok(Scope {
        after: GraphState::new(graph)?.render()?,
        canvases: removed.len(),
        shared: inside.intersection(&kept).count(),
        exclusive: inside.difference(&kept).copied().collect(),
    })
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Guard {
    module: ModuleId,
    path: String,
    sha256: String,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Header {
    schema: u32,
    workspace: WorkspaceId,
    operation: OperationId,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Intent {
    canvas: CanvasId,
    graph: String,
    documents: Vec<Guard>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct CanvasDeletion {
    header: Header,
    intent: Intent,
}

impl CanvasDeletion {
    pub fn review(
        view: &GraphWorkspace,
        operation: OperationId,
        canvas: CanvasId,
    ) -> Result<(Self, usize, usize), ProtocolError> {
        let session = view.session().ok_or(ProtocolError::MissingGraph)?;
        let scope = deletion_scope(session.baseline(), canvas)?;
        let mut documents = Vec::new();
        for module in scope.exclusive {
            let doc = view
                .documents()
                .get(module)
                .ok_or(ProtocolError::MissingModule(module))?;
            documents.push(Guard {
                module,
                path: doc.path().as_str().into(),
                sha256: doc.fingerprint().into(),
            });
        }
        let tx = Self {
            header: Header {
                schema: 16,
                workspace: view.documents().workspace_id(),
                operation,
            },
            intent: Intent {
                canvas,
                graph: session.baseline().into(),
                documents,
            },
        };
        tx.validate()?;
        tx.journal()?;
        Ok((tx, scope.canvases, scope.shared))
    }
    pub fn exclusive_count(&self) -> usize {
        self.intent.documents.len()
    }
    /// Binds the reviewed graph and document guards to the confirming request.
    pub fn for_operation(mut self, operation: OperationId) -> Self {
        self.header.operation = operation;
        self
    }
    pub fn operation(&self) -> OperationId {
        self.header.operation
    }
    pub fn workspace_id(&self) -> WorkspaceId {
        self.header.workspace
    }
    fn validate(&self) -> Result<String, ProtocolError> {
        if self.header.schema != 16 {
            return Err(ProtocolError::Schema(self.header.schema));
        }
        let scope = deletion_scope(&self.intent.graph, self.intent.canvas)?;
        if scope.exclusive.len() != self.intent.documents.len() {
            return Err(invalid("incomplete exclusive module evidence"));
        }
        let mut paths = BTreeSet::new();
        for (module, guard) in scope.exclusive.iter().zip(&self.intent.documents) {
            DocumentPath::new(&guard.path)?;
            if guard.module != *module
                || guard.sha256.len() != 64
                || !guard
                    .sha256
                    .bytes()
                    .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
                || !guard.path.to_ascii_lowercase().ends_with(".md")
                || guard
                    .path
                    .split('/')
                    .any(|s| s.eq_ignore_ascii_case(".dian"))
                || !paths.insert(&guard.path)
            {
                return Err(invalid("invalid exclusive module evidence"));
            }
        }
        Ok(scope.after)
    }
    pub(crate) fn parse(header: &str, body: &str) -> Result<Self, ProtocolError> {
        let tx = Self {
            header: serde_json::from_str(header).map_err(invalid)?,
            intent: serde_json::from_str(body).map_err(invalid)?,
        };
        tx.validate()?;
        Ok(tx)
    }
    fn journal(&self) -> Result<String, ProtocolError> {
        let source = format!(
            "{}\n{}",
            serde_json::to_string(&self.header).map_err(invalid)?,
            serde_json::to_string(&self.intent).map_err(invalid)?
        );
        if source.len() > crate::MAX_TRANSACTION_BYTES {
            return Err(dian_core::Error::Limit(crate::MAX_TRANSACTION_BYTES).into());
        }
        Ok(source)
    }
}

impl<S: RecycleIo> Coordinator<S> {
    fn deletion_document(
        &mut self,
        guard: &Guard,
        allow_absent: bool,
    ) -> Result<Option<String>, Error<S::Error>> {
        let path = DocumentPath::new(&guard.path)?;
        match storage(self.io.read(&path), "read deletion guard")? {
            Some(source)
                if fingerprint(source.as_bytes()) == guard.sha256
                    && Document::parse(&source).map_err(ProtocolError::from)?.id()
                        == guard.module =>
            {
                Ok(Some(source))
            }
            None if allow_absent => Ok(None),
            _ => Err(Error::ReviewChanged),
        }
    }
    fn check_deletion_namespace(
        &mut self,
        tx: &CanvasDeletion,
        allow_absent: bool,
    ) -> Result<(), Error<S::Error>> {
        let previous = crate::WorkspaceSnapshot::empty(self.workspace_id());
        let (documents, _, issues) = self.inspect_documents(&previous)?;
        if !issues.is_empty() {
            return Err(Error::ScanRejected { issues });
        }
        for guard in &tx.intent.documents {
            match documents.get(&guard.module) {
                Some(doc)
                    if doc.path().as_str() == guard.path && doc.fingerprint() == guard.sha256 => {}
                None if allow_absent => (),
                _ => return Err(Error::ReviewChanged),
            }
        }
        Ok(())
    }
    pub fn commit_canvas_deletion(&mut self, tx: &CanvasDeletion) -> Result<(), Error<S::Error>> {
        self.check_graph_workspace(tx.workspace_id())?;
        let after = tx.validate()?;
        let journal = tx.journal()?;
        let pending = storage(self.io.pending(), "read pending canvas deletion")?;
        if let Some(other) = &pending
            && other != &journal
        {
            return Err(Error::Pending(
                TransactionRecord::parse_journal(other)?.operation(),
            ));
        }
        if let Some(receipt) = storage(
            self.io.completed(tx.operation()),
            "read canvas deletion receipt",
        )? {
            if receipt != journal {
                return Err(Error::OperationReuse(tx.operation()));
            }
            if pending.is_some() {
                storage(
                    self.io.clear_pending(&journal),
                    "clear completed canvas deletion",
                )?;
            }
            return Ok(());
        }
        if storage(
            self.io.superseded(tx.operation()),
            "check canvas deletion identity",
        )?
        .is_some()
        {
            return Err(Error::OperationReuse(tx.operation()));
        }
        let graph = storage(self.io.read_graph(), "read canvas deletion graph")?;
        let graph_applied = graph.as_deref() == Some(&after) && pending.is_some();
        if !graph_applied && graph.as_deref() != Some(&tx.intent.graph) {
            return Err(Error::ReviewChanged);
        }
        self.check_deletion_namespace(tx, graph_applied)?;
        // Check the whole reviewed set before staging or resuming changes.
        for guard in &tx.intent.documents {
            self.deletion_document(guard, graph_applied)?;
        }
        if pending.is_none() {
            storage(self.io.stage(&journal), "stage canvas deletion")?;
        }
        if storage(self.io.pending(), "verify canvas deletion journal")?.as_deref()
            != Some(&journal)
        {
            return Err(Error::JournalVerification(tx.operation()));
        }
        if !graph_applied
            && storage(
                self.io.replace_graph(Some(&tx.intent.graph), &after),
                "remove canvas subtree",
            )? != Replacement::Written
        {
            return Err(Error::ReviewChanged);
        }
        storage(self.io.sync_graph(), "sync canvas deletion graph")?;
        for guard in &tx.intent.documents {
            if storage(self.io.read_graph(), "verify surviving references")?.as_deref()
                != Some(&after)
            {
                return Err(Error::ReviewChanged);
            }
            let resource = RecycleResource::Document(DocumentPath::new(&guard.path)?);
            if let Some(source) = self.deletion_document(guard, true)?
                && storage(
                    self.io.change_recycle(&resource, Some(&source), None),
                    "unlink exclusive module",
                )? != Replacement::Written
            {
                return Err(Error::ReviewChanged);
            }
            storage(
                self.io.sync_recycle(&resource),
                "sync exclusive module absence",
            )?;
        }
        if storage(self.io.read_graph(), "verify deleted canvas")?.as_deref() != Some(&after) {
            return Err(Error::ReviewChanged);
        }
        self.check_deletion_namespace(tx, true)?;
        for guard in &tx.intent.documents {
            if self.deletion_document(guard, true)?.is_some() {
                return Err(Error::ReviewChanged);
            }
        }
        storage(
            self.io.record_completed(tx.operation(), &journal),
            "receipt canvas deletion",
        )?;
        storage(self.io.clear_pending(&journal), "finish canvas deletion")
    }
}

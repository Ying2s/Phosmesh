use crate::{Coordinator, DocumentPath, Error, ProtocolError, Transaction, WorkspaceIo};
use dian_core::{
    DocumentMerge, EditPreparation, EditorSession, ModuleId, OperationId, WorkspaceId,
};

/// An existing document's original edit baseline, bound to its workspace and exact path.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct EditSession {
    workspace: WorkspaceId,
    target: DocumentPath,
    editor: EditorSession,
}

impl EditSession {
    pub(crate) fn restore(
        workspace: WorkspaceId,
        target: DocumentPath,
        baseline: String,
    ) -> Result<Self, ProtocolError> {
        Ok(Self {
            workspace,
            target,
            editor: EditorSession::new(baseline)?,
        })
    }
    pub fn workspace_id(&self) -> WorkspaceId {
        self.workspace
    }
    pub fn target(&self) -> &DocumentPath {
        &self.target
    }
    pub fn baseline(&self) -> &str {
        self.editor.baseline()
    }
    pub fn module(&self) -> ModuleId {
        self.editor.module()
    }
}

#[derive(Debug)]
pub enum Submission {
    Ready(Transaction),
    Conflict(DocumentMerge),
    Deleted { module: ModuleId },
}

/// An unstaged conflict shown to the editor. Exact inputs and their original session stay
/// immutable while a user chooses content. Preparation does not read or write storage.
#[derive(Debug)]
pub struct EditConflictReview {
    session: EditSession,
    operation: OperationId,
    local: String,
    observed: Option<String>,
    preview: DocumentMerge,
}

impl EditConflictReview {
    pub fn session(&self) -> &EditSession {
        &self.session
    }
    pub fn operation(&self) -> OperationId {
        self.operation
    }
    pub fn local(&self) -> &str {
        &self.local
    }
    pub fn observed(&self) -> Option<&str> {
        self.observed.as_deref()
    }
    pub fn preview(&self) -> &DocumentMerge {
        &self.preview
    }

    pub fn prepare(
        &self,
        operation: OperationId,
        resolved: String,
    ) -> Result<Transaction, ProtocolError> {
        if operation == self.operation {
            return Err(dian_core::Error::OperationReuse(operation).into());
        }
        let plan = self.session.editor.resolve_conflict(
            operation,
            &self.local,
            self.observed.as_deref(),
            resolved,
        )?;
        Ok(Transaction::new(
            self.session.workspace,
            self.session.target.clone(),
            plan,
        ))
    }
}

impl<S: WorkspaceIo> Coordinator<S> {
    pub fn begin_module_edit(
        &mut self,
        snapshot: &crate::WorkspaceSnapshot,
        module: ModuleId,
    ) -> Result<EditSession, Error<S::Error>> {
        if snapshot.workspace_id() != self.workspace_id() {
            return Err(Error::WorkspaceMismatch {
                expected: self.workspace_id(),
                actual: snapshot.workspace_id(),
            });
        }
        let path = snapshot
            .get(module)
            .ok_or(ProtocolError::MissingModule(module))?
            .path()
            .clone();
        let session = self.begin_edit(path)?;
        if session.module() != module {
            return Err(Error::ModuleIdentityChanged {
                expected: module,
                actual: session.module(),
            });
        }
        Ok(session)
    }
    /// Read a new immutable review for display. If called after a previous preview, the
    /// caller must show this review's versions before accepting the explicit choice.
    pub fn review_edit_conflict(
        &mut self,
        session: &EditSession,
        operation: OperationId,
        local: &str,
    ) -> Result<EditConflictReview, Error<S::Error>> {
        match self.prepare_edit(session, operation, local)? {
            Submission::Conflict(preview) => {
                let observed = match &preview {
                    DocumentMerge::Conflict { external, .. } => external.clone(),
                    DocumentMerge::Clean { .. } => return Err(Error::NoConflict),
                };
                Ok(EditConflictReview {
                    session: session.clone(),
                    operation,
                    local: local.into(),
                    observed,
                    preview,
                })
            }
            Submission::Ready(_) | Submission::Deleted { .. } => Err(Error::NoConflict),
        }
    }

    pub fn begin_edit(&mut self, target: DocumentPath) -> Result<EditSession, Error<S::Error>> {
        let source = self
            .read(&target)?
            .ok_or_else(|| Error::MissingDocument(target.clone()))?;
        Ok(EditSession {
            workspace: self.workspace_id(),
            target,
            editor: EditorSession::new(source).map_err(ProtocolError::from)?,
        })
    }

    /// Observe and prepare only. Commit the returned immutable transaction separately;
    /// later changes are checked by the normal journal/replacement/recovery protocol.
    pub fn prepare_edit(
        &mut self,
        session: &EditSession,
        operation: OperationId,
        local: &str,
    ) -> Result<Submission, Error<S::Error>> {
        if session.workspace != self.workspace_id() {
            return Err(Error::WorkspaceMismatch {
                expected: self.workspace_id(),
                actual: session.workspace,
            });
        }
        let external = self.read(&session.target)?;
        match session
            .editor
            .prepare(operation, local, external.as_deref())
            .map_err(ProtocolError::from)?
        {
            EditPreparation::Write(plan) => Ok(Submission::Ready(Transaction::new(
                session.workspace,
                session.target.clone(),
                plan,
            ))),
            EditPreparation::Conflict(conflict) => Ok(Submission::Conflict(conflict)),
            EditPreparation::Deleted { module } => Ok(Submission::Deleted { module }),
        }
    }
}

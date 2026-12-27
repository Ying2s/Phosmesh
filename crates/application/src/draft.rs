//! Checked recovery evidence for uncommitted input, separate from workspace write journals.
use crate::{
    Coordinator, DocumentPath, EditSession, Error, ProtocolError, WorkspaceIo, WorkspaceSnapshot,
};
use dian_core::{Document, MAX_DOCUMENT_BYTES, ModuleId, OperationId, WorkspaceId, fingerprint};
use serde::{Deserialize, Serialize};

pub const MAX_DRAFT_BYTES: usize = 16 * 1024 * 1024;

/// Raw input may be temporarily invalid Markdown/color; persistence never repairs or erases it.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct DraftFields {
    pub title: String,
    pub color: String,
    pub body: String,
}
impl DraftFields {
    fn validate(&self) -> Result<(), ProtocolError> {
        if self
            .title
            .len()
            .saturating_add(self.color.len())
            .saturating_add(self.body.len())
            > MAX_DOCUMENT_BYTES
        {
            return Err(dian_core::Error::Limit(MAX_DOCUMENT_BYTES).into());
        }
        Ok(())
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Payload {
    checkpoint: OperationId,
    workspace: WorkspaceId,
    target: String,
    module: ModuleId,
    baseline: String,
    fields: DraftFields,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Wire {
    schema: u32,
    payload: Payload,
    sha256: String,
}

#[derive(Clone, Debug)]
pub struct EditDraft {
    payload: Payload,
    target: DocumentPath,
}
impl EditDraft {
    pub fn new(
        checkpoint: OperationId,
        session: &EditSession,
        fields: DraftFields,
    ) -> Result<Self, ProtocolError> {
        fields.validate()?;
        let draft = Self {
            payload: Payload {
                checkpoint,
                workspace: session.workspace_id(),
                target: session.target().as_str().into(),
                module: session.module(),
                baseline: session.baseline().into(),
                fields,
            },
            target: session.target().clone(),
        };
        draft.render()?;
        Ok(draft)
    }
    pub fn parse(source: &str) -> Result<Self, ProtocolError> {
        if source.len() > MAX_DRAFT_BYTES {
            return Err(dian_core::Error::Limit(MAX_DRAFT_BYTES).into());
        }
        let wire: Wire =
            serde_json::from_str(source).map_err(|e| ProtocolError::Draft(e.to_string()))?;
        if wire.schema != 1 {
            return Err(ProtocolError::DraftSchema(wire.schema));
        }
        let target = DocumentPath::new(&wire.payload.target)?;
        let baseline = Document::parse(&wire.payload.baseline)?;
        if baseline.id() != wire.payload.module {
            return Err(ProtocolError::Draft(
                "baseline module identity differs".into(),
            ));
        }
        wire.payload.fields.validate()?;
        if fingerprint(
            &serde_json::to_vec(&wire.payload).map_err(|e| ProtocolError::Draft(e.to_string()))?,
        ) != wire.sha256
        {
            return Err(ProtocolError::Draft("checksum mismatch".into()));
        }
        Ok(Self {
            payload: wire.payload,
            target,
        })
    }
    pub fn render(&self) -> Result<String, ProtocolError> {
        let encoded =
            serde_json::to_vec(&self.payload).map_err(|e| ProtocolError::Draft(e.to_string()))?;
        let wire = Wire {
            schema: 1,
            payload: self.payload.clone(),
            sha256: fingerprint(&encoded),
        };
        let source =
            serde_json::to_string(&wire).map_err(|e| ProtocolError::Draft(e.to_string()))?;
        if source.len() > MAX_DRAFT_BYTES {
            return Err(dian_core::Error::Limit(MAX_DRAFT_BYTES).into());
        }
        Ok(source)
    }
    pub fn workspace_id(&self) -> WorkspaceId {
        self.payload.workspace
    }
    pub fn module(&self) -> ModuleId {
        self.payload.module
    }
    pub fn checkpoint(&self) -> OperationId {
        self.payload.checkpoint
    }
    pub fn target(&self) -> &DocumentPath {
        &self.target
    }
    pub fn baseline(&self) -> &str {
        &self.payload.baseline
    }
    pub fn fields(&self) -> &DraftFields {
        &self.payload.fields
    }
}

impl<S: WorkspaceIo> Coordinator<S> {
    /// Reopen the original session. Current bytes are observed, never promoted to its baseline.
    pub fn restore_draft(
        &mut self,
        snapshot: &WorkspaceSnapshot,
        draft: &EditDraft,
    ) -> Result<EditSession, Error<S::Error>> {
        for identity in [draft.workspace_id(), snapshot.workspace_id()] {
            if identity != self.workspace_id() {
                return Err(Error::WorkspaceMismatch {
                    expected: self.workspace_id(),
                    actual: identity,
                });
            }
        }
        if snapshot
            .get(draft.module())
            .is_some_and(|d| d.path() != draft.target())
        {
            return Err(ProtocolError::Draft(
                "original module moved to another path; draft retained".into(),
            )
            .into());
        }
        if let Some(observed) = self.read(draft.target())? {
            let module = Document::parse(&observed)
                .map_err(ProtocolError::from)?
                .id();
            if module != draft.module() {
                return Err(Error::ModuleIdentityChanged {
                    expected: draft.module(),
                    actual: module,
                });
            }
        }
        Ok(EditSession::restore(
            draft.workspace_id(),
            draft.target().clone(),
            draft.baseline().into(),
        )?)
    }
}

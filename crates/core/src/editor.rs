use crate::{Document, DocumentMerge, ModuleId, OperationId, Result, WritePlan, merge_document};

/// Existing-document editing authority. The common baseline never advances during preparation.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct EditorSession {
    baseline: String,
    module: ModuleId,
}

/// Exact inputs retained in merged-write journals, independently of the replacement guard.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct EditEvidence {
    pub(crate) base: String,
    pub(crate) local: String,
    pub(crate) external: Option<String>,
    explicit: bool,
}

impl EditEvidence {
    pub fn is_explicit(&self) -> bool {
        self.explicit
    }

    pub fn base(&self) -> &str {
        &self.base
    }
    pub fn local(&self) -> &str {
        &self.local
    }
    pub fn external(&self) -> Option<&str> {
        self.external.as_deref()
    }
}

#[derive(Debug)]
pub enum EditPreparation {
    Write(WritePlan),
    Conflict(DocumentMerge),
    /// External deletion won the merge. No write or deletion execution is authorized.
    Deleted {
        module: ModuleId,
    },
}

impl EditorSession {
    pub fn new(baseline: String) -> Result<Self> {
        let module = Document::parse(&baseline)?.id();
        Ok(Self { baseline, module })
    }

    pub fn baseline(&self) -> &str {
        &self.baseline
    }
    pub fn module(&self) -> ModuleId {
        self.module
    }

    /// Explicit valid content chosen for a conflicting three-way preview. Preserve all
    /// original inputs; never advance the common baseline to the replacement guard.
    pub fn resolve_conflict(
        &self,
        operation: OperationId,
        local: &str,
        external: Option<&str>,
        resolved: String,
    ) -> Result<WritePlan> {
        if !matches!(
            merge_document(&self.baseline, Some(local), external)?,
            DocumentMerge::Conflict { .. }
        ) {
            return Err(crate::Error::NotConflict(operation));
        }
        let mut plan = WritePlan::new(operation, external.map(str::to_owned), resolved)?;
        if plan.module() != self.module {
            return Err(crate::Error::Identity {
                kind: "edit choice module changed",
            });
        }
        plan.edit_evidence = Some(EditEvidence {
            base: self.baseline.clone(),
            local: local.into(),
            external: external.map(str::to_owned),
            explicit: true,
        });
        Ok(plan)
    }

    /// `external: None` means a confirmed missing file, never a failed platform read.
    pub fn prepare(
        &self,
        operation: OperationId,
        local: &str,
        external: Option<&str>,
    ) -> Result<EditPreparation> {
        match merge_document(&self.baseline, Some(local), external)? {
            DocumentMerge::Clean {
                source: Some(proposed),
                ..
            } => {
                let evidence = EditEvidence {
                    base: self.baseline.clone(),
                    local: local.into(),
                    external: external.map(str::to_owned),
                    explicit: false,
                };
                let mut plan = WritePlan::new(operation, evidence.external.clone(), proposed)?;
                plan.edit_evidence = Some(evidence);
                Ok(EditPreparation::Write(plan))
            }
            DocumentMerge::Clean {
                module,
                source: None,
                ..
            } => Ok(EditPreparation::Deleted { module }),
            conflict @ DocumentMerge::Conflict { .. } => Ok(EditPreparation::Conflict(conflict)),
        }
    }
}

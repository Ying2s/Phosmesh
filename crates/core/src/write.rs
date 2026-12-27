use crate::{
    BlockId, Document, EditEvidence, EditPreparation, EditorSession, Error, MAX_DOCUMENT_BYTES,
    ModuleId, OperationId, Result, fingerprint,
};
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;

pub const JOURNAL_SCHEMA: u32 = 1;
pub const MERGED_JOURNAL_SCHEMA: u32 = 2;
pub const REPAIR_JOURNAL_SCHEMA: u32 = 3;
pub const EDIT_CHOICE_JOURNAL_SCHEMA: u32 = 4;
// JSON may escape each source byte as six bytes. Four full documents plus envelope.
pub const MAX_JOURNAL_BYTES: usize = 24 * MAX_DOCUMENT_BYTES + 1024;

/// Immutable replacement guard and proposed bytes, suitable for a durable recovery journal.
/// Session-generated merges additionally preserve their original common baseline and inputs.
/// This is a single-document protocol; it performs no filesystem or Android operations.
///
/// ```
/// use dian_core::{Document, OperationId, WriteDecision, WritePlan};
/// # fn main() -> dian_core::Result<()> {
/// let document = Document::new("学习".into(), "#123456".parse()?);
/// let source = document.render()?;
/// let plan = WritePlan::new(OperationId::new(), None, source.clone())?;
/// assert_eq!(plan.reconcile(None), WriteDecision::Apply);
/// assert_eq!(plan.reconcile(Some(&source)), WriteDecision::AlreadyApplied);
/// assert_eq!(plan.verify(Some(&source))?.module(), document.id());
/// # Ok(())
/// # }
/// ```
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct WritePlan {
    operation: OperationId,
    module: ModuleId,
    baseline: Option<String>,
    proposed: String,
    pub(crate) edit_evidence: Option<EditEvidence>,
    missing_tag_targets: BTreeSet<BlockId>,
    repair: bool,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct MergedJournal {
    schema: u32,
    operation: OperationId,
    base: String,
    local: String,
    #[serde(deserialize_with = "required_baseline")]
    external: Option<String>,
    proposed: String,
}

#[derive(Deserialize)]
struct Version {
    schema: u32,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Journal {
    schema: u32,
    operation: OperationId,
    #[serde(deserialize_with = "required_baseline")]
    baseline: Option<String>,
    proposed: String,
}

// Missing is a corrupt journal; explicit null alone represents an intended create.
fn required_baseline<'de, D: serde::Deserializer<'de>>(
    deserializer: D,
) -> std::result::Result<Option<String>, D::Error> {
    Option::<String>::deserialize(deserializer)
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum WriteDecision {
    Apply,
    AlreadyApplied,
    Conflict {
        baseline: Option<String>,
        proposed: String,
        observed: Option<String>,
    },
}

/// Readback evidence only. The executor must separately guarantee durable journal/write
/// ordering and flush outcomes before acknowledging completion or releasing observer reads.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct VerifiedWrite {
    operation: OperationId,
    module: ModuleId,
    fingerprint: String,
}

impl VerifiedWrite {
    pub fn operation(&self) -> OperationId {
        self.operation
    }

    pub fn module(&self) -> ModuleId {
        self.module
    }

    pub fn fingerprint(&self) -> &str {
        &self.fingerprint
    }
}

impl WritePlan {
    /// Explicitly chosen content, guarded by the exact reviewed conflict bytes. The executor
    /// must retain and bind this predecessor journal before replacing the pending operation.
    pub fn resolve(
        &self,
        operation: OperationId,
        observed: Option<String>,
        resolved: String,
    ) -> Result<Self> {
        if operation == self.operation {
            return Err(Error::OperationReuse(operation));
        }
        if !matches!(
            self.reconcile(observed.as_deref()),
            WriteDecision::Conflict { .. }
        ) {
            return Err(Error::NotConflict(self.operation));
        }
        let plan = Self::new(operation, observed, resolved)?;
        if plan.module != self.module {
            return Err(Error::Identity {
                kind: "resolution module changed",
            });
        }
        Ok(plan)
    }

    /// Explicit repair of invalid body markers. A supported, checked header is required;
    /// the durable repair journal preserves the exact damaged source before replacement.
    pub fn repair(
        &self,
        operation: OperationId,
        observed: String,
        resolved: String,
    ) -> Result<Self> {
        if operation == self.operation {
            return Err(Error::OperationReuse(operation));
        }
        if !matches!(
            self.reconcile(Some(&observed)),
            WriteDecision::Conflict { .. }
        ) {
            return Err(Error::NotConflict(self.operation));
        }
        let plan = Self::from_repair(operation, observed, resolved)?;
        if plan.module != self.module {
            return Err(Error::Identity {
                kind: "repair module changed",
            });
        }
        Ok(plan)
    }

    fn from_repair(operation: OperationId, damaged: String, resolved: String) -> Result<Self> {
        let header = Document::parse_structure(&damaged)?;
        match Document::parse(&damaged) {
            Ok(_) => return Err(Error::NotDamaged),
            Err(Error::Document(_) | Error::Duplicate(_) | Error::Identity { .. }) => {}
            Err(error) => return Err(error),
        }
        let mut plan = Self::new(operation, None, resolved)?;
        if header.id() != plan.module {
            return Err(Error::Identity {
                kind: "repair module changed",
            });
        }
        plan.baseline = Some(damaged);
        plan.repair = true;
        Ok(plan)
    }

    pub fn is_repair(&self) -> bool {
        self.repair
    }

    /// Ordinary writes use the original editor baseline; absence represents a create.
    /// Use `EditorSession::prepare` for an evidence-backed merge against a newer observation.
    pub fn new(operation: OperationId, baseline: Option<String>, proposed: String) -> Result<Self> {
        let document = Document::parse(&proposed)?;
        if let Some(before) = &baseline
            && Document::parse(before)?.id() != document.id()
        {
            return Err(Error::Identity {
                kind: "write module changed",
            });
        }
        Ok(Self {
            operation,
            module: document.id(),
            baseline,
            proposed,
            edit_evidence: None,
            missing_tag_targets: document.missing_tag_targets()?,
            repair: false,
        })
    }

    pub fn operation(&self) -> OperationId {
        self.operation
    }

    pub fn module(&self) -> ModuleId {
        self.module
    }

    pub fn baseline(&self) -> Option<&str> {
        self.baseline.as_deref()
    }

    pub fn edit_evidence(&self) -> Option<&EditEvidence> {
        self.edit_evidence.as_ref()
    }

    pub fn missing_tag_targets(&self) -> &BTreeSet<BlockId> {
        &self.missing_tag_targets
    }

    pub fn proposed(&self) -> &str {
        &self.proposed
    }

    pub fn render_journal(&self) -> Result<String> {
        if let Some(evidence) = &self.edit_evidence {
            return serde_json::to_string(&MergedJournal {
                schema: if evidence.is_explicit() {
                    EDIT_CHOICE_JOURNAL_SCHEMA
                } else {
                    MERGED_JOURNAL_SCHEMA
                },
                operation: self.operation,
                base: evidence.base.clone(),
                local: evidence.local.clone(),
                external: evidence.external.clone(),
                proposed: self.proposed.clone(),
            })
            .map_err(|error| Error::Journal(error.to_string()));
        }
        serde_json::to_string(&Journal {
            schema: if self.repair {
                REPAIR_JOURNAL_SCHEMA
            } else {
                JOURNAL_SCHEMA
            },
            operation: self.operation,
            baseline: self.baseline.clone(),
            proposed: self.proposed.clone(),
        })
        .map_err(|error| Error::Journal(error.to_string()))
    }

    pub fn parse_journal(source: &str) -> Result<Self> {
        if source.len() > MAX_JOURNAL_BYTES {
            return Err(Error::Limit(MAX_JOURNAL_BYTES));
        }
        let version: Version =
            serde_json::from_str(source).map_err(|error| Error::Journal(error.to_string()))?;
        if version.schema == MERGED_JOURNAL_SCHEMA || version.schema == EDIT_CHOICE_JOURNAL_SCHEMA {
            let journal: MergedJournal =
                serde_json::from_str(source).map_err(|error| Error::Journal(error.to_string()))?;
            let session = EditorSession::new(journal.base)?;
            if version.schema == EDIT_CHOICE_JOURNAL_SCHEMA {
                return session.resolve_conflict(
                    journal.operation,
                    &journal.local,
                    journal.external.as_deref(),
                    journal.proposed,
                );
            }
            let prepared = session.prepare(
                journal.operation,
                &journal.local,
                journal.external.as_deref(),
            )?;
            return match prepared {
                EditPreparation::Write(plan) if plan.proposed == journal.proposed => Ok(plan),
                _ => Err(Error::Journal(
                    "merge evidence does not prove the proposed bytes".into(),
                )),
            };
        }
        if version.schema == REPAIR_JOURNAL_SCHEMA {
            let journal: Journal =
                serde_json::from_str(source).map_err(|error| Error::Journal(error.to_string()))?;
            return Self::from_repair(
                journal.operation,
                journal
                    .baseline
                    .ok_or_else(|| Error::Journal("repair source is missing".into()))?,
                journal.proposed,
            );
        }
        if version.schema != JOURNAL_SCHEMA {
            return Err(Error::Schema(version.schema));
        }
        let journal: Journal =
            serde_json::from_str(source).map_err(|error| Error::Journal(error.to_string()))?;
        Self::new(journal.operation, journal.baseline, journal.proposed)
    }

    /// Compare exact bytes, including YAML formatting, BOM and line endings. Never treat
    /// a parse failure or missing file as an empty successful read. Keep the journal on conflict.
    pub fn reconcile(&self, observed: Option<&str>) -> WriteDecision {
        if observed == Some(self.proposed.as_str()) {
            WriteDecision::AlreadyApplied
        } else if observed == self.baseline() {
            WriteDecision::Apply
        } else {
            WriteDecision::Conflict {
                baseline: self.baseline.clone(),
                proposed: self.proposed.clone(),
                observed: observed.map(str::to_owned),
            }
        }
    }

    /// Call after the executor has completed its durable write and readback. A matching
    /// fingerprint alone is insufficient: the bytes must match the proposed document exactly.
    pub fn verify(&self, observed: Option<&str>) -> Result<VerifiedWrite> {
        if observed != Some(self.proposed.as_str()) {
            return Err(Error::WriteVerification(self.operation));
        }
        Ok(VerifiedWrite {
            operation: self.operation,
            module: self.module,
            fingerprint: fingerprint(self.proposed.as_bytes()),
        })
    }
}

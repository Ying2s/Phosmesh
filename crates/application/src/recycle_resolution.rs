//! Explicit recycle choices retain the original intent and exact reviewed observations.
//! The successor never trusts a caller-provided resource/effects list.
use crate::{
    Coordinator, Error, MAX_RESOLUTION_DEPTH, ProtocolError, RecycleConflict, RecycleEffect,
    RecycleIo, RecycleResource, RecycleTransaction, Supersession, TransactionRecord, storage,
};
use dian_core::{OperationId, fingerprint};
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;

type Result<T> = std::result::Result<T, ProtocolError>;

/// Whole-operation decisions: arbitrary mixtures could acknowledge a half-deleted graph.
/// Both choices retain the canonical archive and all reviewed bytes in durable history.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RecycleChoice {
    CompleteOriginal,
    RestoreBefore,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub(super) struct Resolution {
    origin: OperationId,
    link: Supersession,
    choice: RecycleChoice,
    observed: Vec<Option<String>>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct RecycleConflictReview {
    transaction: RecycleTransaction,
    journal: String,
    resources: Vec<RecycleConflict>,
}
impl RecycleConflictReview {
    pub fn transaction(&self) -> &RecycleTransaction {
        &self.transaction
    }
    /// Every resource, including unchanged guards, is part of the reviewed snapshot.
    pub fn resources(&self) -> &[RecycleConflict] {
        &self.resources
    }
    pub fn prepare(
        &self,
        operation: OperationId,
        choice: RecycleChoice,
    ) -> Result<RecycleTransaction> {
        let mut tx = self.transaction.clone();
        tx.operation = operation;
        tx.resolution = Some(Box::new(Resolution {
            origin: self.transaction.origin(),
            link: Supersession {
                operation: self.transaction.operation(),
                fingerprint: fingerprint(self.journal.as_bytes()),
            },
            choice,
            observed: self.resources.iter().map(|r| r.observed.clone()).collect(),
        }));
        tx.effects()?;
        tx.verify_predecessor(&self.journal)?;
        tx.render_journal()?;
        Ok(tx)
    }
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
enum Target {
    Recycle,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Header {
    schema: u32,
    workspace: dian_core::WorkspaceId,
    operation: OperationId,
    target: Target,
    supersedes: Supersession,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Body {
    origin: OperationId,
    intent: crate::recycle_transaction::Intent,
    choice: RecycleChoice,
    observed: Vec<Option<String>>,
}
fn invalid(message: impl std::fmt::Display) -> ProtocolError {
    ProtocolError::Recycle(message.to_string())
}
fn document_identity(effect: &RecycleEffect) -> Result<dian_core::ModuleId> {
    let identity = effect
        .expected()
        .or(effect.proposed())
        .ok_or_else(|| invalid("missing document identity"))?;
    Ok(dian_core::Document::parse(identity)?.id())
}

impl RecycleTransaction {
    fn origin(&self) -> OperationId {
        self.resolution
            .as_ref()
            .map_or(self.operation, |r| r.origin)
    }
    pub fn resolution_choice(&self) -> Option<RecycleChoice> {
        self.resolution.as_ref().map(|r| r.choice)
    }
    pub fn supersedes(&self) -> Option<OperationId> {
        self.resolution.as_ref().map(|r| r.link.operation)
    }
    pub(super) fn original_effects(&self) -> Result<Vec<RecycleEffect>> {
        Self {
            workspace: self.workspace,
            operation: self.origin(),
            intent: self.intent.clone(),
            resolution: None,
        }
        .effects()
    }
    pub(super) fn resolved_effects(&self) -> Result<Vec<RecycleEffect>> {
        let resolution = self
            .resolution
            .as_ref()
            .ok_or_else(|| invalid("missing recycle choice"))?;
        if self.operation == resolution.origin
            || self.operation == resolution.link.operation
            || resolution.link.fingerprint.len() != 64
            || !resolution
                .link
                .fingerprint
                .bytes()
                .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
        {
            return Err(invalid("invalid recycle predecessor or operation"));
        }
        let original = self.original_effects()?;
        if original.len() != resolution.observed.len() {
            return Err(invalid("review must contain every recycle resource"));
        }
        let batch_target = matches!(
            self.archive()?.plan().target(),
            dian_core::RecycleTarget::Points(_)
        );
        // Only v13 choices that restore or keep affected graph occurrences require real guards.
        let requires_document_guards = batch_target
            && (self.is_restoration() == (resolution.choice == RecycleChoice::CompleteOriginal));
        let mut effects = Vec::with_capacity(original.len());
        for (effect, observed) in original.into_iter().zip(&resolution.observed) {
            if observed
                .as_ref()
                .is_some_and(|s| s.len() > effect.resource.byte_limit())
            {
                return Err(dian_core::Error::Limit(effect.resource.byte_limit()).into());
            }
            if let Some(source) = observed {
                self.validate_observation(&effect, source)?;
            } else if requires_document_guards
                && matches!(effect.resource, RecycleResource::Document(_))
                && effect.expected == effect.proposed
            {
                return Err(ProtocolError::MissingModule(document_identity(&effect)?));
            }
            // New resolution identities cannot reuse operations already in the catalog.
            if matches!(effect.resource, RecycleResource::Catalog) {
                for source in [effect.expected(), effect.proposed()].into_iter().flatten() {
                    crate::TrashCatalog::parse(source)?.require_new(self.operation)?;
                }
            }
            // v13 batch resolution only mutates the graph/catalog/archive; Markdown guards remain read-only.
            let proposed = if batch_target
                && matches!(effect.resource, RecycleResource::Document(_))
                && effect.expected == effect.proposed
            {
                observed.clone()
            } else if matches!(effect.resource, RecycleResource::Archive(_))
                || resolution.choice == RecycleChoice::CompleteOriginal
            {
                effect.proposed
            } else {
                effect.expected
            };
            effects.push(RecycleEffect {
                resource: effect.resource,
                expected: observed.clone(),
                proposed,
            });
        }
        Ok(effects)
    }
    fn validate_observation(&self, effect: &RecycleEffect, source: &str) -> Result<()> {
        match effect.resource() {
            RecycleResource::Document(_) => {
                if dian_core::Document::parse(source)?.id() != document_identity(effect)? {
                    return Err(invalid(
                        "reviewed document identity is occupied by another module",
                    ));
                }
            }
            RecycleResource::Graph => {
                dian_core::GraphState::parse(source)?;
            }
            RecycleResource::Catalog => {
                let catalog = crate::TrashCatalog::parse(source)?;
                if catalog.workspace_id() != self.workspace {
                    return Err(invalid("reviewed catalog belongs to another workspace"));
                }
                catalog.require_new(self.operation)?;
            }
            RecycleResource::Archive(operation) => {
                let archive = crate::RecycleArchive::parse(source).map_err(invalid)?;
                archive.require_workspace(self.workspace).map_err(invalid)?;
                if archive.operation() != *operation {
                    return Err(invalid(
                        "reviewed archive identity does not match its route",
                    ));
                }
            }
        }
        Ok(())
    }
    pub fn verify_predecessor(&self, journal: &str) -> Result<()> {
        let resolution = self
            .resolution
            .as_ref()
            .ok_or_else(|| invalid("missing recycle predecessor"))?;
        let previous = Self::parse_journal(journal)?;
        if previous.workspace != self.workspace
            || previous.operation != resolution.link.operation
            || fingerprint(journal.as_bytes()) != resolution.link.fingerprint
            || previous.origin() != resolution.origin
            || previous.intent != self.intent
        {
            return Err(invalid(
                "recycle predecessor does not match original intent",
            ));
        }
        if conflicting_effects(&previous.effects()?, &resolution.observed)?.is_empty() {
            return Err(invalid("reviewed recycle state is not in conflict"));
        }
        self.effects()?;
        Ok(())
    }
    pub(super) fn render_resolution(&self) -> Result<String> {
        self.effects()?;
        let r = self
            .resolution
            .as_ref()
            .ok_or_else(|| invalid("missing recycle choice"))?;
        let header = serde_json::to_string(&Header {
            schema: self.envelope_schema(true)?,
            workspace: self.workspace,
            operation: self.operation,
            target: Target::Recycle,
            supersedes: r.link.clone(),
        })
        .map_err(invalid)?;
        let body = serde_json::to_string(&Body {
            origin: r.origin,
            intent: self.intent.clone(),
            choice: r.choice,
            observed: r.observed.clone(),
        })
        .map_err(invalid)?;
        let source = format!("{header}\n{body}");
        if source.len() > crate::MAX_TRANSACTION_BYTES {
            return Err(dian_core::Error::Limit(crate::MAX_TRANSACTION_BYTES).into());
        }
        Ok(source)
    }
    pub(super) fn parse_resolution(header: &str, body: &str) -> Result<Self> {
        let header: Header = serde_json::from_str(header).map_err(invalid)?;
        if !matches!(header.schema, 7 | 9 | 11 | 13 | 15) {
            return Err(ProtocolError::Schema(header.schema));
        }
        let body: Body = serde_json::from_str(body).map_err(invalid)?;
        let tx = Self {
            workspace: header.workspace,
            operation: header.operation,
            intent: body.intent,
            resolution: Some(Box::new(Resolution {
                origin: body.origin,
                link: header.supersedes,
                choice: body.choice,
                observed: body.observed,
            })),
        };
        if header.schema != tx.envelope_schema(true)? {
            return Err(invalid(
                "geometry evidence does not match resolution envelope version",
            ));
        }
        tx.effects()?;
        Ok(tx)
    }
}

/// A legal interrupted execution is an ordered prefix, ignoring unchanged guard resources.
pub(super) fn conflicting_effects(
    effects: &[RecycleEffect],
    observed: &[Option<String>],
) -> Result<Vec<RecycleConflict>> {
    if effects.len() != observed.len() {
        return Err(invalid("incomplete recycle observations"));
    }
    let mut before_seen = false;
    let mut conflicts = Vec::new();
    for (effect, observed) in effects.iter().zip(observed) {
        let before = observed.as_deref() == effect.expected();
        let after = observed.as_deref() == effect.proposed();
        if (!before && !after) || (!before && before_seen) {
            conflicts.push(RecycleConflict::new(effect, observed.clone()));
        }
        if before && !after {
            before_seen = true;
        }
    }
    Ok(conflicts)
}

impl<S: RecycleIo> Coordinator<S> {
    pub fn review_recycle_conflict(
        &mut self,
    ) -> std::result::Result<RecycleConflictReview, Error<S::Error>> {
        let journal =
            storage(self.io.pending(), "read recycle conflict")?.ok_or(Error::NoConflict)?;
        let record = TransactionRecord::parse_journal(&journal)?;
        self.check_graph_workspace(record.workspace_id())?;
        let TransactionRecord::Recycle(transaction) = record else {
            return Err(Error::Pending(record.operation()));
        };
        self.check_recycle_provenance(&transaction)?;
        if self.recycle_completed(&transaction)? {
            return Err(Error::NoConflict);
        }
        let effects = transaction.effects()?;
        let mut observed = Vec::with_capacity(effects.len());
        for effect in &effects {
            observed.push(storage(
                self.io.read_recycle(effect.resource()),
                "review recycle resource",
            )?);
        }
        if conflicting_effects(&effects, &observed)?.is_empty() {
            return Err(Error::NoConflict);
        }
        let states = observed.iter().map(|s| s.as_deref()).collect::<Vec<_>>();
        if !self.recycle_conflicts(&effects, &states)?.is_empty() {
            return Err(Error::ReviewChanged);
        }
        self.verify_recycle_journal(&transaction, &journal)?;
        let original = transaction.original_effects()?;
        let resources = original
            .iter()
            .zip(observed)
            .map(|(e, s)| RecycleConflict::new(e, s))
            .collect();
        Ok(RecycleConflictReview {
            transaction,
            journal,
            resources,
        })
    }
    pub(super) fn check_recycle_provenance(
        &mut self,
        tx: &RecycleTransaction,
    ) -> std::result::Result<usize, Error<S::Error>> {
        let mut current = tx.clone();
        let mut seen = BTreeSet::from([current.operation()]);
        let mut depth = 0;
        while let Some(operation) = current.supersedes() {
            if !seen.insert(operation) {
                return Err(invalid("recycle resolution history contains a cycle").into());
            }
            if depth >= MAX_RESOLUTION_DEPTH {
                return Err(ProtocolError::ResolutionLimit(MAX_RESOLUTION_DEPTH).into());
            }
            let source = storage(self.io.superseded(operation), "read recycle predecessor")?
                .ok_or_else(|| invalid("recycle predecessor is missing"))?;
            current.verify_predecessor(&source)?;
            current = RecycleTransaction::parse_journal(&source)?;
            depth += 1;
        }
        Ok(depth)
    }
}

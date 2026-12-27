use crate::{Coordinator, Error, ProtocolError, Supersession, Transaction, WorkspaceIo, storage};
use dian_core::{OperationId, WriteDecision, fingerprint};
use std::collections::BTreeSet;

pub const MAX_RESOLUTION_DEPTH: usize = 64;

/// Exact pending transaction and bytes shown for an explicit content choice. No setters or
/// public constructor: a caller cannot substitute a fresh observation during submission.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ConflictReview {
    transaction: Transaction,
    journal: String,
    observed: Option<String>,
}

impl ConflictReview {
    pub fn transaction(&self) -> &Transaction {
        &self.transaction
    }
    pub fn observed(&self) -> Option<&str> {
        self.observed.as_deref()
    }

    /// Explicit body repair; exact damaged bytes are retained in the successor journal.
    pub fn prepare_repair(
        &self,
        operation: OperationId,
        resolved: String,
    ) -> Result<Transaction, ProtocolError> {
        let observed = self.observed.clone().ok_or(dian_core::Error::NotDamaged)?;
        let plan = self
            .transaction
            .plan()
            .repair(operation, observed, resolved)?;
        Ok(self.successor(plan))
    }

    pub fn prepare(
        &self,
        operation: OperationId,
        resolved: String,
    ) -> Result<Transaction, ProtocolError> {
        let plan = self
            .transaction
            .plan()
            .resolve(operation, self.observed.clone(), resolved)?;
        Ok(self.successor(plan))
    }

    fn successor(&self, plan: dian_core::WritePlan) -> Transaction {
        let mut transaction = Transaction::new(
            self.transaction.workspace_id(),
            self.transaction.target().clone(),
            plan,
        );
        transaction.supersession = Some(Box::new(Supersession {
            operation: self.transaction.plan().operation(),
            fingerprint: fingerprint(self.journal.as_bytes()),
        }));
        transaction
    }
}

impl Transaction {
    pub fn supersedes(&self) -> Option<OperationId> {
        self.supersession.as_ref().map(|s| s.operation)
    }

    /// Check the exact durable predecessor, including workspace, path, identity and the
    /// domain conflict predicate. A matching operation ID alone is insufficient.
    pub fn verify_predecessor(&self, journal: &str) -> Result<(), ProtocolError> {
        let link = self
            .supersession
            .as_ref()
            .ok_or_else(|| ProtocolError::Journal("missing resolution predecessor".into()))?;
        let previous = Self::parse_journal(journal)?;
        if previous.workspace != self.workspace
            || previous.target != self.target
            || previous.plan.operation() != link.operation
            || fingerprint(journal.as_bytes()) != link.fingerprint
        {
            return Err(ProtocolError::Journal(
                "resolution predecessor does not match".into(),
            ));
        }
        let expected = if self.plan.is_repair() {
            previous.plan.repair(
                self.plan.operation(),
                self.plan
                    .baseline()
                    .ok_or(dian_core::Error::NotDamaged)?
                    .into(),
                self.plan.proposed().into(),
            )?
        } else {
            previous.plan.resolve(
                self.plan.operation(),
                self.plan.baseline().map(str::to_owned),
                self.plan.proposed().into(),
            )?
        };
        if expected != self.plan {
            return Err(ProtocolError::Journal(
                "resolution plan does not match its predecessor".into(),
            ));
        }
        Ok(())
    }
}

impl<S: WorkspaceIo> Coordinator<S> {
    pub fn review_conflict(&mut self) -> Result<ConflictReview, Error<S::Error>> {
        let journal =
            storage(self.io.pending(), "read pending journal")?.ok_or(Error::NoConflict)?;
        let transaction = Transaction::parse_journal(&journal)?;
        self.check_workspace(&transaction)?;
        self.check_provenance(&transaction)?;
        if self.was_completed(&transaction)? {
            return Err(Error::NoConflict);
        }
        let observed = storage(self.io.read(transaction.target()), "read conflict document")?;
        if !matches!(
            transaction.plan().reconcile(observed.as_deref()),
            WriteDecision::Conflict { .. }
        ) {
            return Err(Error::NoConflict);
        }
        if storage(self.io.pending(), "verify reviewed journal")?.as_deref() != Some(&journal) {
            return Err(Error::JournalVerification(transaction.plan().operation()));
        }
        Ok(ConflictReview {
            transaction,
            journal,
            observed,
        })
    }

    pub(super) fn check_provenance(
        &mut self,
        transaction: &Transaction,
    ) -> Result<usize, Error<S::Error>> {
        let mut current = transaction.clone();
        let mut seen = BTreeSet::from([current.plan().operation()]);
        let mut depth = 0;
        while let Some(operation) = current.supersedes() {
            if !seen.insert(operation) {
                return Err(
                    ProtocolError::Journal("resolution history contains a cycle".into()).into(),
                );
            }
            if depth >= MAX_RESOLUTION_DEPTH {
                return Err(ProtocolError::ResolutionLimit(MAX_RESOLUTION_DEPTH).into());
            }
            let journal = storage(self.io.superseded(operation), "read resolution predecessor")?
                .ok_or_else(|| {
                    ProtocolError::Journal("resolution predecessor is missing".into())
                })?;
            current.verify_predecessor(&journal)?;
            current = Transaction::parse_journal(&journal)?;
            depth += 1;
        }
        Ok(depth)
    }
}

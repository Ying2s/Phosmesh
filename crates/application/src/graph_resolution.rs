use crate::{
    Coordinator, Error, GraphIo, GraphTransaction, MAX_RESOLUTION_DEPTH, ProtocolError,
    Supersession, TransactionRecord, storage,
};
use dian_core::{OperationId, WriteDecision, fingerprint};
use std::collections::BTreeSet;

/// Immutable evidence shown to the caller. Preparation performs no platform actions.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct GraphConflictReview {
    transaction: GraphTransaction,
    journal: String,
    observed: Option<String>,
}
impl GraphConflictReview {
    pub fn transaction(&self) -> &GraphTransaction {
        &self.transaction
    }
    pub fn observed(&self) -> Option<&str> {
        self.observed.as_deref()
    }
    pub fn prepare(
        &self,
        operation: OperationId,
        resolved: String,
    ) -> Result<GraphTransaction, ProtocolError> {
        let plan = self
            .transaction
            .plan
            .resolve(operation, self.observed.clone(), resolved)?;
        let mut tx = GraphTransaction::new(self.transaction.workspace, plan);
        tx.supersession = Some(Box::new(Supersession {
            operation: self.transaction.plan.operation(),
            fingerprint: fingerprint(self.journal.as_bytes()),
        }));
        Ok(tx)
    }
}
impl GraphTransaction {
    pub fn supersedes(&self) -> Option<OperationId> {
        self.supersession.as_ref().map(|s| s.operation)
    }
    pub fn verify_predecessor(&self, journal: &str) -> Result<(), ProtocolError> {
        let link = self
            .supersession
            .as_ref()
            .ok_or_else(|| ProtocolError::Journal("missing graph resolution predecessor".into()))?;
        let previous = Self::parse_journal(journal)?;
        if previous.workspace != self.workspace
            || previous.plan.operation() != link.operation
            || fingerprint(journal.as_bytes()) != link.fingerprint
        {
            return Err(ProtocolError::Journal(
                "graph resolution predecessor does not match".into(),
            ));
        }
        previous.plan.resolve(
            self.plan.operation(),
            self.plan.baseline().map(str::to_owned),
            self.plan.proposed().into(),
        )?;
        Ok(())
    }
}
impl<S: GraphIo> Coordinator<S> {
    pub fn review_graph_conflict(&mut self) -> Result<GraphConflictReview, Error<S::Error>> {
        let journal =
            storage(self.io.pending(), "read graph conflict journal")?.ok_or(Error::NoConflict)?;
        let record = TransactionRecord::parse_journal(&journal)?;
        self.check_graph_workspace(record.workspace_id())?;
        let TransactionRecord::Graph(transaction) = record else {
            return Err(Error::Pending(record.operation()));
        };
        self.check_graph_provenance(&transaction)?;
        if self.graph_completed(&transaction)? {
            return Err(Error::NoConflict);
        }
        let observed = storage(self.io.read_graph(), "read conflict graph")?;
        if !matches!(
            transaction.plan.reconcile(observed.as_deref()),
            WriteDecision::Conflict { .. }
        ) {
            return Err(Error::NoConflict);
        }
        if storage(self.io.pending(), "verify reviewed graph journal")?.as_deref() != Some(&journal)
        {
            return Err(Error::JournalVerification(transaction.plan.operation()));
        }
        Ok(GraphConflictReview {
            transaction,
            journal,
            observed,
        })
    }
    pub(super) fn check_graph_provenance(
        &mut self,
        tx: &GraphTransaction,
    ) -> Result<usize, Error<S::Error>> {
        let mut current = tx.clone();
        let mut seen = BTreeSet::from([current.plan.operation()]);
        let mut depth = 0;
        while let Some(operation) = current.supersedes() {
            if !seen.insert(operation) {
                return Err(ProtocolError::Journal(
                    "graph resolution history contains a cycle".into(),
                )
                .into());
            }
            if depth >= MAX_RESOLUTION_DEPTH {
                return Err(ProtocolError::ResolutionLimit(MAX_RESOLUTION_DEPTH).into());
            }
            let source = storage(
                self.io.superseded(operation),
                "read graph resolution predecessor",
            )?
            .ok_or_else(|| {
                ProtocolError::Journal("graph resolution predecessor is missing".into())
            })?;
            current.verify_predecessor(&source)?;
            current = GraphTransaction::parse_journal(&source)?;
            depth += 1;
        }
        Ok(depth)
    }
}

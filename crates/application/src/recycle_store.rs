//! Ordered, recoverable recycle execution. A pending journal blocks every observer until
//! archive, graph, content and catalog have been durably verified and receipted.
use crate::{
    Coordinator, DocumentPath, Error, GraphIo, ProtocolError, RecycleEffect, RecycleResource,
    RecycleTransaction, Replacement, ScanIo, ScanIssue, TransactionRecord, storage,
};
use dian_core::{Document, OperationId, fingerprint};
use std::collections::{BTreeMap, BTreeSet};

/// Fixed, checked recycle resources only. Changes recheck exact bytes at the final I/O
/// boundary. Sync verifies either a regular file or durable absence plus its parent.
/// As with document writes, this is not atomic CAS against noncooperating writers.
pub trait RecycleIo: GraphIo + ScanIo {
    fn read_recycle(&mut self, resource: &RecycleResource) -> Result<Option<String>, Self::Error>;
    fn change_recycle(
        &mut self,
        resource: &RecycleResource,
        expected: Option<&str>,
        proposed: Option<&str>,
    ) -> Result<Replacement, Self::Error>;
    fn sync_recycle(&mut self, resource: &RecycleResource) -> Result<(), Self::Error>;
}

/// Historical acknowledgement, never proof of current resource contents after replay.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct RecycleReceipt {
    operation: OperationId,
    fingerprint: String,
    replayed: bool,
}
impl RecycleReceipt {
    pub fn operation(&self) -> OperationId {
        self.operation
    }
    pub fn fingerprint(&self) -> &str {
        &self.fingerprint
    }
    pub fn replayed(&self) -> bool {
        self.replayed
    }
    fn new(tx: &RecycleTransaction, replayed: bool) -> Result<Self, ProtocolError> {
        Ok(Self {
            operation: tx.operation(),
            fingerprint: fingerprint(tx.render_journal()?.as_bytes()),
            replayed,
        })
    }
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct RecycleConflict {
    pub resource: RecycleResource,
    pub expected: Option<String>,
    pub proposed: Option<String>,
    pub observed: Option<String>,
}
impl RecycleConflict {
    pub(super) fn new(effect: &RecycleEffect, observed: Option<String>) -> Self {
        Self {
            resource: effect.resource().clone(),
            expected: effect.expected().map(str::to_owned),
            proposed: effect.proposed().map(str::to_owned),
            observed,
        }
    }
}
#[derive(Debug)]
pub enum RecycleOutcome {
    Committed(RecycleReceipt),
    Conflict {
        transaction: Box<RecycleTransaction>,
        conflicts: Vec<RecycleConflict>,
    },
}

impl<S: RecycleIo> Coordinator<S> {
    pub fn creation_receipt(
        &mut self,
        operation: OperationId,
    ) -> Result<Option<String>, Error<S::Error>> {
        self.ensure_no_pending()?;
        storage(self.io.completed(operation), "read creation receipt")
    }
    fn verify_recycle_creation(&mut self, tx: &RecycleTransaction) -> Result<(), Error<S::Error>> {
        let archive = tx.archive()?;
        if let Some(receipt) = archive.creation_receipt() {
            let original = crate::Transaction::parse_journal(receipt)?;
            if storage(
                self.io.completed(original.plan().operation()),
                "verify empty cleanup receipt",
            )?
            .as_deref()
                != Some(receipt)
            {
                return Err(
                    ProtocolError::Recycle("creation receipt changed or missing".into()).into(),
                );
            }
        }
        Ok(())
    }
    pub fn commit_recycle(
        &mut self,
        tx: &RecycleTransaction,
    ) -> Result<RecycleOutcome, Error<S::Error>> {
        self.check_graph_workspace(tx.workspace_id())?;
        self.verify_recycle_creation(tx)?;
        let effects = tx.effects()?;
        let pending = storage(self.io.pending(), "read recycle pending")?;
        let mut replacing = false;
        if let Some(source) = &pending {
            let record = TransactionRecord::parse_journal(source)?;
            self.check_graph_workspace(record.workspace_id())?;
            if record != TransactionRecord::Recycle(tx.clone()) {
                if let TransactionRecord::Recycle(previous) = &record
                    && tx.supersedes() == Some(previous.operation())
                {
                    if self.check_recycle_provenance(previous)? >= crate::MAX_RESOLUTION_DEPTH {
                        return Err(
                            ProtocolError::ResolutionLimit(crate::MAX_RESOLUTION_DEPTH).into()
                        );
                    }
                    tx.verify_predecessor(source)?;
                    if self.recycle_completed(previous)? {
                        return Err(Error::NoConflict);
                    }
                    if self.recycle_completed(tx)? {
                        return Err(Error::OperationReuse(tx.operation()));
                    }
                    let states = effects.iter().map(|e| e.expected()).collect::<Vec<_>>();
                    let conflicts = self.recycle_conflicts(&effects, &states)?;
                    if !conflicts.is_empty() {
                        return Ok(RecycleOutcome::Conflict {
                            transaction: Box::new(previous.clone()),
                            conflicts,
                        });
                    }
                    self.admit_recycle_documents(tx, &effects)?;
                    self.verify_recycle_journal(previous, source)?;
                    replacing = true;
                } else {
                    return Err(if record.operation() == tx.operation() {
                        Error::OperationReuse(tx.operation())
                    } else {
                        Error::Pending(record.operation())
                    });
                }
            }
        }
        if !replacing {
            self.check_recycle_provenance(tx)?;
            if self.recycle_completed(tx)? {
                if let Some(source) = pending {
                    storage(self.io.clear_pending(&source), "clear completed recycle")?;
                }
                return Ok(RecycleOutcome::Committed(RecycleReceipt::new(tx, true)?));
            }
        }
        if let Some(source) = storage(self.io.superseded(tx.operation()), "check recycle history")?
        {
            let archived = TransactionRecord::parse_journal(&source)?;
            self.check_graph_workspace(archived.workspace_id())?;
            if archived != TransactionRecord::Recycle(tx.clone()) {
                return Err(Error::OperationReuse(tx.operation()));
            }
            if replacing || pending.is_none() {
                return Err(Error::Superseded(tx.operation()));
            }
        }
        let fresh = replacing || pending.is_none();
        let journal = if replacing {
            let source = tx.render_journal()?;
            storage(
                self.io
                    .supersede_pending(pending.as_deref().ok_or(Error::NoConflict)?, &source),
                "supersede recycle journal",
            )?;
            self.check_recycle_provenance(tx)?;
            source
        } else {
            match pending {
                Some(source) => source,
                None => {
                    if tx.supersedes().is_some() {
                        return Err(Error::NoConflict);
                    }
                    let journal = tx.render_journal()?;
                    storage(self.io.stage(&journal), "stage recycle journal")?;
                    journal
                }
            }
        };
        self.verify_recycle_journal(tx, &journal)?;
        // A first submission must match every original guard. Only an already-pending
        // operation may resume an ordered prefix of its proposed resource changes.
        let states = effects.iter().map(|e| e.expected()).collect::<Vec<_>>();
        if fresh {
            let conflicts = self.recycle_conflicts(&effects, &states)?;
            if !conflicts.is_empty() {
                return Ok(RecycleOutcome::Conflict {
                    transaction: Box::new(tx.clone()),
                    conflicts,
                });
            }
        }
        self.execute_recycle(tx, &effects, &journal)
    }

    pub fn recover_recycle(&mut self) -> Result<Option<RecycleOutcome>, Error<S::Error>> {
        let Some(journal) = storage(self.io.pending(), "read recycle recovery")? else {
            return Ok(None);
        };
        let record = TransactionRecord::parse_journal(&journal)?;
        self.check_graph_workspace(record.workspace_id())?;
        let TransactionRecord::Recycle(tx) = record else {
            return Err(Error::Pending(record.operation()));
        };
        self.commit_recycle(&tx).map(Some)
    }

    pub(super) fn recycle_completed(
        &mut self,
        tx: &RecycleTransaction,
    ) -> Result<bool, Error<S::Error>> {
        let Some(source) = storage(self.io.completed(tx.operation()), "read recycle receipt")?
        else {
            return Ok(false);
        };
        let record = TransactionRecord::parse_journal(&source)?;
        self.check_graph_workspace(record.workspace_id())?;
        if record != TransactionRecord::Recycle(tx.clone()) {
            return Err(Error::OperationReuse(tx.operation()));
        }
        Ok(true)
    }
    pub(super) fn verify_recycle_journal(
        &mut self,
        tx: &RecycleTransaction,
        journal: &str,
    ) -> Result<(), Error<S::Error>> {
        if storage(self.io.pending(), "verify recycle journal")?.as_deref() != Some(journal) {
            return Err(Error::JournalVerification(tx.operation()));
        }
        Ok(())
    }
    pub(super) fn recycle_conflicts(
        &mut self,
        effects: &[RecycleEffect],
        states: &[Option<&str>],
    ) -> Result<Vec<RecycleConflict>, Error<S::Error>> {
        let mut conflicts = Vec::new();
        for (effect, state) in effects.iter().zip(states) {
            let observed = storage(
                self.io.read_recycle(effect.resource()),
                "read recycle guard",
            )?;
            if observed.as_deref() != *state {
                conflicts.push(RecycleConflict::new(effect, observed));
            }
        }
        Ok(conflicts)
    }
    fn execute_recycle(
        &mut self,
        tx: &RecycleTransaction,
        effects: &[RecycleEffect],
        journal: &str,
    ) -> Result<RecycleOutcome, Error<S::Error>> {
        let mut states = Vec::new();
        for effect in effects {
            let observed = storage(
                self.io.read_recycle(effect.resource()),
                "read recycle state",
            )?;
            states.push(observed);
        }
        let conflicts = crate::recycle_resolution::conflicting_effects(effects, &states)?;
        if !conflicts.is_empty() {
            return Ok(RecycleOutcome::Conflict {
                transaction: Box::new(tx.clone()),
                conflicts,
            });
        }
        self.admit_recycle_documents(tx, effects)?;
        for (index, effect) in effects.iter().enumerate() {
            // Shared documents are guards, not writes. Check them with the bounded set
            // of actual mutations below instead of doing a quadratic series of scans.
            // A restoration archive is still synced before any graph/content change.
            if effect.expected() == effect.proposed()
                && !matches!(effect.resource(), RecycleResource::Archive(_))
            {
                continue;
            }
            self.verify_recycle_journal(tx, journal)?;
            self.check_recycle_provenance(tx)?;
            // Recheck all remaining baselines and completed effects before each mutation,
            // including unchanged shared documents and the durable archive.
            let guards = states.iter().map(|s| s.as_deref()).collect::<Vec<_>>();
            let conflicts = self.recycle_conflicts(effects, &guards)?;
            if !conflicts.is_empty() {
                return Ok(RecycleOutcome::Conflict {
                    transaction: Box::new(tx.clone()),
                    conflicts,
                });
            }
            if states[index].as_deref() != effect.proposed() {
                if let Replacement::Changed { observed } = storage(
                    self.io.change_recycle(
                        effect.resource(),
                        states[index].as_deref(),
                        effect.proposed(),
                    ),
                    "apply recycle resource",
                )? {
                    return Ok(RecycleOutcome::Conflict {
                        transaction: Box::new(tx.clone()),
                        conflicts: vec![RecycleConflict::new(effect, observed)],
                    });
                }
                states[index] = effect.proposed().map(str::to_owned);
            }
            storage(
                self.io.sync_recycle(effect.resource()),
                "sync recycle resource",
            )?;
        }
        self.verify_recycle_journal(tx, journal)?;
        self.admit_recycle_documents(tx, effects)?;
        let proposed = effects.iter().map(|e| e.proposed()).collect::<Vec<_>>();
        let conflicts = self.recycle_conflicts(effects, &proposed)?;
        if !conflicts.is_empty() {
            return Ok(RecycleOutcome::Conflict {
                transaction: Box::new(tx.clone()),
                conflicts,
            });
        }
        self.check_recycle_provenance(tx)?;
        storage(
            self.io.record_completed(tx.operation(), journal),
            "record recycle completion",
        )?;
        storage(self.io.clear_pending(journal), "clear recycle journal")?;
        Ok(RecycleOutcome::Committed(RecycleReceipt::new(tx, false)?))
    }

    /// A restore destination can be empty while the same identity was externally created
    /// elsewhere. Pending-aware admission inspects the whole document namespace without
    /// publishing a snapshot, and rejects invalid, duplicate or vanished documents.
    fn admit_recycle_documents(
        &mut self,
        tx: &RecycleTransaction,
        effects: &[RecycleEffect],
    ) -> Result<(), Error<S::Error>> {
        let mut paths = storage(self.io.list_documents(), "list recycle documents")?;
        if paths.len() > crate::MAX_SCAN_DOCUMENTS {
            return Err(Error::ScanLimit {
                kind: "document count",
                limit: crate::MAX_SCAN_DOCUMENTS,
            });
        }
        let mut bound = BTreeMap::new();
        let identities = tx.original_effects()?;
        for effect in &identities {
            if let RecycleResource::Document(path) = effect.resource() {
                let source = effect.expected().or(effect.proposed()).ok_or_else(|| {
                    ProtocolError::Recycle("document effect has no identity evidence".into())
                })?;
                bound.insert(
                    Document::parse(source).map_err(ProtocolError::from)?.id(),
                    path,
                );
            }
        }
        let mut seen = BTreeSet::new();
        let listed = paths.iter().cloned().collect::<BTreeSet<_>>();
        let proposals = effects
            .iter()
            .filter_map(|effect| {
                if let RecycleResource::Document(path) = effect.resource() {
                    Some((path.clone(), effect.proposed()))
                } else {
                    None
                }
            })
            .collect::<BTreeMap<_, _>>();
        for (path, source) in &proposals {
            if source.is_some() && !listed.contains(path) {
                paths.push(path.clone());
            }
        }
        if paths.len() > crate::MAX_SCAN_DOCUMENTS {
            return Err(Error::ScanLimit {
                kind: "document count",
                limit: crate::MAX_SCAN_DOCUMENTS,
            });
        }
        let mut identities: BTreeMap<_, Vec<DocumentPath>> = BTreeMap::new();
        let mut issues = Vec::new();
        let mut bytes = 0usize;
        let mut projected_bytes = 0usize;
        for path in paths {
            if !seen.insert(path.clone()) {
                issues.push(ScanIssue::DuplicatePath { path });
                continue;
            }
            let source = if listed.contains(&path) {
                match self.io.read(&path) {
                    Ok(Some(source)) => Some(source),
                    Ok(None) => {
                        issues.push(ScanIssue::Vanished { path });
                        continue;
                    }
                    Err(source) => {
                        issues.push(ScanIssue::Read { path, source });
                        continue;
                    }
                }
            } else {
                None
            };
            bytes = bytes
                .checked_add(source.as_ref().map_or(0, String::len))
                .filter(|n| *n <= crate::MAX_SCAN_SOURCE_BYTES)
                .ok_or(Error::ScanLimit {
                    kind: "source bytes",
                    limit: crate::MAX_SCAN_SOURCE_BYTES,
                })?;
            let source = match proposals.get(&path) {
                Some(None) => continue,
                Some(Some(proposed)) => *proposed,
                None => source
                    .as_deref()
                    .ok_or_else(|| ProtocolError::Recycle("missing projected document".into()))?,
            };
            projected_bytes = projected_bytes
                .checked_add(source.len())
                .filter(|n| *n <= crate::MAX_SCAN_SOURCE_BYTES)
                .ok_or(Error::ScanLimit {
                    kind: "source bytes",
                    limit: crate::MAX_SCAN_SOURCE_BYTES,
                })?;
            let document = match Document::parse(source) {
                Ok(document) => document,
                Err(source) => {
                    issues.push(ScanIssue::Parse { path, source });
                    continue;
                }
            };
            let id = document.id();
            if let Some(expected_path) = bound.get(&id)
                && **expected_path != path
            {
                issues.push(ScanIssue::DuplicateIdentity {
                    id,
                    paths: vec![(**expected_path).clone(), path.clone()],
                });
            }
            identities.entry(id).or_default().push(path);
        }
        for (id, paths) in identities {
            if paths.len() > 1 {
                issues.push(ScanIssue::DuplicateIdentity { id, paths });
            }
        }
        if !issues.is_empty() {
            return Err(Error::ScanRejected { issues });
        }
        Ok(())
    }
}

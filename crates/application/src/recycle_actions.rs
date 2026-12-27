//! Immutable user-facing recycle evidence. Previewing never stages a transaction.
use crate::{
    Coordinator, DocumentPath, Error, GraphWorkspace, ProtocolError, RecycleArchive, RecycleIo,
    RecycleResource, RecycleTransaction, Replacement, TrashCatalog, TrashStatus, storage,
};
use dian_core::{OccurrenceId, OperationId, RecycleTarget, RestorePlacement, fingerprint};
use serde::Serialize;
use std::collections::BTreeMap;

pub const MAX_TRASH_REVIEW_BYTES: usize = 32 * 1024 * 1024;
pub const MAX_TRASH_REVIEW_ITEMS: usize = 1024;

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct TrashPurgeReceipt {
    pub purged_entries: usize,
    pub deleted_archives: usize,
    pub skipped_archives: Vec<OperationId>,
    pub freed_bytes: usize,
}

#[derive(Clone, Debug)]
pub struct TrashReview {
    source: Option<String>,
    archives: BTreeMap<OperationId, String>,
    catalog: TrashCatalog,
}
impl TrashReview {
    pub fn catalog(&self) -> &TrashCatalog {
        &self.catalog
    }
    pub fn archives(&self) -> &BTreeMap<OperationId, String> {
        &self.archives
    }
    pub fn restoration(
        &self,
        view: &GraphWorkspace,
        entry: OperationId,
        placements: BTreeMap<OccurrenceId, RestorePlacement>,
        content_path: Option<DocumentPath>,
    ) -> Result<RecycleActionReview, ProtocolError> {
        self.restoration_with_options(
            view,
            entry,
            dian_core::RestoreOptions {
                placements,
                ..Default::default()
            },
            content_path,
        )
    }
    pub fn restoration_with_geometry(
        &self,
        view: &GraphWorkspace,
        entry: OperationId,
        placements: BTreeMap<OccurrenceId, RestorePlacement>,
        content_path: Option<DocumentPath>,
        geometry: BTreeMap<OccurrenceId, dian_core::NodeGeometry>,
    ) -> Result<RecycleActionReview, ProtocolError> {
        self.restoration_with_options(
            view,
            entry,
            dian_core::RestoreOptions {
                placements,
                geometry,
                ..Default::default()
            },
            content_path,
        )
    }
    pub fn restoration_with_options(
        &self,
        view: &GraphWorkspace,
        entry: OperationId,
        options: dian_core::RestoreOptions,
        content_path: Option<DocumentPath>,
    ) -> Result<RecycleActionReview, ProtocolError> {
        let item = self
            .catalog
            .items()
            .get(&entry)
            .ok_or_else(|| invalid("unknown trash entry"))?;
        if item.status != TrashStatus::Removed {
            return Err(invalid("trash entry has already been restored"));
        }
        let review = RecycleActionReview {
            view: view.clone(),
            action: Action::Restore {
                archive: self
                    .archives
                    .get(&entry)
                    .ok_or_else(|| invalid("missing archive"))?
                    .clone(),
                catalog: self
                    .source
                    .clone()
                    .ok_or_else(|| invalid("missing trash catalog"))?,
                options,
                content_path,
            },
        };
        review.prepare(OperationId::new())?;
        Ok(review)
    }
}

#[derive(Clone, Debug)]
enum Action {
    Remove {
        target: RecycleTarget,
        catalog: Option<String>,
        creation: Option<String>,
    },
    Restore {
        archive: String,
        catalog: String,
        options: dian_core::RestoreOptions,
        content_path: Option<DocumentPath>,
    },
}
#[derive(Clone, Debug)]
pub struct RecycleActionReview {
    view: GraphWorkspace,
    action: Action,
}
impl RecycleActionReview {
    pub fn view(&self) -> &GraphWorkspace {
        &self.view
    }
    /// Only the submission identity is new; every reviewed guard and choice stays pinned.
    pub fn prepare(&self, operation: OperationId) -> Result<RecycleTransaction, ProtocolError> {
        match &self.action {
            Action::Remove {
                target,
                catalog,
                creation,
            } => match creation {
                Some(proof) => RecycleTransaction::prepare_removal_created(
                    &self.view,
                    operation,
                    target.clone(),
                    catalog.as_deref(),
                    proof.clone(),
                ),
                None => RecycleTransaction::prepare_removal(
                    &self.view,
                    operation,
                    target.clone(),
                    catalog.as_deref(),
                ),
            },
            Action::Restore {
                archive,
                catalog,
                options,
                content_path,
            } => RecycleTransaction::prepare_restoration_with_options(
                &self.view,
                operation,
                archive,
                catalog,
                options,
                content_path.as_ref(),
            ),
        }
    }
}
fn invalid(message: impl Into<String>) -> ProtocolError {
    ProtocolError::Recycle(message.into())
}
impl<S: RecycleIo> Coordinator<S> {
    fn read_verified_trash_archive(
        &mut self,
        item: &crate::TrashItem,
    ) -> Result<String, Error<S::Error>> {
        let archive = storage(
            self.io
                .read_recycle(&RecycleResource::Archive(item.operation)),
            "read trash archive",
        )?
        .ok_or_else(|| invalid("catalog archive is missing"))?;
        let parsed = RecycleArchive::parse(&archive).map_err(|e| invalid(e.to_string()))?;
        self.check_graph_workspace(parsed.workspace_id())?;
        if parsed.operation() != item.operation
            || fingerprint(archive.as_bytes()) != item.archive_sha256
        {
            return Err(invalid("catalog archive route or fingerprint mismatch").into());
        }
        Ok(archive)
    }

    fn load_checked_trash_catalog(
        &mut self,
    ) -> Result<(Option<String>, TrashCatalog), Error<S::Error>> {
        self.ensure_no_pending()?;
        let source = storage(
            self.io.read_recycle(&RecycleResource::Catalog),
            "read trash catalog",
        )?;
        let catalog = match &source {
            Some(value) => TrashCatalog::parse(value)?,
            None => TrashCatalog::empty(self.workspace_id()),
        };
        self.check_graph_workspace(catalog.workspace_id())?;
        Ok((source, catalog))
    }

    fn finish_trash_review(
        &mut self,
        source: Option<String>,
        catalog: TrashCatalog,
        archives: BTreeMap<OperationId, String>,
    ) -> Result<TrashReview, Error<S::Error>> {
        if storage(
            self.io.read_recycle(&RecycleResource::Catalog),
            "recheck trash catalog",
        )? != source
        {
            return Err(Error::ReviewChanged);
        }
        self.ensure_no_pending()?;
        Ok(TrashReview {
            source,
            archives,
            catalog,
        })
    }

    pub fn review_trash_entry(
        &mut self,
        entry: OperationId,
    ) -> Result<TrashReview, Error<S::Error>> {
        let (source, catalog) = self.load_checked_trash_catalog()?;
        let item = catalog
            .items()
            .get(&entry)
            .ok_or_else(|| invalid("unknown trash entry"))?
            .clone();
        let archive = self.read_verified_trash_archive(&item)?;
        self.finish_trash_review(source, catalog, BTreeMap::from([(item.operation, archive)]))
    }

    /// All catalog entries are validated. A broken archive never disappears from a list
    /// through filtering/defaults. Rechecks reject a catalog changing during observation.
    pub fn review_trash(&mut self) -> Result<TrashReview, Error<S::Error>> {
        let (source, catalog) = self.load_checked_trash_catalog()?;
        if catalog.items().len() > MAX_TRASH_REVIEW_ITEMS {
            return Err(
                ProtocolError::from(dian_core::Error::Limit(MAX_TRASH_REVIEW_ITEMS)).into(),
            );
        }
        let mut bytes = source.as_ref().map_or(0, String::len);
        let mut archives = BTreeMap::new();
        for item in catalog.items().values() {
            let archive = self.read_verified_trash_archive(item)?;
            bytes = bytes
                .checked_add(archive.len())
                .filter(|n| *n <= MAX_TRASH_REVIEW_BYTES)
                .ok_or(ProtocolError::from(dian_core::Error::Limit(
                    MAX_TRASH_REVIEW_BYTES,
                )))?;
            archives.insert(item.operation, archive);
        }
        self.finish_trash_review(source, catalog, archives)
    }

    pub fn purge_trash(
        &mut self,
        review: &TrashReview,
    ) -> Result<TrashPurgeReceipt, Error<S::Error>> {
        self.ensure_no_pending()?;
        self.check_graph_workspace(review.catalog().workspace_id())?;
        if review.catalog().items().is_empty() {
            return Err(invalid("trash is already empty").into());
        }
        if review.source.is_none()
            || review.archives().len() != review.catalog().items().len()
            || review
                .catalog()
                .items()
                .keys()
                .any(|id| !review.archives().contains_key(id))
        {
            return Err(invalid("incomplete trash review for purge").into());
        }
        let observed_catalog = storage(
            self.io.read_recycle(&RecycleResource::Catalog),
            "recheck trash catalog before purge",
        )?;
        if observed_catalog != review.source {
            return Err(Error::ReviewChanged);
        }
        for (op, expected_archive) in review.archives() {
            let observed_archive = storage(
                self.io.read_recycle(&RecycleResource::Archive(*op)),
                "recheck trash archive before purge",
            )?;
            if observed_archive.as_deref() != Some(expected_archive.as_str()) {
                return Err(Error::ReviewChanged);
            }
        }
        let empty_catalog = TrashCatalog::empty(self.workspace_id()).render()?;
        if let Replacement::Changed { .. } = storage(
            self.io.change_recycle(
                &RecycleResource::Catalog,
                review.source.as_deref(),
                Some(&empty_catalog),
            ),
            "clear trash catalog",
        )? {
            return Err(Error::ReviewChanged);
        }
        storage(
            self.io.sync_recycle(&RecycleResource::Catalog),
            "sync cleared trash catalog",
        )?;
        let mut deleted_archives = 0usize;
        let mut skipped_archives = Vec::new();
        let mut freed_bytes = 0usize;
        for (op, expected_archive) in review.archives() {
            let resource = RecycleResource::Archive(*op);
            match storage(
                self.io
                    .change_recycle(&resource, Some(expected_archive.as_str()), None),
                "remove purged trash archive",
            )? {
                Replacement::Written => {
                    storage(
                        self.io.sync_recycle(&resource),
                        "sync removed trash archive",
                    )?;
                    deleted_archives += 1;
                    freed_bytes = freed_bytes.saturating_add(expected_archive.len());
                }
                Replacement::Changed { .. } => {
                    skipped_archives.push(*op);
                }
            }
        }
        self.ensure_no_pending()?;
        Ok(TrashPurgeReceipt {
            purged_entries: review.catalog().items().len(),
            deleted_archives,
            skipped_archives,
            freed_bytes,
        })
    }
    pub fn review_removal(
        &mut self,
        view: &GraphWorkspace,
        target: RecycleTarget,
    ) -> Result<RecycleActionReview, Error<S::Error>> {
        self.review_removal_with_creation(view, target, None)
    }
    pub fn review_removal_with_creation(
        &mut self,
        view: &GraphWorkspace,
        target: RecycleTarget,
        creation: Option<String>,
    ) -> Result<RecycleActionReview, Error<S::Error>> {
        self.check_graph_workspace(view.documents().workspace_id())?;
        self.ensure_no_pending()?;
        let catalog = storage(
            self.io.read_recycle(&RecycleResource::Catalog),
            "review removal catalog",
        )?;
        let review = RecycleActionReview {
            view: view.clone(),
            action: Action::Remove {
                target,
                catalog,
                creation,
            },
        };
        review.prepare(OperationId::new())?;
        self.ensure_no_pending()?;
        Ok(review)
    }
}

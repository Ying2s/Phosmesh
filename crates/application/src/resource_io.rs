use crate::{
    AssetIo, DocumentPath, GraphIo, MAX_TRANSACTION_BYTES, ProtocolError, Replacement, ScanIo,
    TransactionRecord, WorkspaceIo,
};
use dian_core::{
    AssetPath, MAX_DOCUMENT_BYTES, MAX_GRAPH_BYTES, MAX_WORKSPACE_BYTES, OperationId, WorkspaceId,
    WorkspaceManifest, fingerprint,
};
use serde::{Deserialize, Serialize};
use std::error::Error;

const MANIFEST: &str = ".dian/workspace.json";
const PENDING: &str = ".dian/pending.jsonl";
const GRAPH: &str = ".dian/graph.json";
pub const ASSET_CHUNK_BYTES: usize = 65_536;

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct AssetEntry {
    pub path: String,
    pub bytes: usize,
}

pub enum GuardedDocumentRead {
    Source(Option<String>),
    RestoreIncomplete,
    ManifestChanged(Option<String>),
}

/// Platform primitives, including actual provider failures. Create/remove include namespace
/// durability; sync must fail if unsupported. Replacement compares exact bytes just before
/// writing. This contract does not claim atomic CAS against noncooperating external editors.
/// All journal interpretation and publication decisions remain in portable Rust.
pub trait ResourceIo {
    type Error: Error + 'static;
    fn read_resource(&mut self, path: &str, limit: usize) -> Result<Option<String>, Self::Error>;
    /// Optional scan primitive. Read the restore marker and exact manifest before reading
    /// the document. A present marker or different manifest must stop the document read.
    fn read_guarded_document(
        &mut self,
        _path: &DocumentPath,
        _manifest: &str,
    ) -> Result<Option<GuardedDocumentRead>, Self::Error> {
        Ok(None)
    }
    fn create_resource(&mut self, path: &str, source: &str) -> Result<(), Self::Error>;
    fn replace_resource(
        &mut self,
        path: &str,
        expected: Option<&str>,
        proposed: &str,
    ) -> Result<Replacement, Self::Error>;
    fn sync_resource(&mut self, path: &str) -> Result<(), Self::Error>;
    /// Recheck that the path is absent, then sync its existing parent directory. Required
    /// when recovery sees an unlink that may have interrupted before namespace sync.
    fn sync_absent_resource(&mut self, path: &str) -> Result<(), Self::Error>;
    fn remove_resource(&mut self, path: &str, expected: &str) -> Result<(), Self::Error>;
    fn list_documents(&mut self) -> Result<Vec<DocumentPath>, Self::Error>;
    fn list_metadata(&mut self) -> Result<Vec<String>, Self::Error>;
    fn list_assets(&mut self) -> Result<Vec<AssetEntry>, Self::Error>;
    fn read_asset_chunk(
        &mut self,
        path: &str,
        offset: usize,
        limit: usize,
    ) -> Result<Option<Vec<u8>>, Self::Error>;
    fn write_asset_stage(
        &mut self,
        token: &str,
        path: &str,
        offset: usize,
        bytes: &[u8],
    ) -> Result<(), Self::Error>;
    fn publish_asset_stage(
        &mut self,
        token: &str,
        path: &str,
        expected_len: usize,
        expected_sha256: &str,
    ) -> Result<(), Self::Error>;
    fn replace_asset_stage(
        &mut self,
        token: &str,
        path: &str,
        expected_sha256: &str,
        expected_len: usize,
        proposed_len: usize,
        proposed_sha256: &str,
    ) -> Result<bool, Self::Error>;
    fn discard_asset_stage(&mut self, token: &str, path: &str) -> Result<(), Self::Error>;
    fn remove_asset(
        &mut self,
        path: &str,
        expected_sha256: &str,
        expected_len: usize,
    ) -> Result<bool, Self::Error>;
    fn supports_guarded_asset_delete(&self) -> bool {
        true
    }
    fn verify_capabilities_guarded(
        &mut self,
        manifest: Option<&str>,
        staged_manifest: Option<&str>,
    ) -> Result<bool, Self::Error> {
        let _ = (manifest, staged_manifest);
        Ok(true)
    }
}

#[derive(Debug, thiserror::Error)]
pub enum ResourceError<E: Error + 'static> {
    #[error("platform resource failed: {source}")]
    Platform {
        #[source]
        source: E,
    },
    #[error(transparent)]
    Protocol(#[from] ProtocolError),
    #[error(transparent)]
    Core(#[from] dian_core::Error),
    #[error("workspace manifest is missing")]
    MissingManifest,
    #[error("workspace restore is incomplete")]
    RestoreIncomplete,
    #[error("workspace metadata already exists")]
    MetadataInUse,
    #[error("workspace changed from {expected} to {actual}")]
    WorkspaceChanged {
        expected: WorkspaceId,
        actual: WorkspaceId,
    },
    #[error("record changed or publication readback failed: {0}")]
    RecordChanged(String),
    #[error("record operation does not match route {0}")]
    OperationRoute(OperationId),
}
fn platform<T, E: Error + 'static>(result: Result<T, E>) -> Result<T, ResourceError<E>> {
    result.map_err(|source| ResourceError::Platform { source })
}

/// Portable journal executor for SAF-like resources. Platforms execute primitives rather
/// than reimplementing versions, identities, archive lineage or completion rules.
pub struct ResourceWorkspace<I: ResourceIo> {
    io: I,
    workspace: WorkspaceId,
    checked_manifest: String,
}
struct ManifestEvidence {
    workspace: WorkspaceId,
    published: Option<String>,
    staged: Option<String>,
}

fn read_workspace_record<I: ResourceIo>(
    io: &mut I,
    path: &str,
) -> Result<Option<String>, ResourceError<I::Error>> {
    let source = platform(io.read_resource(path, MAX_WORKSPACE_BYTES))?;
    if source
        .as_ref()
        .is_some_and(|s| s.len() > MAX_WORKSPACE_BYTES)
    {
        return Err(dian_core::Error::Limit(MAX_WORKSPACE_BYTES).into());
    }
    Ok(source)
}

fn read_manifest_evidence<I: ResourceIo>(
    io: &mut I,
) -> Result<ManifestEvidence, ResourceError<I::Error>> {
    if read_workspace_record(io, dian_core::RESTORE_MARKER)?.is_some() {
        return Err(ResourceError::RestoreIncomplete);
    }
    let prepared = format!("{MANIFEST}.part");
    let published = read_workspace_record(io, MANIFEST)?;
    let staged = read_workspace_record(io, &prepared)?;
    let source = published
        .as_ref()
        .or(staged.as_ref())
        .ok_or(ResourceError::MissingManifest)?;
    let manifest = WorkspaceManifest::parse(source)?;
    if let Some(staged_source) = &staged {
        WorkspaceManifest::parse(staged_source)?;
        if published.as_ref().is_some_and(|p| p != staged_source) {
            return Err(ResourceError::RecordChanged(prepared));
        }
    }
    Ok(ManifestEvidence {
        workspace: manifest.id(),
        published,
        staged,
    })
}

fn read_expected_evidence<I: ResourceIo>(
    io: &mut I,
    expected: WorkspaceId,
) -> Result<ManifestEvidence, ResourceError<I::Error>> {
    let evidence = read_manifest_evidence(io)?;
    if evidence.workspace != expected {
        return Err(ResourceError::WorkspaceChanged {
            expected,
            actual: evidence.workspace,
        });
    }
    Ok(evidence)
}

fn verify_expected_with_probe<I: ResourceIo>(
    io: &mut I,
    expected: WorkspaceId,
) -> Result<ManifestEvidence, ResourceError<I::Error>> {
    let evidence = read_expected_evidence(io, expected)?;
    if !platform(
        io.verify_capabilities_guarded(evidence.published.as_deref(), evidence.staged.as_deref()),
    )? {
        return Err(ResourceError::RecordChanged(MANIFEST.into()));
    }
    let rechecked = read_manifest_evidence(io)?;
    if rechecked.published != evidence.published || rechecked.staged != evidence.staged {
        return Err(ResourceError::RecordChanged(MANIFEST.into()));
    }
    if rechecked.workspace != expected {
        return Err(ResourceError::WorkspaceChanged {
            expected,
            actual: rechecked.workspace,
        });
    }
    Ok(evidence)
}

fn publish_staged_manifest<I: ResourceIo>(
    io: &mut I,
    evidence: &ManifestEvidence,
) -> Result<(), ResourceError<I::Error>> {
    let Some(staged) = &evidence.staged else {
        return Ok(());
    };
    let prepared = format!("{MANIFEST}.part");
    if evidence.published.is_none()
        && platform(io.replace_resource(MANIFEST, None, staged))? != Replacement::Written
    {
        return Err(ResourceError::RecordChanged(MANIFEST.into()));
    }
    platform(io.sync_resource(MANIFEST))?;
    if read_workspace_record(io, MANIFEST)?.as_deref() != Some(staged) {
        return Err(ResourceError::RecordChanged(MANIFEST.into()));
    }
    platform(io.remove_resource(&prepared, staged))?;
    Ok(())
}

impl<I: ResourceIo> ResourceWorkspace<I> {
    pub fn create(mut io: I) -> Result<Self, ResourceError<I::Error>> {
        if !platform(io.list_metadata())?.is_empty() {
            return Err(ResourceError::MetadataInUse);
        }
        let manifest = WorkspaceManifest::new().render()?;
        platform(io.create_resource(&format!("{MANIFEST}.part"), &manifest))?;
        Self::open(io)
    }
    pub fn open(mut io: I) -> Result<Self, ResourceError<I::Error>> {
        let evidence = read_manifest_evidence(&mut io)?;
        Self::open_with_evidence(io, evidence)
    }
    pub fn verify_expected(
        mut io: I,
        expected: WorkspaceId,
    ) -> Result<(), ResourceError<I::Error>> {
        verify_expected_with_probe(&mut io, expected)?;
        Ok(())
    }
    pub fn open_expected(
        mut io: I,
        expected: WorkspaceId,
    ) -> Result<Self, ResourceError<I::Error>> {
        let evidence = verify_expected_with_probe(&mut io, expected)?;
        Self::open_with_evidence(io, evidence)
    }
    fn open_with_evidence(
        mut io: I,
        evidence: ManifestEvidence,
    ) -> Result<Self, ResourceError<I::Error>> {
        publish_staged_manifest(&mut io, &evidence)?;
        Ok(Self {
            io,
            workspace: evidence.workspace,
            checked_manifest: evidence
                .published
                .or(evidence.staged)
                .ok_or(ResourceError::MissingManifest)?,
        })
    }
    pub fn into_inner(self) -> I {
        self.io
    }
    pub fn resource_io_mut(&mut self) -> &mut I {
        &mut self.io
    }
    fn guard(&mut self) -> Result<(), ResourceError<I::Error>> {
        if platform(
            self.io
                .read_resource(dian_core::RESTORE_MARKER, MAX_WORKSPACE_BYTES),
        )?
        .is_some()
        {
            return Err(ResourceError::RestoreIncomplete);
        }
        let source = platform(self.io.read_resource(MANIFEST, MAX_WORKSPACE_BYTES))?
            .ok_or(ResourceError::MissingManifest)?;
        self.validate_manifest(&source)
    }
    fn validate_manifest(&self, source: &str) -> Result<(), ResourceError<I::Error>> {
        let actual = WorkspaceManifest::parse(source)?.id();
        if actual != self.workspace {
            return Err(ResourceError::WorkspaceChanged {
                expected: self.workspace,
                actual,
            });
        }
        Ok(())
    }
    fn read(
        &mut self,
        path: &str,
        limit: usize,
    ) -> Result<Option<String>, ResourceError<I::Error>> {
        self.guard()?;
        let source = platform(self.io.read_resource(path, limit))?;
        if source.as_ref().is_some_and(|s| s.len() > limit) {
            return Err(dian_core::Error::Limit(limit).into());
        }
        Ok(source)
    }
    fn sync(&mut self, path: &str) -> Result<(), ResourceError<I::Error>> {
        self.guard()?;
        platform(self.io.sync_resource(path))
    }
    fn remove(&mut self, path: &str, expected: &str) -> Result<(), ResourceError<I::Error>> {
        self.guard()?;
        platform(self.io.remove_resource(path, expected))
    }
    fn checked(
        &self,
        source: &str,
        operation: Option<OperationId>,
    ) -> Result<TransactionRecord, ResourceError<I::Error>> {
        let record = TransactionRecord::parse_journal(source)?;
        if record.workspace_id() != self.workspace {
            return Err(ResourceError::WorkspaceChanged {
                expected: self.workspace,
                actual: record.workspace_id(),
            });
        }
        if let Some(operation) = operation
            && record.operation() != operation
        {
            return Err(ResourceError::OperationRoute(operation));
        }
        Ok(record)
    }
    fn publish(
        &mut self,
        path: &str,
        part: &str,
        source: &str,
        expected: Option<&str>,
    ) -> Result<(), ResourceError<I::Error>> {
        if self.read(path, MAX_TRANSACTION_BYTES)?.as_deref() != expected
            || self.read(part, MAX_TRANSACTION_BYTES)?.as_deref() != Some(source)
        {
            return Err(ResourceError::RecordChanged(path.into()));
        }
        self.guard()?;
        if platform(self.io.replace_resource(path, expected, source))? != Replacement::Written {
            return Err(ResourceError::RecordChanged(path.into()));
        }
        self.sync(path)?;
        if self.read(path, MAX_TRANSACTION_BYTES)?.as_deref() != Some(source) {
            return Err(ResourceError::RecordChanged(path.into()));
        }
        self.remove(part, source)
    }
    fn new_record(&mut self, path: &str, source: &str) -> Result<(), ResourceError<I::Error>> {
        let part = format!("{path}.part");
        self.guard()?;
        platform(self.io.create_resource(&part, source))?;
        self.publish(path, &part, source, None)
    }
    fn load_record(
        &mut self,
        path: &str,
        operation: Option<OperationId>,
        recover: bool,
    ) -> Result<Option<String>, ResourceError<I::Error>> {
        let part = format!("{path}.part");
        let published = self.read(path, MAX_TRANSACTION_BYTES)?;
        let staged = self.read(&part, MAX_TRANSACTION_BYTES)?;
        if let Some(source) = &published {
            self.checked(source, operation)?;
        }
        match (published, staged) {
            (Some(published), Some(staged)) if published == staged => {
                if recover {
                    self.sync(path)?;
                    if self.read(path, MAX_TRANSACTION_BYTES)?.as_deref() != Some(&published) {
                        return Err(ResourceError::RecordChanged(path.into()));
                    }
                    self.remove(&part, &staged)?;
                }
                Ok(Some(published))
            }
            (Some(published), Some(staged)) if path == PENDING => {
                let tx = self.checked(&staged, None)?;
                tx.verify_predecessor(&published)?;
                let old = tx
                    .supersedes()
                    .ok_or_else(|| ResourceError::RecordChanged(part.clone()))?;
                let archive = self
                    .load_operation_record("superseded", old, recover)?
                    .ok_or_else(|| ResourceError::RecordChanged(part.clone()))?;
                tx.verify_predecessor(&archive)?;
                if self
                    .load_operation_record("completed", old, recover)?
                    .is_some()
                    || self
                        .load_operation_record("completed", tx.operation(), recover)?
                        .is_some()
                    || self
                        .load_operation_record("superseded", tx.operation(), recover)?
                        .is_some()
                {
                    return Err(ResourceError::RecordChanged(part));
                }
                if recover {
                    self.publish(path, &part, &staged, Some(&published))?;
                }
                Ok(Some(staged))
            }
            (Some(_), Some(_)) => Err(ResourceError::RecordChanged(part)),
            (None, Some(staged)) => {
                let tx = self.checked(&staged, operation)?;
                if path == PENDING && tx.supersedes().is_some() {
                    return Err(ResourceError::RecordChanged(part));
                }
                if recover {
                    self.publish(path, &part, &staged, None)?;
                }
                Ok(Some(staged))
            }
            (published, None) => Ok(published),
        }
    }

    fn load_operation_record(
        &mut self,
        directory: &str,
        operation: OperationId,
        recover: bool,
    ) -> Result<Option<String>, ResourceError<I::Error>> {
        self.load_record(
            &format!(".dian/{directory}/{operation}.jsonl"),
            Some(operation),
            recover,
        )
    }
}
impl<I: ResourceIo> WorkspaceIo for ResourceWorkspace<I> {
    type Error = ResourceError<I::Error>;
    fn workspace_id(&self) -> WorkspaceId {
        self.workspace
    }
    fn pending_for_read(&mut self) -> Result<Option<String>, Self::Error> {
        self.load_record(PENDING, None, false)
    }
    fn pending(&mut self) -> Result<Option<String>, Self::Error> {
        self.load_record(PENDING, None, true)
    }
    fn completed(&mut self, operation: OperationId) -> Result<Option<String>, Self::Error> {
        self.load_operation_record("completed", operation, true)
    }
    fn superseded(&mut self, operation: OperationId) -> Result<Option<String>, Self::Error> {
        self.load_operation_record("superseded", operation, true)
    }
    fn stage(&mut self, journal: &str) -> Result<(), Self::Error> {
        let tx = self.checked(journal, None)?;
        if tx.supersedes().is_some() || self.pending()?.is_some() {
            return Err(ResourceError::RecordChanged(PENDING.into()));
        }
        self.new_record(PENDING, journal)
    }
    fn supersede_pending(&mut self, expected: &str, successor: &str) -> Result<(), Self::Error> {
        let next = self.checked(successor, None)?;
        let previous = self.checked(expected, None)?;
        next.verify_predecessor(expected)?;
        if self.pending()?.as_deref() != Some(expected)
            || self.completed(previous.operation())?.is_some()
            || self.completed(next.operation())?.is_some()
            || self.superseded(next.operation())?.is_some()
        {
            return Err(ResourceError::RecordChanged(PENDING.into()));
        }
        let archive = format!(".dian/superseded/{}.jsonl", previous.operation());
        match self.superseded(previous.operation())? {
            Some(source) if source != expected => {
                return Err(ResourceError::RecordChanged(archive));
            }
            Some(_) => {}
            None => self.new_record(&archive, expected)?,
        }
        self.guard()?;
        platform(
            self.io
                .create_resource(&format!("{PENDING}.part"), successor),
        )?;
        if self.pending()?.as_deref() != Some(successor) {
            return Err(ResourceError::RecordChanged(PENDING.into()));
        }
        Ok(())
    }
    fn read(&mut self, target: &DocumentPath) -> Result<Option<String>, Self::Error> {
        self.read(target.as_str(), MAX_DOCUMENT_BYTES)
    }
    fn replace(
        &mut self,
        target: &DocumentPath,
        expected: Option<&str>,
        proposed: &str,
    ) -> Result<Replacement, Self::Error> {
        self.guard()?;
        platform(
            self.io
                .replace_resource(target.as_str(), expected, proposed),
        )
    }
    fn sync_document(&mut self, target: &DocumentPath) -> Result<(), Self::Error> {
        self.sync(target.as_str())
    }
    fn record_completed(
        &mut self,
        operation: OperationId,
        journal: &str,
    ) -> Result<(), Self::Error> {
        self.checked(journal, Some(operation))?;
        let path = format!(".dian/completed/{operation}.jsonl");
        if let Some(old) = self.completed(operation)? {
            return if old == journal {
                Ok(())
            } else {
                Err(ResourceError::RecordChanged(path))
            };
        }
        self.new_record(&path, journal)
    }
    fn clear_pending(&mut self, expected: &str) -> Result<(), Self::Error> {
        if self.pending()?.as_deref() != Some(expected) {
            return Err(ResourceError::RecordChanged(PENDING.into()));
        }
        self.remove(PENDING, expected)
    }
}
impl<I: ResourceIo> GraphIo for ResourceWorkspace<I> {
    fn read_graph(&mut self) -> Result<Option<String>, Self::Error> {
        self.read(GRAPH, MAX_GRAPH_BYTES)
    }
    fn replace_graph(
        &mut self,
        expected: Option<&str>,
        proposed: &str,
    ) -> Result<Replacement, Self::Error> {
        self.guard()?;
        platform(self.io.replace_resource(GRAPH, expected, proposed))
    }
    fn sync_graph(&mut self) -> Result<(), Self::Error> {
        self.sync(GRAPH)
    }
}
impl<I: ResourceIo> ScanIo for ResourceWorkspace<I> {
    fn list_documents(&mut self) -> Result<Vec<DocumentPath>, Self::Error> {
        self.guard()?;
        platform(self.io.list_documents())
    }

    fn read_scanned_document(
        &mut self,
        path: &DocumentPath,
    ) -> Result<Option<String>, Self::Error> {
        match platform(self.io.read_guarded_document(path, &self.checked_manifest))? {
            Some(GuardedDocumentRead::Source(source)) => {
                if source
                    .as_ref()
                    .is_some_and(|s| s.len() > MAX_DOCUMENT_BYTES)
                {
                    return Err(dian_core::Error::Limit(MAX_DOCUMENT_BYTES).into());
                }
                Ok(source)
            }
            Some(GuardedDocumentRead::RestoreIncomplete) => Err(ResourceError::RestoreIncomplete),
            Some(GuardedDocumentRead::ManifestChanged(observed)) => {
                let observed = observed.ok_or(ResourceError::MissingManifest)?;
                self.validate_manifest(&observed)?;
                // The same identity may have new formatting. Recheck before reading this
                // document, then use the newly validated bytes for later guarded reads.
                let source = self.read(path.as_str(), MAX_DOCUMENT_BYTES)?;
                self.checked_manifest = observed;
                Ok(source)
            }
            None => self.read(path.as_str(), MAX_DOCUMENT_BYTES),
        }
    }
}
impl<I: ResourceIo> crate::RecycleIo for ResourceWorkspace<I> {
    fn read_recycle(
        &mut self,
        resource: &crate::RecycleResource,
    ) -> Result<Option<String>, Self::Error> {
        self.read(&resource.path(), resource.byte_limit())
    }
    fn change_recycle(
        &mut self,
        resource: &crate::RecycleResource,
        expected: Option<&str>,
        proposed: Option<&str>,
    ) -> Result<Replacement, Self::Error> {
        self.guard()?;
        let path = resource.path();
        if let Some(proposed) = proposed {
            return platform(self.io.replace_resource(&path, expected, proposed));
        }
        let observed = self.read(&path, resource.byte_limit())?;
        if observed.as_deref() != expected {
            return Ok(Replacement::Changed { observed });
        }
        if let Some(expected) = expected {
            self.remove(&path, expected)?;
        }
        Ok(Replacement::Written)
    }
    fn sync_recycle(&mut self, resource: &crate::RecycleResource) -> Result<(), Self::Error> {
        let path = resource.path();
        if self.read(&path, resource.byte_limit())?.is_some() {
            self.sync(&path)
        } else {
            self.guard()?;
            platform(self.io.sync_absent_resource(&path))
        }
    }
}

fn stage_asset_chunks<I: ResourceIo>(
    io: &mut I,
    token: &str,
    path: &str,
    bytes: &[u8],
) -> Result<(), ResourceError<I::Error>> {
    if bytes.is_empty() {
        return io.write_asset_stage(token, path, 0, &[]).map_err(|source| {
            let _ = io.discard_asset_stage(token, path);
            ResourceError::Platform { source }
        });
    }
    let mut offset = 0usize;
    for chunk in bytes.chunks(ASSET_CHUNK_BYTES) {
        if let Err(source) = io.write_asset_stage(token, path, offset, chunk) {
            let _ = io.discard_asset_stage(token, path);
            return Err(ResourceError::Platform { source });
        }
        offset += chunk.len();
    }
    Ok(())
}

impl<I: ResourceIo> AssetIo for ResourceWorkspace<I> {
    fn list_assets(&mut self) -> Result<Vec<AssetEntry>, Self::Error> {
        self.guard()?;
        platform(self.io.list_assets())
    }

    fn read_asset(
        &mut self,
        path: &AssetPath,
        limit: usize,
    ) -> Result<Option<Vec<u8>>, Self::Error> {
        self.guard()?;
        let mut acc = Vec::new();
        let mut offset = 0usize;
        loop {
            let remaining = limit.saturating_add(1).saturating_sub(acc.len());
            if remaining == 0 {
                return Err(dian_core::Error::Limit(limit).into());
            }
            let chunk_limit = ASSET_CHUNK_BYTES.min(remaining);
            let chunk = platform(self.io.read_asset_chunk(path.as_str(), offset, chunk_limit))?;
            match chunk {
                None if offset == 0 => return Ok(None),
                None => return Err(ResourceError::RecordChanged(path.as_str().into())),
                Some(bytes) => {
                    if bytes.len() > chunk_limit {
                        return Err(ResourceError::RecordChanged(path.as_str().into()));
                    }
                    acc.extend_from_slice(&bytes);
                    if acc.len() > limit {
                        return Err(dian_core::Error::Limit(limit).into());
                    }
                    if bytes.is_empty() {
                        break;
                    }
                    offset += bytes.len();
                }
            }
        }
        Ok(Some(acc))
    }

    fn create_asset(&mut self, path: &AssetPath, bytes: &[u8]) -> Result<(), Self::Error> {
        self.guard()?;
        let token = OperationId::new().to_string();
        stage_asset_chunks(&mut self.io, &token, path.as_str(), bytes)?;
        let expected_sha256 = fingerprint(bytes);
        if let Err(source) =
            self.io
                .publish_asset_stage(&token, path.as_str(), bytes.len(), &expected_sha256)
        {
            let _ = self.io.discard_asset_stage(&token, path.as_str());
            return Err(ResourceError::Platform { source });
        }
        if self.read_asset(path, bytes.len())?.as_deref() != Some(bytes) {
            return Err(ResourceError::RecordChanged(path.as_str().into()));
        }
        Ok(())
    }

    fn replace_asset(
        &mut self,
        path: &AssetPath,
        expected: &[u8],
        proposed: &[u8],
    ) -> Result<bool, Self::Error> {
        self.guard()?;
        let token = OperationId::new().to_string();
        stage_asset_chunks(&mut self.io, &token, path.as_str(), proposed)?;
        let expected_sha256 = fingerprint(expected);
        let proposed_sha256 = fingerprint(proposed);
        let replaced = match self.io.replace_asset_stage(
            &token,
            path.as_str(),
            &expected_sha256,
            expected.len(),
            proposed.len(),
            &proposed_sha256,
        ) {
            Ok(replaced) => replaced,
            Err(source) => {
                let _ = self.io.discard_asset_stage(&token, path.as_str());
                return Err(ResourceError::Platform { source });
            }
        };
        if !replaced {
            let _ = self.io.discard_asset_stage(&token, path.as_str());
            return Ok(false);
        }
        if self.read_asset(path, proposed.len())?.as_deref() != Some(proposed) {
            return Err(ResourceError::RecordChanged(path.as_str().into()));
        }
        Ok(true)
    }

    fn remove_asset(
        &mut self,
        path: &AssetPath,
        expected_sha256: &str,
        expected_len: usize,
    ) -> Result<bool, Self::Error> {
        self.guard()?;
        platform(
            self.io
                .remove_asset(path.as_str(), expected_sha256, expected_len),
        )
    }

    fn supports_guarded_asset_delete(&self) -> bool {
        self.io.supports_guarded_asset_delete()
    }
}

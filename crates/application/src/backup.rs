//! Portable backup orchestration; platforms execute byte and directory primitives only.
use dian_core::{
    BackupEntry, BackupError, BackupStreamReceipt, MAX_BACKUP_ENTRIES, MAX_BACKUP_SOURCE_BYTES,
    RESTORE_MARKER, WorkspaceBackup, WorkspaceId,
};
use serde::{Deserialize, Serialize};
use std::{
    error::Error as StdError,
    io::{self, Read, Write},
};

pub const BACKUP_CHUNK_BYTES: usize = 65536;
#[derive(Clone, Copy, Debug, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum BackupTree {
    Source,
    Destination,
    Archive,
}
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct BackupNode {
    pub path: String,
    pub directory: bool,
}
pub trait BackupIo {
    type Error: StdError + Send + Sync + 'static;
    fn list(&mut self, tree: BackupTree) -> Result<Vec<BackupNode>, Self::Error>;
    fn read_chunk(
        &mut self,
        tree: BackupTree,
        path: &str,
        offset: usize,
        limit: usize,
    ) -> Result<Vec<u8>, Self::Error>;
    fn create_archive(&mut self) -> Result<(), Self::Error>;
    fn begin_restore(&mut self, forbidden_ancestor: &str) -> Result<(), Self::Error>;
    fn create_directory(&mut self, path: &str) -> Result<(), Self::Error>;
    fn create_file(&mut self, path: &str) -> Result<(), Self::Error>;
    fn append(
        &mut self,
        tree: BackupTree,
        path: &str,
        offset: usize,
        bytes: &[u8],
    ) -> Result<(), Self::Error>;
    fn sync(&mut self, tree: BackupTree, path: &str) -> Result<(), Self::Error>;
    fn clear_marker(&mut self, expected: &[u8]) -> Result<(), Self::Error>;
}
#[derive(Debug, thiserror::Error)]
pub enum BackupRunError<E: StdError + 'static> {
    #[error(transparent)]
    Invalid(#[from] BackupError),
    #[error("backup resource failed: {0}")]
    Storage(#[source] E),
    #[error("backup resources changed or readback differs")]
    Changed,
    #[error("backup contains an incomplete restoration")]
    Incomplete,
}
#[derive(Debug, Serialize)]
pub struct PortableBackupReceipt {
    pub workspace: WorkspaceId,
    pub entries: usize,
    pub source_bytes: usize,
    pub sha256: String,
    pub archive_bytes: usize,
}
#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct BackupPreflight {
    pub workspace: WorkspaceId,
    pub entries: usize,
    pub source_bytes: usize,
    pub max_entries: usize,
    pub max_source_bytes: usize,
    pub managed_asset_files: usize,
    pub managed_asset_bytes: usize,
    pub external_video_links: usize,
    pub over_limit_reason: Option<String>,
}
impl PortableBackupReceipt {
    fn new(backup: &WorkspaceBackup, stream: BackupStreamReceipt) -> Self {
        Self {
            workspace: backup.workspace_id(),
            entries: backup.entries().count(),
            source_bytes: backup.source_bytes(),
            sha256: stream.sha256,
            archive_bytes: stream.bytes,
        }
    }
}
fn storage<T, E: StdError + 'static>(result: Result<T, E>) -> Result<T, BackupRunError<E>> {
    result.map_err(BackupRunError::Storage)
}
pub struct BackupCoordinator<S> {
    io: S,
}
impl<S: BackupIo> BackupCoordinator<S> {
    pub fn new(io: S) -> Self {
        Self { io }
    }
    pub fn into_io(self) -> S {
        self.io
    }
    fn capture(
        &mut self,
        tree: BackupTree,
        workspace: WorkspaceId,
        restoring: bool,
    ) -> Result<WorkspaceBackup, BackupRunError<S::Error>> {
        let nodes = storage(self.io.list(tree))?;
        if nodes.len() > MAX_BACKUP_ENTRIES + usize::from(restoring) {
            return Err(BackupError::Limit {
                kind: "entry count",
                limit: MAX_BACKUP_ENTRIES,
            }
            .into());
        }
        let mut entries = Vec::new();
        let mut total = 0;
        for node in nodes {
            if node.path == RESTORE_MARKER {
                if restoring {
                    continue;
                }
                return Err(BackupRunError::Incomplete);
            }
            let entry = if node.directory {
                BackupEntry::directory(&node.path)?
            } else {
                BackupEntry::file(&node.path, Vec::new())?;
                let mut input = ChunkReader::new(&mut self.io, tree, &node.path);
                let mut bytes = Vec::new();
                input
                    .by_ref()
                    .take((MAX_BACKUP_SOURCE_BYTES - total + 1) as u64)
                    .read_to_end(&mut bytes)
                    .map_err(BackupError::Io)?;
                total += bytes.len();
                if total > MAX_BACKUP_SOURCE_BYTES {
                    return Err(BackupError::Limit {
                        kind: "source bytes",
                        limit: MAX_BACKUP_SOURCE_BYTES,
                    }
                    .into());
                }
                BackupEntry::file(&node.path, bytes)?
            };
            entries.push(entry);
        }
        Ok(WorkspaceBackup::new(workspace, entries)?)
    }
    pub fn inspect(
        &mut self,
        workspace: WorkspaceId,
    ) -> Result<BackupPreflight, BackupRunError<S::Error>> {
        let nodes = storage(self.io.list(BackupTree::Source))?;
        let mut folded = std::collections::BTreeSet::new();
        let mut dirs = std::collections::BTreeSet::new();
        let mut has_manifest = false;
        let mut entries = 0usize;
        let mut source_bytes = 0usize;
        let mut managed_asset_files = 0usize;
        let mut managed_asset_bytes = 0usize;
        let mut external_video_links = 0usize;

        for node in &nodes {
            if node.path == RESTORE_MARKER {
                return Err(BackupRunError::Incomplete);
            }
            if node.directory {
                BackupEntry::directory(&node.path)?;
                dirs.insert(node.path.as_str());
            } else {
                BackupEntry::file(&node.path, Vec::new())?;
            }
            if !folded.insert(node.path.to_lowercase()) {
                return Err(BackupError::Duplicate(node.path.clone()).into());
            }
            if let Some((parent, _)) = node.path.rsplit_once('/')
                && !dirs.contains(parent)
            {
                return Err(BackupError::Parent(node.path.clone()).into());
            }
            entries += 1;
            if node.path == ".dian/workspace.json" && !node.directory {
                let mut manifest = Vec::new();
                ChunkReader::new(&mut self.io, BackupTree::Source, &node.path)
                    .take((dian_core::MAX_WORKSPACE_BYTES + 1) as u64)
                    .read_to_end(&mut manifest)
                    .map_err(BackupError::Io)?;
                let text = std::str::from_utf8(&manifest)
                    .map_err(|e| BackupError::Record(e.to_string()))?;
                let manifest = dian_core::WorkspaceManifest::parse(text)
                    .map_err(|e| BackupError::Record(e.to_string()))?;
                if manifest.id() != workspace {
                    return Err(BackupError::Workspace.into());
                }
                has_manifest = true;
            }
            if !node.directory {
                let mut file_bytes = 0usize;
                if source_bytes <= MAX_BACKUP_SOURCE_BYTES {
                    let limit = (MAX_BACKUP_SOURCE_BYTES + 1 - source_bytes) as u64;
                    let mut limited =
                        ChunkReader::new(&mut self.io, BackupTree::Source, &node.path).take(limit);
                    file_bytes =
                        io::copy(&mut limited, &mut io::sink()).map_err(BackupError::Io)? as usize;
                    source_bytes += file_bytes;
                }
                if node.path.starts_with("assets/") {
                    managed_asset_files += 1;
                    managed_asset_bytes = managed_asset_bytes.saturating_add(file_bytes);
                    if node.path.starts_with("assets/videos/")
                        && node.path.to_ascii_lowercase().ends_with(".video.json")
                    {
                        external_video_links += 1;
                    }
                }
            }
        }
        if !has_manifest {
            return Err(BackupError::Workspace.into());
        }
        let over_limit_reason = if entries > MAX_BACKUP_ENTRIES {
            Some(format!(
                "工作区条目数 {entries} 超过备份上限 {MAX_BACKUP_ENTRIES}"
            ))
        } else if source_bytes > MAX_BACKUP_SOURCE_BYTES {
            let source_label = format_over_limit_mb(source_bytes, MAX_BACKUP_SOURCE_BYTES);
            let limit_label = format_size_mb(MAX_BACKUP_SOURCE_BYTES);
            Some(format!(
                "工作区内容总量已达 {source_label}，超过 {limit_label} 备份上限；请先清理闲置媒体或减少大附件后再导出"
            ))
        } else {
            None
        };
        Ok(BackupPreflight {
            workspace,
            entries,
            source_bytes,
            max_entries: MAX_BACKUP_ENTRIES,
            max_source_bytes: MAX_BACKUP_SOURCE_BYTES,
            managed_asset_files,
            managed_asset_bytes,
            external_video_links,
            over_limit_reason,
        })
    }

    pub fn export(
        &mut self,
        workspace: WorkspaceId,
    ) -> Result<PortableBackupReceipt, BackupRunError<S::Error>> {
        let first = self.capture(BackupTree::Source, workspace, false)?;
        let second = self.capture(BackupTree::Source, workspace, false)?;
        if first != second {
            return Err(BackupRunError::Changed);
        }
        drop(second);
        storage(self.io.create_archive())?;
        let stream = first.write_stream(ChunkWriter::new(&mut self.io, BackupTree::Archive, ""))?;
        storage(self.io.sync(BackupTree::Archive, ""))?;
        let (observed, actual) =
            WorkspaceBackup::read_stream(ChunkReader::new(&mut self.io, BackupTree::Archive, ""))?;
        if observed != first || actual != stream {
            return Err(BackupRunError::Changed);
        }
        Ok(PortableBackupReceipt::new(&first, stream))
    }
    pub fn restore(&mut self) -> Result<PortableBackupReceipt, BackupRunError<S::Error>> {
        let (backup, stream) =
            WorkspaceBackup::read_stream(ChunkReader::new(&mut self.io, BackupTree::Archive, ""))?;
        if backup.entries().any(|e| e.path() == RESTORE_MARKER) {
            return Err(BackupRunError::Incomplete);
        }
        let receipt = PortableBackupReceipt::new(&backup, stream);
        storage(self.io.begin_restore(".dian/workspace.json"))?;
        storage(self.io.create_directory(".dian"))?;
        self.write_file(RESTORE_MARKER, receipt.sha256.as_bytes())?;
        for entry in backup.entries() {
            if let Some(bytes) = entry.contents() {
                self.write_file(entry.path(), bytes)?;
            } else if entry.path() != ".dian" {
                storage(self.io.create_directory(entry.path()))?;
            }
        }
        let observed = self.capture(BackupTree::Destination, backup.workspace_id(), true)?;
        if observed != backup {
            return Err(BackupRunError::Changed);
        }
        let mut marker = Vec::new();
        ChunkReader::new(&mut self.io, BackupTree::Destination, RESTORE_MARKER)
            .take(65)
            .read_to_end(&mut marker)
            .map_err(BackupError::Io)?;
        if marker != receipt.sha256.as_bytes() {
            return Err(BackupRunError::Changed);
        }
        storage(self.io.clear_marker(receipt.sha256.as_bytes()))?;
        storage(self.io.sync(BackupTree::Destination, ".dian"))?;
        storage(self.io.sync(BackupTree::Destination, ""))?;
        Ok(receipt)
    }
    fn write_file(&mut self, path: &str, bytes: &[u8]) -> Result<(), BackupRunError<S::Error>> {
        storage(self.io.create_file(path))?;
        let mut output = ChunkWriter::new(&mut self.io, BackupTree::Destination, path);
        output
            .write_all(bytes)
            .and_then(|()| output.flush())
            .map_err(BackupError::Io)?;
        storage(self.io.sync(BackupTree::Destination, path))?;
        let mut observed = Vec::new();
        ChunkReader::new(&mut self.io, BackupTree::Destination, path)
            .take((bytes.len() + 1) as u64)
            .read_to_end(&mut observed)
            .map_err(BackupError::Io)?;
        if observed != bytes {
            return Err(BackupRunError::Changed);
        }
        Ok(())
    }
}
struct ChunkReader<'a, S> {
    io: &'a mut S,
    tree: BackupTree,
    path: &'a str,
    offset: usize,
    buffer: Vec<u8>,
    index: usize,
}
impl<'a, S> ChunkReader<'a, S> {
    fn new(io: &'a mut S, tree: BackupTree, path: &'a str) -> Self {
        Self {
            io,
            tree,
            path,
            offset: 0,
            buffer: Vec::new(),
            index: 0,
        }
    }
}
impl<S: BackupIo> Read for ChunkReader<'_, S> {
    fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
        if out.is_empty() {
            return Ok(0);
        }
        if self.index == self.buffer.len() {
            self.buffer = self
                .io
                .read_chunk(self.tree, self.path, self.offset, BACKUP_CHUNK_BYTES)
                .map_err(io::Error::other)?;
            if self.buffer.len() > BACKUP_CHUNK_BYTES {
                return Err(io::Error::other("backup callback exceeded chunk budget"));
            }
            self.offset += self.buffer.len();
            self.index = 0;
        }
        let n = out.len().min(self.buffer.len() - self.index);
        out[..n].copy_from_slice(&self.buffer[self.index..self.index + n]);
        self.index += n;
        Ok(n)
    }
}
struct ChunkWriter<'a, S> {
    io: &'a mut S,
    tree: BackupTree,
    path: &'a str,
    offset: usize,
    buffer: Vec<u8>,
}
impl<'a, S> ChunkWriter<'a, S> {
    fn new(io: &'a mut S, tree: BackupTree, path: &'a str) -> Self {
        Self {
            io,
            tree,
            path,
            offset: 0,
            buffer: Vec::with_capacity(BACKUP_CHUNK_BYTES),
        }
    }
}
impl<S: BackupIo> Write for ChunkWriter<'_, S> {
    fn write(&mut self, input: &[u8]) -> io::Result<usize> {
        let n = input.len().min(BACKUP_CHUNK_BYTES - self.buffer.len());
        self.buffer.extend_from_slice(&input[..n]);
        if self.buffer.len() == BACKUP_CHUNK_BYTES {
            self.flush()?;
        }
        Ok(n)
    }
    fn flush(&mut self) -> io::Result<()> {
        if !self.buffer.is_empty() {
            self.io
                .append(self.tree, self.path, self.offset, &self.buffer)
                .map_err(io::Error::other)?;
            self.offset += self.buffer.len();
            self.buffer.clear();
        }
        Ok(())
    }
}

const BYTES_PER_MB: usize = 1_048_576;
const MIN_VISIBLE_MB_BYTES: usize = 10_486;

fn format_size_mb(bytes: usize) -> String {
    if bytes == 0 {
        return "0.00 MB".to_string();
    }
    if bytes < MIN_VISIBLE_MB_BYTES {
        return "< 0.01 MB".to_string();
    }
    let hundredths = ((bytes as u128) * 100 + (BYTES_PER_MB as u128) / 2) / (BYTES_PER_MB as u128);
    format!("{}.{:02} MB", hundredths / 100, hundredths % 100)
}

fn format_over_limit_mb(source_bytes: usize, limit_bytes: usize) -> String {
    let source = format_size_mb(source_bytes);
    let limit = format_size_mb(limit_bytes);
    if source == limit {
        format!("> {limit}")
    } else {
        source
    }
}

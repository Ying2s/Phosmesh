//! Checked, byte-preserving workspace archive; it does not claim contained journals are healthy.
use crate::{WorkspaceId, WorkspaceManifest, fingerprint, hex::encode};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
mod stream;
pub use stream::BackupStreamReceipt;

pub const MAX_BACKUP_ENTRIES: usize = 50_000;
pub const MAX_BACKUP_SOURCE_BYTES: usize = 64 * 1024 * 1024;
pub const MAX_BACKUP_BYTES: usize = 3 * MAX_BACKUP_SOURCE_BYTES;
pub const MAX_BACKUP_DEPTH: usize = 32;
pub const RESTORE_MARKER: &str = ".dian/restore-incomplete";

#[derive(Debug, thiserror::Error)]
pub enum BackupError {
    #[error("backup stream I/O failed: {0}")]
    Io(#[source] std::io::Error),
    #[error(transparent)]
    Core(#[from] crate::Error),
    #[error("invalid backup record: {0}")]
    Record(String),
    #[error("unsafe or unsupported backup path: {0}")]
    Path(String),
    #[error("backup has a duplicate or case-colliding path: {0}")]
    Duplicate(String),
    #[error("backup file checksum mismatch: {0}")]
    Checksum(String),
    #[error("backup parent directory is missing or is a file: {0}")]
    Parent(String),
    #[error("backup workspace identity does not match its manifest")]
    Workspace,
    #[error("backup {kind} exceeds limit {limit}")]
    Limit { kind: &'static str, limit: usize },
}
type Result<T> = std::result::Result<T, BackupError>;

/// None represents an actual directory; Some(empty) is an actual empty file.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct BackupEntry {
    path: String,
    contents: Option<Vec<u8>>,
}
impl BackupEntry {
    pub fn file(path: &str, contents: Vec<u8>) -> Result<Self> {
        checked_path(path)?;
        Ok(Self {
            path: path.into(),
            contents: Some(contents),
        })
    }
    pub fn directory(path: &str) -> Result<Self> {
        checked_path(path)?;
        Ok(Self {
            path: path.into(),
            contents: None,
        })
    }
    pub fn path(&self) -> &str {
        &self.path
    }
    pub fn contents(&self) -> Option<&[u8]> {
        self.contents.as_deref()
    }
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct WorkspaceBackup {
    workspace: WorkspaceId,
    entries: BTreeMap<String, BackupEntry>,
    source_bytes: usize,
}
#[derive(Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case", deny_unknown_fields)]
enum EntryWire {
    Directory {
        path: String,
    },
    File {
        path: String,
        hex: String,
        sha256: String,
    },
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Wire {
    schema: u32,
    workspace: WorkspaceId,
    entries: Vec<EntryWire>,
}
impl WorkspaceBackup {
    pub fn new(
        workspace: WorkspaceId,
        entries: impl IntoIterator<Item = BackupEntry>,
    ) -> Result<Self> {
        let mut all = BTreeMap::new();
        let mut folded = BTreeSet::new();
        let mut source_bytes = 0;
        for entry in entries {
            checked_path(&entry.path)?;
            if !folded.insert(entry.path.to_lowercase()) {
                return Err(BackupError::Duplicate(entry.path));
            }
            let length = entry.contents.as_ref().map_or(0, Vec::len);
            source_bytes = budget(
                source_bytes,
                length,
                MAX_BACKUP_SOURCE_BYTES,
                "source bytes",
            )?;
            budget(all.len(), 1, MAX_BACKUP_ENTRIES, "entry count")?;
            all.insert(entry.path.clone(), entry);
        }
        for entry in all.values() {
            if let Some((parent, _)) = entry.path.rsplit_once('/')
                && all.get(parent).is_none_or(|e| e.contents.is_some())
            {
                return Err(BackupError::Parent(entry.path.clone()));
            }
        }
        let manifest = all
            .get(".dian/workspace.json")
            .and_then(|e| e.contents.as_ref())
            .ok_or(BackupError::Workspace)?;
        let source =
            std::str::from_utf8(manifest).map_err(|e| BackupError::Record(e.to_string()))?;
        if WorkspaceManifest::parse(source)?.id() != workspace {
            return Err(BackupError::Workspace);
        }
        Ok(Self {
            workspace,
            entries: all,
            source_bytes,
        })
    }
    pub fn workspace_id(&self) -> WorkspaceId {
        self.workspace
    }
    pub fn entries(&self) -> impl Iterator<Item = &BackupEntry> {
        self.entries.values()
    }
    pub fn source_bytes(&self) -> usize {
        self.source_bytes
    }
    pub fn render(&self) -> Result<String> {
        let entries = self
            .entries
            .values()
            .map(|entry| match &entry.contents {
                Some(bytes) => EntryWire::File {
                    path: entry.path.clone(),
                    hex: encode(bytes),
                    sha256: fingerprint(bytes),
                },
                None => EntryWire::Directory {
                    path: entry.path.clone(),
                },
            })
            .collect();
        let source = serde_json::to_string(&Wire {
            schema: 1,
            workspace: self.workspace,
            entries,
        })
        .map_err(|e| BackupError::Record(e.to_string()))?;
        budget(0, source.len(), MAX_BACKUP_BYTES, "archive bytes")?;
        Ok(source)
    }
    pub fn parse(source: &str) -> Result<Self> {
        budget(0, source.len(), MAX_BACKUP_BYTES, "archive bytes")?;
        let wire: Wire =
            serde_json::from_str(source).map_err(|e| BackupError::Record(e.to_string()))?;
        Self::from_wire(wire)
    }
    fn from_wire(wire: Wire) -> Result<Self> {
        if wire.schema != 1 {
            return Err(crate::Error::Schema(wire.schema).into());
        }
        budget(0, wire.entries.len(), MAX_BACKUP_ENTRIES, "entry count")?;
        let mut entries = Vec::with_capacity(wire.entries.len());
        let mut total = 0;
        for entry in wire.entries {
            let checked = match entry {
                EntryWire::Directory { path } => BackupEntry::directory(&path)?,
                EntryWire::File { path, hex, sha256 } => {
                    total = budget(
                        total,
                        hex.len() / 2,
                        MAX_BACKUP_SOURCE_BYTES,
                        "source bytes",
                    )?;
                    let bytes = decode(&hex)?;
                    if fingerprint(&bytes) != sha256 {
                        return Err(BackupError::Checksum(path));
                    }
                    BackupEntry::file(&path, bytes)?
                }
            };
            entries.push(checked);
        }
        Self::new(wire.workspace, entries)
    }
}
fn budget(current: usize, extra: usize, limit: usize, kind: &'static str) -> Result<usize> {
    current
        .checked_add(extra)
        .filter(|value| *value <= limit)
        .ok_or(BackupError::Limit { kind, limit })
}
fn checked_path(path: &str) -> Result<()> {
    validate_workspace_relative_path(path, 1024, MAX_BACKUP_DEPTH)
}

pub(crate) fn validate_workspace_relative_path(
    path: &str,
    max_bytes: usize,
    max_depth: usize,
) -> Result<()> {
    let components: Vec<_> = path.split('/').collect();
    if path.is_empty()
        || path.len() > max_bytes
        || components.len() > max_depth
        || path
            .chars()
            .any(|c| c.is_control() || matches!(c, '\\' | ':' | '<' | '>' | '"' | '|' | '?' | '*'))
        || components.iter().any(|part| {
            part.is_empty()
                || matches!(*part, "." | "..")
                || part.ends_with(['.', ' '])
                || reserved_name(part)
        })
    {
        return Err(BackupError::Path(path.into()));
    }
    Ok(())
}
fn reserved_name(part: &str) -> bool {
    let stem = part
        .split_once('.')
        .map_or(part, |(stem, _)| stem)
        .to_ascii_uppercase();
    matches!(
        stem.as_str(),
        "CON"
            | "PRN"
            | "AUX"
            | "NUL"
            | "COM1"
            | "COM2"
            | "COM3"
            | "COM4"
            | "COM5"
            | "COM6"
            | "COM7"
            | "COM8"
            | "COM9"
            | "LPT1"
            | "LPT2"
            | "LPT3"
            | "LPT4"
            | "LPT5"
            | "LPT6"
            | "LPT7"
            | "LPT8"
            | "LPT9"
    )
}
fn decode(hex: &str) -> Result<Vec<u8>> {
    fn digit(value: u8) -> Result<u8> {
        match value {
            b'0'..=b'9' => Ok(value - b'0'),
            b'a'..=b'f' => Ok(value - b'a' + 10),
            _ => Err(BackupError::Record("invalid hex byte".into())),
        }
    }
    if !hex.len().is_multiple_of(2) {
        return Err(BackupError::Record("odd hex byte count".into()));
    }
    hex.as_bytes()
        .as_chunks::<2>()
        .0
        .iter()
        .map(|pair| Ok(digit(pair[0])? * 16 + digit(pair[1])?))
        .collect()
}

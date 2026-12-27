use crate::{Coordinator, DocumentPath, Error, WorkspaceIo, storage};
use dian_core::{Document, ModuleId, WorkspaceId, fingerprint};
use std::{
    collections::{BTreeMap, BTreeSet},
    sync::Arc,
};

pub const MAX_SCAN_DOCUMENTS: usize = 20_000;
pub const MAX_SCAN_SOURCE_BYTES: usize = 128 * 1024 * 1024;

/// Listing is complete or an error: implementations must not return a successful prefix.
pub trait ScanIo: WorkspaceIo {
    fn list_documents(&mut self) -> Result<Vec<DocumentPath>, Self::Error>;

    fn read_scanned_document(
        &mut self,
        path: &DocumentPath,
    ) -> Result<Option<String>, Self::Error> {
        self.read(path)
    }
}

#[derive(Clone, Debug)]
pub struct ScannedDocument {
    path: DocumentPath,
    source: Arc<str>,
    fingerprint: String,
    document: Arc<Document>,
}
impl ScannedDocument {
    pub fn path(&self) -> &DocumentPath {
        &self.path
    }
    pub fn source(&self) -> &str {
        &self.source
    }
    pub fn fingerprint(&self) -> &str {
        &self.fingerprint
    }
    pub fn document(&self) -> &Document {
        &self.document
    }
}

/// Disposable projection. Failed scans retain this value; they never construct empty notes.
#[derive(Clone, Debug)]
pub struct WorkspaceSnapshot {
    workspace: WorkspaceId,
    documents: Arc<BTreeMap<ModuleId, ScannedDocument>>,
}
impl WorkspaceSnapshot {
    pub fn empty(workspace: WorkspaceId) -> Self {
        Self {
            workspace,
            documents: Arc::default(),
        }
    }
    pub fn workspace_id(&self) -> WorkspaceId {
        self.workspace
    }
    pub fn documents(&self) -> &BTreeMap<ModuleId, ScannedDocument> {
        &self.documents
    }
    pub fn get(&self, module: ModuleId) -> Option<&ScannedDocument> {
        self.documents.get(&module)
    }
}

#[derive(Debug)]
pub enum ScanIssue<E> {
    Read {
        path: DocumentPath,
        source: E,
    },
    Parse {
        path: DocumentPath,
        source: dian_core::Error,
    },
    Vanished {
        path: DocumentPath,
    },
    DuplicatePath {
        path: DocumentPath,
    },
    DuplicateIdentity {
        id: ModuleId,
        paths: Vec<DocumentPath>,
    },
}

#[derive(Debug, Default)]
pub struct ScanChanges {
    pub added: BTreeSet<ModuleId>,
    pub modified: BTreeSet<ModuleId>,
    pub renamed: BTreeMap<ModuleId, (DocumentPath, DocumentPath)>,
    /// Retain the previous source for explicit delete/edit handling; do not delete graph facts.
    pub removed: BTreeMap<ModuleId, ScannedDocument>,
}

#[derive(Debug, Default)]
pub struct ScanStats {
    pub parsed: usize,
    pub reused: usize,
}

#[derive(Debug)]
pub enum ScanResult<E> {
    Published {
        snapshot: WorkspaceSnapshot,
        changes: ScanChanges,
        stats: ScanStats,
    },
    Rejected {
        retained: WorkspaceSnapshot,
        issues: Vec<ScanIssue<E>>,
    },
}

impl<S: ScanIo> Coordinator<S> {
    pub fn scan(
        &mut self,
        previous: &WorkspaceSnapshot,
    ) -> Result<ScanResult<S::Error>, Error<S::Error>> {
        if previous.workspace != self.workspace_id() {
            return Err(Error::WorkspaceMismatch {
                expected: self.workspace_id(),
                actual: previous.workspace,
            });
        }
        self.ensure_no_pending()?;
        let (documents, stats, issues) = self.inspect_documents(previous)?;
        // A transaction appearing while a platform scan is in progress invalidates publication.
        self.ensure_no_pending()?;
        if !issues.is_empty() {
            return Ok(ScanResult::Rejected {
                retained: previous.clone(),
                issues,
            });
        }
        let mut changes = ScanChanges::default();
        for (id, record) in &documents {
            if let Some(old) = previous.documents.get(id) {
                if old.path != record.path {
                    changes
                        .renamed
                        .insert(*id, (old.path.clone(), record.path.clone()));
                }
                if old.source != record.source {
                    changes.modified.insert(*id);
                }
            } else {
                changes.added.insert(*id);
            }
        }
        for (id, old) in previous.documents.iter() {
            if !documents.contains_key(id) {
                changes.removed.insert(*id, old.clone());
            }
        }
        Ok(ScanResult::Published {
            snapshot: WorkspaceSnapshot {
                workspace: previous.workspace,
                documents: Arc::new(documents),
            },
            changes,
            stats,
        })
    }
    /// Validate raw observations without publishing. Transaction executors may inspect their
    /// own pending intermediate state. Public scans guard publication on both sides.
    pub(crate) fn inspect_documents(
        &mut self,
        previous: &WorkspaceSnapshot,
    ) -> Result<DocumentInspection<S::Error>, Error<S::Error>> {
        let paths = storage(self.io.list_documents(), "list documents")?;
        if paths.len() > MAX_SCAN_DOCUMENTS {
            return Err(Error::ScanLimit {
                kind: "document count",
                limit: MAX_SCAN_DOCUMENTS,
            });
        }
        let by_path: BTreeMap<_, _> = previous
            .documents
            .values()
            .map(|record| (record.path(), record))
            .collect();
        let mut by_fingerprint = None;
        let mut documents = BTreeMap::new();
        let mut identities: BTreeMap<ModuleId, Vec<DocumentPath>> = BTreeMap::new();
        let mut seen = BTreeSet::new();
        let mut issues = Vec::new();
        let mut stats = ScanStats::default();
        let mut bytes = 0usize;
        for path in paths {
            if !seen.insert(path.clone()) {
                issues.push(ScanIssue::DuplicatePath { path });
                continue;
            }
            let source = match self.io.read_scanned_document(&path) {
                Ok(Some(source)) => source,
                Ok(None) => {
                    issues.push(ScanIssue::Vanished { path });
                    continue;
                }
                Err(source) => {
                    issues.push(ScanIssue::Read { path, source });
                    continue;
                }
            };
            bytes = bytes.checked_add(source.len()).ok_or(Error::ScanLimit {
                kind: "source bytes",
                limit: MAX_SCAN_SOURCE_BYTES,
            })?;
            if bytes > MAX_SCAN_SOURCE_BYTES {
                return Err(Error::ScanLimit {
                    kind: "source bytes",
                    limit: MAX_SCAN_SOURCE_BYTES,
                });
            }
            let record = if let Some(old) = by_path.get(&path).filter(|old| old.source() == source)
            {
                stats.reused += 1;
                (*old).clone()
            } else {
                let digest = fingerprint(source.as_bytes());
                let index = by_fingerprint.get_or_insert_with(|| {
                    let mut index: BTreeMap<&str, Vec<&ScannedDocument>> = BTreeMap::new();
                    for old in previous.documents.values() {
                        index.entry(old.fingerprint()).or_default().push(old);
                    }
                    index
                });
                match index
                    .get(digest.as_str())
                    .and_then(|candidates| candidates.iter().find(|old| old.source() == source))
                {
                    Some(old) => {
                        stats.reused += 1;
                        ScannedDocument {
                            path: path.clone(),
                            ..(**old).clone()
                        }
                    }
                    None => {
                        stats.parsed += 1;
                        let document = match Document::parse(&source) {
                            Ok(document) => document,
                            Err(source) => {
                                issues.push(ScanIssue::Parse { path, source });
                                continue;
                            }
                        };
                        ScannedDocument {
                            path: path.clone(),
                            source: Arc::from(source),
                            fingerprint: digest,
                            document: Arc::new(document),
                        }
                    }
                }
            };
            let id = record.document.id();
            identities.entry(id).or_default().push(path);
            documents.entry(id).or_insert(record);
        }
        for (id, paths) in identities {
            if paths.len() > 1 {
                issues.push(ScanIssue::DuplicateIdentity { id, paths });
            }
        }
        Ok((documents, stats, issues))
    }
}

type DocumentInspection<E> = (
    BTreeMap<ModuleId, ScannedDocument>,
    ScanStats,
    Vec<ScanIssue<E>>,
);

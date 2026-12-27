//! Host filesystem executor for cooperative workspace access, independent of Android.

use dian_application::{
    DocumentPath, MAX_TRANSACTION_BYTES, Replacement, TransactionRecord, WorkspaceIo,
};
use dian_core::{MAX_DOCUMENT_BYTES, OperationId, WorkspaceId};
use std::{
    fs::{self, File, OpenOptions, TryLockError},
    io::{self, Read, Write},
    path::{Path, PathBuf},
};

#[cfg(test)]
mod atomic_create_tests;
mod backup;
mod graph_store;
mod media;
mod recycle_store;
pub use backup::BackupReceipt;
mod mount;
mod resolution;
#[cfg(test)]
mod resolution_tests;
mod scan;
#[cfg(test)]
mod scan_tests;

#[derive(Debug, thiserror::Error)]
pub enum Error {
    #[error("workspace is locked")]
    Locked,
    #[error(transparent)]
    Backup(#[from] dian_core::BackupError),
    #[error("workspace changed during backup capture")]
    BackupChanged,
    #[error("workspace restore is incomplete: {0}")]
    RestoreIncomplete(PathBuf),
    #[error("{action} failed at {path}: {source}")]
    Io {
        action: &'static str,
        path: PathBuf,
        #[source]
        source: io::Error,
    },
    #[error("unsupported filesystem entry: {0}")]
    Entry(PathBuf),
    #[error("file exceeds {limit} bytes: {path}")]
    Limit { path: PathBuf, limit: usize },
    #[error("file is not UTF-8: {path}: {source}")]
    Encoding {
        path: PathBuf,
        #[source]
        source: std::string::FromUtf8Error,
    },
    #[error("journal changed unexpectedly: {0}")]
    JournalChanged(PathBuf),
    #[error(transparent)]
    Protocol(#[from] dian_application::ProtocolError),
    #[error(transparent)]
    Core(#[from] dian_core::Error),
    #[error("workspace manifest is missing")]
    MissingWorkspace,
    #[error("workspace already has an identity")]
    WorkspaceAlreadyExists,
    #[error("uninitialized workspace contains existing metadata: {0}")]
    UninitializedState(PathBuf),
    #[error("workspace identity changed: expected {expected}, found {actual}")]
    WorkspaceChanged {
        expected: WorkspaceId,
        actual: WorkspaceId,
    },
    #[error("scan {kind} exceeds limit {limit}")]
    ScanLimit { kind: &'static str, limit: usize },
    #[error("workspace path is not UTF-8: {0}")]
    PathEncoding(PathBuf),
    #[error("operation route mismatch: expected {expected}, received {actual}")]
    OperationRoute {
        expected: OperationId,
        actual: OperationId,
    },
}

/// Serializes cooperating host executors with a workspace file lock. External programs
/// do not necessarily honor this lock. Existing-file comparison + rename is not atomic CAS.
pub struct HostFs {
    root: PathBuf,
    metadata: PathBuf,
    _lock: File,
    workspace: WorkspaceId,
}

fn io_at<T>(result: io::Result<T>, action: &'static str, path: &Path) -> Result<T, Error> {
    result.map_err(|source| Error::Io {
        action,
        path: path.into(),
        source,
    })
}

fn sync_directory(path: &Path) -> Result<(), Error> {
    let directory = io_at(File::open(path), "open directory", path)?;
    io_at(directory.sync_all(), "sync directory", path)
}

fn directory(path: &Path) -> Result<(), Error> {
    let metadata = io_at(fs::symlink_metadata(path), "inspect directory", path)?;
    if !metadata.is_dir() || metadata.file_type().is_symlink() {
        return Err(Error::Entry(path.into()));
    }
    Ok(())
}

fn ensure_directory(path: &Path, parent: &Path) -> Result<(), Error> {
    match fs::create_dir(path) {
        Ok(()) => {
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                io_at(
                    fs::set_permissions(path, fs::Permissions::from_mode(0o700)),
                    "set directory permissions",
                    path,
                )?;
            }
            sync_directory(path)?;
            sync_directory(parent)?;
        }
        Err(error) if error.kind() == io::ErrorKind::AlreadyExists => directory(path)?,
        Err(source) => {
            return Err(Error::Io {
                action: "create directory",
                path: path.into(),
                source,
            });
        }
    }
    Ok(())
}

fn regular_file(path: &Path) -> Result<bool, Error> {
    match fs::symlink_metadata(path) {
        Ok(metadata) if metadata.is_file() && !metadata.file_type().is_symlink() => Ok(true),
        Ok(_) => Err(Error::Entry(path.into())),
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(false),
        Err(source) => Err(Error::Io {
            action: "inspect file",
            path: path.into(),
            source,
        }),
    }
}

fn read_file(
    path: &Path,
    parent: &Path,
    limit: usize,
    durable: bool,
) -> Result<Option<String>, Error> {
    if !regular_file(path)? {
        if durable {
            sync_directory(parent)?;
        }
        return Ok(None);
    }
    let mut file = match File::open(path) {
        Ok(file) => file,
        Err(error) if error.kind() == io::ErrorKind::NotFound => {
            if durable {
                sync_directory(parent)?;
            }
            return Ok(None);
        }
        Err(source) => {
            return Err(Error::Io {
                action: "open file",
                path: path.into(),
                source,
            });
        }
    };
    let mut bytes = Vec::new();
    io_at(
        (&mut file).take((limit + 1) as u64).read_to_end(&mut bytes),
        "read file",
        path,
    )?;
    if bytes.len() > limit {
        return Err(Error::Limit {
            path: path.into(),
            limit,
        });
    }
    let text = String::from_utf8(bytes).map_err(|source| Error::Encoding {
        path: path.into(),
        source,
    })?;
    if durable {
        io_at(file.sync_all(), "sync file", path)?;
        sync_directory(parent)?;
    }
    Ok(Some(text))
}

fn write_new(
    path: &Path,
    parent: &Path,
    contents: &str,
    permissions: Option<fs::Permissions>,
) -> Result<(), Error> {
    let mut file = io_at(
        OpenOptions::new().write(true).create_new(true).open(path),
        "create file",
        path,
    )?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        io_at(
            file.set_permissions(fs::Permissions::from_mode(0o600)),
            "set private permissions",
            path,
        )?;
    }
    if let Some(permissions) = permissions {
        io_at(
            file.set_permissions(permissions),
            "preserve document permissions",
            path,
        )?;
    }
    io_at(file.write_all(contents.as_bytes()), "write file", path)?;
    io_at(file.sync_all(), "sync file", path)?;
    sync_directory(parent)
}

fn prepared_path(path: &Path) -> PathBuf {
    let mut name = path.as_os_str().to_owned();
    name.push(".part");
    PathBuf::from(name)
}

fn publish_prepared(path: &Path, parent: &Path, prepared: &Path) -> Result<(), Error> {
    // A hard link atomically publishes a complete record without replacing an existing one.
    io_at(fs::hard_link(prepared, path), "publish journal", path)?;
    sync_directory(parent)?;
    io_at(
        fs::remove_file(prepared),
        "remove prepared journal link",
        prepared,
    )?;
    sync_directory(parent)
}

fn validate_journal(
    source: &str,
    workspace: WorkspaceId,
    operation: Option<OperationId>,
) -> Result<(), Error> {
    let transaction = TransactionRecord::parse_journal(source)?;
    if transaction.workspace_id() != workspace {
        return Err(Error::WorkspaceChanged {
            expected: workspace,
            actual: transaction.workspace_id(),
        });
    }
    if let Some(expected) = operation
        && transaction.operation() != expected
    {
        return Err(Error::OperationRoute {
            expected,
            actual: transaction.operation(),
        });
    }
    Ok(())
}

fn load_record(
    path: &Path,
    parent: &Path,
    workspace: WorkspaceId,
    operation: Option<OperationId>,
    recover: bool,
) -> Result<Option<String>, Error> {
    load_record_with(path, parent, MAX_TRANSACTION_BYTES, recover, |source| {
        validate_journal(source, workspace, operation)
    })
}

fn load_record_with(
    path: &Path,
    parent: &Path,
    limit: usize,
    recover: bool,
    validate: impl Fn(&str) -> Result<(), Error>,
) -> Result<Option<String>, Error> {
    let prepared = prepared_path(path);
    let published = read_file(path, parent, limit, true)?;
    let staged = read_file(&prepared, parent, limit, true)?;
    match (published, staged) {
        (Some(published), Some(staged)) => {
            if published != staged {
                return Err(Error::JournalChanged(prepared));
            }
            if recover {
                io_at(
                    fs::remove_file(&prepared),
                    "remove published journal link",
                    &prepared,
                )?;
                sync_directory(parent)?;
            }
            Ok(Some(published))
        }
        (None, Some(staged)) => {
            // Delegate format/identity authority to the portable owner before publication.
            // A partial/invalid record remains intact and blocks further writes explicitly.
            validate(&staged)?;
            if recover {
                publish_prepared(path, parent, &prepared)?;
            }
            Ok(Some(staged))
        }
        (published, None) => Ok(published),
    }
}

fn publish_new_record(path: &Path, parent: &Path, journal: &str) -> Result<(), Error> {
    let prepared = prepared_path(path);
    write_new(&prepared, parent, journal, None)?;
    publish_prepared(path, parent, &prepared)
}

fn create_document_link(scratch: &Path, path: &Path) -> Result<bool, Error> {
    match fs::hard_link(scratch, path) {
        Ok(()) => Ok(true),
        Err(error) if error.kind() == io::ErrorKind::AlreadyExists => Ok(false),
        Err(source) => Err(Error::Io {
            action: "create document link",
            path: path.into(),
            source,
        }),
    }
}

impl HostFs {
    /// The selected root must already exist. Ancestor renames/symlink races by hostile processes
    /// are outside this host harness's cooperative access contract.
    fn acquire(root: &Path, workspace: WorkspaceId) -> Result<Self, Error> {
        let root = io_at(fs::canonicalize(root), "resolve workspace", root)?;
        directory(&root)?;
        let metadata = root.join(".dian");
        ensure_directory(&metadata, &root)?;
        let lock_path = metadata.join("lock");
        regular_file(&lock_path)?;
        let lock = io_at(
            OpenOptions::new()
                .read(true)
                .write(true)
                .create(true)
                .truncate(false)
                .open(&lock_path),
            "open lock",
            &lock_path,
        )?;
        match lock.try_lock() {
            Ok(()) => {}
            Err(TryLockError::WouldBlock) => return Err(Error::Locked),
            Err(TryLockError::Error(source)) => {
                return Err(Error::Io {
                    action: "lock workspace",
                    path: lock_path,
                    source,
                });
            }
        }
        ensure_directory(&metadata.join("completed"), &metadata)?;
        ensure_directory(&metadata.join("superseded"), &metadata)?;
        Ok(Self {
            root,
            metadata,
            _lock: lock,
            workspace,
        })
    }

    fn replace_file(
        &mut self,
        path: PathBuf,
        parent: PathBuf,
        expected: Option<&str>,
        proposed: &str,
        limit: usize,
    ) -> Result<Replacement, Error> {
        let permissions = if regular_file(&path)? {
            Some(io_at(fs::metadata(&path), "read document permissions", &path)?.permissions())
        } else {
            None
        };
        let scratch = self.metadata.join("replacement.tmp");
        // Never truncate a stale scratch inode: a crash during exclusive creation may have
        // left it hard-linked to the destination. The durable journal retains both versions.
        if regular_file(&scratch)? {
            io_at(
                fs::remove_file(&scratch),
                "remove old scratch link",
                &scratch,
            )?;
            sync_directory(&self.metadata)?;
        }
        write_new(&scratch, &self.metadata, proposed, permissions)?;
        self.check_workspace()?;
        let observed = read_file(&path, &parent, limit, false)?;
        if observed.as_deref() != expected {
            return Ok(Replacement::Changed { observed });
        }
        if expected.is_none() {
            if !create_document_link(&scratch, &path)? {
                return Ok(Replacement::Changed {
                    observed: read_file(&path, &parent, limit, false)?,
                });
            }
            sync_directory(&parent)?;
            io_at(fs::remove_file(&scratch), "remove scratch link", &scratch)?;
        } else {
            io_at(fs::rename(&scratch, &path), "replace document", &path)?;
            sync_directory(&parent)?;
        }
        sync_directory(&self.metadata)?;
        Ok(Replacement::Written)
    }

    fn document_path(&self, target: &DocumentPath) -> Result<(PathBuf, PathBuf), Error> {
        let mut at = self.root.clone();
        let mut parts = target.as_str().split('/').peekable();
        while let Some(part) = parts.next() {
            at.push(part);
            if parts.peek().is_some() {
                directory(&at)?;
            }
        }
        let parent = at
            .parent()
            .ok_or_else(|| Error::Entry(at.clone()))?
            .to_owned();
        regular_file(&at)?;
        Ok((at, parent))
    }
}

impl WorkspaceIo for HostFs {
    type Error = Error;
    fn workspace_id(&self) -> WorkspaceId {
        self.workspace
    }

    fn pending_for_read(&mut self) -> Result<Option<String>, Error> {
        self.check_workspace()?;
        self.load_pending(false)
    }

    fn pending(&mut self) -> Result<Option<String>, Error> {
        self.check_workspace()?;
        self.load_pending(true)
    }

    fn completed(&mut self, operation: OperationId) -> Result<Option<String>, Error> {
        self.completed_record(operation, true)
    }

    fn stage(&mut self, journal: &str) -> Result<(), Error> {
        self.check_workspace()?;
        validate_journal(journal, self.workspace, None)?;
        let transaction = TransactionRecord::parse_journal(journal)?;
        if transaction.supersedes().is_some() {
            return Err(Error::JournalChanged(self.metadata.join("pending.jsonl")));
        }
        publish_new_record(
            &self.metadata.join("pending.jsonl"),
            &self.metadata,
            journal,
        )
    }

    fn superseded(&mut self, operation: OperationId) -> Result<Option<String>, Error> {
        self.superseded_record(operation, true)
    }

    fn supersede_pending(&mut self, expected: &str, successor: &str) -> Result<(), Error> {
        self.prepare_supersession(expected, successor)?;
        if self.pending()?.as_deref() != Some(successor) {
            return Err(Error::JournalChanged(self.metadata.join("pending.jsonl")));
        }
        Ok(())
    }

    fn read(&mut self, target: &DocumentPath) -> Result<Option<String>, Error> {
        self.check_workspace()?;
        let (path, parent) = self.document_path(target)?;
        read_file(&path, &parent, MAX_DOCUMENT_BYTES, false)
    }

    fn replace(
        &mut self,
        target: &DocumentPath,
        expected: Option<&str>,
        proposed: &str,
    ) -> Result<Replacement, Error> {
        self.check_workspace()?;
        let (path, parent) = self.document_path(target)?;
        self.replace_file(path, parent, expected, proposed, MAX_DOCUMENT_BYTES)
    }

    fn sync_document(&mut self, target: &DocumentPath) -> Result<(), Error> {
        self.check_workspace()?;
        let (path, parent) = self.document_path(target)?;
        let file = io_at(File::open(&path), "open document for sync", &path)?;
        io_at(file.sync_all(), "sync document", &path)?;
        sync_directory(&parent)
    }

    fn record_completed(&mut self, operation: OperationId, journal: &str) -> Result<(), Error> {
        self.check_workspace()?;
        let parent = self.metadata.join("completed");
        let path = parent.join(format!("{operation}.jsonl"));
        if let Some(existing) = load_record(&path, &parent, self.workspace, Some(operation), true)?
        {
            return if existing == journal {
                Ok(())
            } else {
                Err(Error::JournalChanged(path))
            };
        }
        validate_journal(journal, self.workspace, Some(operation))?;
        publish_new_record(&path, &parent, journal)
    }

    fn clear_pending(&mut self, expected_journal: &str) -> Result<(), Error> {
        self.check_workspace()?;
        let path = self.metadata.join("pending.jsonl");
        if self.pending()?.as_deref() != Some(expected_journal) {
            return Err(Error::JournalChanged(path));
        }
        io_at(fs::remove_file(&path), "remove completed journal", &path)?;
        sync_directory(&self.metadata)
    }
}

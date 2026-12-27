use super::{Error, HostFs, directory, io_at, regular_file, sync_directory};
use dian_core::{
    BackupEntry, MAX_BACKUP_BYTES, MAX_BACKUP_ENTRIES, MAX_BACKUP_SOURCE_BYTES, RESTORE_MARKER,
    WorkspaceBackup, WorkspaceId, fingerprint,
};
use std::{
    fs::{self, File},
    io::{Read, Write},
    path::Path,
};

#[derive(Debug)]
pub struct BackupReceipt {
    pub workspace: WorkspaceId,
    pub sha256: String,
    pub entries: usize,
    pub source_bytes: usize,
}
impl BackupReceipt {
    fn new(backup: &WorkspaceBackup, source: &[u8]) -> Self {
        Self {
            workspace: backup.workspace_id(),
            sha256: fingerprint(source),
            entries: backup.entries().count(),
            source_bytes: backup.source_bytes(),
        }
    }
}
impl HostFs {
    /// Cooperative writers are excluded by this handle's workspace lock. Two complete byte
    /// scans detect external changes; this is not an atomic snapshot of noncooperating writes.
    pub fn export_backup(&mut self, destination: &Path) -> Result<BackupReceipt, Error> {
        self.export_backup_with(destination, |_| Ok(()))
    }
    fn export_backup_with(
        &mut self,
        destination: &Path,
        between_scans: impl FnOnce(&Path) -> Result<(), Error>,
    ) -> Result<BackupReceipt, Error> {
        self.check_workspace()?;
        let parent = destination
            .parent()
            .ok_or_else(|| Error::Entry(destination.into()))?;
        directory(parent)?;
        let parent = io_at(fs::canonicalize(parent), "resolve backup parent", parent)?;
        if parent.starts_with(&self.root) {
            return Err(Error::Entry(destination.into()));
        }
        let first = self.capture_backup()?;
        between_scans(&self.root)?;
        let second = self.capture_backup()?;
        self.check_workspace()?;
        if first != second {
            return Err(Error::BackupChanged);
        }
        let source = first.render()?;
        write_new(destination, source.as_bytes())?;
        sync_directory(&parent)?;
        let observed = read_bytes(destination, MAX_BACKUP_BYTES)?;
        if observed != source.as_bytes() {
            return Err(Error::BackupChanged);
        }
        WorkspaceBackup::parse(&source)?;
        Ok(BackupReceipt::new(&first, source.as_bytes()))
    }
    fn capture_backup(&self) -> Result<WorkspaceBackup, Error> {
        let mut entries = Vec::new();
        let mut bytes = 0;
        walk(&self.root, &self.root, &mut entries, &mut bytes, false)?;
        Ok(WorkspaceBackup::new(self.workspace, entries)?)
    }
    /// Restore only to a new directory. An incomplete marker blocks host/Android mounting
    /// until every archived file/directory is read back and durably synchronized.
    pub fn restore_backup(source: &Path, destination: &Path) -> Result<BackupReceipt, Error> {
        Self::restore_backup_with(source, destination, || Ok(()))
    }
    fn restore_backup_with(
        source: &Path,
        destination: &Path,
        mut after_durable_step: impl FnMut() -> Result<(), Error>,
    ) -> Result<BackupReceipt, Error> {
        let bytes = read_bytes(source, MAX_BACKUP_BYTES)?;
        let text = std::str::from_utf8(&bytes)
            .map_err(|e| dian_core::BackupError::Record(e.to_string()))?;
        let backup = WorkspaceBackup::parse(text)?;
        if backup.entries().any(|e| e.path() == RESTORE_MARKER) {
            return Err(Error::RestoreIncomplete(destination.join(RESTORE_MARKER)));
        }
        let parent = destination
            .parent()
            .ok_or_else(|| Error::Entry(destination.into()))?;
        directory(parent)?;
        reject_workspace_parent(parent)?;
        io_at(
            fs::create_dir(destination),
            "create exclusive restore directory",
            destination,
        )?;
        sync_directory(parent)?;
        let metadata = destination.join(".dian");
        io_at(
            fs::create_dir(&metadata),
            "create restore metadata directory",
            &metadata,
        )?;
        sync_directory(destination)?;
        let marker = destination.join(RESTORE_MARKER);
        let receipt = BackupReceipt::new(&backup, &bytes);
        write_new(&marker, receipt.sha256.as_bytes())?;
        sync_directory(&metadata)?;
        after_durable_step()?;
        for entry in backup.entries() {
            let path = destination.join(entry.path());
            if let Some(contents) = entry.contents() {
                write_new(&path, contents)?;
                let observed = read_bytes(&path, MAX_BACKUP_SOURCE_BYTES)?;
                if observed != contents {
                    return Err(Error::BackupChanged);
                }
            } else if entry.path() != ".dian" {
                io_at(fs::create_dir(&path), "create restore directory", &path)?;
                sync_directory(&path)?;
            }
            let entry_parent = path.parent().ok_or_else(|| Error::Entry(path.clone()))?;
            sync_directory(entry_parent)?;
            after_durable_step()?;
        }
        // A fresh listing must match the entire archive, including empty directories.
        let mut restored = Vec::new();
        let mut size = 0;
        walk(destination, destination, &mut restored, &mut size, true)?;
        if WorkspaceBackup::new(backup.workspace_id(), restored)? != backup {
            return Err(Error::BackupChanged);
        }
        if read_bytes(&marker, MAX_BACKUP_SOURCE_BYTES)? != receipt.sha256.as_bytes() {
            return Err(Error::BackupChanged);
        }
        after_durable_step()?;
        io_at(
            fs::remove_file(&marker),
            "clear verified restore marker",
            &marker,
        )?;
        sync_directory(&metadata)?;
        sync_directory(destination)?;
        sync_directory(parent)?;
        Ok(receipt)
    }
}
fn reject_workspace_parent(parent: &Path) -> Result<(), Error> {
    let parent = io_at(fs::canonicalize(parent), "resolve restore parent", parent)?;
    for ancestor in parent.ancestors() {
        let manifest = ancestor.join(".dian/workspace.json");
        match fs::symlink_metadata(&manifest) {
            Ok(_) => return Err(Error::Entry(parent)),
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
            Err(source) => {
                return Err(Error::Io {
                    action: "inspect restore ancestor",
                    path: manifest,
                    source,
                });
            }
        }
    }
    Ok(())
}
fn read_bytes(path: &Path, limit: usize) -> Result<Vec<u8>, Error> {
    if !regular_file(path)? {
        return Err(Error::Entry(path.into()));
    }
    let file = io_at(File::open(path), "open backup resource", path)?;
    let mut bytes = Vec::new();
    io_at(
        file.take((limit as u64) + 1).read_to_end(&mut bytes),
        "read backup resource",
        path,
    )?;
    if bytes.len() > limit {
        return Err(Error::Limit {
            path: path.into(),
            limit,
        });
    }
    Ok(bytes)
}
fn write_new(path: &Path, bytes: &[u8]) -> Result<(), Error> {
    let mut file = io_at(
        File::create_new(path),
        "create exclusive backup resource",
        path,
    )?;
    io_at(file.write_all(bytes), "write backup resource", path)?;
    io_at(file.sync_all(), "sync backup resource", path)
}
fn walk(
    root: &Path,
    at: &Path,
    entries: &mut Vec<BackupEntry>,
    size: &mut usize,
    skip_restore_marker: bool,
) -> Result<(), Error> {
    directory(at)?;
    let mut children = io_at(fs::read_dir(at), "list backup directory", at)?
        .collect::<Result<Vec<_>, _>>()
        .map_err(|source| Error::Io {
            action: "read backup directory entry",
            path: at.into(),
            source,
        })?;
    children.sort_by_key(|entry| entry.file_name());
    for child in children {
        let path = child.path();
        let relative = path
            .strip_prefix(root)
            .map_err(|_| Error::Entry(path.clone()))?;
        let name = relative
            .to_str()
            .ok_or_else(|| Error::PathEncoding(path.clone()))?;
        let name = name.replace(std::path::MAIN_SEPARATOR, "/");
        if skip_restore_marker && name == RESTORE_MARKER {
            continue;
        }
        let metadata = io_at(fs::symlink_metadata(&path), "inspect backup entry", &path)?;
        if entries.len() >= MAX_BACKUP_ENTRIES {
            return Err(dian_core::BackupError::Limit {
                kind: "entry count",
                limit: MAX_BACKUP_ENTRIES,
            }
            .into());
        }
        // symlink_metadata never follows links. Its file/directory predicates exclude
        // symlinks and special entries; BackupEntry validates path depth before descent.
        if metadata.is_dir() {
            entries.push(BackupEntry::directory(&name)?);
            walk(root, &path, entries, size, skip_restore_marker)?;
        } else if metadata.is_file() {
            let bytes = read_bytes(&path, MAX_BACKUP_SOURCE_BYTES - *size)?;
            *size += bytes.len();
            entries.push(BackupEntry::file(&name, bytes)?);
        } else {
            return Err(Error::Entry(path));
        }
    }
    Ok(())
}

#[cfg(test)]
#[path = "backup_tests.rs"]
mod tests;

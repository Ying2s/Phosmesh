//! Host filesystem implementation of controlled workspace binary asset storage.
use crate::{Error, HostFs, directory, ensure_directory, io_at, regular_file, sync_directory};
use dian_application::{AssetEntry, AssetIo};
use dian_core::{
    AssetPath, MAX_BACKUP_DEPTH, MAX_MANAGED_ASSETS, MAX_VIDEO_DESCRIPTOR_BYTES, OperationId,
    fingerprint,
};
use std::{
    fs::{self, File, OpenOptions},
    io::{self, Read, Write},
    path::{Path, PathBuf},
};

fn is_temp_stage_file(name: &str) -> bool {
    name.starts_with(".dian-asset-") && name.ends_with(".tmp")
}

fn read_binary_file(path: &Path, limit: usize) -> Result<Option<Vec<u8>>, Error> {
    if !regular_file(path)? {
        return Ok(None);
    }
    let file = match File::open(path) {
        Ok(file) => file,
        Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(None),
        Err(source) => {
            return Err(Error::Io {
                action: "open asset file",
                path: path.into(),
                source,
            });
        }
    };
    let mut bytes = Vec::new();
    io_at(
        file.take((limit as u64).saturating_add(1))
            .read_to_end(&mut bytes),
        "read asset file",
        path,
    )?;
    if bytes.len() > limit {
        return Err(Error::Limit {
            path: path.into(),
            limit,
        });
    }
    Ok(Some(bytes))
}

fn write_binary_new(path: &Path, bytes: &[u8]) -> Result<(), Error> {
    let mut file = io_at(
        OpenOptions::new().write(true).create_new(true).open(path),
        "create staged asset file",
        path,
    )?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        io_at(
            file.set_permissions(fs::Permissions::from_mode(0o600)),
            "set asset permissions",
            path,
        )?;
    }
    io_at(file.write_all(bytes), "write staged asset file", path)?;
    io_at(file.sync_all(), "sync staged asset file", path)
}

impl HostFs {
    fn resolve_existing_asset(
        &self,
        target: &AssetPath,
    ) -> Result<Option<(PathBuf, PathBuf)>, Error> {
        let mut at = self.root.clone();
        let mut parts = target.as_str().split('/').peekable();
        while let Some(part) = parts.next() {
            at.push(part);
            if parts.peek().is_some() {
                match fs::symlink_metadata(&at) {
                    Ok(meta) if meta.is_dir() && !meta.file_type().is_symlink() => {}
                    Ok(_) => return Err(Error::Entry(at)),
                    Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(None),
                    Err(source) => {
                        return Err(Error::Io {
                            action: "inspect asset directory",
                            path: at,
                            source,
                        });
                    }
                }
            }
        }
        if !regular_file(&at)? {
            return Ok(None);
        }
        let parent = at
            .parent()
            .ok_or_else(|| Error::Entry(at.clone()))?
            .to_owned();
        Ok(Some((at, parent)))
    }

    fn resolve_writable_asset(&self, target: &AssetPath) -> Result<(PathBuf, PathBuf), Error> {
        let mut at = self.root.clone();
        let mut parts = target.as_str().split('/').peekable();
        while let Some(part) = parts.next() {
            let prev = at.clone();
            at.push(part);
            if parts.peek().is_some() {
                ensure_directory(&at, &prev)?;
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

impl AssetIo for HostFs {
    fn list_assets(&mut self) -> Result<Vec<AssetEntry>, Error> {
        self.check_workspace()?;
        let assets_root = self.root.join(dian_core::ASSETS_DIR);
        match fs::symlink_metadata(&assets_root) {
            Ok(_) => directory(&assets_root)?,
            Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(Vec::new()),
            Err(source) => {
                return Err(Error::Io {
                    action: "inspect assets directory",
                    path: assets_root,
                    source,
                });
            }
        }
        let mut stack = vec![(assets_root, dian_core::ASSETS_DIR.to_owned(), 1usize)];
        let mut entries = Vec::new();
        while let Some((dir, prefix, depth)) = stack.pop() {
            directory(&dir)?;
            for item in io_at(fs::read_dir(&dir), "list assets directory", &dir)? {
                let item = io_at(item, "read asset directory entry", &dir)?;
                let name = item
                    .file_name()
                    .to_str()
                    .ok_or_else(|| Error::PathEncoding(item.path()))?
                    .to_owned();
                let path = item.path();
                let metadata = io_at(fs::symlink_metadata(&path), "inspect asset entry", &path)?;
                if metadata.file_type().is_symlink() {
                    return Err(Error::Entry(path));
                }
                let relative = format!("{prefix}/{name}");
                if metadata.is_dir() {
                    if depth >= MAX_BACKUP_DEPTH {
                        return Err(Error::ScanLimit {
                            kind: "asset directory depth",
                            limit: MAX_BACKUP_DEPTH,
                        });
                    }
                    stack.push((path, relative, depth + 1));
                } else if metadata.is_file() {
                    if is_temp_stage_file(&name) {
                        continue;
                    }
                    if entries.len() >= MAX_MANAGED_ASSETS {
                        return Err(Error::ScanLimit {
                            kind: "managed assets",
                            limit: MAX_MANAGED_ASSETS,
                        });
                    }
                    let bytes = usize::try_from(metadata.len()).map_err(|_| Error::Limit {
                        path: path.clone(),
                        limit: usize::MAX,
                    })?;
                    entries.push(AssetEntry {
                        path: relative,
                        bytes,
                    });
                } else {
                    return Err(Error::Entry(path));
                }
            }
        }
        self.check_workspace()?;
        entries.sort_by(|a, b| a.path.cmp(&b.path));
        Ok(entries)
    }

    fn read_asset(&mut self, path: &AssetPath, limit: usize) -> Result<Option<Vec<u8>>, Error> {
        self.check_workspace()?;
        let Some((file_path, _)) = self.resolve_existing_asset(path)? else {
            return Ok(None);
        };
        read_binary_file(&file_path, limit)
    }

    fn create_asset(&mut self, path: &AssetPath, bytes: &[u8]) -> Result<(), Error> {
        self.check_workspace()?;
        let (dest, parent) = self.resolve_writable_asset(path)?;
        let stage = parent.join(format!(".dian-asset-{}.tmp", OperationId::new()));
        if let Err(error) = write_binary_new(&stage, bytes) {
            let _ = fs::remove_file(&stage);
            return Err(error);
        }
        self.check_workspace().inspect_err(|_| {
            let _ = fs::remove_file(&stage);
        })?;
        if let Err(source) = fs::hard_link(&stage, &dest) {
            let _ = fs::remove_file(&stage);
            return Err(Error::Io {
                action: "publish exclusive asset",
                path: dest,
                source,
            });
        }
        let _ = fs::remove_file(&stage);
        sync_directory(&parent)?;
        let readback = read_binary_file(&dest, bytes.len())?;
        if readback.as_deref() != Some(bytes)
            || readback
                .as_deref()
                .is_none_or(|b| fingerprint(b) != fingerprint(bytes))
        {
            return Err(Error::JournalChanged(dest));
        }
        Ok(())
    }

    fn replace_asset(
        &mut self,
        path: &AssetPath,
        expected: &[u8],
        proposed: &[u8],
    ) -> Result<bool, Error> {
        self.check_workspace()?;
        let Some((dest, parent)) = self.resolve_existing_asset(path)? else {
            return Ok(false);
        };
        let limit = expected.len().max(MAX_VIDEO_DESCRIPTOR_BYTES);
        if read_binary_file(&dest, limit)?.as_deref() != Some(expected) {
            return Ok(false);
        }
        let stage = parent.join(format!(".dian-asset-{}.tmp", OperationId::new()));
        if let Err(error) = write_binary_new(&stage, proposed) {
            let _ = fs::remove_file(&stage);
            return Err(error);
        }
        self.check_workspace().inspect_err(|_| {
            let _ = fs::remove_file(&stage);
        })?;
        if read_binary_file(&dest, limit)?.as_deref() != Some(expected) {
            let _ = fs::remove_file(&stage);
            return Ok(false);
        }
        if let Err(source) = fs::rename(&stage, &dest) {
            let _ = fs::remove_file(&stage);
            return Err(Error::Io {
                action: "replace asset",
                path: dest,
                source,
            });
        }
        sync_directory(&parent)?;
        let readback = read_binary_file(&dest, proposed.len())?;
        if readback.as_deref() != Some(proposed) {
            return Err(Error::JournalChanged(dest));
        }
        Ok(true)
    }

    fn remove_asset(
        &mut self,
        path: &AssetPath,
        expected_sha256: &str,
        expected_len: usize,
    ) -> Result<bool, Error> {
        self.check_workspace()?;
        let Some((dest, parent)) = self.resolve_existing_asset(path)? else {
            return Ok(false);
        };
        let file = match File::open(&dest) {
            Ok(file) => file,
            Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(false),
            Err(source) => {
                return Err(Error::Io {
                    action: "open asset for guarded removal",
                    path: dest,
                    source,
                });
            }
        };
        let mut observed = Vec::new();
        io_at(
            file.take((expected_len as u64).saturating_add(1))
                .read_to_end(&mut observed),
            "verify asset before removal",
            &dest,
        )?;
        if observed.len() != expected_len || fingerprint(&observed) != expected_sha256 {
            return Ok(false);
        }
        match fs::remove_file(&dest) {
            Ok(()) => {}
            Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(false),
            Err(source) => {
                return Err(Error::Io {
                    action: "remove guarded asset",
                    path: dest,
                    source,
                });
            }
        }
        sync_directory(&parent)?;
        Ok(true)
    }
}

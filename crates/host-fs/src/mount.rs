use super::{
    Error, HostFs, directory, io_at, load_record_with, prepared_path, publish_new_record, read_file,
};
use dian_core::{MAX_WORKSPACE_BYTES, WorkspaceId, WorkspaceManifest};
use std::{fs, path::Path};

fn candidate(metadata: &Path) -> Result<WorkspaceManifest, Error> {
    directory(metadata)?;
    if super::regular_file(&metadata.join("restore-incomplete"))? {
        return Err(Error::RestoreIncomplete(
            metadata.join("restore-incomplete"),
        ));
    }
    let path = metadata.join("workspace.json");
    let published = read_file(&path, metadata, MAX_WORKSPACE_BYTES, false)?;
    let staged = read_file(&prepared_path(&path), metadata, MAX_WORKSPACE_BYTES, false)?;
    let source = published
        .as_ref()
        .or(staged.as_ref())
        .ok_or(Error::MissingWorkspace)?;
    let manifest = WorkspaceManifest::parse(source)?;
    if let (Some(published), Some(staged)) = (&published, &staged)
        && published != staged
    {
        return Err(Error::JournalChanged(prepared_path(&path)));
    }
    Ok(manifest)
}

fn unused_metadata(metadata: &Path) -> Result<(), Error> {
    let entries = match fs::read_dir(metadata) {
        Ok(entries) => entries,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(()),
        Err(source) => {
            return Err(Error::Io {
                action: "inspect workspace metadata",
                path: metadata.into(),
                source,
            });
        }
    };
    directory(metadata)?;
    for entry in entries {
        let entry = io_at(entry, "read workspace metadata entry", metadata)?;
        if matches!(
            entry.file_name().to_str(),
            Some("workspace.json" | "workspace.json.part")
        ) {
            return Err(Error::WorkspaceAlreadyExists);
        }
        match entry.file_name().to_str() {
            Some("lock") => {}
            Some("completed" | "superseded") => {
                directory(&entry.path())?;
                if let Some(child) = io_at(
                    fs::read_dir(entry.path()),
                    "inspect existing records",
                    &entry.path(),
                )?
                .next()
                {
                    let child = io_at(child, "read existing record", &entry.path())?;
                    return Err(Error::UninitializedState(child.path()));
                }
            }
            _ => return Err(Error::UninitializedState(entry.path())),
        }
    }
    Ok(())
}

impl HostFs {
    /// Explicit initialization. Existing or legacy metadata is never silently adopted.
    pub fn create(root: &Path) -> Result<Self, Error> {
        let root = io_at(fs::canonicalize(root), "resolve workspace", root)?;
        directory(&root)?;
        unused_metadata(&root.join(".dian"))?;
        let manifest = WorkspaceManifest::new();
        let host = Self::acquire(&root, manifest.id())?;
        unused_metadata(&host.metadata)?;
        publish_new_record(
            &host.metadata.join("workspace.json"),
            &host.metadata,
            &manifest.render()?,
        )?;
        host.check_workspace()?;
        Ok(host)
    }

    /// A valid existing/prepared manifest is required before any lock or namespace creation.
    pub fn open(root: &Path) -> Result<Self, Error> {
        let root = io_at(fs::canonicalize(root), "resolve workspace", root)?;
        directory(&root)?;
        let expected = candidate(&root.join(".dian"))?;
        let host = Self::acquire(&root, expected.id())?;
        host.check_workspace()?;
        let source = load_record_with(
            &host.metadata.join("workspace.json"),
            &host.metadata,
            MAX_WORKSPACE_BYTES,
            true,
            |source| {
                let manifest = WorkspaceManifest::parse(source)?;
                host.check_identity(manifest.id())
            },
        )?
        .ok_or(Error::MissingWorkspace)?;
        host.check_identity(WorkspaceManifest::parse(&source)?.id())?;
        Ok(host)
    }

    pub fn workspace_id(&self) -> WorkspaceId {
        self.workspace
    }

    fn check_identity(&self, actual: WorkspaceId) -> Result<(), Error> {
        if self.workspace != actual {
            return Err(Error::WorkspaceChanged {
                expected: self.workspace,
                actual,
            });
        }
        Ok(())
    }

    pub(super) fn check_workspace(&self) -> Result<(), Error> {
        self.check_identity(candidate(&self.metadata)?.id())
    }
}

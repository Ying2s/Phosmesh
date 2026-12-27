use crate::{
    Error, HostFs, directory, ensure_directory, io_at, read_file, regular_file, sync_directory,
};
use dian_application::{RecycleIo, RecycleResource, Replacement};
use std::{fs, path::PathBuf};

impl HostFs {
    fn recycle_path(&self, resource: &RecycleResource) -> Result<(PathBuf, PathBuf), Error> {
        match resource {
            RecycleResource::Document(path) => self.document_path(path),
            RecycleResource::Archive(operation) => {
                let parent = self.metadata.join("trash");
                // A missing trash directory is normal before the first removal. It is
                // created durably only when writing, not while reviewing a plan.
                match fs::symlink_metadata(&parent) {
                    Ok(_) => directory(&parent)?,
                    Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
                    Err(source) => {
                        return Err(Error::Io {
                            action: "inspect trash directory",
                            path: parent,
                            source,
                        });
                    }
                }
                Ok((parent.join(format!("{operation}.json")), parent))
            }
            RecycleResource::Graph | RecycleResource::Catalog => {
                let name = if matches!(resource, RecycleResource::Graph) {
                    "graph.json"
                } else {
                    "trash-index.json"
                };
                Ok((self.metadata.join(name), self.metadata.clone()))
            }
        }
    }
}
impl RecycleIo for HostFs {
    fn read_recycle(&mut self, resource: &RecycleResource) -> Result<Option<String>, Error> {
        self.check_workspace()?;
        let (path, parent) = self.recycle_path(resource)?;
        read_file(&path, &parent, resource.byte_limit(), false)
    }
    fn change_recycle(
        &mut self,
        resource: &RecycleResource,
        expected: Option<&str>,
        proposed: Option<&str>,
    ) -> Result<Replacement, Error> {
        self.check_workspace()?;
        let (path, parent) = self.recycle_path(resource)?;
        if let Some(proposed) = proposed {
            if matches!(resource, RecycleResource::Archive(_)) {
                ensure_directory(&parent, &self.metadata)?;
            }
            return self.replace_file(path, parent, expected, proposed, resource.byte_limit());
        }
        let observed = read_file(&path, &parent, resource.byte_limit(), false)?;
        if observed.as_deref() != expected {
            return Ok(Replacement::Changed { observed });
        }
        if expected.is_some() {
            io_at(fs::remove_file(&path), "remove recycled document", &path)?;
        }
        sync_directory(&parent)?;
        Ok(Replacement::Written)
    }
    fn sync_recycle(&mut self, resource: &RecycleResource) -> Result<(), Error> {
        self.check_workspace()?;
        let (path, parent) = self.recycle_path(resource)?;
        if regular_file(&path)? {
            let file = io_at(
                fs::File::open(&path),
                "open recycle resource for sync",
                &path,
            )?;
            io_at(file.sync_all(), "sync recycle resource", &path)?;
        }
        sync_directory(&parent)
    }
}

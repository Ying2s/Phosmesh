use super::{Error, HostFs, directory, io_at};
use dian_application::{DocumentPath, MAX_SCAN_DOCUMENTS, ScanIo};
use std::fs;

const MAX_SCAN_ENTRIES: usize = 100_000;

#[derive(Default)]
pub(super) struct EnumerationBudget {
    entries: usize,
    documents: usize,
}

impl EnumerationBudget {
    pub(super) fn entry(&mut self) -> Result<(), Error> {
        self.entries += 1;
        if self.entries > MAX_SCAN_ENTRIES {
            return Err(Error::ScanLimit {
                kind: "directory entries",
                limit: MAX_SCAN_ENTRIES,
            });
        }
        Ok(())
    }

    pub(super) fn document(&mut self) -> Result<(), Error> {
        self.documents += 1;
        if self.documents > MAX_SCAN_DOCUMENTS {
            return Err(Error::ScanLimit {
                kind: "document count",
                limit: MAX_SCAN_DOCUMENTS,
            });
        }
        Ok(())
    }
}

impl ScanIo for HostFs {
    fn list_documents(&mut self) -> Result<Vec<DocumentPath>, Error> {
        self.check_workspace()?;
        let mut pending = vec![(self.root.clone(), String::new(), 0usize)];
        let mut documents = Vec::new();
        let mut budget = EnumerationBudget::default();
        while let Some((folder, prefix, depth)) = pending.pop() {
            directory(&folder)?;
            for entry in io_at(fs::read_dir(&folder), "list document directory", &folder)? {
                let entry = io_at(entry, "read document directory entry", &folder)?;
                budget.entry()?;
                let name = entry
                    .file_name()
                    .to_str()
                    .ok_or_else(|| Error::PathEncoding(entry.path()))?
                    .to_owned();
                if prefix.is_empty() && name.eq_ignore_ascii_case(".dian") {
                    continue;
                }
                let relative = if prefix.is_empty() {
                    name.clone()
                } else {
                    format!("{prefix}/{name}")
                };
                let kind = io_at(entry.file_type(), "inspect directory entry", &entry.path())?;
                if kind.is_dir() {
                    if depth >= 64 {
                        return Err(Error::ScanLimit {
                            kind: "directory depth",
                            limit: 64,
                        });
                    }
                    pending.push((entry.path(), relative, depth + 1));
                } else if kind.is_file() {
                    let name = name.to_ascii_lowercase();
                    if name.ends_with(".md") || name.ends_with(".markdown") {
                        budget.document()?;
                        documents.push(DocumentPath::new(&relative)?);
                    }
                } else {
                    return Err(Error::Entry(entry.path()));
                }
            }
        }
        self.check_workspace()?;
        documents.sort();
        Ok(documents)
    }
}

use super::{
    Error, HostFs, io_at, load_record, prepared_path, publish_new_record, publish_prepared,
    read_file, sync_directory, validate_journal, write_new,
};
use dian_application::{MAX_TRANSACTION_BYTES, TransactionRecord, WorkspaceIo};
use dian_core::OperationId;
use std::fs;

impl HostFs {
    pub(super) fn completed_record(
        &self,
        operation: OperationId,
        recover: bool,
    ) -> Result<Option<String>, Error> {
        self.check_workspace()?;
        let parent = self.metadata.join("completed");
        load_record(
            &parent.join(format!("{operation}.jsonl")),
            &parent,
            self.workspace,
            Some(operation),
            recover,
        )
    }

    pub(super) fn superseded_record(
        &self,
        operation: OperationId,
        recover: bool,
    ) -> Result<Option<String>, Error> {
        self.check_workspace()?;
        let parent = self.metadata.join("superseded");
        let source = load_record(
            &parent.join(format!("{operation}.jsonl")),
            &parent,
            self.workspace,
            Some(operation),
            recover,
        )?;
        if let Some(source) = &source {
            validate_journal(source, self.workspace, Some(operation))?;
        }
        Ok(source)
    }

    fn validate_lineage(&self, source: &str, recover: bool) -> Result<(), Error> {
        validate_journal(source, self.workspace, None)?;
        let tx = TransactionRecord::parse_journal(source)?;
        if let Some(operation) = tx.supersedes() {
            let archive = self.superseded_record(operation, recover)?.ok_or_else(|| {
                Error::JournalChanged(
                    self.metadata
                        .join("superseded")
                        .join(format!("{operation}.jsonl")),
                )
            })?;
            tx.verify_predecessor(&archive)?;
        }
        Ok(())
    }

    pub(super) fn load_pending(&self, recover: bool) -> Result<Option<String>, Error> {
        let path = self.metadata.join("pending.jsonl");
        let prepared = prepared_path(&path);
        let published = read_file(&path, &self.metadata, MAX_TRANSACTION_BYTES, true)?;
        let staged = read_file(&prepared, &self.metadata, MAX_TRANSACTION_BYTES, true)?;
        match (published, staged) {
            (Some(published), Some(staged)) if published != staged => {
                self.validate_lineage(&staged, recover)?;
                let successor = TransactionRecord::parse_journal(&staged)?;
                successor.verify_predecessor(&published)?;
                let previous = TransactionRecord::parse_journal(&published)?;
                if self
                    .completed_record(previous.operation(), recover)?
                    .is_some()
                    || self
                        .completed_record(successor.operation(), recover)?
                        .is_some()
                    || self
                        .superseded_record(successor.operation(), recover)?
                        .is_some()
                {
                    return Err(Error::JournalChanged(prepared));
                }
                if recover {
                    self.publish_resolution(&published, &staged)?;
                }
                Ok(Some(staged))
            }
            (Some(published), Some(_)) => {
                // Normal exclusive publication may leave two links to the same record.
                if recover {
                    io_at(
                        fs::remove_file(&prepared),
                        "remove published journal link",
                        &prepared,
                    )?;
                    sync_directory(&self.metadata)?;
                }
                Ok(Some(published))
            }
            (None, Some(staged)) => {
                self.validate_lineage(&staged, recover)?;
                if TransactionRecord::parse_journal(&staged)?
                    .supersedes()
                    .is_some()
                {
                    return Err(Error::JournalChanged(prepared));
                }
                if recover {
                    publish_prepared(&path, &self.metadata, &prepared)?;
                }
                Ok(Some(staged))
            }
            // Published records remain inputs to application validation, preserving its
            // typed workspace/protocol failures. Only publication mutates host metadata.
            (Some(published), None) => Ok(Some(published)),
            (None, None) => Ok(None),
        }
    }

    /// Last byte guard and publication form one filesystem boundary. The caller has already
    /// checked lineage and operation status; neither record may change after that review.
    pub(super) fn publish_resolution(&self, published: &str, staged: &str) -> Result<(), Error> {
        self.check_workspace()?;
        let path = self.metadata.join("pending.jsonl");
        let prepared = prepared_path(&path);
        if read_file(&path, &self.metadata, MAX_TRANSACTION_BYTES, true)?.as_deref()
            != Some(published)
            || read_file(&prepared, &self.metadata, MAX_TRANSACTION_BYTES, true)?.as_deref()
                != Some(staged)
        {
            return Err(Error::JournalChanged(prepared));
        }
        // Both journals are durable; the successor references an exact archived copy.
        // Rename keeps one pending operation visible throughout cooperative recovery.
        io_at(
            fs::rename(&prepared, &path),
            "publish resolution journal",
            &path,
        )?;
        sync_directory(&self.metadata)
    }

    /// The archive alone is not an accepted successor intent. A crash before `.part` exists
    /// leaves the old pending operation available for review/retry. Complete `.part` is intent.
    pub(super) fn prepare_supersession(
        &mut self,
        expected: &str,
        successor: &str,
    ) -> Result<(), Error> {
        self.check_workspace()?;
        validate_journal(successor, self.workspace, None)?;
        let tx = TransactionRecord::parse_journal(successor)?;
        tx.verify_predecessor(expected)?;
        let previous = TransactionRecord::parse_journal(expected)?;
        let path = self.metadata.join("pending.jsonl");
        if self.pending()?.as_deref() != Some(expected)
            || self.completed(previous.operation())?.is_some()
            || self.completed(tx.operation())?.is_some()
            || self.superseded(tx.operation())?.is_some()
        {
            return Err(Error::JournalChanged(path));
        }
        let parent = self.metadata.join("superseded");
        let archive_path = parent.join(format!("{}.jsonl", previous.operation()));
        match self.superseded(previous.operation())? {
            Some(archived) if archived != expected => {
                return Err(Error::JournalChanged(archive_path));
            }
            Some(_) => {}
            None => publish_new_record(&archive_path, &parent, expected)?,
        }
        // Archive publication is durable before any successor bytes are created.
        self.check_workspace()?;
        write_new(&prepared_path(&path), &self.metadata, successor, None)
    }
}

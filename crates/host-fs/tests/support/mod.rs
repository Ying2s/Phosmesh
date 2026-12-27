use dian_application::{DocumentPath, Replacement, ScanIo, Transaction, WorkspaceIo};
use dian_core::OperationId;
use dian_host_fs::HostFs;
use std::{
    fs, io,
    path::{Path, PathBuf},
};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Fault {
    None,
    AfterStage,
    CorruptStage,
    PartialReplace,
    AfterReplace,
    BeforeSync,
    ExternalBeforeReplace,
    ExternalAtReadback,
    ReadFailure,
    AfterCompletion,
    AfterClear,
    ListingFailure,
    VanishedRead,
    PendingDuringRead,
    DuplicateListing,
    TooManyDocuments,
    DocumentCountAtLimit,
    AggregateAtLimit,
    AggregateOverLimit,
    GraphJournalDuringRead,
}

pub struct FaultIo {
    inner: HostFs,
    root: PathBuf,
    fault: Fault,
    reads: usize,
    pub replacements: usize,
    pub recycle_fault_resource: Option<dian_application::RecycleResource>,
}

impl FaultIo {
    pub fn open(root: &Path, fault: Fault) -> Result<Self, dian_host_fs::Error> {
        Ok(Self {
            inner: HostFs::open(root)?,
            root: root.into(),
            fault,
            reads: 0,
            replacements: 0,
            recycle_fault_resource: None,
        })
    }

    fn fail(&self, point: Fault) -> io::Result<()> {
        if self.fault == point {
            Err(io::Error::other(format!("injected {point:?}")))
        } else {
            Ok(())
        }
    }

    fn aggregate_count(&self) -> Option<usize> {
        if self.fault == Fault::AggregateAtLimit {
            Some(32)
        } else if self.fault == Fault::AggregateOverLimit {
            Some(33)
        } else {
            None
        }
    }
}

impl WorkspaceIo for FaultIo {
    type Error = io::Error;
    fn workspace_id(&self) -> dian_core::WorkspaceId {
        self.inner.workspace_id()
    }

    fn pending_for_read(&mut self) -> io::Result<Option<String>> {
        self.inner.pending_for_read().map_err(io::Error::other)
    }
    fn pending(&mut self) -> io::Result<Option<String>> {
        self.inner.pending().map_err(io::Error::other)
    }
    fn completed(&mut self, operation: OperationId) -> io::Result<Option<String>> {
        self.inner.completed(operation).map_err(io::Error::other)
    }
    fn superseded(&mut self, operation: OperationId) -> io::Result<Option<String>> {
        self.inner.superseded(operation).map_err(io::Error::other)
    }
    fn supersede_pending(&mut self, expected: &str, successor: &str) -> io::Result<()> {
        self.inner
            .supersede_pending(expected, successor)
            .map_err(io::Error::other)?;
        self.fail(Fault::AfterStage)
    }
    fn stage(&mut self, journal: &str) -> io::Result<()> {
        self.inner.stage(journal).map_err(io::Error::other)?;
        if self.fault == Fault::CorruptStage {
            fs::write(self.root.join(".dian/pending.jsonl"), "broken journal")?;
        }
        self.fail(Fault::AfterStage)
    }
    fn read(&mut self, target: &DocumentPath) -> io::Result<Option<String>> {
        self.fail(Fault::ReadFailure)?;
        self.reads += 1;
        if self.fault == Fault::VanishedRead && self.reads == 1 {
            fs::remove_file(self.root.join(target.as_str()))?;
        }
        if self.aggregate_count().is_some() {
            return self
                .inner
                .read(&DocumentPath::new("budget.md").map_err(io::Error::other)?)
                .map_err(io::Error::other);
        }
        if self.fault == Fault::ExternalAtReadback && self.reads == 2 {
            let file = self.root.join(target.as_str());
            let contents = fs::read_to_string(&file)?.replace("本地修改", "外部修改");
            fs::write(file, contents)?;
        }
        let source = self.inner.read(target).map_err(io::Error::other)?;
        if self.fault == Fault::PendingDuringRead
            && self.reads == 1
            && let Some(source) = &source
        {
            let transaction = Transaction::new(
                self.workspace_id(),
                target.clone(),
                dian_core::WritePlan::new(OperationId::new(), Some(source.clone()), source.clone())
                    .map_err(io::Error::other)?,
            );
            self.inner
                .stage(&transaction.render_journal().map_err(io::Error::other)?)
                .map_err(io::Error::other)?;
        }
        Ok(source)
    }
    fn replace(
        &mut self,
        target: &DocumentPath,
        expected: Option<&str>,
        proposed: &str,
    ) -> io::Result<Replacement> {
        self.replacements += 1;
        if self.fault == Fault::PartialReplace {
            fs::write(self.root.join(target.as_str()), "---\ndian:")?;
            return Err(io::Error::other("injected partial provider write"));
        }
        if self.fault == Fault::ExternalBeforeReplace {
            fs::write(
                self.root.join(target.as_str()),
                proposed.replace("本地修改", "外部修改"),
            )?;
        }
        let result = self
            .inner
            .replace(target, expected, proposed)
            .map_err(io::Error::other)?;
        self.fail(Fault::AfterReplace)?;
        Ok(result)
    }
    fn sync_document(&mut self, target: &DocumentPath) -> io::Result<()> {
        self.fail(Fault::BeforeSync)?;
        self.inner.sync_document(target).map_err(io::Error::other)
    }
    fn record_completed(&mut self, operation: OperationId, journal: &str) -> io::Result<()> {
        self.inner
            .record_completed(operation, journal)
            .map_err(io::Error::other)?;
        self.fail(Fault::AfterCompletion)
    }
    fn clear_pending(&mut self, journal: &str) -> io::Result<()> {
        self.inner
            .clear_pending(journal)
            .map_err(io::Error::other)?;
        self.fail(Fault::AfterClear)
    }
}

impl ScanIo for FaultIo {
    fn list_documents(&mut self) -> io::Result<Vec<DocumentPath>> {
        self.fail(Fault::ListingFailure)?;
        if self.fault == Fault::TooManyDocuments || self.fault == Fault::DocumentCountAtLimit {
            let count = if self.fault == Fault::DocumentCountAtLimit {
                20_000
            } else {
                20_001
            };
            return Ok(vec![
                DocumentPath::new("note.md")
                    .map_err(io::Error::other)?;
                count
            ]);
        }
        if let Some(count) = self.aggregate_count() {
            return (0..count)
                .map(|i| DocumentPath::new(&format!("copy-{i}.md")).map_err(io::Error::other))
                .collect();
        }
        let mut paths = self.inner.list_documents().map_err(io::Error::other)?;
        if self.fault == Fault::DuplicateListing
            && let Some(first) = paths.first().cloned()
        {
            paths.push(first);
        }
        Ok(paths)
    }
}

impl dian_application::GraphIo for FaultIo {
    fn read_graph(&mut self) -> io::Result<Option<String>> {
        self.fail(Fault::ReadFailure)?;
        self.reads += 1;
        let file = self.root.join(".dian/graph.json");
        if self.fault == Fault::ExternalAtReadback && self.reads == 2 {
            let contents = fs::read_to_string(&file)? + " ";
            fs::write(&file, contents)?;
        }
        let source = self.inner.read_graph().map_err(io::Error::other)?;
        if self.fault == Fault::GraphJournalDuringRead && self.reads == 1 {
            let pending = self.root.join(".dian/pending.jsonl");
            fs::write(&pending, fs::read_to_string(&pending)? + " ")?;
        }
        if self.fault == Fault::PendingDuringRead
            && self.reads == 1
            && let Some(source) = &source
        {
            let tx = dian_application::GraphTransaction::new(
                self.workspace_id(),
                dian_core::GraphWritePlan::new(
                    OperationId::new(),
                    Some(source.clone()),
                    source.clone(),
                )
                .map_err(io::Error::other)?,
            );
            self.inner
                .stage(&tx.render_journal().map_err(io::Error::other)?)
                .map_err(io::Error::other)?;
        }
        Ok(source)
    }
    fn replace_graph(&mut self, expected: Option<&str>, proposed: &str) -> io::Result<Replacement> {
        self.replacements += 1;
        let file = self.root.join(".dian/graph.json");
        if self.fault == Fault::PartialReplace {
            fs::write(file, "truncated graph")?;
            return Err(io::Error::other("injected partial graph write"));
        }
        if self.fault == Fault::ExternalBeforeReplace {
            fs::write(file, proposed.to_owned() + " ")?;
        }
        let result = self
            .inner
            .replace_graph(expected, proposed)
            .map_err(io::Error::other)?;
        self.fail(Fault::AfterReplace)?;
        Ok(result)
    }
    fn sync_graph(&mut self) -> io::Result<()> {
        self.fail(Fault::BeforeSync)?;
        self.inner.sync_graph().map_err(io::Error::other)
    }
}

impl dian_application::RecycleIo for FaultIo {
    fn read_recycle(
        &mut self,
        resource: &dian_application::RecycleResource,
    ) -> io::Result<Option<String>> {
        self.fail(Fault::ReadFailure)?;
        self.inner.read_recycle(resource).map_err(io::Error::other)
    }
    fn change_recycle(
        &mut self,
        resource: &dian_application::RecycleResource,
        expected: Option<&str>,
        proposed: Option<&str>,
    ) -> io::Result<Replacement> {
        let targeted = self.recycle_fault_resource.as_ref() == Some(resource);
        if targeted && self.fault == Fault::ExternalBeforeReplace {
            fs::write(self.root.join(resource.path()), "external bytes")?;
        }
        let result = self
            .inner
            .change_recycle(resource, expected, proposed)
            .map_err(io::Error::other)?;
        if targeted {
            self.fail(Fault::AfterReplace)?;
        }
        Ok(result)
    }
    fn sync_recycle(&mut self, resource: &dian_application::RecycleResource) -> io::Result<()> {
        if self.recycle_fault_resource.as_ref() == Some(resource) {
            self.fail(Fault::BeforeSync)?;
        }
        self.inner.sync_recycle(resource).map_err(io::Error::other)
    }
}

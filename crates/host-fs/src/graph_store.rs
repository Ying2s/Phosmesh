use crate::{Error, HostFs, io_at, read_file, regular_file, sync_directory};
use dian_application::{GraphIo, Replacement};
use dian_core::MAX_GRAPH_BYTES;
use std::fs::File;
impl GraphIo for HostFs {
    fn read_graph(&mut self) -> Result<Option<String>, Error> {
        self.check_workspace()?;
        read_file(
            &self.metadata.join("graph.json"),
            &self.metadata,
            MAX_GRAPH_BYTES,
            false,
        )
    }
    fn replace_graph(
        &mut self,
        expected: Option<&str>,
        proposed: &str,
    ) -> Result<Replacement, Error> {
        self.check_workspace()?;
        self.replace_file(
            self.metadata.join("graph.json"),
            self.metadata.clone(),
            expected,
            proposed,
            MAX_GRAPH_BYTES,
        )
    }
    fn sync_graph(&mut self) -> Result<(), Error> {
        self.check_workspace()?;
        let path = self.metadata.join("graph.json");
        regular_file(&path)?;
        let file = io_at(File::open(&path), "open graph for sync", &path)?;
        io_at(file.sync_all(), "sync graph", &path)?;
        sync_directory(&self.metadata)
    }
}

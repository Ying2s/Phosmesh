//! Run on an offline workspace copy. The standard host mount may initialize its lock.
use dian_application::{Coordinator, ProtocolError};
use dian_core::{MAX_GRAPH_BYTES, RelationPreview};
use dian_host_fs::HostFs;
use std::{error::Error, path::Path};

fn main() -> Result<(), Box<dyn Error>> {
    let args: Vec<_> = std::env::args_os().skip(1).collect();
    let [root] = args.as_slice() else {
        return Err("usage: relation_preview <offline-workspace-copy>".into());
    };
    let mut reader = Coordinator::new(HostFs::open(Path::new(root))?);
    let session = reader.load_graph()?.ok_or(ProtocolError::MissingGraph)?;
    let preview = reader.preview_relations(&session)?;
    let candidate = preview.render()?;
    let reopened = RelationPreview::parse(session.workspace_id(), &candidate)?;
    if reopened != preview || reopened.graph() != session.state().graph() {
        return Err("relation preview readback mismatch".into());
    }
    let report = serde_json::json!({
        "summary": reopened.summary(),
        "source_bytes": session.baseline().len(),
        "candidate_bytes": candidate.len(),
        "remaining_bytes": MAX_GRAPH_BYTES - candidate.len(),
    });
    println!("{}", serde_json::to_string_pretty(&report)?);
    Ok(())
}

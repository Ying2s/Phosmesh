//! Host-only archive utility. Android document-picker/export integration remains separate.
use dian_host_fs::HostFs;
use std::{error::Error, path::Path};
fn main() -> Result<(), Box<dyn Error>> {
    let arguments: Vec<_> = std::env::args().skip(1).collect();
    if arguments.len() != 3 || !matches!(arguments[0].as_str(), "export" | "restore") {
        return Err(
            "usage: workspace_backup <export|restore> <workspace-or-archive> <new-output-path>"
                .into(),
        );
    }
    let receipt = if arguments[0] == "export" {
        HostFs::open(Path::new(&arguments[1]))?.export_backup(Path::new(&arguments[2]))?
    } else {
        HostFs::restore_backup(Path::new(&arguments[1]), Path::new(&arguments[2]))?
    };
    println!(
        "Verified workspace {}: {} entries, {} source bytes, archive SHA256 {}",
        receipt.workspace, receipt.entries, receipt.source_bytes, receipt.sha256
    );
    Ok(())
}

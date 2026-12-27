//! Android platform primitive: publish a complete staged inode without replacing a target.
//! Android denies app hard links; the kernel's NOREPLACE rename retains the same exclusion.
use crate::NativeFailure;

#[boltffi::export]
pub fn publish_new_file(source: String, destination: String) -> Result<bool, NativeFailure> {
    #[cfg(any(target_os = "android", target_os = "linux"))]
    {
        use std::path::Path;
        let source = Path::new(&source);
        let destination = Path::new(&destination);
        // A shared absolute parent also admits only named, absolute sibling entries.
        let parent = source
            .parent()
            .filter(|parent| parent.is_absolute())
            .ok_or_else(|| {
                NativeFailure::Input("publication requires an absolute parent".into())
            })?;
        if source == destination
            || destination.parent() != Some(parent)
            || [source, destination].iter().any(|path| {
                path.as_os_str().len() >= 4096
                    || path.as_os_str().as_encoded_bytes().contains(&0)
                    || path
                        .components()
                        .any(|c| matches!(c, std::path::Component::ParentDir))
            })
        {
            return Err(NativeFailure::Input(
                "publication requires distinct absolute sibling paths".into(),
            ));
        }
        let metadata = std::fs::symlink_metadata(source)
            .map_err(|e| NativeFailure::Storage(format!("read staged resource: {e}")))?;
        if !metadata.is_file() || metadata.file_type().is_symlink() {
            return Err(NativeFailure::Input(
                "staged resource must be a regular file".into(),
            ));
        }
        match rustix::fs::renameat_with(
            rustix::fs::CWD,
            source,
            rustix::fs::CWD,
            destination,
            rustix::fs::RenameFlags::NOREPLACE,
        ) {
            Ok(()) => Ok(true),
            Err(rustix::io::Errno::EXIST) => Ok(false),
            Err(error) => Err(NativeFailure::Storage(format!(
                "publish new resource without replacement: {error}"
            ))),
        }
    }
    #[cfg(not(any(target_os = "android", target_os = "linux")))]
    {
        let _ = (source, destination);
        Err(NativeFailure::Storage(
            "exclusive publication is unsupported on this platform".into(),
        ))
    }
}

#![cfg(any(target_os = "android", target_os = "linux"))]
use dian_core::OperationId;
use dian_native::{NativeFailure, publish_new_file};
use std::{
    fs,
    path::{Path, PathBuf},
    sync::{Arc, Barrier},
};

type TestResult = Result<(), Box<dyn std::error::Error>>;
struct Area(PathBuf);
impl Area {
    fn new() -> std::io::Result<Self> {
        let path =
            std::env::temp_dir().join(format!("phosmesh-publication-{}", OperationId::new()));
        fs::create_dir(&path)?;
        Ok(Self(path))
    }
}
impl Drop for Area {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}
fn publish(source: &Path, target: &Path) -> Result<bool, NativeFailure> {
    publish_new_file(
        source.to_string_lossy().into_owned(),
        target.to_string_lossy().into_owned(),
    )
}

#[test]
fn unicode_publication_moves_complete_bytes_without_a_hard_link() -> TestResult {
    use std::os::unix::fs::MetadataExt;
    let area = Area::new()?;
    let folder = area.0.join("日记");
    fs::create_dir(&folder)?;
    let source = folder.join("暂存.part");
    let target = folder.join("workspace.json");
    let bytes = b"complete\0bytes\r\n";
    fs::write(&source, bytes)?;
    assert!(publish(&source, &target)?);
    assert_eq!(fs::read(&target)?, bytes);
    assert!(!source.exists());
    assert_eq!(fs::metadata(&target)?.nlink(), 1);
    Ok(())
}

#[test]
fn occupied_targets_retain_both_existing_and_staged_content() -> TestResult {
    let area = Area::new()?;
    let source = area.0.join("staged");
    let target = area.0.join("existing");
    fs::write(&source, "proposed")?;
    fs::write(&target, "external")?;
    assert!(!publish(&source, &target)?);
    assert_eq!(fs::read_to_string(&source)?, "proposed");
    assert_eq!(fs::read_to_string(&target)?, "external");
    Ok(())
}

#[test]
fn concurrent_publications_have_one_winner_and_preserve_every_loser() -> TestResult {
    let area = Area::new()?;
    let barrier = Arc::new(Barrier::new(8));
    let target = area.0.join("manifest");
    let mut threads = Vec::new();
    for number in 0..8 {
        let source = area.0.join(format!("stage-{number}"));
        fs::write(&source, number.to_string())?;
        let barrier = barrier.clone();
        let target = target.clone();
        threads.push(std::thread::spawn(move || {
            barrier.wait();
            publish(&source, &target).map(|won| (number, source, won))
        }));
    }
    let mut winners = Vec::new();
    for thread in threads {
        let (number, source, won) = thread.join().map_err(|_| "publication thread panicked")??;
        if won {
            winners.push(number);
            assert!(!source.exists());
        } else {
            assert_eq!(fs::read_to_string(source)?, number.to_string());
        }
    }
    assert_eq!(winners.len(), 1);
    assert_eq!(fs::read_to_string(target)?, winners[0].to_string());
    Ok(())
}

#[test]
fn invalid_paths_and_missing_or_nonregular_staging_never_create_a_target() -> TestResult {
    let area = Area::new()?;
    let source = area.0.join("stage");
    let target = area.0.join("target");
    fs::write(&source, "kept")?;
    for (from, to) in [
        ("relative".to_owned(), target.display().to_string()),
        ("relative".to_owned(), "other".to_owned()),
        (source.display().to_string(), "/".to_owned()),
        ("/".to_owned(), target.display().to_string()),
        (source.display().to_string(), source.display().to_string()),
        (
            source.display().to_string(),
            area.0.join("sub/other").display().to_string(),
        ),
        (
            format!("{}\0", source.display()),
            target.display().to_string(),
        ),
    ] {
        assert!(matches!(
            publish_new_file(from, to),
            Err(NativeFailure::Input(_))
        ));
    }
    assert!(matches!(
        publish(&area.0.join("missing"), &target),
        Err(NativeFailure::Storage(_))
    ));
    let directory = area.0.join("directory");
    fs::create_dir(&directory)?;
    assert!(matches!(
        publish(&directory, &target),
        Err(NativeFailure::Input(_))
    ));
    assert!(!target.exists());
    assert_eq!(fs::read_to_string(source)?, "kept");
    Ok(())
}

#[test]
fn path_byte_budget_rejects_the_exact_limit_before_filesystem_access() -> TestResult {
    let boundary = format!("/{}", "x".repeat(4095));
    assert_eq!(boundary.len(), 4096);
    assert!(matches!(
        publish_new_file(boundary.clone(), "/target".into()),
        Err(NativeFailure::Input(_))
    ));
    assert!(matches!(
        publish_new_file(boundary[..4095].into(), "/target".into()),
        Err(NativeFailure::Storage(_))
    ));
    Ok(())
}

#[test]
fn symlink_sources_are_rejected_and_existing_symlink_targets_are_not_replaced() -> TestResult {
    use std::os::unix::fs::symlink;
    let area = Area::new()?;
    let source = area.0.join("stage");
    let target = area.0.join("target");
    let link = area.0.join("source-link");
    fs::write(&source, "kept")?;
    symlink(&source, &link)?;
    assert!(matches!(
        publish(&link, &target),
        Err(NativeFailure::Input(_))
    ));
    symlink(&source, &target)?;
    assert!(!publish(&source, &target)?);
    assert_eq!(fs::read_link(&target)?, source);
    assert_eq!(fs::read_to_string(source)?, "kept");
    Ok(())
}

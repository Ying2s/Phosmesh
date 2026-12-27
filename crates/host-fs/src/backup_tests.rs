use super::*;
use dian_application::{Coordinator, DocumentPath, Transaction, WorkspaceIo};
use dian_core::{Document, OperationId, WritePlan};
use std::{io, path::PathBuf};
type TestResult = Result<(), Box<dyn std::error::Error>>;
struct Area(PathBuf);
impl Area {
    fn new() -> io::Result<Self> {
        let root = std::env::temp_dir().join(format!("phosmesh-backup-{}", OperationId::new()));
        fs::create_dir(&root)?;
        Ok(Self(root))
    }
    fn path(&self, name: &str) -> PathBuf {
        self.0.join(name)
    }
    fn workspace(&self) -> Result<HostFs, Box<dyn std::error::Error>> {
        let root = self.path("workspace");
        fs::create_dir(&root)?;
        let host = HostFs::create(&root)?;
        fs::write(
            root.join("note.md"),
            Document::new("Original".into(), "#aabbcc".parse()?).render()?,
        )?;
        fs::write(root.join("binary.bin"), [0xff, 0x00, 0x80])?;
        fs::create_dir(root.join("empty"))?;
        Ok(host)
    }
}
impl Drop for Area {
    fn drop(&mut self) {
        // Best-effort test cleanup is not a production success path.
        let _ = fs::remove_dir_all(&self.0);
    }
}
#[test]
fn backup_restores_exact_bytes_binary_and_empty_directories_with_original_identity() -> TestResult {
    let area = Area::new()?;
    let mut host = area.workspace()?;
    let source = area.path("workspace");
    let backup = area.path("copy.phosmesh-backup");
    let restored = area.path("restored");
    let before = fs::read(source.join("note.md"))?;
    let receipt = host.export_backup(&backup)?;
    let result = HostFs::restore_backup(&backup, &restored)?;
    assert_eq!(receipt.workspace, result.workspace);
    assert_eq!(receipt.sha256, result.sha256);
    assert_eq!(receipt.entries, result.entries);
    assert_eq!(receipt.source_bytes, result.source_bytes);
    assert_eq!(fs::read(restored.join("note.md"))?, before);
    assert_eq!(fs::read(restored.join("binary.bin"))?, [0xff, 0, 0x80]);
    assert!(restored.join("empty").is_dir());
    assert!(!restored.join(RESTORE_MARKER).exists());
    assert_eq!(HostFs::open(&restored)?.workspace_id(), host.workspace_id());
    Ok(())
}
#[test]
fn existing_backup_or_restore_destinations_are_never_overwritten() -> TestResult {
    let area = Area::new()?;
    let mut host = area.workspace()?;
    let backup = area.path("backup.json");
    host.export_backup(&backup)?;
    let original = fs::read(&backup)?;
    assert!(host.export_backup(&backup).is_err());
    assert_eq!(fs::read(&backup)?, original);
    let destination = area.path("existing");
    fs::create_dir(&destination)?;
    fs::write(destination.join("mine.txt"), "preserve")?;
    assert!(HostFs::restore_backup(&backup, &destination).is_err());
    assert_eq!(
        fs::read_to_string(destination.join("mine.txt"))?,
        "preserve"
    );
    assert!(!destination.join(".dian").exists());
    assert!(
        host.export_backup(&area.path("workspace/inside.json"))
            .is_err()
    );
    assert!(!area.path("workspace/inside.json").exists());
    assert!(HostFs::restore_backup(&backup, &area.path("workspace/nested")).is_err());
    assert!(!area.path("workspace/nested").exists());
    Ok(())
}
#[test]
fn interrupted_restore_blocks_open_at_every_durable_checkpoint_and_keeps_original_backup()
-> TestResult {
    let area = Area::new()?;
    let mut host = area.workspace()?;
    let backup = area.path("backup.json");
    let receipt = host.export_backup(&backup)?;
    let original = fs::read(&backup)?;
    for fail_at in 0..receipt.entries + 2 {
        let destination = area.path(&format!("partial{fail_at}"));
        let mut step = 0;
        let result = HostFs::restore_backup_with(&backup, &destination, || {
            if step == fail_at {
                return Err(Error::Io {
                    action: "injected interruption",
                    path: destination.clone(),
                    source: io::Error::other("power lost"),
                });
            }
            step += 1;
            Ok(())
        });
        assert!(
            matches!(
                result,
                Err(Error::Io {
                    action: "injected interruption",
                    ..
                })
            ),
            "step {fail_at}"
        );
        assert!(destination.join(RESTORE_MARKER).is_file());
        assert!(matches!(
            HostFs::open(&destination),
            Err(Error::RestoreIncomplete(_))
        ));
        assert_eq!(fs::read(&backup)?, original);
    }
    Ok(())
}
#[test]
fn external_edit_between_complete_capture_scans_fails_without_creating_an_archive() -> TestResult {
    let area = Area::new()?;
    let mut host = area.workspace()?;
    let backup = area.path("backup.json");
    let result = host.export_backup_with(&backup, |root| {
        io_at(
            fs::write(root.join("binary.bin"), "changed externally"),
            "external edit",
            root,
        )
    });
    assert!(matches!(result, Err(Error::BackupChanged)));
    assert!(!backup.exists());
    assert_eq!(
        fs::read_to_string(area.path("workspace/binary.bin"))?,
        "changed externally"
    );
    Ok(())
}
#[test]
fn a_recoverable_pending_journal_is_preserved_and_can_finish_after_restore() -> TestResult {
    let area = Area::new()?;
    let mut host = area.workspace()?;
    let source = fs::read_to_string(area.path("workspace/note.md"))?;
    let document = Document::parse(&source)?;
    let mut after = document.clone();
    after.body = "after recovery".into();
    let tx = Transaction::new(
        host.workspace_id(),
        DocumentPath::new("note.md")?,
        WritePlan::new(OperationId::new(), Some(source), after.render()?)?,
    );
    host.stage(&tx.render_journal()?)?;
    let backup = area.path("backup.json");
    host.export_backup(&backup)?;
    let restored = area.path("restored");
    HostFs::restore_backup(&backup, &restored)?;
    assert_eq!(
        fs::read_to_string(restored.join(".dian/pending.jsonl"))?,
        tx.render_journal()?
    );
    let mut coordinator = Coordinator::new(HostFs::open(&restored)?);
    assert!(coordinator.recover()?.is_some());
    assert_eq!(
        fs::read_to_string(restored.join("note.md"))?,
        after.render()?
    );
    assert_eq!(
        fs::read_to_string(area.path("workspace/note.md"))?,
        document.render()?
    );
    Ok(())
}
#[test]
fn corrupt_archives_fail_before_creating_the_destination() -> TestResult {
    let area = Area::new()?;
    let bad = area.path("corrupt.json");
    fs::write(&bad, "{\"schema\":99}")?;
    let destination = area.path("untouched");
    assert!(HostFs::restore_backup(&bad, &destination).is_err());
    assert!(!destination.exists());
    Ok(())
}
#[cfg(unix)]
#[test]
fn a_symlink_cannot_escape_the_capture_boundary_or_replace_the_archive_source() -> TestResult {
    use std::os::unix::fs::symlink;
    let area = Area::new()?;
    let mut host = area.workspace()?;
    let outside = area.path("outside.txt");
    fs::write(&outside, "do not read")?;
    symlink(&outside, area.path("workspace/link"))?;
    let backup = area.path("backup.json");
    assert!(matches!(host.export_backup(&backup), Err(Error::Entry(_))));
    assert!(!backup.exists());
    assert_eq!(fs::read_to_string(&outside)?, "do not read");
    let linked = area.path("linked.json");
    symlink(&outside, &linked)?;
    assert!(HostFs::restore_backup(&linked, &area.path("restored")).is_err());
    assert!(!area.path("restored").exists());
    Ok(())
}

#[test]
fn maximum_source_bytes_restore_without_counting_the_temporary_restore_marker() -> TestResult {
    let area = Area::new()?;
    let mut host = area.workspace()?;
    let before = host.capture_backup()?.source_bytes();
    let large = area.path("workspace/large.bin");
    File::create_new(&large)?.set_len((MAX_BACKUP_SOURCE_BYTES - before) as u64)?;
    let backup = area.path("maximum.json");
    let exported = host.export_backup(&backup)?;
    assert_eq!(exported.source_bytes, MAX_BACKUP_SOURCE_BYTES);
    let destination = area.path("maximum-restored");
    let restored = HostFs::restore_backup(&backup, &destination)?;
    assert_eq!(restored.source_bytes, MAX_BACKUP_SOURCE_BYTES);
    assert_eq!(
        fs::metadata(destination.join("large.bin"))?.len(),
        (MAX_BACKUP_SOURCE_BYTES - before) as u64
    );
    assert!(!destination.join(RESTORE_MARKER).exists());
    Ok(())
}

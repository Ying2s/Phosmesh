/* Public backup operations must admit the exact portable depth and reject aggregate bytes
before publishing an archive, even when each individual file fits the source budget. */
use dian_core::{BackupError, MAX_BACKUP_DEPTH, MAX_BACKUP_SOURCE_BYTES, OperationId};
use dian_host_fs::{Error, HostFs};
use std::{fs, io, path::PathBuf};

type TestResult = Result<(), Box<dyn std::error::Error>>;

struct Area(PathBuf);
impl Area {
    fn new() -> io::Result<Self> {
        let path =
            std::env::temp_dir().join(format!("phosmesh-backup-boundary-{}", OperationId::new()));
        fs::create_dir(&path)?;
        fs::create_dir(path.join("workspace"))?;
        Ok(Self(path))
    }
}
impl Drop for Area {
    fn drop(&mut self) {
        // Only this test's exclusive temporary tree is eligible for cleanup.
        let _ = fs::remove_dir_all(&self.0);
    }
}

#[test]
fn deepest_empty_directory_survives_export_restore_but_one_more_level_is_rejected() -> TestResult {
    let area = Area::new()?;
    let root = area.0.join("workspace");
    let mut host = HostFs::create(&root)?;
    let relative = vec!["a"; MAX_BACKUP_DEPTH].join("/");
    let deepest = root.join(&relative);
    fs::create_dir_all(&deepest)?;
    let archive = area.0.join("exact.json");
    let receipt = host.export_backup(&archive)?;
    let restored = area.0.join("restored");
    let result = HostFs::restore_backup(&archive, &restored)?;
    assert_eq!(receipt.sha256, result.sha256);
    assert!(restored.join(&relative).is_dir());
    assert_eq!(fs::read_dir(restored.join(&relative))?.count(), 0);

    let original = fs::read(&archive)?;
    fs::create_dir(deepest.join("b"))?;
    let refused = area.0.join("too-deep.json");
    assert!(matches!(
        host.export_backup(&refused),
        Err(Error::Backup(BackupError::Path(_)))
    ));
    assert!(!refused.exists());
    assert!(deepest.join("b").is_dir());
    assert_eq!(fs::read(&archive)?, original);
    Ok(())
}

#[test]
fn aggregate_capture_budget_stops_reading_before_publishing_an_oversized_archive() -> TestResult {
    let area = Area::new()?;
    let root = area.0.join("workspace");
    let mut host = HostFs::create(&root)?;
    let manifest = fs::read(root.join(".dian/workspace.json"))?;
    let half = MAX_BACKUP_SOURCE_BYTES / 2;
    for name in ["first.bin", "second.bin"] {
        fs::File::create_new(root.join(name))?.set_len(half as u64)?;
    }
    let destination = area.0.join("oversized.json");
    match host.export_backup(&destination) {
        Err(Error::Limit { path, limit }) => {
            assert_eq!(path, root.join("second.bin"));
            assert_eq!(limit, half - manifest.len());
        }
        other => return Err(format!("expected bounded read failure, received {other:?}").into()),
    }
    assert!(!destination.exists());
    assert_eq!(fs::read(root.join(".dian/workspace.json"))?, manifest);
    for name in ["first.bin", "second.bin"] {
        assert_eq!(fs::metadata(root.join(name))?.len(), half as u64);
    }
    Ok(())
}

#[test]
fn backup_restores_exact_line_format_graph_and_both_kinds_of_line() -> TestResult {
    use dian_core::{CanvasId, EdgeId, FreeLineId, GraphState, ModuleId, OccurrenceId};
    use serde_json::json;

    let area = Area::new()?;
    let root = area.0.join("workspace");
    let mut host = HostFs::create(&root)?;
    let canvas = CanvasId::new();
    let a = OccurrenceId::new();
    let b = OccurrenceId::new();
    let edge = EdgeId::new();
    let line = FreeLineId::new();
    let node = |id, x| {
        json!({"id":id,"module":ModuleId::new(),"canvas":canvas,"parent":null,
        "x":x,"y":0,"pinned":false,"collapsed":false,"hide_subcanvas":false,"date":null,"segment":null,
        "order":0,"shape":"circle","width":160,"height":160,"schedule":"normal"})
    };
    let graph = json!({"schema":4,
        "canvases":{canvas.to_string():{"id":canvas,"title":"导图","narrative":"mindmap","owner":null}},
        "occurrences":{a.to_string():node(a,0),b.to_string():node(b,400)},
        "relationships":{edge.to_string():{"id":edge,"from":a,"to":b}},
        "tags":{},"tracks":{},
        "relationship_curves":{edge.to_string():[{"ratio":0.5,"perpendicular_offset":80}]},
        "free_lines":{line.to_string():{"id":line,"canvas":canvas,"start":{"x":0,"y":80},"end":{"x":400,"y":120}}}
    });
    let source = GraphState::parse(&graph.to_string())?.render()?;
    fs::write(root.join(".dian/graph.json"), &source)?;
    let archive = area.0.join("lines.json");
    let receipt = host.export_backup(&archive)?;
    let restored = area.0.join("restored");
    assert_eq!(
        HostFs::restore_backup(&archive, &restored)?.sha256,
        receipt.sha256
    );
    let restored_source = fs::read_to_string(restored.join(".dian/graph.json"))?;
    assert_eq!(restored_source, source);
    let view = GraphState::parse(&restored_source)?.canvas_view(canvas)?;
    assert_eq!(view.relationship_curves[&edge][0].perpendicular_offset, 80.);
    assert_eq!(view.free_lines[0].id, line);
    let shared = GraphState::parse(&source)?
        .with_shared_relations()?
        .apply(dian_core::GraphEdit::RenameRelation {
            edge,
            name: "共享".into(),
        })?
        .apply(dian_core::GraphEdit::RemoveRelationship { edge })?;
    let hidden = shared.render()?;
    fs::write(root.join(".dian/graph.json"), &hidden)?;
    let archive = area.0.join("shared.json");
    let receipt = host.export_backup(&archive)?;
    let copy = area.0.join("shared-restored");
    assert_eq!(
        HostFs::restore_backup(&archive, &copy)?.sha256,
        receipt.sha256
    );
    let reopened = fs::read_to_string(copy.join(".dian/graph.json"))?;
    assert_eq!(reopened, hidden);
    assert_eq!(GraphState::parse(&reopened)?, shared);
    Ok(())
}

#[cfg(unix)]
#[test]
fn special_files_and_dangling_or_directory_links_are_rejected_before_publication() -> TestResult {
    use std::os::unix::{fs::symlink, net::UnixListener};
    let area = Area::new()?;
    let root = area.0.join("workspace");
    let mut host = HostFs::create(&root)?;
    let entry = root.join("unsupported");
    let destination = area.0.join("refused.json");
    let listener = UnixListener::bind(&entry)?;
    assert!(matches!(host.export_backup(&destination), Err(Error::Entry(path)) if path == entry));
    assert!(!destination.exists());
    drop(listener);
    fs::remove_file(&entry)?;
    for target in [root.join("missing"), root.join(".dian")] {
        symlink(target, &entry)?;
        assert!(
            matches!(host.export_backup(&destination), Err(Error::Entry(path)) if path == entry)
        );
        assert!(!destination.exists());
        assert!(fs::symlink_metadata(&entry)?.file_type().is_symlink());
        fs::remove_file(&entry)?;
    }
    Ok(())
}

/* Behavior Contract: explicit mount/create, workspace identity and write-version guards.
Unknown schemas, altered identities and foreign requests fail before document mutation.
*/
use dian_application::{Coordinator, DocumentPath, Transaction};
use dian_core::{Document, OperationId, WorkspaceManifest, WritePlan};
use dian_host_fs::HostFs;
use std::{fs, path::Path};
type TestResult = Result<(), Box<dyn std::error::Error>>;

fn with_root(test: impl FnOnce(&Path) -> TestResult) -> TestResult {
    let root = std::env::temp_dir().join(format!("dian-mount-{}", OperationId::new()));
    fs::create_dir(&root)?;
    let result = test(&root);
    let cleanup = fs::remove_dir_all(root);
    result?;
    cleanup?;
    Ok(())
}

#[test]
fn opening_does_not_create_identity_and_explicit_creation_is_stable() -> TestResult {
    with_root(|root| {
        assert!(HostFs::open(root).is_err());
        assert!(!root.join(".dian").exists());
        let host = HostFs::create(root)?;
        let id = host.workspace_id();
        drop(host);
        assert_eq!(HostFs::open(root)?.workspace_id(), id);
        let before = fs::read(root.join(".dian/workspace.json"))?;
        assert!(HostFs::create(root).is_err());
        assert_eq!(fs::read(root.join(".dian/workspace.json"))?, before);
        Ok(())
    })
}

#[test]
fn unsupported_or_changed_manifest_blocks_an_existing_handle_before_staging() -> TestResult {
    for future in [true, false] {
        with_root(|root| {
            let host = HostFs::create(root)?;
            let id = host.workspace_id();
            let source = Document::new("保护内容".into(), "#123456".parse()?).render()?;
            let tx = Transaction::new(
                id,
                DocumentPath::new("note.md")?,
                WritePlan::new(OperationId::new(), None, source)?,
            );
            let changed = if future {
                format!("{{\"schema\":2,\"id\":\"{id}\"}}")
            } else {
                WorkspaceManifest::new().render()?
            };
            fs::write(root.join(".dian/workspace.json"), &changed)?;
            let mut coordinator = Coordinator::new(host);
            assert!(coordinator.commit(&tx).is_err());
            assert!(!root.join("note.md").exists());
            assert!(!root.join(".dian/pending.jsonl").exists());
            assert_eq!(
                fs::read_to_string(root.join(".dian/workspace.json"))?,
                changed
            );
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn foreign_workspace_request_is_rejected_without_a_pending_journal() -> TestResult {
    with_root(|root| {
        let host = HostFs::create(root)?;
        let foreign = WorkspaceManifest::new().id();
        let source = Document::new("其他工作区".into(), "#123456".parse()?).render()?;
        let tx = Transaction::new(
            foreign,
            DocumentPath::new("note.md")?,
            WritePlan::new(OperationId::new(), None, source)?,
        );
        let mut coordinator = Coordinator::new(host);
        assert!(matches!(
            coordinator.commit(&tx),
            Err(dian_application::Error::WorkspaceMismatch { .. })
        ));
        assert!(!root.join(".dian/pending.jsonl").exists());
        assert!(!root.join("note.md").exists());
        Ok(())
    })
}

#[test]
fn valid_prepared_manifest_recovers_identity_but_damaged_one_is_retained() -> TestResult {
    for valid in [true, false] {
        with_root(|root| {
            fs::create_dir(root.join(".dian"))?;
            let manifest = WorkspaceManifest::new();
            let raw = if valid {
                manifest.render()?
            } else {
                "truncated".into()
            };
            fs::write(root.join(".dian/workspace.json.part"), &raw)?;
            if valid {
                assert_eq!(HostFs::open(root)?.workspace_id(), manifest.id());
                assert!(!root.join(".dian/workspace.json.part").exists());
            } else {
                assert!(HostFs::open(root).is_err());
                assert_eq!(
                    fs::read_to_string(root.join(".dian/workspace.json.part"))?,
                    raw
                );
                assert!(!root.join(".dian/workspace.json").exists());
            }
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn future_workspace_is_rejected_before_creating_a_lock_or_other_metadata() -> TestResult {
    with_root(|root| {
        fs::create_dir(root.join(".dian"))?;
        let raw = format!(
            "{{\"schema\":2,\"id\":\"{}\"}}",
            WorkspaceManifest::new().id()
        );
        fs::write(root.join(".dian/workspace.json"), &raw)?;
        assert!(matches!(
            HostFs::open(root),
            Err(dian_host_fs::Error::Core(dian_core::Error::Schema(2)))
        ));
        assert!(HostFs::create(root).is_err());
        assert_eq!(fs::read_dir(root.join(".dian"))?.count(), 1);
        assert_eq!(fs::read_to_string(root.join(".dian/workspace.json"))?, raw);
        Ok(())
    })
}

#[test]
fn legacy_metadata_is_not_silently_given_a_new_identity() -> TestResult {
    for location in ["pending.jsonl", "completed/old.jsonl", "unknown.json"] {
        with_root(|root| {
            fs::create_dir(root.join(".dian"))?;
            fs::create_dir(root.join(".dian/completed"))?;
            let path = root.join(".dian").join(location);
            fs::write(&path, "legacy bytes")?;
            assert!(matches!(
                HostFs::create(root),
                Err(dian_host_fs::Error::UninitializedState(_))
            ));
            assert!(HostFs::open(root).is_err());
            assert!(!root.join(".dian/workspace.json").exists());
            assert_eq!(fs::read_to_string(path)?, "legacy bytes");
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn matching_manifest_links_are_cleaned_but_disagreement_is_retained() -> TestResult {
    for matching in [true, false] {
        with_root(|root| {
            let host = HostFs::create(root)?;
            let id = host.workspace_id();
            drop(host);
            let original = fs::read_to_string(root.join(".dian/workspace.json"))?;
            let prepared = if matching {
                original.clone()
            } else {
                WorkspaceManifest::new().render()?
            };
            fs::write(root.join(".dian/workspace.json.part"), &prepared)?;
            if matching {
                assert_eq!(HostFs::open(root)?.workspace_id(), id);
                assert!(!root.join(".dian/workspace.json.part").exists());
            } else {
                assert!(matches!(
                    HostFs::open(root),
                    Err(dian_host_fs::Error::JournalChanged(_))
                ));
                assert_eq!(
                    fs::read_to_string(root.join(".dian/workspace.json.part"))?,
                    prepared
                );
            }
            assert_eq!(
                fs::read_to_string(root.join(".dian/workspace.json"))?,
                original
            );
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn a_foreign_pending_record_cannot_replay_into_the_mounted_workspace() -> TestResult {
    with_root(|root| {
        let host = HostFs::create(root)?;
        let source = Document::new("外来事务".into(), "#123456".parse()?).render()?;
        let foreign = Transaction::new(
            WorkspaceManifest::new().id(),
            DocumentPath::new("note.md")?,
            WritePlan::new(OperationId::new(), None, source)?,
        );
        let raw = foreign.render_journal()?;
        fs::write(root.join(".dian/pending.jsonl"), &raw)?;
        let mut coordinator = Coordinator::new(host);
        assert!(matches!(
            coordinator.recover(),
            Err(dian_application::Error::WorkspaceMismatch { .. })
        ));
        assert!(matches!(
            coordinator.read(foreign.target()),
            Err(dian_application::Error::WorkspaceMismatch { .. })
        ));
        assert_eq!(fs::read_to_string(root.join(".dian/pending.jsonl"))?, raw);
        assert!(!root.join("note.md").exists());
        Ok(())
    })
}

#[test]
fn foreign_prepared_records_and_mismatched_completion_routes_are_not_published() -> TestResult {
    with_root(|root| {
        use dian_application::WorkspaceIo;
        let mut host = HostFs::create(root)?;
        let source = Document::new("目的地校验".into(), "#123456".parse()?).render()?;
        let foreign = Transaction::new(
            WorkspaceManifest::new().id(),
            DocumentPath::new("note.md")?,
            WritePlan::new(OperationId::new(), None, source.clone())?,
        );
        let raw = foreign.render_journal()?;
        assert!(host.stage(&raw).is_err());
        assert!(!root.join(".dian/pending.jsonl").exists());
        fs::write(root.join(".dian/pending.jsonl.part"), &raw)?;
        let mut coordinator = Coordinator::new(host);
        assert!(coordinator.recover().is_err());
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl.part"))?,
            raw
        );
        assert!(!root.join(".dian/pending.jsonl").exists());
        fs::remove_file(root.join(".dian/pending.jsonl.part"))?;
        let mut host = coordinator.into_io();
        let local = Transaction::new(
            host.workspace_id(),
            DocumentPath::new("note.md")?,
            WritePlan::new(OperationId::new(), None, source)?,
        );
        let other_operation = OperationId::new();
        assert!(
            host.record_completed(other_operation, &local.render_journal()?)
                .is_err()
        );
        assert!(host.completed(other_operation)?.is_none());
        Ok(())
    })
}

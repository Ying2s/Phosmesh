use crate::HostFs;
use dian_application::{Coordinator, DocumentPath, Outcome, Transaction, WorkspaceIo};
use dian_core::{Document, OperationId, WritePlan};
use std::{fs, path::Path};
type TestResult = Result<(), Box<dyn std::error::Error>>;

fn with_conflict(test: impl FnOnce(&Path, Transaction, Transaction) -> TestResult) -> TestResult {
    let root = std::env::temp_dir().join(format!("dian-handoff-{}", OperationId::new()));
    fs::create_dir(&root)?;
    let mut coordinator = Coordinator::new(HostFs::create(&root)?);
    let base = Document::new("handoff".into(), "#123456".parse()?).render()?;
    let external = base.replace("handoff", "external");
    fs::write(root.join("note.md"), &external)?;
    let old = Transaction::new(
        coordinator.workspace_id(),
        DocumentPath::new("note.md")?,
        WritePlan::new(
            OperationId::new(),
            Some(base.clone()),
            base.replace("handoff", "local"),
        )?,
    );
    assert!(matches!(
        coordinator.commit(&old)?,
        Outcome::Conflict { .. }
    ));
    let next = coordinator
        .review_conflict()?
        .prepare(OperationId::new(), old.plan().proposed().into())?;
    drop(coordinator);
    let result = test(&root, old, next);
    let cleanup = fs::remove_dir_all(root);
    result?;
    cleanup?;
    Ok(())
}

#[test]
fn complete_successor_preparation_recovers_before_any_observer_can_read() -> TestResult {
    with_conflict(|root, old, next| {
        let mut host = HostFs::open(root)?;
        host.prepare_supersession(&old.render_journal()?, &next.render_journal()?)?;
        let predecessor = root.join(format!(".dian/superseded/{}.jsonl", old.plan().operation()));
        let predecessor_part = crate::prepared_path(&predecessor);
        fs::hard_link(&predecessor, &predecessor_part)?;
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl"))?,
            old.render_journal()?
        );
        drop(host);
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        assert!(
            matches!(coordinator.read(old.target()), Err(dian_application::Error::Pending(id)) if id == next.plan().operation())
        );
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl"))?,
            old.render_journal()?
        );
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl.part"))?,
            next.render_journal()?
        );
        assert_eq!(
            fs::read_to_string(&predecessor_part)?,
            old.render_journal()?
        );
        assert!(matches!(
            coordinator.recover()?,
            Some(Outcome::Committed(_))
        ));
        assert!(!predecessor_part.exists());
        assert_eq!(
            coordinator.read(old.target())?.as_deref(),
            Some(next.plan().proposed())
        );
        assert_eq!(
            coordinator.into_io().superseded(old.plan().operation())?,
            Some(old.render_journal()?)
        );
        Ok(())
    })
}

#[test]
fn incomplete_or_inconsistent_handoff_preserves_both_journals() -> TestResult {
    for fault in [
        "partial",
        "archive",
        "completed_parent",
        "completed_successor",
        "retired_successor",
        "missing_parent",
    ] {
        with_conflict(|root, old, next| {
            let mut host = HostFs::open(root)?;
            host.prepare_supersession(&old.render_journal()?, &next.render_journal()?)?;
            let prepared = root.join(".dian/pending.jsonl.part");
            match fault {
                "partial" => fs::write(&prepared, "truncated")?,
                "archive" => fs::remove_file(
                    root.join(format!(".dian/superseded/{}.jsonl", old.plan().operation())),
                )?,
                "completed_parent" => {
                    host.record_completed(old.plan().operation(), &old.render_journal()?)?
                }
                "completed_successor" => {
                    host.record_completed(next.plan().operation(), &next.render_journal()?)?
                }
                "retired_successor" => fs::write(
                    root.join(format!(
                        ".dian/superseded/{}.jsonl",
                        next.plan().operation()
                    )),
                    next.render_journal()?,
                )?,
                "missing_parent" => fs::remove_file(root.join(".dian/pending.jsonl"))?,
                _ => return Err("unexpected fixture".into()),
            }
            let retained = fs::read_to_string(&prepared)?;
            assert!(host.pending_for_read().is_err(), "fault {fault}");
            assert_eq!(fs::read_to_string(&prepared)?, retained);
            assert!(host.pending().is_err(), "fault {fault}");
            assert_eq!(fs::read_to_string(&prepared)?, retained);
            if fault != "missing_parent" {
                assert_eq!(
                    fs::read_to_string(root.join(".dian/pending.jsonl"))?,
                    old.render_journal()?
                );
            }
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn completed_or_retired_operations_cannot_prepare_a_successor() -> TestResult {
    for fault in [
        "completed_parent",
        "completed_successor",
        "retired_successor",
    ] {
        with_conflict(|root, old, next| {
            let mut host = HostFs::open(root)?;
            let old_journal = old.render_journal()?;
            let next_journal = next.render_journal()?;
            match fault {
                "completed_parent" => {
                    host.record_completed(old.plan().operation(), &old_journal)?;
                }
                "completed_successor" => {
                    host.record_completed(next.plan().operation(), &next_journal)?;
                }
                "retired_successor" => fs::write(
                    root.join(format!(
                        ".dian/superseded/{}.jsonl",
                        next.plan().operation()
                    )),
                    &next_journal,
                )?,
                _ => return Err("unexpected fixture".into()),
            }
            let content = fs::read_to_string(root.join("note.md"))?;
            assert!(
                matches!(
                    host.prepare_supersession(&old_journal, &next_journal),
                    Err(crate::Error::JournalChanged(_))
                ),
                "fault {fault}"
            );
            assert_eq!(
                fs::read_to_string(root.join(".dian/pending.jsonl"))?,
                old_journal
            );
            assert_eq!(fs::read_to_string(root.join("note.md"))?, content);
            assert!(!root.join(".dian/pending.jsonl.part").exists());
            assert!(
                !root
                    .join(format!(".dian/superseded/{}.jsonl", old.plan().operation()))
                    .exists()
            );
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn publication_rechecks_each_journal_and_retains_changed_or_missing_records() -> TestResult {
    // Invoke the real final publication boundary after a deterministic external edit,
    // rather than relying on thread scheduling between validation and rename.
    for file in ["pending.jsonl", "pending.jsonl.part"] {
        for remove in [false, true] {
            with_conflict(|root, old, next| {
                let mut host = HostFs::open(root)?;
                let published = old.render_journal()?;
                let staged = next.render_journal()?;
                host.prepare_supersession(&published, &staged)?;
                let changed = root.join(".dian").join(file);
                if remove {
                    fs::remove_file(&changed)?;
                } else {
                    fs::write(&changed, "external journal bytes")?;
                }
                let pending = root.join(".dian/pending.jsonl");
                let prepared = root.join(".dian/pending.jsonl.part");
                let before_pending = fs::read(&pending).ok();
                let before_prepared = fs::read(&prepared).ok();
                let content = fs::read(root.join("note.md"))?;
                assert!(
                    matches!(
                        host.publish_resolution(&published, &staged),
                        Err(crate::Error::JournalChanged(_))
                    ),
                    "changed {file}, remove {remove}"
                );
                assert_eq!(fs::read(&pending).ok(), before_pending);
                assert_eq!(fs::read(&prepared).ok(), before_prepared);
                assert_eq!(fs::read(root.join("note.md"))?, content);
                assert_eq!(host.superseded(old.plan().operation())?, Some(published));
                Ok(())
            })?;
        }
    }
    Ok(())
}

/* Behavior Contract:
Workspace/path-bound edit sessions retain their initial bytes. Merge preparation cannot stage
or write content. Commit guards its observed revision; recovery revalidates durable evidence.
*/
use dian_application::{Coordinator, DocumentPath, Outcome, Submission, Transaction};
use dian_core::{Document, DocumentMerge, EditPreparation, EditorSession, OperationId};
use dian_host_fs::HostFs;
use std::{fs, path::Path};
mod support;
use support::{Fault, FaultIo};

type TestResult = Result<(), Box<dyn std::error::Error>>;

fn with_workspace(test: impl FnOnce(&Path) -> TestResult) -> TestResult {
    let root = std::env::temp_dir().join(format!("dian-editor-{}", OperationId::new()));
    fs::create_dir(&root)?;
    drop(HostFs::create(&root)?);
    let result = test(&root);
    let cleanup = fs::remove_dir_all(&root);
    result?;
    cleanup?;
    Ok(())
}

fn versions() -> dian_core::Result<(String, String, String)> {
    let mut doc = Document::new("编辑事务".into(), "#123456".parse()?);
    doc.body = "first\nsecond\nthird\n".into();
    let base = doc.render()?;
    doc.body = "local\nsecond\nthird\n".into();
    let local = doc.render()?;
    doc.body = "first\nsecond\nexternal\n".into();
    Ok((base, local, doc.render()?))
}

#[test]
fn clean_merge_commits_both_edits_and_replays_without_overwriting_later_content() -> TestResult {
    with_workspace(|root| {
        let (base, local, external) = versions()?;
        fs::write(root.join("note.md"), &base)?;
        let mut coordinator = Coordinator::new(FaultIo::open(root, Fault::None)?);
        let session = coordinator.begin_edit(DocumentPath::new("note.md")?)?;
        fs::write(root.join("note.md"), &external)?;
        let Submission::Ready(tx) =
            coordinator.prepare_edit(&session, OperationId::new(), &local)?
        else {
            return Err("expected ready submission".into());
        };
        assert_eq!(session.baseline(), base);
        assert_eq!(session.target().as_str(), "note.md");
        assert_eq!(session.workspace_id(), coordinator.workspace_id());
        assert_eq!(session.module(), tx.plan().module());
        assert!(!root.join(".dian/pending.jsonl").exists());
        assert_eq!(fs::read_to_string(root.join("note.md"))?, external);
        assert!(matches!(coordinator.commit(&tx)?, Outcome::Committed(_)));
        assert_eq!(
            Document::parse(&fs::read_to_string(root.join("note.md"))?)?.body,
            "local\nsecond\nexternal\n"
        );
        fs::write(root.join("note.md"), &local)?;
        let Outcome::Committed(receipt) = coordinator.commit(&tx)? else {
            return Err("expected receipt".into());
        };
        assert!(receipt.replayed());
        assert_eq!(fs::read_to_string(root.join("note.md"))?, local);
        Ok(())
    })
}

#[test]
fn later_changes_and_deletion_conflict_without_refreshing_the_session_baseline() -> TestResult {
    for delete in [false, true] {
        with_workspace(|root| {
            let (base, local, external) = versions()?;
            fs::write(root.join("note.md"), &base)?;
            let mut coordinator = Coordinator::new(HostFs::open(root)?);
            let session = coordinator.begin_edit(DocumentPath::new("note.md")?)?;
            fs::write(root.join("note.md"), &external)?;
            let Submission::Ready(tx) =
                coordinator.prepare_edit(&session, OperationId::new(), &local)?
            else {
                return Err("expected merge".into());
            };
            let later = external.replace("external", "later");
            let expected = if delete {
                fs::remove_file(root.join("note.md"))?;
                None
            } else {
                fs::write(root.join("note.md"), &later)?;
                Some(later)
            };
            let Outcome::Conflict {
                transaction,
                observed,
            } = coordinator.commit(&tx)?
            else {
                return Err("must conflict".into());
            };
            assert_eq!(observed, expected);
            assert_eq!(
                transaction
                    .plan()
                    .edit_evidence()
                    .ok_or("missing evidence")?
                    .base(),
                base
            );
            assert_eq!(session.baseline(), base);
            assert!(matches!(
                coordinator.prepare_edit(&session, OperationId::new(), &local),
                Err(dian_application::Error::Pending(_))
            ));
            drop(coordinator);
            let mut reopened = Coordinator::new(HostFs::open(root)?);
            assert!(matches!(
                reopened.recover()?,
                Some(Outcome::Conflict { .. })
            ));
            assert_eq!(fs::read_to_string(root.join("note.md")).ok(), expected);
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn merge_conflict_deletion_and_failed_reads_never_stage_a_transaction() -> TestResult {
    with_workspace(|root| {
        let (base, local, _) = versions()?;
        fs::write(root.join("note.md"), &base)?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        let session = coordinator.begin_edit(DocumentPath::new("note.md")?)?;
        let overlap = local.replace("local", "overlap");
        fs::write(root.join("note.md"), &overlap)?;
        assert!(matches!(
            coordinator.prepare_edit(&session, OperationId::new(), &local)?,
            Submission::Conflict(DocumentMerge::Conflict { .. })
        ));
        fs::remove_file(root.join("note.md"))?;
        assert!(matches!(
            coordinator.prepare_edit(&session, OperationId::new(), &base)?,
            Submission::Deleted { .. }
        ));
        assert!(
            coordinator
                .begin_edit(DocumentPath::new("note.md")?)
                .is_err()
        );
        fs::write(root.join("note.md"), "damaged")?;
        assert!(
            coordinator
                .prepare_edit(&session, OperationId::new(), &local)
                .is_err()
        );
        drop(coordinator);
        let mut failed = Coordinator::new(FaultIo::open(root, Fault::ReadFailure)?);
        assert!(matches!(
            failed.prepare_edit(&session, OperationId::new(), &local),
            Err(dian_application::Error::Storage { .. })
        ));
        assert!(!root.join(".dian/pending.jsonl").exists());
        assert_eq!(fs::read_to_string(root.join("note.md"))?, "damaged");
        Ok(())
    })
}

#[test]
fn foreign_sessions_fail_before_preparation_and_renames_do_not_retarget_writes() -> TestResult {
    with_workspace(|root| {
        let (base, local, _) = versions()?;
        fs::write(root.join("note.md"), &base)?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        let session = coordinator.begin_edit(DocumentPath::new("note.md")?)?;
        with_workspace(|other| {
            let mut foreign = Coordinator::new(HostFs::open(other)?);
            assert!(matches!(
                foreign.prepare_edit(&session, OperationId::new(), &local),
                Err(dian_application::Error::WorkspaceMismatch { .. })
            ));
            assert!(!other.join(".dian/pending.jsonl").exists());
            Ok(())
        })?;
        fs::rename(root.join("note.md"), root.join("renamed.md"))?;
        assert!(matches!(
            coordinator.prepare_edit(&session, OperationId::new(), &local)?,
            Submission::Conflict(_)
        ));
        assert_eq!(fs::read_to_string(root.join("renamed.md"))?, base);
        assert!(!root.join("note.md").exists());
        Ok(())
    })
}

#[test]
fn interrupted_merged_writes_recover_with_the_original_three_way_evidence() -> TestResult {
    for fault in [
        Fault::AfterStage,
        Fault::AfterReplace,
        Fault::BeforeSync,
        Fault::AfterCompletion,
        Fault::AfterClear,
    ] {
        with_workspace(|root| {
            let (base, local, external) = versions()?;
            fs::write(root.join("note.md"), &base)?;
            let mut coordinator = Coordinator::new(HostFs::open(root)?);
            let session = coordinator.begin_edit(DocumentPath::new("note.md")?)?;
            fs::write(root.join("note.md"), &external)?;
            let Submission::Ready(tx) =
                coordinator.prepare_edit(&session, OperationId::new(), &local)?
            else {
                return Err("expected merge".into());
            };
            assert_eq!(Transaction::parse_journal(&tx.render_journal()?)?, tx);
            drop(coordinator);
            let mut failing = Coordinator::new(FaultIo::open(root, fault)?);
            assert!(failing.commit(&tx).is_err(), "fault {fault:?}");
            drop(failing);
            let mut reopened = Coordinator::new(HostFs::open(root)?);
            if fault == Fault::AfterClear {
                assert!(reopened.recover()?.is_none());
            } else {
                assert!(matches!(reopened.recover()?, Some(Outcome::Committed(_))));
            }
            assert_eq!(
                fs::read_to_string(root.join("note.md"))?,
                tx.plan().proposed()
            );
            assert!(matches!(reopened.commit(&tx)?, Outcome::Committed(_)));
            let record = fs::read_to_string(
                root.join(format!(".dian/completed/{}.jsonl", tx.plan().operation())),
            )?;
            let recovered = Transaction::parse_journal(&record)?;
            assert_eq!(
                recovered
                    .plan()
                    .edit_evidence()
                    .ok_or("lost evidence")?
                    .base(),
                base
            );
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn pending_operations_appearing_during_editor_reads_block_session_and_preparation() -> TestResult {
    for opening in [false, true] {
        with_workspace(|root| {
            let (base, local, _) = versions()?;
            fs::write(root.join("note.md"), &base)?;
            let mut coordinator = Coordinator::new(HostFs::open(root)?);
            let session = coordinator.begin_edit(DocumentPath::new("note.md")?)?;
            drop(coordinator);
            let mut racing = Coordinator::new(FaultIo::open(root, Fault::PendingDuringRead)?);
            if opening {
                assert!(matches!(
                    racing.begin_edit(DocumentPath::new("note.md")?),
                    Err(dian_application::Error::Pending(_))
                ));
            } else {
                assert!(matches!(
                    racing.prepare_edit(&session, OperationId::new(), &local),
                    Err(dian_application::Error::Pending(_))
                ));
            }
            assert_eq!(fs::read_to_string(root.join("note.md"))?, base);
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn completion_identity_also_binds_the_original_edit_evidence() -> TestResult {
    with_workspace(|root| {
        let (base, local, external) = versions()?;
        fs::write(root.join("note.md"), &base)?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        let session = coordinator.begin_edit(DocumentPath::new("note.md")?)?;
        fs::write(root.join("note.md"), &external)?;
        let operation = OperationId::new();
        let Submission::Ready(tx) = coordinator.prepare_edit(&session, operation, &local)? else {
            return Err("expected merge".into());
        };
        assert!(matches!(coordinator.commit(&tx)?, Outcome::Committed(_)));
        let EditPreparation::Write(different_evidence) = EditorSession::new(external)?.prepare(
            operation,
            tx.plan().proposed(),
            tx.plan().baseline(),
        )?
        else {
            return Err("expected alternate plan".into());
        };
        assert_eq!(different_evidence.baseline(), tx.plan().baseline());
        assert_eq!(different_evidence.proposed(), tx.plan().proposed());
        let reused = Transaction::new(
            coordinator.workspace_id(),
            tx.target().clone(),
            different_evidence,
        );
        assert!(
            matches!(coordinator.commit(&reused), Err(dian_application::Error::OperationReuse(id)) if id == operation)
        );
        assert_eq!(
            fs::read_to_string(root.join("note.md"))?,
            tx.plan().proposed()
        );
        Ok(())
    })
}

#[test]
fn incoherent_durable_merge_evidence_is_retained_and_blocks_recovery() -> TestResult {
    with_workspace(|root| {
        let (base, local, external) = versions()?;
        fs::write(root.join("note.md"), &base)?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        let session = coordinator.begin_edit(DocumentPath::new("note.md")?)?;
        fs::write(root.join("note.md"), &external)?;
        let Submission::Ready(tx) =
            coordinator.prepare_edit(&session, OperationId::new(), &local)?
        else {
            return Err("expected merge".into());
        };
        let journal = tx.render_journal()?;
        let (header, plan) = journal.split_once('\n').ok_or("missing separator")?;
        // Keep each document valid, but change the observed body without changing the result.
        let damaged = format!(
            "{header}\n{}",
            plan.replacen("\\nexternal\\n", "\\nchanged\\n", 1)
        );
        assert_ne!(damaged, journal);
        assert!(Transaction::parse_journal(&damaged).is_err());
        drop(coordinator);
        let pending = root.join(".dian/pending.jsonl");
        fs::write(&pending, &damaged)?;
        let mut reopened = Coordinator::new(HostFs::open(root)?);
        assert!(reopened.recover().is_err());
        assert!(reopened.read(tx.target()).is_err());
        assert_eq!(fs::read_to_string(&pending)?, damaged);
        assert_eq!(fs::read_to_string(root.join("note.md"))?, external);
        Ok(())
    })
}

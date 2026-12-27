/* Unsaved conflict reviews bind workspace/path and the exact observed version. Choosing
content stages no I/O; commit preserves original evidence and follows normal recovery. */
use dian_application::{Coordinator, DocumentPath, Outcome, Transaction};
use dian_core::{Document, DocumentMerge, OperationId};
use dian_host_fs::HostFs;
use std::{fs, path::Path};
mod support;
use support::{Fault, FaultIo};
type TestResult = Result<(), Box<dyn std::error::Error>>;
fn with_workspace(test: impl FnOnce(&Path, String, String, String) -> TestResult) -> TestResult {
    let root = std::env::temp_dir().join(format!("dian-edit-choice-{}", OperationId::new()));
    fs::create_dir(&root)?;
    drop(HostFs::create(&root)?);
    let mut doc = Document::new("choice".into(), "#123456".parse()?);
    doc.body = "base\n".into();
    let base = doc.render()?;
    doc.body = "local\n".into();
    let local = doc.render()?;
    doc.body = "external\n".into();
    let external = doc.render()?;
    fs::write(root.join("note.md"), &base)?;
    let result = test(&root, base, local, external);
    let cleanup = fs::remove_dir_all(root);
    result?;
    cleanup?;
    Ok(())
}
#[test]
fn unsaved_review_commits_a_choice_with_original_evidence_and_historical_retry() -> TestResult {
    with_workspace(|root, base, local, external| {
        let mut c = Coordinator::new(FaultIo::open(root, Fault::None)?);
        let session = c.begin_edit(DocumentPath::new("note.md")?)?;
        fs::write(root.join("note.md"), &external)?;
        let attempted = OperationId::new();
        let review = c.review_edit_conflict(&session, attempted, &local)?;
        assert_eq!(review.session(), &session);
        assert_eq!(review.operation(), attempted);
        assert_eq!(review.local(), local);
        assert_eq!(review.observed(), Some(external.as_str()));
        assert!(matches!(review.preview(), DocumentMerge::Conflict { .. }));
        assert!(review.prepare(attempted, local.clone()).is_err());
        let chosen = local.replace("local", "chosen");
        let tx = review.prepare(OperationId::new(), chosen.clone())?;
        assert!(tx.supersedes().is_none());
        assert!(!root.join(".dian/pending.jsonl").exists());
        assert_eq!(fs::read_to_string(root.join("note.md"))?, external);
        assert_eq!(session.baseline(), base);
        assert_eq!(Transaction::parse_journal(&tx.render_journal()?)?, tx);
        assert!(matches!(c.commit(&tx)?, Outcome::Committed(_)));
        assert_eq!(c.read(session.target())?, Some(chosen));
        fs::write(root.join("note.md"), &external)?;
        let Outcome::Committed(receipt) = c.commit(&tx)? else {
            return Err("receipt".into());
        };
        assert!(receipt.replayed());
        assert_eq!(fs::read_to_string(root.join("note.md"))?, external);
        Ok(())
    })
}
#[test]
fn later_changes_and_deletion_keep_a_stale_choice_in_conflict() -> TestResult {
    for delete in [false, true] {
        with_workspace(|root, base, local, external| {
            let mut c = Coordinator::new(HostFs::open(root)?);
            let session = c.begin_edit(DocumentPath::new("note.md")?)?;
            fs::write(root.join("note.md"), &external)?;
            let review = c.review_edit_conflict(&session, OperationId::new(), &local)?;
            let tx = review.prepare(OperationId::new(), local.clone())?;
            let later = external.replace("external", "later");
            if delete {
                fs::remove_file(root.join("note.md"))?;
            } else {
                fs::write(root.join("note.md"), &later)?;
            }
            let Outcome::Conflict { observed, .. } = c.commit(&tx)? else {
                return Err("stale choice must conflict".into());
            };
            assert_eq!(
                observed.as_deref(),
                if delete { None } else { Some(later.as_str()) }
            );
            assert_eq!(tx.plan().edit_evidence().ok_or("evidence")?.base(), base);
            assert!(c.read(session.target()).is_err());
            let next = c
                .review_conflict()?
                .prepare(OperationId::new(), local.clone())?;
            assert!(matches!(c.commit(&next)?, Outcome::Committed(_)));
            Ok(())
        })?;
    }
    Ok(())
}
#[test]
fn reviewed_external_deletion_can_be_restored_explicitly() -> TestResult {
    with_workspace(|root, base, local, _| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let session = c.begin_edit(DocumentPath::new("note.md")?)?;
        fs::remove_file(root.join("note.md"))?;
        let review = c.review_edit_conflict(&session, OperationId::new(), &local)?;
        assert_eq!(review.observed(), None);
        let tx = review.prepare(OperationId::new(), local.clone())?;
        assert_eq!(tx.plan().baseline(), None);
        assert_eq!(tx.plan().edit_evidence().ok_or("evidence")?.base(), base);
        assert!(matches!(c.commit(&tx)?, Outcome::Committed(_)));
        assert_eq!(c.read(session.target())?, Some(local));
        Ok(())
    })
}
#[test]
fn interrupted_chosen_writes_recover_with_all_three_original_sources() -> TestResult {
    for fault in [
        Fault::AfterStage,
        Fault::AfterReplace,
        Fault::BeforeSync,
        Fault::AfterCompletion,
        Fault::AfterClear,
    ] {
        with_workspace(|root, base, local, external| {
            let mut c = Coordinator::new(HostFs::open(root)?);
            let session = c.begin_edit(DocumentPath::new("note.md")?)?;
            fs::write(root.join("note.md"), &external)?;
            let tx = c
                .review_edit_conflict(&session, OperationId::new(), &local)?
                .prepare(OperationId::new(), local.clone())?;
            drop(c);
            let mut failing = Coordinator::new(FaultIo::open(root, fault)?);
            assert!(failing.commit(&tx).is_err());
            drop(failing);
            let mut reopened = Coordinator::new(HostFs::open(root)?);
            if fault == Fault::AfterClear {
                assert!(reopened.recover()?.is_none());
            } else {
                assert!(matches!(reopened.recover()?, Some(Outcome::Committed(_))));
            }
            assert_eq!(reopened.read(session.target())?, Some(local.clone()));
            let record = fs::read_to_string(
                root.join(format!(".dian/completed/{}.jsonl", tx.plan().operation())),
            )?;
            let recovered = Transaction::parse_journal(&record)?;
            let evidence = recovered.plan().edit_evidence().ok_or("evidence")?;
            assert!(evidence.is_explicit());
            assert_eq!(evidence.base(), base);
            assert_eq!(evidence.local(), local);
            assert_eq!(evidence.external(), Some(external.as_str()));
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn review_admission_rejects_clean_deleted_invalid_foreign_and_failed_reads() -> TestResult {
    with_workspace(|root, base, local, external| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let session = c.begin_edit(DocumentPath::new("note.md")?)?;
        assert!(matches!(
            c.review_edit_conflict(&session, OperationId::new(), &local),
            Err(dian_application::Error::NoConflict)
        ));
        fs::remove_file(root.join("note.md"))?;
        assert!(matches!(
            c.review_edit_conflict(&session, OperationId::new(), &base),
            Err(dian_application::Error::NoConflict)
        ));
        fs::write(root.join("note.md"), &external)?;
        assert!(
            c.review_edit_conflict(&session, OperationId::new(), "broken")
                .is_err()
        );
        with_workspace(|other, _, _, _| {
            let mut foreign = Coordinator::new(HostFs::open(other)?);
            assert!(matches!(
                foreign.review_edit_conflict(&session, OperationId::new(), &local),
                Err(dian_application::Error::WorkspaceMismatch { .. })
            ));
            let tx = c
                .review_edit_conflict(&session, OperationId::new(), &local)?
                .prepare(OperationId::new(), local.clone())?;
            assert!(matches!(
                foreign.commit(&tx),
                Err(dian_application::Error::WorkspaceMismatch { .. })
            ));
            assert!(!other.join(".dian/pending.jsonl").exists());
            Ok(())
        })?;
        drop(c);
        let mut failed = Coordinator::new(FaultIo::open(root, Fault::ReadFailure)?);
        assert!(matches!(
            failed.review_edit_conflict(&session, OperationId::new(), &local),
            Err(dian_application::Error::Storage { .. })
        ));
        drop(failed);
        let mut racing = Coordinator::new(FaultIo::open(root, Fault::PendingDuringRead)?);
        assert!(matches!(
            racing.review_edit_conflict(&session, OperationId::new(), &local),
            Err(dian_application::Error::Pending(_))
        ));
        assert_eq!(fs::read_to_string(root.join("note.md"))?, external);
        Ok(())
    })
}

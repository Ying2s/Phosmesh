/* Behavior Contract: explicit resolution of a pending conflict.
Reviewed bytes are immutable. Archive the predecessor before publishing its successor;
never unblock observers between them. Recovery retains versions and refuses identity reuse.
*/
use dian_application::{Coordinator, DocumentPath, Outcome, Transaction, WorkspaceIo};
use dian_core::{Document, OperationId, WritePlan};
use dian_host_fs::HostFs;
use std::{fs, path::Path};
mod support;
use support::{Fault, FaultIo};

type TestResult = Result<(), Box<dyn std::error::Error>>;

fn with_workspace(test: impl FnOnce(&Path) -> TestResult) -> TestResult {
    let root = std::env::temp_dir().join(format!("dian-resolution-{}", OperationId::new()));
    fs::create_dir(&root)?;
    drop(HostFs::create(&root)?);
    let result = test(&root);
    let cleanup = fs::remove_dir_all(&root);
    result?;
    cleanup?;
    Ok(())
}

fn conflict(root: &Path) -> Result<(Transaction, String), Box<dyn std::error::Error>> {
    let mut doc = Document::new("解决".into(), "#123456".parse()?);
    doc.body = "base\n".into();
    let base = doc.render()?;
    doc.body = "local\n".into();
    let local = doc.render()?;
    doc.body = "external\n".into();
    let external = doc.render()?;
    fs::write(root.join("note.md"), &external)?;
    let mut coordinator = Coordinator::new(HostFs::open(root)?);
    let tx = Transaction::new(
        coordinator.workspace_id(),
        DocumentPath::new("note.md")?,
        WritePlan::new(OperationId::new(), Some(base), local)?,
    );
    assert!(matches!(coordinator.commit(&tx)?, Outcome::Conflict { .. }));
    Ok((tx, external))
}

#[test]
fn explicit_resolution_retains_the_predecessor_and_rejects_its_later_retry() -> TestResult {
    with_workspace(|root| {
        let (old, external) = conflict(root)?;
        let mut coordinator = Coordinator::new(FaultIo::open(root, Fault::None)?);
        let review = coordinator.review_conflict()?;
        assert_eq!(review.transaction(), &old);
        assert_eq!(review.observed(), Some(external.as_str()));
        let resolved = old.plan().proposed().replace("local", "chosen");
        let tx = review.prepare(OperationId::new(), resolved.clone())?;
        assert_eq!(tx.supersedes(), Some(old.plan().operation()));
        assert_eq!(Transaction::parse_journal(&tx.render_journal()?)?, tx);
        assert!(matches!(
            coordinator.read(old.target()),
            Err(dian_application::Error::Pending(_))
        ));
        assert!(matches!(coordinator.commit(&tx)?, Outcome::Committed(_)));
        assert_eq!(coordinator.read(old.target())?, Some(resolved));
        let mut io = coordinator.into_io();
        assert_eq!(
            io.superseded(old.plan().operation())?,
            Some(old.render_journal()?)
        );
        let mut reopened = Coordinator::new(io);
        assert!(
            matches!(reopened.commit(&old), Err(dian_application::Error::Superseded(id)) if id == old.plan().operation())
        );
        let Outcome::Committed(receipt) = reopened.commit(&tx)? else {
            return Err("expected replay".into());
        };
        assert!(receipt.replayed());
        Ok(())
    })
}

#[test]
fn stale_reviews_keep_new_external_content_and_can_be_resolved_again() -> TestResult {
    with_workspace(|root| {
        let (old, external) = conflict(root)?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        let review = coordinator.review_conflict()?;
        let chosen = old.plan().proposed().replace("local", "chosen");
        let tx = review.prepare(OperationId::new(), chosen.clone())?;
        let later = external.replace("external", "later");
        fs::write(root.join("note.md"), &later)?;
        let Outcome::Conflict {
            transaction,
            observed,
        } = coordinator.commit(&tx)?
        else {
            return Err("stale review must conflict".into());
        };
        assert_eq!(transaction, tx);
        assert_eq!(observed.as_deref(), Some(later.as_str()));
        assert_eq!(fs::read_to_string(root.join("note.md"))?, later);
        let next = coordinator
            .review_conflict()?
            .prepare(OperationId::new(), chosen.clone())?;
        assert!(matches!(coordinator.commit(&next)?, Outcome::Committed(_)));
        assert_eq!(coordinator.read(old.target())?, Some(chosen));
        let mut io = coordinator.into_io();
        assert_eq!(
            io.superseded(old.plan().operation())?,
            Some(old.render_journal()?)
        );
        assert_eq!(
            io.superseded(tx.plan().operation())?,
            Some(tx.render_journal()?)
        );
        Ok(())
    })
}

#[test]
fn deletion_can_be_explicitly_restored_and_invalid_resolutions_cannot_stage() -> TestResult {
    with_workspace(|root| {
        let (old, _) = conflict(root)?;
        fs::remove_file(root.join("note.md"))?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        let review = coordinator.review_conflict()?;
        assert!(review.observed().is_none());
        assert!(
            review
                .prepare(old.plan().operation(), old.plan().proposed().into())
                .is_err()
        );
        assert!(review.prepare(OperationId::new(), "broken".into()).is_err());
        assert!(
            review
                .prepare(
                    OperationId::new(),
                    Document::new("foreign".into(), "#123456".parse()?).render()?
                )
                .is_err()
        );
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl"))?,
            old.render_journal()?
        );
        let tx = review.prepare(OperationId::new(), old.plan().proposed().into())?;
        assert!(matches!(coordinator.commit(&tx)?, Outcome::Committed(_)));
        assert_eq!(
            coordinator.read(old.target())?.as_deref(),
            Some(old.plan().proposed())
        );
        Ok(())
    })
}

#[test]
fn interrupted_resolution_publication_and_document_writes_recover() -> TestResult {
    for fault in [
        Fault::AfterStage,
        Fault::AfterReplace,
        Fault::BeforeSync,
        Fault::AfterCompletion,
        Fault::AfterClear,
    ] {
        with_workspace(|root| {
            let (old, _) = conflict(root)?;
            let mut coordinator = Coordinator::new(HostFs::open(root)?);
            let tx = coordinator
                .review_conflict()?
                .prepare(OperationId::new(), old.plan().proposed().into())?;
            drop(coordinator);
            let mut failing = Coordinator::new(FaultIo::open(root, fault)?);
            assert!(failing.commit(&tx).is_err());
            drop(failing);
            let mut reopened = Coordinator::new(HostFs::open(root)?);
            if fault == Fault::AfterClear {
                assert!(reopened.recover()?.is_none());
            } else {
                assert!(matches!(reopened.recover()?, Some(Outcome::Committed(_))));
            }
            assert_eq!(
                reopened.read(old.target())?.as_deref(),
                Some(tx.plan().proposed())
            );
            assert!(matches!(
                reopened.commit(&old),
                Err(dian_application::Error::Superseded(_))
            ));
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn choosing_the_external_version_completes_without_replacing_its_bytes() -> TestResult {
    with_workspace(|root| {
        let (old, external) = conflict(root)?;
        let mut coordinator = Coordinator::new(FaultIo::open(root, Fault::None)?);
        let next = coordinator
            .review_conflict()?
            .prepare(OperationId::new(), external.clone())?;
        assert!(matches!(coordinator.commit(&next)?, Outcome::Committed(_)));
        let io = coordinator.into_io();
        assert_eq!(io.replacements, 0);
        assert_eq!(fs::read_to_string(root.join("note.md"))?, external);
        assert!(
            root.join(format!(".dian/superseded/{}.jsonl", old.plan().operation()))
                .exists()
        );
        Ok(())
    })
}

#[test]
fn an_archive_without_successor_intent_keeps_the_original_operation_recoverable() -> TestResult {
    for prepared_archive in [false, true] {
        with_workspace(|root| {
            let (old, _) = conflict(root)?;
            let suffix = if prepared_archive {
                ".jsonl.part"
            } else {
                ".jsonl"
            };
            fs::write(
                root.join(format!(
                    ".dian/superseded/{}{suffix}",
                    old.plan().operation()
                )),
                old.render_journal()?,
            )?;
            let mut coordinator = Coordinator::new(HostFs::open(root)?);
            assert!(
                matches!(coordinator.recover()?, Some(Outcome::Conflict { transaction, .. }) if transaction == old)
            );
            assert!(matches!(
                coordinator.commit(&old)?,
                Outcome::Conflict { .. }
            ));
            let next = coordinator
                .review_conflict()?
                .prepare(OperationId::new(), old.plan().proposed().into())?;
            assert!(matches!(coordinator.commit(&next)?, Outcome::Committed(_)));
            assert!(matches!(
                coordinator.commit(&old),
                Err(dian_application::Error::Superseded(_))
            ));
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn stale_alternative_reviews_cannot_supersede_a_completed_or_different_operation() -> TestResult {
    with_workspace(|root| {
        let (old, _) = conflict(root)?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        let review = coordinator.review_conflict()?;
        let first = review.prepare(OperationId::new(), old.plan().proposed().into())?;
        let alternate = review.prepare(OperationId::new(), old.plan().proposed().into())?;
        assert!(matches!(coordinator.commit(&first)?, Outcome::Committed(_)));
        assert!(matches!(
            coordinator.commit(&alternate),
            Err(dian_application::Error::NoConflict)
        ));
        assert!(matches!(
            coordinator.review_conflict(),
            Err(dian_application::Error::NoConflict)
        ));
        let changed = Transaction::new(
            coordinator.workspace_id(),
            old.target().clone(),
            WritePlan::new(old.plan().operation(), None, old.plan().proposed().into())?,
        );
        assert!(matches!(
            coordinator.commit(&changed),
            Err(dian_application::Error::OperationReuse(_))
        ));
        Ok(())
    })
}

#[test]
fn malformed_current_content_is_displayable_but_cannot_be_erased_by_resolution() -> TestResult {
    with_workspace(|root| {
        let (old, _) = conflict(root)?;
        fs::write(root.join("note.md"), "partial provider write")?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        let review = coordinator.review_conflict()?;
        assert_eq!(review.observed(), Some("partial provider write"));
        assert!(
            review
                .prepare(OperationId::new(), old.plan().proposed().into())
                .is_err()
        );
        assert_eq!(
            fs::read_to_string(root.join("note.md"))?,
            "partial provider write"
        );
        assert_eq!(fs::read_dir(root.join(".dian/superseded"))?.count(), 0);
        Ok(())
    })
}

#[test]
fn resolution_history_accepts_64_links_and_rejects_the_next_before_staging() -> TestResult {
    with_workspace(|root| {
        let (old, external) = conflict(root)?;
        // Fixed-length on-disk history fixture, built without 64 complete write transactions.
        // Recovery still reads and verifies every real archive through the host adapter.
        let mut latest = old.clone();
        for index in 0..64 {
            let predecessor = latest.render_journal()?;
            fs::write(
                root.join(format!(
                    ".dian/superseded/{}.jsonl",
                    latest.plan().operation()
                )),
                &predecessor,
            )?;
            let plan = latest.plan().resolve(
                OperationId::new(),
                Some(external.replace("external", &format!("external-{index}"))),
                old.plan().proposed().into(),
            )?;
            let header = format!(
                r#"{{"schema":3,"workspace":"{}","target":"note.md","supersedes":{{"operation":"{}","fingerprint":"{}"}}}}"#,
                old.workspace_id(),
                latest.plan().operation(),
                dian_core::fingerprint(predecessor.as_bytes())
            );
            latest = Transaction::parse_journal(&format!("{header}\n{}", plan.render_journal()?))?;
        }
        fs::write(root.join(".dian/pending.jsonl"), latest.render_journal()?)?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        assert!(matches!(
            coordinator.recover()?,
            Some(Outcome::Conflict { .. })
        ));
        let rejected = coordinator
            .review_conflict()?
            .prepare(OperationId::new(), old.plan().proposed().into())?;
        assert!(matches!(
            coordinator.commit(&rejected),
            Err(dian_application::Error::Protocol(
                dian_application::ProtocolError::ResolutionLimit(64)
            ))
        ));
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl"))?,
            latest.render_journal()?
        );
        assert_eq!(fs::read_dir(root.join(".dian/superseded"))?.count(), 64);
        assert!(!root.join(".dian/pending.jsonl.part").exists());
        // Losing even the oldest predecessor must block subsequent recovery.
        fs::remove_file(root.join(format!(".dian/superseded/{}.jsonl", old.plan().operation())))?;
        assert!(coordinator.recover().is_err());
        fs::write(
            root.join(format!(".dian/superseded/{}.jsonl", old.plan().operation())),
            old.render_journal()?,
        )?;
        // A pre-existing 65-link journal must also fail at recovery, independently of admission.
        fs::write(
            root.join(format!(
                ".dian/superseded/{}.jsonl",
                latest.plan().operation()
            )),
            latest.render_journal()?,
        )?;
        fs::write(root.join(".dian/pending.jsonl"), rejected.render_journal()?)?;
        assert!(matches!(
            coordinator.recover(),
            Err(dian_application::Error::Protocol(
                dian_application::ProtocolError::ResolutionLimit(64)
            ))
        ));
        Ok(())
    })
}

#[test]
fn resolved_merge_keeps_the_original_editor_evidence_in_its_archive() -> TestResult {
    with_workspace(|root| {
        let mut doc = Document::new("merged".into(), "#123456".parse()?);
        doc.body = "one\ntwo\nthree\n".into();
        let base = doc.render()?;
        fs::write(root.join("note.md"), &base)?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        let session = coordinator.begin_edit(DocumentPath::new("note.md")?)?;
        doc.body = "local\ntwo\nthree\n".into();
        let local = doc.render()?;
        doc.body = "one\ntwo\nexternal\n".into();
        fs::write(root.join("note.md"), doc.render()?)?;
        let dian_application::Submission::Ready(merged) =
            coordinator.prepare_edit(&session, OperationId::new(), &local)?
        else {
            return Err("expected merge".into());
        };
        fs::write(
            root.join("note.md"),
            doc.render()?.replace("external", "later"),
        )?;
        assert!(matches!(
            coordinator.commit(&merged)?,
            Outcome::Conflict { .. }
        ));
        let next = coordinator
            .review_conflict()?
            .prepare(OperationId::new(), merged.plan().proposed().into())?;
        assert!(matches!(coordinator.commit(&next)?, Outcome::Committed(_)));
        let mut io = coordinator.into_io();
        let archived = Transaction::parse_journal(
            &io.superseded(merged.plan().operation())?
                .ok_or("missing archive")?,
        )?;
        let evidence = archived
            .plan()
            .edit_evidence()
            .ok_or("missing original editor evidence")?;
        assert_eq!(evidence.base(), base);
        assert_eq!(evidence.local(), local);
        Ok(())
    })
}

#[test]
fn cyclic_history_and_missing_archive_records_never_publish_success() -> TestResult {
    with_workspace(|root| {
        let (old, external) = conflict(root)?;
        let current_id = OperationId::new();
        let previous_id = OperationId::new();
        let previous_plan = old.plan().resolve(
            previous_id,
            Some(external.clone()),
            old.plan().proposed().into(),
        )?;
        let previous_header = format!(
            r#"{{"schema":3,"workspace":"{}","target":"note.md","supersedes":{{"operation":"{}","fingerprint":"{}"}}}}"#,
            old.workspace_id(),
            current_id,
            "0".repeat(64)
        );
        let previous = format!("{previous_header}\n{}", previous_plan.render_journal()?);
        let current_plan = previous_plan.resolve(
            current_id,
            Some(external.replace("external", "newer")),
            old.plan().proposed().into(),
        )?;
        let current_header = format!(
            r#"{{"schema":3,"workspace":"{}","target":"note.md","supersedes":{{"operation":"{}","fingerprint":"{}"}}}}"#,
            old.workspace_id(),
            previous_id,
            dian_core::fingerprint(previous.as_bytes())
        );
        let current = format!("{current_header}\n{}", current_plan.render_journal()?);
        let archive = root.join(format!(".dian/superseded/{previous_id}.jsonl"));
        fs::write(&archive, previous)?;
        fs::write(root.join(".dian/pending.jsonl"), &current)?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        assert!(
            matches!(coordinator.recover(), Err(dian_application::Error::Protocol(dian_application::ProtocolError::Journal(message))) if message.contains("cycle"))
        );
        fs::remove_file(&archive)?;
        assert!(coordinator.recover().is_err());
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl"))?,
            current
        );
        assert_eq!(fs::read_to_string(root.join("note.md"))?, external);
        Ok(())
    })
}

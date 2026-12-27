/* Given a pending conflict with damaged body markers, explicit repair journals retain
raw bytes before write, bind the reviewed version, and recover through normal durability steps. */
use dian_application::{Coordinator, DocumentPath, Outcome, Transaction};
use dian_core::{BlockId, Document, OperationId, WritePlan};
use dian_host_fs::HostFs;
use std::{fs, path::Path};
mod support;
use support::{Fault, FaultIo};
type TestResult = Result<(), Box<dyn std::error::Error>>;

fn with_conflict(test: impl FnOnce(&Path, Transaction, String) -> TestResult) -> TestResult {
    let root = std::env::temp_dir().join(format!("dian-repair-{}", OperationId::new()));
    fs::create_dir(&root)?;
    let mut c = Coordinator::new(HostFs::create(&root)?);
    let base = Document::new("repair".into(), "#123456".parse()?).render()?;
    let block = BlockId::new();
    let damaged =
        format!("{base}<!-- dian:block:{block} -->\nfirst\n<!-- dian:block:{block} -->\nsecond\n");
    fs::write(root.join("note.md"), &damaged)?;
    let old = Transaction::new(
        c.workspace_id(),
        DocumentPath::new("note.md")?,
        WritePlan::new(
            OperationId::new(),
            Some(base.clone()),
            base.replace("repair", "local"),
        )?,
    );
    assert!(matches!(c.commit(&old)?, Outcome::Conflict { .. }));
    drop(c);
    let result = test(&root, old, damaged);
    let cleanup = fs::remove_dir_all(root);
    result?;
    cleanup?;
    Ok(())
}

#[test]
fn explicit_repair_keeps_raw_source_in_durable_receipt_and_predecessor_in_archive() -> TestResult {
    with_conflict(|root, old, damaged| {
        let mut c = Coordinator::new(FaultIo::open(root, Fault::None)?);
        let review = c.review_conflict()?;
        assert_eq!(review.observed(), Some(damaged.as_str()));
        assert!(
            review
                .prepare(OperationId::new(), old.plan().proposed().into())
                .is_err()
        );
        let next = review.prepare_repair(OperationId::new(), old.plan().proposed().into())?;
        assert_eq!(Transaction::parse_journal(&next.render_journal()?)?, next);
        assert!(matches!(c.commit(&next)?, Outcome::Committed(_)));
        assert_eq!(
            c.read(old.target())?.as_deref(),
            Some(old.plan().proposed())
        );
        let receipt = fs::read_to_string(
            root.join(format!(".dian/completed/{}.jsonl", next.plan().operation())),
        )?;
        assert_eq!(
            Transaction::parse_journal(&receipt)?.plan().baseline(),
            Some(damaged.as_str())
        );
        assert_eq!(
            fs::read_to_string(
                root.join(format!(".dian/superseded/{}.jsonl", old.plan().operation()))
            )?,
            old.render_journal()?
        );
        fs::write(root.join("note.md"), &damaged)?;
        let Outcome::Committed(replayed) = c.commit(&next)? else {
            return Err("replay".into());
        };
        assert!(replayed.replayed());
        assert_eq!(fs::read_to_string(root.join("note.md"))?, damaged);
        Ok(())
    })
}

#[test]
fn later_edits_and_deletion_are_never_overwritten_by_a_reviewed_repair() -> TestResult {
    for deleted in [false, true] {
        with_conflict(|root, old, damaged| {
            let mut c = Coordinator::new(HostFs::open(root)?);
            let next = c
                .review_conflict()?
                .prepare_repair(OperationId::new(), old.plan().proposed().into())?;
            let later = damaged.replace("first", "later");
            if deleted {
                fs::remove_file(root.join("note.md"))?;
            } else {
                fs::write(root.join("note.md"), &later)?;
            }
            let Outcome::Conflict { observed, .. } = c.commit(&next)? else {
                return Err("stale repair must conflict".into());
            };
            assert_eq!(
                observed.as_deref(),
                if deleted { None } else { Some(later.as_str()) }
            );
            assert_eq!(
                fs::read_to_string(root.join(".dian/pending.jsonl"))?,
                next.render_journal()?
            );
            assert!(c.read(old.target()).is_err());
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn interrupted_repairs_recover_without_losing_the_damaged_original() -> TestResult {
    for fault in [
        Fault::AfterStage,
        Fault::AfterReplace,
        Fault::BeforeSync,
        Fault::AfterCompletion,
        Fault::AfterClear,
    ] {
        with_conflict(|root, old, damaged| {
            let mut c = Coordinator::new(HostFs::open(root)?);
            let next = c
                .review_conflict()?
                .prepare_repair(OperationId::new(), old.plan().proposed().into())?;
            drop(c);
            let mut failing = Coordinator::new(FaultIo::open(root, fault)?);
            assert!(failing.commit(&next).is_err());
            drop(failing);
            let mut reopened = Coordinator::new(HostFs::open(root)?);
            if fault == Fault::AfterClear {
                assert!(reopened.recover()?.is_none());
            } else {
                assert!(matches!(reopened.recover()?, Some(Outcome::Committed(_))));
            }
            assert_eq!(
                reopened.read(old.target())?.as_deref(),
                Some(old.plan().proposed())
            );
            let receipt = fs::read_to_string(
                root.join(format!(".dian/completed/{}.jsonl", next.plan().operation())),
            )?;
            assert_eq!(
                Transaction::parse_journal(&receipt)?.plan().baseline(),
                Some(damaged.as_str())
            );
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn repair_rejects_unconfirmed_headers_foreign_identity_and_deletion_without_staging() -> TestResult
{
    for kind in [
        "unknown_version",
        "bad_header",
        "foreign",
        "valid",
        "deleted",
    ] {
        with_conflict(|root, old, damaged| {
            let source = match kind {
                "unknown_version" => Some(damaged.replacen("schema: 1", "schema: 99", 1)),
                "bad_header" => Some("---\ndian:".into()),
                "foreign" => Some(
                    damaged.replace(
                        &old.plan().module().to_string(),
                        &Document::new("other".into(), "#123456".parse()?)
                            .id()
                            .to_string(),
                    ),
                ),
                "valid" => Some(old.plan().proposed().replace("local", "external")),
                "deleted" => None,
                _ => return Err("fixture".into()),
            };
            if let Some(source) = &source {
                fs::write(root.join("note.md"), source)?;
            } else {
                fs::remove_file(root.join("note.md"))?;
            }
            let mut c = Coordinator::new(HostFs::open(root)?);
            let review = c.review_conflict()?;
            assert!(
                review
                    .prepare_repair(OperationId::new(), old.plan().proposed().into())
                    .is_err(),
                "{kind}"
            );
            assert_eq!(
                fs::read_to_string(root.join(".dian/pending.jsonl"))?,
                old.render_journal()?
            );
            assert_eq!(fs::read_dir(root.join(".dian/superseded"))?.count(), 0);
            assert!(!root.join(".dian/pending.jsonl.part").exists());
            assert_eq!(review.observed(), source.as_deref());
            Ok(())
        })?;
    }
    Ok(())
}

/* Explicit graph choices retain predecessor evidence and use the shared durable handoff.
A later external change remains a conflict; no stale review can overwrite another operation. */
use dian_application::{Coordinator, GraphOutcome, GraphTransaction, WorkspaceIo};
use dian_core::{Graph, GraphState, GraphWritePlan, OperationId};
use dian_host_fs::HostFs;
use std::{fs, path::Path};
mod support;
use support::{Fault, FaultIo};
type TestResult = Result<(), Box<dyn std::error::Error>>;
fn with_conflict(test: impl FnOnce(&Path, GraphTransaction, String) -> TestResult) -> TestResult {
    let root = std::env::temp_dir().join(format!("dian-graph-resolution-{}", OperationId::new()));
    fs::create_dir(&root)?;
    let mut c = Coordinator::new(HostFs::create(&root)?);
    let base = GraphState::new(Graph::default())?.render()?;
    let external = format!(" {base}\n");
    fs::write(root.join(".dian/graph.json"), &external)?;
    let old = GraphTransaction::new(
        c.workspace_id(),
        GraphWritePlan::new(OperationId::new(), Some(base.clone()), format!("{base} "))?,
    );
    assert!(matches!(
        c.commit_graph(&old)?,
        GraphOutcome::Conflict { .. }
    ));
    drop(c);
    let result = test(&root, old, external);
    let cleanup = fs::remove_dir_all(root);
    result?;
    cleanup?;
    Ok(())
}
#[test]
fn external_choice_archives_original_without_replacement_and_retires_old_operation() -> TestResult {
    with_conflict(|root, old, external| {
        let mut c = Coordinator::new(FaultIo::open(root, Fault::None)?);
        let review = c.review_graph_conflict()?;
        assert_eq!(review.transaction(), &old);
        assert_eq!(review.observed(), Some(external.as_str()));
        let next = review.prepare(OperationId::new(), external.clone())?;
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl"))?,
            old.render_journal()?
        );
        assert!(matches!(c.commit_graph(&next)?, GraphOutcome::Committed(_)));
        assert!(matches!(
            c.commit_graph(&old),
            Err(dian_application::Error::Superseded(_))
        ));
        let mut io = c.into_io();
        assert_eq!(io.replacements, 0);
        assert_eq!(
            io.superseded(old.plan().operation())?,
            Some(old.render_journal()?)
        );
        fs::write(root.join(".dian/graph.json"), format!("{external} "))?;
        let mut c = Coordinator::new(io);
        let GraphOutcome::Committed(receipt) = c.commit_graph(&next)? else {
            return Err("replay".into());
        };
        assert!(receipt.replayed());
        assert_eq!(
            fs::read_to_string(root.join(".dian/graph.json"))?,
            format!("{external} ")
        );
        assert!(matches!(
            c.commit_graph(&review.prepare(OperationId::new(), external)?),
            Err(dian_application::Error::NoConflict)
        ));
        Ok(())
    })
}
#[test]
fn later_change_or_deletion_conflicts_again_and_can_be_explicitly_restored() -> TestResult {
    for delete in [false, true] {
        with_conflict(|root, old, external| {
            let mut c = Coordinator::new(HostFs::open(root)?);
            let review = c.review_graph_conflict()?;
            let next = review.prepare(OperationId::new(), old.plan().proposed().into())?;
            if delete {
                fs::remove_file(root.join(".dian/graph.json"))?;
            } else {
                fs::write(root.join(".dian/graph.json"), format!("{external} "))?;
            }
            assert!(matches!(
                c.commit_graph(&next)?,
                GraphOutcome::Conflict { .. }
            ));
            assert!(c.load_graph().is_err());
            let final_tx = c
                .review_graph_conflict()?
                .prepare(OperationId::new(), old.plan().proposed().into())?;
            assert!(matches!(
                c.commit_graph(&final_tx)?,
                GraphOutcome::Committed(_)
            ));
            assert_eq!(
                c.load_graph()?.ok_or("graph")?.baseline(),
                old.plan().proposed()
            );
            Ok(())
        })?;
    }
    Ok(())
}
#[test]
fn choices_recover_after_each_durable_submission_boundary() -> TestResult {
    for fault in [
        Fault::AfterStage,
        Fault::AfterReplace,
        Fault::BeforeSync,
        Fault::AfterCompletion,
        Fault::AfterClear,
    ] {
        with_conflict(|root, old, _| {
            let mut c = Coordinator::new(HostFs::open(root)?);
            let next = c
                .review_graph_conflict()?
                .prepare(OperationId::new(), old.plan().proposed().into())?;
            drop(c);
            let mut c = Coordinator::new(FaultIo::open(root, fault)?);
            assert!(c.commit_graph(&next).is_err());
            drop(c);
            let mut c = Coordinator::new(HostFs::open(root)?);
            if fault == Fault::AfterClear {
                assert!(c.recover_graph()?.is_none());
            } else {
                assert!(matches!(
                    c.recover_graph()?,
                    Some(GraphOutcome::Committed(_))
                ));
            }
            assert_eq!(
                c.load_graph()?.ok_or("graph")?.baseline(),
                next.plan().proposed()
            );
            assert_eq!(
                c.into_io().superseded(old.plan().operation())?,
                Some(old.render_journal()?)
            );
            Ok(())
        })?;
    }
    Ok(())
}

fn successor(
    old: &GraphTransaction,
    observed: String,
) -> Result<GraphTransaction, Box<dyn std::error::Error>> {
    let source = old.render_journal()?;
    let plan = old.plan().resolve(
        OperationId::new(),
        Some(observed),
        old.plan().proposed().into(),
    )?;
    let header = format!(
        r#"{{"schema":5,"workspace":"{}","target":"graph","supersedes":{{"operation":"{}","fingerprint":"{}"}}}}"#,
        old.workspace_id(),
        old.plan().operation(),
        dian_core::fingerprint(source.as_bytes())
    );
    Ok(GraphTransaction::parse_journal(&format!(
        "{header}\n{}",
        plan.render_journal()?
    ))?)
}
#[test]
fn complete_preparation_recovers_and_archive_only_window_keeps_original_active() -> TestResult {
    with_conflict(|root, old, external| {
        let archive = root.join(format!(".dian/superseded/{}.jsonl", old.plan().operation()));
        fs::write(&archive, old.render_journal()?)?;
        let mut c = Coordinator::new(HostFs::open(root)?);
        assert!(matches!(
            c.commit_graph(&old)?,
            GraphOutcome::Conflict { .. }
        ));
        let next = c
            .review_graph_conflict()?
            .prepare(OperationId::new(), old.plan().proposed().into())?;
        let mut host = c.into_io();
        assert!(host.stage(&next.render_journal()?).is_err());
        fs::write(
            root.join(".dian/pending.jsonl.part"),
            next.render_journal()?,
        )?;
        drop(host);
        let mut c = Coordinator::new(HostFs::open(root)?);
        assert!(
            matches!(c.load_graph(), Err(dian_application::Error::Pending(id)) if id == next.plan().operation())
        );
        assert_eq!(fs::read_to_string(root.join(".dian/graph.json"))?, external);
        assert!(matches!(
            c.recover_graph()?,
            Some(GraphOutcome::Committed(_))
        ));
        assert_eq!(
            c.load_graph()?.ok_or("graph")?.baseline(),
            old.plan().proposed()
        );
        Ok(())
    })
}
#[test]
fn inconsistent_preparation_keeps_both_journals_and_the_graph() -> TestResult {
    for fault in [
        "partial",
        "archive_missing",
        "archive_changed",
        "parent_missing",
        "completed_parent",
        "completed_successor",
        "retired_successor",
    ] {
        with_conflict(|root, old, external| {
            let next = successor(&old, external.clone())?;
            let archive = root.join(format!(".dian/superseded/{}.jsonl", old.plan().operation()));
            fs::write(&archive, old.render_journal()?)?;
            let prepared = root.join(".dian/pending.jsonl.part");
            fs::write(&prepared, next.render_journal()?)?;
            let mut host = HostFs::open(root)?;
            match fault {
                "partial" => fs::write(&prepared, "truncated")?,
                "archive_missing" => fs::remove_file(&archive)?,
                "archive_changed" => fs::write(&archive, old.render_journal()? + " ")?,
                "parent_missing" => fs::remove_file(root.join(".dian/pending.jsonl"))?,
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
                _ => return Err("fixture".into()),
            }
            let retained = fs::read_to_string(&prepared)?;
            assert!(host.pending().is_err(), "{fault}");
            assert_eq!(fs::read_to_string(&prepared)?, retained);
            assert_eq!(fs::read_to_string(root.join(".dian/graph.json"))?, external);
            if fault != "parent_missing" {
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
fn review_admission_rejects_failed_reads_changed_journals_and_nonconflicts() -> TestResult {
    for fault in [Fault::ReadFailure, Fault::GraphJournalDuringRead] {
        with_conflict(|root, _, external| {
            let mut c = Coordinator::new(FaultIo::open(root, fault)?);
            let result = c.review_graph_conflict();
            if fault == Fault::GraphJournalDuringRead {
                assert!(matches!(
                    result,
                    Err(dian_application::Error::JournalVerification(_))
                ));
            } else {
                assert!(matches!(
                    result,
                    Err(dian_application::Error::Storage { .. })
                ));
            }
            assert_eq!(fs::read_to_string(root.join(".dian/graph.json"))?, external);
            Ok(())
        })?;
    }
    with_conflict(|root, old, _| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        for unchanged in [
            old.plan().baseline().ok_or("baseline")?,
            old.plan().proposed(),
        ] {
            fs::write(root.join(".dian/graph.json"), unchanged)?;
            assert!(matches!(
                c.review_graph_conflict(),
                Err(dian_application::Error::NoConflict)
            ));
        }
        fs::write(root.join(".dian/graph.json"), "damaged graph")?;
        assert!(
            c.review_graph_conflict()?
                .prepare(OperationId::new(), old.plan().proposed().into())
                .is_err()
        );
        fs::remove_file(root.join(".dian/pending.jsonl"))?;
        assert!(matches!(
            c.review_graph_conflict(),
            Err(dian_application::Error::NoConflict)
        ));
        Ok(())
    })
}
#[test]
fn completed_and_retired_identities_cannot_be_replaced_or_prepared_again() -> TestResult {
    for fault in [
        "completed_parent",
        "completed_successor",
        "retired_successor",
    ] {
        with_conflict(|root, old, _| {
            let mut c = Coordinator::new(HostFs::open(root)?);
            let next = c
                .review_graph_conflict()?
                .prepare(OperationId::new(), old.plan().proposed().into())?;
            let mut host = c.into_io();
            match fault {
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
                _ => return Err("fixture".into()),
            }
            let mut c = Coordinator::new(host);
            if fault == "completed_parent" {
                assert!(matches!(
                    c.review_graph_conflict(),
                    Err(dian_application::Error::NoConflict)
                ));
            }
            assert!(c.commit_graph(&next).is_err());
            assert_eq!(
                fs::read_to_string(root.join(".dian/pending.jsonl"))?,
                old.render_journal()?
            );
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
fn history_accepts_64_links_rejects_65_and_requires_the_oldest_archive() -> TestResult {
    with_conflict(|root, old, external| {
        let mut latest = old.clone();
        for i in 0..64 {
            fs::write(
                root.join(format!(
                    ".dian/superseded/{}.jsonl",
                    latest.plan().operation()
                )),
                latest.render_journal()?,
            )?;
            latest = successor(&latest, format!("{external}{}", " ".repeat(i + 1)))?;
        }
        let pending = root.join(".dian/pending.jsonl");
        fs::write(&pending, latest.render_journal()?)?;
        let mut c = Coordinator::new(HostFs::open(root)?);
        assert!(matches!(
            c.recover_graph()?,
            Some(GraphOutcome::Conflict { .. })
        ));
        let next = c
            .review_graph_conflict()?
            .prepare(OperationId::new(), old.plan().proposed().into())?;
        assert!(matches!(
            c.commit_graph(&next),
            Err(dian_application::Error::Protocol(
                dian_application::ProtocolError::ResolutionLimit(64)
            ))
        ));
        assert_eq!(fs::read_to_string(&pending)?, latest.render_journal()?);
        assert_eq!(fs::read_dir(root.join(".dian/superseded"))?.count(), 64);
        assert!(!root.join(".dian/pending.jsonl.part").exists());
        let oldest = root.join(format!(".dian/superseded/{}.jsonl", old.plan().operation()));
        fs::remove_file(&oldest)?;
        assert!(c.recover_graph().is_err());
        assert!(c.commit_graph(&latest).is_err());
        fs::write(oldest, old.render_journal()?)?;
        fs::write(
            root.join(format!(
                ".dian/superseded/{}.jsonl",
                latest.plan().operation()
            )),
            latest.render_journal()?,
        )?;
        fs::write(&pending, next.render_journal()?)?;
        assert!(matches!(
            c.recover_graph(),
            Err(dian_application::Error::Protocol(
                dian_application::ProtocolError::ResolutionLimit(64)
            ))
        ));
        Ok(())
    })
}

#[test]
fn cyclic_graph_history_is_rejected_before_any_write() -> TestResult {
    with_conflict(|root, old, external| {
        let current_id = OperationId::new();
        let prior_id = OperationId::new();
        let prior_plan = old.plan().resolve(
            prior_id,
            Some(external.clone()),
            old.plan().proposed().into(),
        )?;
        let prior_header = format!(
            r#"{{"schema":5,"workspace":"{}","target":"graph","supersedes":{{"operation":"{}","fingerprint":"{}"}}}}"#,
            old.workspace_id(),
            current_id,
            "0".repeat(64)
        );
        let prior = format!("{prior_header}\n{}", prior_plan.render_journal()?);
        let current_plan = prior_plan.resolve(
            current_id,
            Some(format!("{external} ")),
            old.plan().proposed().into(),
        )?;
        let current_header = format!(
            r#"{{"schema":5,"workspace":"{}","target":"graph","supersedes":{{"operation":"{}","fingerprint":"{}"}}}}"#,
            old.workspace_id(),
            prior_id,
            dian_core::fingerprint(prior.as_bytes())
        );
        let current = format!("{current_header}\n{}", current_plan.render_journal()?);
        fs::write(
            root.join(format!(".dian/superseded/{prior_id}.jsonl")),
            prior,
        )?;
        fs::write(root.join(".dian/pending.jsonl"), &current)?;
        let mut c = Coordinator::new(HostFs::open(root)?);
        assert!(
            matches!(c.recover_graph(), Err(dian_application::Error::Protocol(dian_application::ProtocolError::Journal(message))) if message.contains("cycle"))
        );
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl"))?,
            current
        );
        assert_eq!(fs::read_to_string(root.join(".dian/graph.json"))?, external);
        Ok(())
    })
}

#[test]
fn foreign_and_unrelated_pending_records_cannot_be_reviewed_or_replaced() -> TestResult {
    with_conflict(|root, old, external| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let next = c
            .review_graph_conflict()?
            .prepare(OperationId::new(), old.plan().proposed().into())?;
        let reused = GraphTransaction::new(
            old.workspace_id(),
            GraphWritePlan::new(old.plan().operation(), None, old.plan().proposed().into())?,
        );
        assert!(matches!(
            c.commit_graph(&reused),
            Err(dian_application::Error::OperationReuse(_))
        ));
        let unrelated = GraphTransaction::new(
            old.workspace_id(),
            GraphWritePlan::new(OperationId::new(), None, external.clone())?,
        );
        fs::write(
            root.join(".dian/pending.jsonl"),
            unrelated.render_journal()?,
        )?;
        assert!(
            matches!(c.commit_graph(&next), Err(dian_application::Error::Pending(id)) if id == unrelated.plan().operation())
        );
        let foreign = GraphTransaction::new(dian_core::WorkspaceId::new(), old.plan().clone());
        fs::write(root.join(".dian/pending.jsonl"), foreign.render_journal()?)?;
        assert!(matches!(
            c.review_graph_conflict(),
            Err(dian_application::Error::WorkspaceMismatch { .. })
        ));
        assert!(matches!(
            c.commit_graph(&next),
            Err(dian_application::Error::WorkspaceMismatch { .. })
        ));
        fs::remove_file(root.join(".dian/pending.jsonl"))?;
        assert!(matches!(
            c.commit_graph(&next),
            Err(dian_application::Error::Protocol(_))
        ));
        assert_eq!(fs::read_to_string(root.join(".dian/graph.json"))?, external);
        Ok(())
    })
}

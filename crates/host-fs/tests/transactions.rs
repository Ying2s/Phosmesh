/* Behavior Contract:
Capability: durable single-file host transactions; owners: application/host-fs; P0.
Given an editor baseline, stage and verify its journal before changing a document.
Given an interrupted operation, reopening recovers or retains an explicit conflict.
Observers reject pending or malformed content. Completed operation retries do not rewrite files.
Excludes: power-loss hardware certification, noncooperating-writer atomic CAS and SAF.
*/
use dian_application::{Coordinator, DocumentPath, Outcome, Transaction};
use dian_core::{Document, OperationId, WritePlan};
use dian_host_fs::HostFs;
use std::{fs, path::Path};
mod support;
use support::{Fault, FaultIo};

type TestResult = Result<(), Box<dyn std::error::Error>>;

fn with_workspace(test: impl FnOnce(&Path) -> TestResult) -> TestResult {
    let root = std::env::temp_dir().join(format!("dian-host-{}", OperationId::new()));
    fs::create_dir(&root)?;
    drop(HostFs::create(&root)?);
    let result = test(&root);
    let cleanup = fs::remove_dir_all(&root);
    result?;
    cleanup?;
    Ok(())
}

fn transaction(
    root: &Path,
    before: Option<String>,
    after: String,
) -> Result<Transaction, Box<dyn std::error::Error>> {
    Ok(Transaction::new(
        dian_core::WorkspaceManifest::parse(&fs::read_to_string(
            root.join(".dian/workspace.json"),
        )?)?
        .id(),
        DocumentPath::new("学习.md")?,
        WritePlan::new(OperationId::new(), before, after)?,
    ))
}

fn versions() -> dian_core::Result<(String, String)> {
    let mut doc = Document::new("事务".into(), "#123456".parse()?);
    doc.body = "共同基线\n".into();
    let before = doc.render()?;
    doc.body = "本地修改\n".into();
    Ok((before, doc.render()?))
}

#[test]
fn commit_persists_document_and_receipt_and_rejects_operation_reuse() -> TestResult {
    with_workspace(|root| {
        let (before, after) = versions()?;
        fs::write(root.join("学习.md"), &before)?;
        let tx = transaction(root, Some(before), after.clone())?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        let Outcome::Committed(receipt) = coordinator.commit(&tx)? else {
            return Err("expected commit".into());
        };
        assert_eq!(receipt.operation(), tx.plan().operation());
        assert_eq!(receipt.module(), tx.plan().module());
        assert_eq!(
            receipt.fingerprint(),
            dian_core::fingerprint(after.as_bytes())
        );
        assert!(!receipt.replayed());
        assert_eq!(fs::read_to_string(root.join("学习.md"))?, after);
        assert_eq!(coordinator.read(tx.target())?, Some(after.clone()));
        drop(coordinator);

        // A later external edit must survive a retry of the previously completed operation.
        let external = after.replace("本地修改", "外部后续修改");
        fs::write(root.join("学习.md"), &external)?;
        let mut reopened = Coordinator::new(HostFs::open(root)?);
        let Outcome::Committed(replayed) = reopened.commit(&tx)? else {
            return Err("expected replayed receipt".into());
        };
        assert!(replayed.replayed());
        assert_eq!(fs::read_to_string(root.join("学习.md"))?, external);
        let reused = Transaction::new(
            dian_core::WorkspaceManifest::parse(&fs::read_to_string(
                root.join(".dian/workspace.json"),
            )?)?
            .id(),
            tx.target().clone(),
            WritePlan::new(tx.plan().operation(), Some(after), external)?,
        );
        assert!(matches!(
            reopened.commit(&reused),
            Err(dian_application::Error::OperationReuse(_))
        ));
        Ok(())
    })
}

#[test]
fn stale_baseline_keeps_both_versions_and_blocks_observer_publication() -> TestResult {
    with_workspace(|root| {
        let (before, after) = versions()?;
        let external = before.replace("共同基线", "外部修改");
        fs::write(root.join("学习.md"), &external)?;
        let tx = transaction(root, Some(before), after)?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        let Outcome::Conflict {
            transaction,
            observed,
        } = coordinator.commit(&tx)?
        else {
            return Err("expected conflict".into());
        };
        assert_eq!(transaction, tx);
        assert_eq!(observed, Some(external.clone()));
        assert_eq!(fs::read_to_string(root.join("学习.md"))?, external);
        assert!(matches!(
            coordinator.read(tx.target()),
            Err(dian_application::Error::Pending(_))
        ));
        drop(coordinator);
        let mut reopened = Coordinator::new(HostFs::open(root)?);
        assert!(matches!(
            reopened.recover()?,
            Some(Outcome::Conflict { .. })
        ));
        Ok(())
    })
}

#[test]
fn create_is_exclusive_and_workspace_lock_is_released_on_drop() -> TestResult {
    with_workspace(|root| {
        let (_, after) = versions()?;
        let tx = transaction(root, None, after.clone())?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        assert!(matches!(
            HostFs::open(root),
            Err(dian_host_fs::Error::Locked)
        ));
        assert!(matches!(coordinator.commit(&tx)?, Outcome::Committed(_)));
        assert_eq!(fs::read_to_string(root.join("学习.md"))?, after);
        drop(coordinator);
        let mut reopened = Coordinator::new(HostFs::open(root)?);
        assert_eq!(reopened.recover()?, None);
        Ok(())
    })
}

#[test]
fn invalid_locations_and_malformed_documents_cannot_publish() -> TestResult {
    for target in [
        "",
        "/outside.md",
        "../outside.md",
        "a/../outside.md",
        ".dian/pending.jsonl",
        "a\\b.md",
        "a//b.md",
    ] {
        assert!(DocumentPath::new(target).is_err(), "{target}");
    }
    with_workspace(|root| {
        fs::write(root.join("学习.md"), "truncated")?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        assert!(coordinator.read(&DocumentPath::new("学习.md")?).is_err());
        Ok(())
    })
}

#[test]
fn interrupted_staged_or_replaced_document_recovers_after_reopening() -> TestResult {
    for fault in [
        Fault::AfterStage,
        Fault::AfterReplace,
        Fault::BeforeSync,
        Fault::AfterCompletion,
        Fault::AfterClear,
    ] {
        with_workspace(|root| {
            let (before, after) = versions()?;
            fs::write(root.join("学习.md"), &before)?;
            let tx = transaction(root, Some(before.clone()), after.clone())?;
            let mut coordinator = Coordinator::new(FaultIo::open(root, fault)?);
            assert!(matches!(
                coordinator.commit(&tx),
                Err(dian_application::Error::Storage { .. })
            ));
            if fault == Fault::AfterStage {
                assert_eq!(fs::read_to_string(root.join("学习.md"))?, before);
            } else {
                assert_eq!(fs::read_to_string(root.join("学习.md"))?, after);
            }
            if fault != Fault::AfterClear {
                assert!(matches!(
                    coordinator.read(tx.target()),
                    Err(dian_application::Error::Pending(_))
                ));
            }
            drop(coordinator);
            let mut reopened = Coordinator::new(FaultIo::open(root, Fault::None)?);
            if fault == Fault::AfterClear {
                assert_eq!(reopened.recover()?, None);
                assert!(matches!(reopened.commit(&tx)?, Outcome::Committed(_)));
            } else {
                assert!(matches!(reopened.recover()?, Some(Outcome::Committed(_))));
            }
            assert_eq!(reopened.read(tx.target())?, Some(after));
            let io = reopened.into_io();
            assert_eq!(io.replacements, usize::from(fault == Fault::AfterStage));
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn external_edit_between_initial_read_and_replace_is_preserved() -> TestResult {
    with_workspace(|root| {
        let (before, after) = versions()?;
        fs::write(root.join("学习.md"), &before)?;
        let tx = transaction(root, Some(before), after.clone())?;
        let mut coordinator = Coordinator::new(FaultIo::open(root, Fault::ExternalBeforeReplace)?);
        let external = after.replace("本地修改", "外部修改");
        assert!(
            matches!(coordinator.commit(&tx)?, Outcome::Conflict { observed: Some(value), .. } if value == external)
        );
        assert_eq!(fs::read_to_string(root.join("学习.md"))?, external);
        assert!(coordinator.read(tx.target()).is_err());
        Ok(())
    })
}

#[test]
fn partial_write_and_external_readback_remain_conflicts_after_restart() -> TestResult {
    for fault in [Fault::PartialReplace, Fault::ExternalAtReadback] {
        with_workspace(|root| {
            let (before, after) = versions()?;
            fs::write(root.join("学习.md"), &before)?;
            let tx = transaction(root, Some(before), after)?;
            let mut coordinator = Coordinator::new(FaultIo::open(root, fault)?);
            assert!(coordinator.commit(&tx).is_err());
            let actual = fs::read_to_string(root.join("学习.md"))?;
            assert!(coordinator.read(tx.target()).is_err());
            drop(coordinator);
            let mut reopened = Coordinator::new(HostFs::open(root)?);
            let Some(Outcome::Conflict {
                transaction,
                observed,
            }) = reopened.recover()?
            else {
                return Err("expected recovery conflict".into());
            };
            assert_eq!(transaction, tx);
            assert_eq!(observed, Some(actual.clone()));
            assert_eq!(fs::read_to_string(root.join("学习.md"))?, actual);
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn failed_read_is_not_interpreted_as_file_absence() -> TestResult {
    with_workspace(|root| {
        let (before, after) = versions()?;
        fs::write(root.join("学习.md"), &before)?;
        let tx = transaction(root, Some(before.clone()), after)?;
        let mut coordinator = Coordinator::new(FaultIo::open(root, Fault::ReadFailure)?);
        assert!(matches!(
            coordinator.commit(&tx),
            Err(dian_application::Error::Storage {
                step: "read current document",
                ..
            })
        ));
        assert_eq!(fs::read_to_string(root.join("学习.md"))?, before);
        assert!(coordinator.read(tx.target()).is_err());
        Ok(())
    })
}

#[test]
fn damaged_stage_is_rejected_before_touching_the_document() -> TestResult {
    with_workspace(|root| {
        let (before, after) = versions()?;
        fs::write(root.join("学习.md"), &before)?;
        let tx = transaction(root, Some(before.clone()), after)?;
        let mut coordinator = Coordinator::new(FaultIo::open(root, Fault::CorruptStage)?);
        assert!(matches!(
            coordinator.commit(&tx),
            Err(dian_application::Error::JournalVerification(_))
        ));
        assert_eq!(fs::read_to_string(root.join("学习.md"))?, before);
        assert!(coordinator.read(tx.target()).is_err());
        assert!(coordinator.recover().is_err());
        Ok(())
    })
}

#[test]
fn pending_operation_cannot_be_replaced_and_external_deletion_is_not_recreated() -> TestResult {
    with_workspace(|root| {
        let (before, after) = versions()?;
        fs::write(root.join("学习.md"), &before)?;
        let tx = transaction(root, Some(before.clone()), after.clone())?;
        let mut coordinator = Coordinator::new(FaultIo::open(root, Fault::AfterStage)?);
        assert!(coordinator.commit(&tx).is_err());
        let another = transaction(root, Some(before.clone()), after.clone())?;
        assert!(matches!(
            coordinator.commit(&another),
            Err(dian_application::Error::Pending(_))
        ));
        let reused = Transaction::new(
            dian_core::WorkspaceManifest::parse(&fs::read_to_string(
                root.join(".dian/workspace.json"),
            )?)?
            .id(),
            tx.target().clone(),
            WritePlan::new(
                tx.plan().operation(),
                Some(before),
                after.replace("本地修改", "再次修改"),
            )?,
        );
        assert!(matches!(
            coordinator.commit(&reused),
            Err(dian_application::Error::OperationReuse(_))
        ));
        drop(coordinator);
        fs::remove_file(root.join("学习.md"))?;
        let mut reopened = Coordinator::new(HostFs::open(root)?);
        assert!(matches!(
            reopened.recover()?,
            Some(Outcome::Conflict { observed: None, .. })
        ));
        assert!(!root.join("学习.md").exists());
        Ok(())
    })
}

#[test]
fn observers_block_on_prepared_journal_without_publishing_it() -> TestResult {
    with_workspace(|root| {
        let (before, after) = versions()?;
        fs::write(root.join("学习.md"), &before)?;
        let tx = transaction(root, Some(before), after.clone())?;
        drop(HostFs::open(root)?);
        let published = root.join(".dian/pending.jsonl");
        let staged = root.join(".dian/pending.jsonl.part");
        let source = tx.render_journal()?;
        fs::write(&staged, &source)?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        for with_published in [false, true] {
            if with_published {
                fs::write(&published, &source)?;
            }
            assert!(matches!(
                coordinator.read(tx.target()),
                Err(dian_application::Error::Pending(id)) if id == tx.plan().operation()
            ));
            assert_eq!(fs::read_to_string(&staged)?, source);
            if with_published {
                assert_eq!(fs::read_to_string(&published)?, source);
            } else {
                assert!(!published.exists());
            }
        }
        assert!(matches!(
            coordinator.recover()?,
            Some(Outcome::Committed(_))
        ));
        assert_eq!(coordinator.read(tx.target())?, Some(after));
        assert!(!staged.exists());
        Ok(())
    })
}

#[test]
fn prepared_completion_record_is_replayed_without_rewriting_later_external_edits() -> TestResult {
    with_workspace(|root| {
        let (before, after) = versions()?;
        fs::write(root.join("学习.md"), &before)?;
        let tx = transaction(root, Some(before), after.clone())?;
        let mut coordinator = Coordinator::new(FaultIo::open(root, Fault::AfterReplace)?);
        assert!(coordinator.commit(&tx).is_err());
        drop(coordinator);
        fs::write(
            root.join(format!(
                ".dian/completed/{}.jsonl.part",
                tx.plan().operation()
            )),
            tx.render_journal()?,
        )?;
        let external = after.replace("本地修改", "标记后外部修改");
        fs::write(root.join("学习.md"), &external)?;
        let mut reopened = Coordinator::new(HostFs::open(root)?);
        let Some(Outcome::Committed(receipt)) = reopened.recover()? else {
            return Err("expected recovered completion".into());
        };
        assert!(receipt.replayed());
        assert_eq!(reopened.read(tx.target())?, Some(external));
        Ok(())
    })
}

#[test]
fn partial_or_disagreeing_prepared_records_remain_explicit_failures() -> TestResult {
    for partial in [true, false] {
        with_workspace(|root| {
            let (before, after) = versions()?;
            fs::write(root.join("学习.md"), &before)?;
            let tx = transaction(root, Some(before.clone()), after.clone())?;
            drop(HostFs::open(root)?);
            if !partial {
                fs::write(root.join(".dian/pending.jsonl"), tx.render_journal()?)?;
            }
            let prepared = if partial {
                "truncated".into()
            } else {
                transaction(root, Some(before.clone()), after)?.render_journal()?
            };
            fs::write(root.join(".dian/pending.jsonl.part"), &prepared)?;
            let mut coordinator = Coordinator::new(HostFs::open(root)?);
            assert!(coordinator.recover().is_err());
            assert!(coordinator.read(tx.target()).is_err());
            assert_eq!(fs::read_to_string(root.join("学习.md"))?, before);
            assert_eq!(
                fs::read_to_string(root.join(".dian/pending.jsonl.part"))?,
                prepared
            );
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn matching_prepared_link_is_cleaned_without_losing_the_pending_operation() -> TestResult {
    with_workspace(|root| {
        let (before, after) = versions()?;
        fs::write(root.join("学习.md"), &before)?;
        let tx = transaction(root, Some(before), after.clone())?;
        let mut coordinator = Coordinator::new(FaultIo::open(root, Fault::AfterStage)?);
        assert!(coordinator.commit(&tx).is_err());
        drop(coordinator);
        fs::hard_link(
            root.join(".dian/pending.jsonl"),
            root.join(".dian/pending.jsonl.part"),
        )?;
        let mut reopened = Coordinator::new(HostFs::open(root)?);
        assert!(matches!(reopened.commit(&tx)?, Outcome::Committed(_)));
        assert!(!root.join(".dian/pending.jsonl.part").exists());
        assert_eq!(reopened.read(tx.target())?, Some(after));
        Ok(())
    })
}

#[test]
fn an_already_applied_document_is_synced_and_completed_without_replacement() -> TestResult {
    with_workspace(|root| {
        let (before, after) = versions()?;
        fs::write(root.join("学习.md"), &after)?;
        let tx = transaction(root, Some(before), after)?;
        let mut coordinator = Coordinator::new(FaultIo::open(root, Fault::None)?);
        assert!(matches!(coordinator.commit(&tx)?, Outcome::Committed(_)));
        assert_eq!(coordinator.into_io().replacements, 0);
        Ok(())
    })
}

#[test]
fn invalid_utf8_and_oversized_files_are_not_published_as_empty_content() -> TestResult {
    with_workspace(|root| {
        let target = DocumentPath::new("学习.md")?;
        fs::write(root.join(target.as_str()), [0xff, 0xfe])?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        assert!(matches!(
            coordinator.read(&target),
            Err(dian_application::Error::Storage {
                source: dian_host_fs::Error::Encoding { .. },
                ..
            })
        ));
        let mut doc = Document::new("边界".into(), "#123456".parse()?);
        doc.body = "x".repeat(4_194_304 - doc.render()?.len());
        let source = doc.render()?;
        fs::write(root.join(target.as_str()), &source)?;
        assert_eq!(coordinator.read(&target)?, Some(source));
        use std::io::Write;
        fs::OpenOptions::new()
            .append(true)
            .open(root.join(target.as_str()))?
            .write_all(b"x")?;
        assert!(matches!(
            coordinator.read(&target),
            Err(dian_application::Error::Storage {
                source: dian_host_fs::Error::Limit {
                    limit: 4_194_304,
                    ..
                },
                ..
            })
        ));
        Ok(())
    })
}

#[test]
fn stale_scratch_hard_link_never_truncates_an_existing_document() -> TestResult {
    with_workspace(|root| {
        let (before, after) = versions()?;
        fs::write(root.join("原文.md"), &before)?;
        let mut host = HostFs::open(root)?;
        fs::hard_link(root.join("原文.md"), root.join(".dian/replacement.tmp"))?;
        fs::create_dir(root.join("主题"))?;
        let target = DocumentPath::new("主题/新建.md")?;
        use dian_application::WorkspaceIo;
        assert_eq!(host.read(&target)?, None);
        let tx = Transaction::new(
            dian_core::WorkspaceManifest::parse(&fs::read_to_string(
                root.join(".dian/workspace.json"),
            )?)?
            .id(),
            target.clone(),
            WritePlan::new(OperationId::new(), None, after.clone())?,
        );
        let mut coordinator = Coordinator::new(host);
        assert!(matches!(coordinator.commit(&tx)?, Outcome::Committed(_)));
        assert_eq!(coordinator.read(&target)?, Some(after));
        assert_eq!(fs::read_to_string(root.join("原文.md"))?, before);
        Ok(())
    })
}

#[test]
fn storage_refuses_to_clear_a_different_journal_or_replace_a_completion_record() -> TestResult {
    with_workspace(|root| {
        use dian_application::WorkspaceIo;
        let (before, after) = versions()?;
        fs::write(root.join("学习.md"), &before)?;
        let tx = transaction(root, Some(before), after)?;
        let journal = tx.render_journal()?;
        let mut host = HostFs::open(root)?;
        host.stage(&journal)?;
        assert!(matches!(
            host.clear_pending("other operation"),
            Err(dian_host_fs::Error::JournalChanged(_))
        ));
        assert_eq!(host.pending()?, Some(journal.clone()));
        let mut coordinator = Coordinator::new(host);
        assert!(matches!(coordinator.commit(&tx)?, Outcome::Committed(_)));
        let mut host = coordinator.into_io();
        host.record_completed(tx.plan().operation(), &journal)?;
        assert!(matches!(
            host.record_completed(tx.plan().operation(), "other operation"),
            Err(dian_host_fs::Error::JournalChanged(_))
        ));
        assert_eq!(host.completed(tx.plan().operation())?, Some(journal));
        Ok(())
    })
}

#[cfg(unix)]
#[test]
fn symlink_targets_parents_and_metadata_are_rejected() -> TestResult {
    use std::os::unix::fs::symlink;
    for location in ["target", "parent", "metadata"] {
        with_workspace(|root| {
            let (before, after) = versions()?;
            fs::create_dir(root.join("outside"))?;
            fs::write(root.join("outside/source.md"), &before)?;
            if location == "metadata" {
                fs::rename(root.join(".dian"), root.join(".dian.saved"))?;
                symlink(root.join("outside"), root.join(".dian"))?;
                assert!(matches!(
                    HostFs::open(root),
                    Err(dian_host_fs::Error::Entry(_))
                ));
            } else {
                let target = if location == "target" {
                    symlink(root.join("outside/source.md"), root.join("学习.md"))?;
                    DocumentPath::new("学习.md")?
                } else {
                    symlink(root.join("outside"), root.join("link"))?;
                    DocumentPath::new("link/source.md")?
                };
                let tx = Transaction::new(
                    dian_core::WorkspaceManifest::parse(&fs::read_to_string(
                        root.join(".dian/workspace.json"),
                    )?)?
                    .id(),
                    target,
                    WritePlan::new(OperationId::new(), Some(before.clone()), after)?,
                );
                let mut coordinator = Coordinator::new(HostFs::open(root)?);
                assert!(matches!(
                    coordinator.commit(&tx),
                    Err(dian_application::Error::Storage {
                        source: dian_host_fs::Error::Entry(_),
                        ..
                    })
                ));
            }
            assert_eq!(fs::read_to_string(root.join("outside/source.md"))?, before);
            Ok(())
        })?;
    }
    Ok(())
}

#[cfg(unix)]
#[test]
fn replacement_preserves_permissions_and_journals_are_private() -> TestResult {
    use std::os::unix::fs::PermissionsExt;
    with_workspace(|root| {
        let (before, after) = versions()?;
        fs::write(root.join("学习.md"), &before)?;
        fs::set_permissions(root.join("学习.md"), fs::Permissions::from_mode(0o640))?;
        let tx = transaction(root, Some(before), after)?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        assert!(matches!(coordinator.commit(&tx)?, Outcome::Committed(_)));
        assert_eq!(
            fs::metadata(root.join("学习.md"))?.permissions().mode() & 0o777,
            0o640
        );
        assert_eq!(
            fs::metadata(root.join(".dian"))?.permissions().mode() & 0o777,
            0o700
        );
        assert_eq!(
            fs::metadata(root.join(format!(".dian/completed/{}.jsonl", tx.plan().operation())))?
                .permissions()
                .mode()
                & 0o777,
            0o600
        );
        Ok(())
    })
}

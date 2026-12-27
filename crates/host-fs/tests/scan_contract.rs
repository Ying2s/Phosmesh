/* Behavior Contract: complete bounded scans publish atomically by stable module identity.
Failed reads/parses, duplicate identity and pending transactions retain the prior snapshot.
*/
use dian_application::{Coordinator, ScanIssue, ScanResult, WorkspaceSnapshot};
use dian_core::{Document, OperationId};
use dian_host_fs::HostFs;
use std::{fs, path::Path};
mod support;
use support::{Fault, FaultIo};

type TestResult = Result<(), Box<dyn std::error::Error>>;
fn with_workspace(test: impl FnOnce(&Path) -> TestResult) -> TestResult {
    let root = std::env::temp_dir().join(format!("dian-scan-{}", OperationId::new()));
    fs::create_dir(&root)?;
    drop(HostFs::create(&root)?);
    let result = test(&root);
    let cleanup = fs::remove_dir_all(root);
    result?;
    cleanup?;
    Ok(())
}

#[test]
fn unchanged_and_renamed_documents_reuse_content_without_changing_identity() -> TestResult {
    with_workspace(|root| {
        let doc = Document::new("主题".into(), "#123456".parse()?);
        let raw = format!("\u{feff}{}", doc.render()?.replace('\n', "\r\n"));
        fs::write(root.join("旧名.md"), &raw)?;
        fs::write(root.join("ignored.txt"), "not markdown")?;
        fs::write(root.join(".dian/ignored.md"), "not a live document")?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        let empty = WorkspaceSnapshot::empty(coordinator.workspace_id());
        let ScanResult::Published {
            snapshot, stats, ..
        } = coordinator.scan(&empty)?
        else {
            return Err("expected snapshot".into());
        };
        assert_eq!(stats.parsed, 1);
        assert_eq!(
            snapshot.get(doc.id()).ok_or("missing module")?.source(),
            raw
        );
        let ScanResult::Published { stats, .. } = coordinator.scan(&snapshot)? else {
            return Err("expected reuse".into());
        };
        assert_eq!((stats.parsed, stats.reused), (0, 1));
        fs::create_dir(root.join("主题"))?;
        fs::rename(root.join("旧名.md"), root.join("主题/新名.MD"))?;
        let ScanResult::Published {
            snapshot: renamed,
            changes,
            stats,
        } = coordinator.scan(&snapshot)?
        else {
            return Err("expected rename".into());
        };
        assert_eq!(
            renamed
                .get(doc.id())
                .ok_or("missing renamed module")?
                .path()
                .as_str(),
            "主题/新名.MD"
        );
        assert_eq!((stats.parsed, stats.reused), (0, 1));
        assert_eq!(changes.renamed.len(), 1);
        assert!(changes.added.is_empty() && changes.removed.is_empty());
        Ok(())
    })
}

#[test]
fn parse_failure_and_duplicate_identity_retain_the_entire_previous_snapshot() -> TestResult {
    with_workspace(|root| {
        let doc = Document::new("有效版本".into(), "#123456".parse()?);
        let raw = doc.render()?;
        fs::write(root.join("note.md"), &raw)?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        let ScanResult::Published { snapshot, .. } =
            coordinator.scan(&WorkspaceSnapshot::empty(coordinator.workspace_id()))?
        else {
            return Err("expected initial scan".into());
        };
        fs::write(root.join("note.md"), "truncated")?;
        fs::write(
            root.join("new.md"),
            Document::new("新模块".into(), "#123456".parse()?).render()?,
        )?;
        let ScanResult::Rejected { retained, issues } = coordinator.scan(&snapshot)? else {
            return Err("must retain old snapshot".into());
        };
        assert_eq!(retained.documents().len(), 1);
        assert_eq!(
            retained
                .get(doc.id())
                .ok_or("lost valid snapshot")?
                .source(),
            raw
        );
        assert!(
            issues
                .iter()
                .any(|issue| matches!(issue, ScanIssue::Parse { .. }))
        );
        fs::write(root.join("note.md"), &raw)?;
        fs::write(root.join("duplicate.md"), &raw)?;
        let ScanResult::Rejected { retained, issues } = coordinator.scan(&snapshot)? else {
            return Err("must reject duplicate IDs".into());
        };
        assert_eq!(retained.documents().len(), 1);
        assert!(issues.iter().any(|issue| matches!(issue, ScanIssue::DuplicateIdentity { id, paths } if *id == doc.id() && paths.len() == 2)));
        Ok(())
    })
}

#[test]
fn changed_document_bytes_publish_a_revision_but_unsupported_document_versions_do_not() -> TestResult
{
    with_workspace(|root| {
        let mut doc = Document::new("基线".into(), "#123456".parse()?);
        fs::write(root.join("note.md"), doc.render()?)?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        let ScanResult::Published { snapshot, .. } =
            coordinator.scan(&WorkspaceSnapshot::empty(coordinator.workspace_id()))?
        else {
            return Err("expected initial scan".into());
        };
        doc.body = "外部新内容\n".into();
        let changed = doc.render()?;
        fs::write(root.join("note.md"), &changed)?;
        let ScanResult::Published {
            snapshot: updated,
            changes,
            stats,
        } = coordinator.scan(&snapshot)?
        else {
            return Err("expected changed content".into());
        };
        let entry = updated.get(doc.id()).ok_or("missing changed document")?;
        assert_eq!(entry.document().body, "外部新内容\n");
        assert_eq!(
            entry.fingerprint(),
            dian_core::fingerprint(changed.as_bytes())
        );
        assert_eq!(updated.workspace_id(), coordinator.workspace_id());
        assert!(changes.modified.contains(&doc.id()));
        assert_eq!(stats.parsed, 1);
        fs::write(
            root.join("note.md"),
            changed.replacen("schema: 1", "schema: 2", 1),
        )?;
        let ScanResult::Rejected { retained, issues } = coordinator.scan(&updated)? else {
            return Err("unsupported schema must retain snapshot".into());
        };
        assert_eq!(
            retained
                .get(doc.id())
                .ok_or("lost prior revision")?
                .source(),
            changed
        );
        assert!(issues.iter().any(|issue| matches!(
            issue,
            ScanIssue::Parse {
                source: dian_core::Error::Schema(2),
                ..
            }
        )));
        Ok(())
    })
}

#[test]
fn stable_deletion_reports_the_previous_bytes_instead_of_empty_content() -> TestResult {
    with_workspace(|root| {
        let doc = Document::new("已删除".into(), "#123456".parse()?);
        let raw = doc.render()?;
        fs::write(root.join("note.md"), &raw)?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        let ScanResult::Published { snapshot, .. } =
            coordinator.scan(&WorkspaceSnapshot::empty(coordinator.workspace_id()))?
        else {
            return Err("expected initial scan".into());
        };
        fs::remove_file(root.join("note.md"))?;
        let ScanResult::Published {
            snapshot, changes, ..
        } = coordinator.scan(&snapshot)?
        else {
            return Err("expected deletion observation".into());
        };
        assert!(snapshot.documents().is_empty());
        assert_eq!(
            changes
                .removed
                .get(&doc.id())
                .ok_or("lost removed version")?
                .source(),
            raw
        );
        Ok(())
    })
}

#[test]
fn provider_failures_and_ambiguous_membership_do_not_replace_the_snapshot() -> TestResult {
    for fault in [
        Fault::ListingFailure,
        Fault::ReadFailure,
        Fault::VanishedRead,
        Fault::DuplicateListing,
        Fault::PendingDuringRead,
    ] {
        with_workspace(|root| {
            let doc = Document::new("上次有效内容".into(), "#123456".parse()?);
            let raw = doc.render()?;
            fs::write(root.join("note.md"), &raw)?;
            let mut coordinator = Coordinator::new(HostFs::open(root)?);
            let ScanResult::Published { snapshot, .. } =
                coordinator.scan(&WorkspaceSnapshot::empty(coordinator.workspace_id()))?
            else {
                return Err("expected initial snapshot".into());
            };
            drop(coordinator);
            let mut coordinator = Coordinator::new(FaultIo::open(root, fault)?);
            match fault {
                Fault::ListingFailure => assert!(matches!(
                    coordinator.scan(&snapshot),
                    Err(dian_application::Error::Storage {
                        step: "list documents",
                        ..
                    })
                )),
                Fault::PendingDuringRead => assert!(matches!(
                    coordinator.scan(&snapshot),
                    Err(dian_application::Error::Pending(_))
                )),
                _ => {
                    let ScanResult::Rejected { retained, issues } = coordinator.scan(&snapshot)?
                    else {
                        return Err("expected retained snapshot".into());
                    };
                    assert_eq!(
                        retained
                            .get(doc.id())
                            .ok_or("missing prior version")?
                            .source(),
                        raw
                    );
                    assert!(issues.iter().any(|issue| matches!(
                        (fault, issue),
                        (Fault::ReadFailure, ScanIssue::Read { .. })
                            | (Fault::VanishedRead, ScanIssue::Vanished { .. })
                            | (Fault::DuplicateListing, ScanIssue::DuplicatePath { .. })
                    )));
                }
            }
            assert_eq!(
                snapshot
                    .get(doc.id())
                    .ok_or("prior snapshot mutated")?
                    .source(),
                raw
            );
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn foreign_snapshots_and_document_count_overflow_are_explicit_failures() -> TestResult {
    with_workspace(|root| {
        let mut coordinator = Coordinator::new(FaultIo::open(root, Fault::None)?);
        assert!(matches!(
            coordinator.scan(&WorkspaceSnapshot::empty(dian_core::WorkspaceId::new())),
            Err(dian_application::Error::WorkspaceMismatch { .. })
        ));
        drop(coordinator);
        let mut exact = Coordinator::new(FaultIo::open(root, Fault::DocumentCountAtLimit)?);
        assert!(matches!(
            exact.scan(&WorkspaceSnapshot::empty(exact.workspace_id()))?,
            ScanResult::Rejected { .. }
        ));
        drop(exact);
        let mut coordinator = Coordinator::new(FaultIo::open(root, Fault::TooManyDocuments)?);
        let snapshot = WorkspaceSnapshot::empty(coordinator.workspace_id());
        assert!(matches!(
            coordinator.scan(&snapshot),
            Err(dian_application::Error::ScanLimit {
                kind: "document count",
                limit: 20_000
            })
        ));
        Ok(())
    })
}

#[test]
fn aggregate_source_budget_allows_the_limit_but_rejects_the_next_document() -> TestResult {
    with_workspace(|root| {
        let mut doc = Document::new("预算".into(), "#123456".parse()?);
        doc.body = "x".repeat(4_194_304 - doc.render()?.len());
        fs::write(root.join("budget.md"), doc.render()?)?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        let ScanResult::Published { snapshot, .. } =
            coordinator.scan(&WorkspaceSnapshot::empty(coordinator.workspace_id()))?
        else {
            return Err("expected initial snapshot".into());
        };
        drop(coordinator);
        let mut exact = Coordinator::new(FaultIo::open(root, Fault::AggregateAtLimit)?);
        // Duplicate-ID errors are expected, but exactly 128 MiB must not be a budget failure.
        assert!(matches!(
            exact.scan(&snapshot)?,
            ScanResult::Rejected { .. }
        ));
        drop(exact);
        let mut oversized = Coordinator::new(FaultIo::open(root, Fault::AggregateOverLimit)?);
        assert!(matches!(
            oversized.scan(&snapshot),
            Err(dian_application::Error::ScanLimit {
                kind: "source bytes",
                limit: 134_217_728
            })
        ));
        Ok(())
    })
}

#[cfg(unix)]
#[test]
fn symbolic_links_and_excessive_directory_depth_fail_the_whole_listing() -> TestResult {
    for depth_case in [false, true] {
        with_workspace(|root| {
            if depth_case {
                let mut folder = root.to_owned();
                for _ in 0..65 {
                    folder.push("d");
                    fs::create_dir(&folder)?;
                }
            } else {
                std::os::unix::fs::symlink(root, root.join("cycle"))?;
            }
            let mut coordinator = Coordinator::new(HostFs::open(root)?);
            assert!(
                coordinator
                    .scan(&WorkspaceSnapshot::empty(coordinator.workspace_id()))
                    .is_err()
            );
            Ok(())
        })?;
    }
    Ok(())
}

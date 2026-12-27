/* Durable graph edits share the document pending slot. Reopening recovers journaled writes,
conflicts retain versions, and historical completion cannot overwrite later graph edits. */
use dian_application::{
    Coordinator, DocumentPath, GraphIo, GraphOutcome, GraphTransaction, Transaction, WorkspaceIo,
};
use dian_core::{
    Canvas, CanvasId, Document, Graph, GraphEdit, GraphState, Narrative, OperationId, WritePlan,
};
use dian_host_fs::HostFs;
use std::{fs, path::Path};
mod support;
use support::{Fault, FaultIo};
type TestResult = Result<(), Box<dyn std::error::Error>>;
fn state(title: &str) -> dian_core::Result<GraphState> {
    GraphState::new(Graph::default())?.apply(GraphEdit::CreateCanvas(Canvas {
        id: CanvasId::new(),
        title: title.into(),
        narrative: Narrative::Mindmap,
        owner: None,
        direction: None,
    }))
}
fn with_workspace(test: impl FnOnce(&Path) -> TestResult) -> TestResult {
    let root = std::env::temp_dir().join(format!("dian-graph-store-{}", OperationId::new()));
    fs::create_dir(&root)?;
    drop(HostFs::create(&root)?);
    let result = test(&root);
    let cleanup = fs::remove_dir_all(root);
    result?;
    cleanup?;
    Ok(())
}
#[test]
fn graph_creation_edit_and_reopen_preserve_checked_state_and_historical_receipts() -> TestResult {
    with_workspace(|root| {
        let mut c = Coordinator::new(FaultIo::open(root, Fault::None)?);
        assert!(c.load_graph()?.is_none());
        let graph = state("root")?;
        let create = GraphTransaction::create(c.workspace_id(), OperationId::new(), &graph)?;
        assert!(matches!(
            c.commit_graph(&create)?,
            GraphOutcome::Committed(_)
        ));
        let session = c.load_graph()?.ok_or("session")?;
        assert_eq!(session.state(), &graph);
        assert_eq!(session.workspace_id(), c.workspace_id());
        let next_canvas = CanvasId::new();
        let tx = session.prepare(
            OperationId::new(),
            [GraphEdit::CreateCanvas(Canvas {
                id: next_canvas,
                title: "next".into(),
                narrative: Narrative::Mindmap,
                owner: None,
                direction: None,
            })],
        )?;
        assert_eq!(session.state(), &graph);
        let GraphOutcome::Committed(receipt) = c.commit_graph(&tx)? else {
            return Err("commit".into());
        };
        assert_eq!(receipt.operation(), tx.plan().operation());
        assert_eq!(
            receipt.fingerprint(),
            dian_core::fingerprint(tx.plan().proposed().as_bytes())
        );
        assert!(!receipt.replayed());
        drop(c);
        let mut reopened = Coordinator::new(HostFs::open(root)?);
        assert!(
            reopened
                .load_graph()?
                .ok_or("session")?
                .state()
                .graph()
                .canvases
                .contains_key(&next_canvas)
        );
        let GraphOutcome::Committed(replayed) = reopened.commit_graph(&create)? else {
            return Err("replay".into());
        };
        assert!(replayed.replayed());
        assert_eq!(
            fs::read_to_string(root.join(".dian/graph.json"))?,
            tx.plan().proposed()
        );
        Ok(())
    })
}
#[test]
fn changed_or_deleted_graphs_conflict_and_block_both_observer_domains() -> TestResult {
    for delete in [false, true] {
        with_workspace(|root| {
            let mut c = Coordinator::new(HostFs::open(root)?);
            let initial =
                GraphTransaction::create(c.workspace_id(), OperationId::new(), &state("initial")?)?;
            c.commit_graph(&initial)?;
            let session = c.load_graph()?.ok_or("session")?;
            let tx = session.prepare(
                OperationId::new(),
                [GraphEdit::CreateCanvas(Canvas {
                    id: CanvasId::new(),
                    title: "new".into(),
                    narrative: Narrative::Mindmap,
                    owner: None,
                    direction: None,
                })],
            )?;
            let external = state("external")?.render()?;
            if delete {
                fs::remove_file(root.join(".dian/graph.json"))?;
            } else {
                fs::write(root.join(".dian/graph.json"), &external)?;
            }
            let GraphOutcome::Conflict {
                transaction,
                observed,
            } = c.commit_graph(&tx)?
            else {
                return Err("conflict".into());
            };
            assert_eq!(transaction, tx);
            assert_eq!(
                observed.as_deref(),
                if delete {
                    None
                } else {
                    Some(external.as_str())
                }
            );
            assert_eq!(
                fs::read_to_string(root.join(".dian/pending.jsonl"))?,
                tx.render_journal()?
            );
            assert!(c.load_graph().is_err());
            assert!(
                matches!(c.read(&DocumentPath::new("note.md")?), Err(dian_application::Error::Pending(id)) if id == tx.plan().operation())
            );
            drop(c);
            let mut reopened = Coordinator::new(HostFs::open(root)?);
            assert!(matches!(
                reopened.recover_graph()?,
                Some(GraphOutcome::Conflict { .. })
            ));
            Ok(())
        })?;
    }
    Ok(())
}
#[test]
fn prepared_graph_journal_is_recovered_and_document_transactions_are_not_bypassed() -> TestResult {
    with_workspace(|root| {
        let mut host = HostFs::open(root)?;
        let tx =
            GraphTransaction::create(host.workspace_id(), OperationId::new(), &state("prepared")?)?;
        fs::write(root.join(".dian/pending.jsonl.part"), tx.render_journal()?)?;
        assert_eq!(host.pending()?, Some(tx.render_journal()?));
        let mut c = Coordinator::new(host);
        assert!(matches!(
            c.recover_graph()?,
            Some(GraphOutcome::Committed(_))
        ));
        assert!(c.recover_graph()?.is_none());
        let source = Document::new("note".into(), "#123456".parse()?).render()?;
        let doc = Transaction::new(
            c.workspace_id(),
            DocumentPath::new("note.md")?,
            WritePlan::new(OperationId::new(), None, source)?,
        );
        let mut host = c.into_io();
        host.stage(&doc.render_journal()?)?;
        let mut c = Coordinator::new(host);
        assert!(
            matches!(c.commit_graph(&tx), Err(dian_application::Error::Pending(id)) if id == doc.plan().operation())
        );
        assert!(
            matches!(c.recover_graph(), Err(dian_application::Error::Pending(id)) if id == doc.plan().operation())
        );
        assert!(c.load_graph().is_err());
        assert!(matches!(
            c.recover()?,
            Some(dian_application::Outcome::Committed(_))
        ));
        Ok(())
    })
}
#[test]
fn invalid_graph_content_and_foreign_workspaces_never_publish_success() -> TestResult {
    with_workspace(|root| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let tx = GraphTransaction::create(c.workspace_id(), OperationId::new(), &state("own")?)?;
        with_workspace(|other| {
            let mut foreign = Coordinator::new(HostFs::open(other)?);
            assert!(matches!(
                foreign.commit_graph(&tx),
                Err(dian_application::Error::WorkspaceMismatch { .. })
            ));
            assert!(!other.join(".dian/pending.jsonl").exists());
            Ok(())
        })?;
        fs::write(root.join(".dian/graph.json"), "truncated")?;
        assert!(c.load_graph().is_err());
        assert_eq!(
            fs::read_to_string(root.join(".dian/graph.json"))?,
            "truncated"
        );
        fs::write(root.join(".dian/pending.jsonl.part"), "truncated journal")?;
        assert!(c.recover_graph().is_err());
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl.part"))?,
            "truncated journal"
        );
        Ok(())
    })
}
#[test]
fn graph_resource_is_separate_from_document_paths_and_guarded_at_replacement() -> TestResult {
    with_workspace(|root| {
        let mut host = HostFs::open(root)?;
        let first = state("first")?.render()?;
        let later = state("later")?.render()?;
        assert!(DocumentPath::new(".dian/graph.json").is_err());
        assert!(matches!(
            host.replace_graph(None, &first)?,
            dian_application::Replacement::Written
        ));
        assert!(matches!(
            host.replace_graph(None, &later)?,
            dian_application::Replacement::Changed { .. }
        ));
        assert_eq!(host.read_graph()?, Some(first));
        Ok(())
    })
}

#[test]
fn interrupted_graph_writes_recover_through_shared_journal_and_completion_steps() -> TestResult {
    for fault in [
        Fault::AfterStage,
        Fault::AfterReplace,
        Fault::BeforeSync,
        Fault::AfterCompletion,
        Fault::AfterClear,
    ] {
        with_workspace(|root| {
            let tx = GraphTransaction::create(
                HostFs::open(root)?.workspace_id(),
                OperationId::new(),
                &state("recover")?,
            )?;
            let mut failing = Coordinator::new(FaultIo::open(root, fault)?);
            assert!(failing.commit_graph(&tx).is_err());
            drop(failing);
            let mut reopened = Coordinator::new(HostFs::open(root)?);
            if fault == Fault::AfterClear {
                assert!(reopened.recover_graph()?.is_none());
            } else {
                assert!(matches!(
                    reopened.recover_graph()?,
                    Some(GraphOutcome::Committed(_))
                ));
            }
            assert_eq!(
                reopened.load_graph()?.ok_or("graph")?.baseline(),
                tx.plan().proposed()
            );
            let GraphOutcome::Committed(receipt) = reopened.commit_graph(&tx)? else {
                return Err("receipt".into());
            };
            assert!(receipt.replayed());
            Ok(())
        })?;
    }
    Ok(())
}
#[test]
fn provider_failures_and_readback_changes_never_publish_graph_success() -> TestResult {
    for fault in [
        Fault::ReadFailure,
        Fault::CorruptStage,
        Fault::PartialReplace,
        Fault::ExternalBeforeReplace,
        Fault::ExternalAtReadback,
    ] {
        with_workspace(|root| {
            let tx = GraphTransaction::create(
                HostFs::open(root)?.workspace_id(),
                OperationId::new(),
                &state("failure")?,
            )?;
            let mut failing = Coordinator::new(FaultIo::open(root, fault)?);
            let result = failing.commit_graph(&tx);
            if fault == Fault::ExternalBeforeReplace {
                assert!(matches!(result?, GraphOutcome::Conflict { .. }));
            } else {
                assert!(result.is_err(), "{fault:?}");
            }
            assert!(
                !root
                    .join(format!(".dian/completed/{}.jsonl", tx.plan().operation()))
                    .exists()
            );
            assert!(root.join(".dian/pending.jsonl").exists());
            Ok(())
        })?;
    }
    Ok(())
}
#[test]
fn pending_during_graph_read_and_operation_reuse_are_rejected() -> TestResult {
    with_workspace(|root| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let op = OperationId::new();
        let tx = GraphTransaction::create(c.workspace_id(), op, &state("initial")?)?;
        c.commit_graph(&tx)?;
        let reused = GraphTransaction::create(c.workspace_id(), op, &state("reused")?)?;
        assert!(
            matches!(c.commit_graph(&reused), Err(dian_application::Error::OperationReuse(id)) if id == op)
        );
        drop(c);
        let mut racing = Coordinator::new(FaultIo::open(root, Fault::PendingDuringRead)?);
        assert!(matches!(
            racing.load_graph(),
            Err(dian_application::Error::Pending(_))
        ));
        Ok(())
    })
}

#[test]
fn shared_operation_identities_cannot_be_reused_across_document_and_graph_receipts() -> TestResult {
    with_workspace(|root| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let graph_op = OperationId::new();
        let graph = GraphTransaction::create(c.workspace_id(), graph_op, &state("graph")?)?;
        c.commit_graph(&graph)?;
        let source = Document::new("note".into(), "#123456".parse()?).render()?;
        let doc_reuse = Transaction::new(
            c.workspace_id(),
            DocumentPath::new("note.md")?,
            WritePlan::new(graph_op, None, source.clone())?,
        );
        assert!(
            matches!(c.commit(&doc_reuse), Err(dian_application::Error::OperationReuse(id)) if id == graph_op)
        );
        let doc_op = OperationId::new();
        let doc = Transaction::new(
            c.workspace_id(),
            DocumentPath::new("note.md")?,
            WritePlan::new(doc_op, None, source)?,
        );
        c.commit(&doc)?;
        let graph_reuse = GraphTransaction::create(c.workspace_id(), doc_op, &state("reuse")?)?;
        assert!(
            matches!(c.commit_graph(&graph_reuse), Err(dian_application::Error::OperationReuse(id)) if id == doc_op)
        );
        Ok(())
    })
}
#[test]
fn foreign_graph_preparations_are_not_published_and_graph_pending_blocks_document_writes()
-> TestResult {
    with_workspace(|root| {
        let mut host = HostFs::open(root)?;
        let foreign = GraphTransaction::create(
            dian_core::WorkspaceId::new(),
            OperationId::new(),
            &state("foreign")?,
        )?;
        assert!(host.stage(&foreign.render_journal()?).is_err());
        let part = root.join(".dian/pending.jsonl.part");
        fs::write(&part, foreign.render_journal()?)?;
        assert!(host.pending().is_err());
        assert!(!root.join(".dian/pending.jsonl").exists());
        assert_eq!(fs::read_to_string(&part)?, foreign.render_journal()?);
        fs::remove_file(part)?;
        let graph =
            GraphTransaction::create(host.workspace_id(), OperationId::new(), &state("own")?)?;
        host.stage(&graph.render_journal()?)?;
        let mut c = Coordinator::new(host);
        let source = Document::new("note".into(), "#123456".parse()?).render()?;
        let doc = Transaction::new(
            c.workspace_id(),
            DocumentPath::new("note.md")?,
            WritePlan::new(OperationId::new(), None, source)?,
        );
        assert!(
            matches!(c.commit(&doc), Err(dian_application::Error::Pending(id)) if id == graph.plan().operation())
        );
        assert!(
            matches!(c.recover(), Err(dian_application::Error::Pending(id)) if id == graph.plan().operation())
        );
        assert!(!root.join("note.md").exists());
        Ok(())
    })
}
#[cfg(unix)]
#[test]
fn graph_symlinks_invalid_utf8_and_oversized_files_are_not_loaded_as_empty() -> TestResult {
    with_workspace(|root| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let graph_path = root.join(".dian/graph.json");
        let outside = root.join("untouched");
        fs::write(&outside, "keep")?;
        std::os::unix::fs::symlink(&outside, &graph_path)?;
        assert!(c.load_graph().is_err());
        fs::remove_file(&graph_path)?;
        assert_eq!(fs::read_to_string(outside)?, "keep");
        fs::write(&graph_path, [0xff, 0xfe])?;
        assert!(c.load_graph().is_err());
        fs::write(&graph_path, " ".repeat(4_194_305))?;
        assert!(c.load_graph().is_err());
        Ok(())
    })
}

#[cfg(unix)]
#[test]
fn graph_sync_refuses_missing_and_symlink_targets() -> TestResult {
    with_workspace(|root| {
        let mut host = HostFs::open(root)?;
        assert!(host.sync_graph().is_err());
        let outside = root.join("untouched-sync");
        fs::write(&outside, "keep")?;
        std::os::unix::fs::symlink(&outside, root.join(".dian/graph.json"))?;
        assert!(matches!(
            host.sync_graph(),
            Err(dian_host_fs::Error::Entry(_))
        ));
        assert_eq!(fs::read_to_string(outside)?, "keep");
        Ok(())
    })
}

#[test]
fn geometry_upgrade_recovers_exact_legacy_guard_at_each_durable_boundary() -> TestResult {
    for fault in [
        Fault::AfterStage,
        Fault::AfterReplace,
        Fault::BeforeSync,
        Fault::AfterCompletion,
        Fault::AfterClear,
    ] {
        with_workspace(|root| {
            let graph = state("legacy")?;
            let canvas = *graph.graph().canvases.keys().next().ok_or("canvas")?;
            let id = dian_core::OccurrenceId::new();
            let graph = graph.apply(GraphEdit::AddOccurrence(dian_core::Occurrence {
                id,
                module: dian_core::ModuleId::new(),
                canvas,
                parent: None,
                x: 12.0,
                y: -20.0,
                pinned: true,
                collapsed: false,
                hide_subcanvas: false,
                date: None,
                segment: None,
                order: 0,
                shape: None,
                width: None,
                height: None,
                track: None,
                schedule: None,
            }))?;
            let geometry =
                dian_core::NodeGeometry::new(dian_core::NodeShape::Circle, 160.0, 160.0)?;
            let choices = std::collections::BTreeMap::from([(id, geometry)]);
            let mut c = Coordinator::new(HostFs::open(root)?);
            let initial = GraphTransaction::create(c.workspace_id(), OperationId::new(), &graph)?;
            c.commit_graph(&initial)?;
            drop(c);
            // Noncanonical whitespace is part of the guard and must survive journal staging.
            let legacy = format!(" {}\n", graph.render()?);
            fs::write(root.join(".dian/graph.json"), &legacy)?;
            let mut c = Coordinator::new(FaultIo::open(root, fault)?);
            let session = c.load_graph()?.ok_or("session")?;
            let tx = session.prepare_geometry_upgrade(OperationId::new(), &choices)?;
            assert_eq!(tx.plan().baseline(), Some(legacy.as_str()));
            assert_eq!(session.state().graph().schema, 1);
            assert!(c.commit_graph(&tx).is_err(), "{fault:?}");
            drop(c);
            let mut reopened = Coordinator::new(HostFs::open(root)?);
            reopened.recover_graph()?;
            assert!(!root.join(".dian/pending.jsonl").exists());
            let loaded = reopened.load_graph()?.ok_or("migrated graph")?;
            assert_eq!(loaded.state().graph().schema, 2);
            let node = loaded.state().graph().node(id)?;
            assert_eq!(node.geometry()?, Some(geometry));
            assert_eq!((node.x, node.y, node.pinned), (12.0, -20.0, true));
            assert_eq!(loaded.baseline(), tx.plan().proposed());
            let GraphOutcome::Committed(receipt) = reopened.commit_graph(&tx)? else {
                return Err("migration replay".into());
            };
            assert!(receipt.replayed());
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn anchor_upgrade_recovers_without_replaying_the_edit_or_losing_the_exact_guard() -> TestResult {
    for fault in [
        Fault::AfterStage,
        Fault::AfterReplace,
        Fault::BeforeSync,
        Fault::AfterCompletion,
        Fault::AfterClear,
    ] {
        with_workspace(|root| {
            let graph = state("anchors")?
                .with_geometry(&Default::default())?
                .with_multitrack(&Default::default(), &Default::default())?
                .with_line_tools()?;
            let original = format!(" {}\n", graph.render()?);
            fs::write(root.join(".dian/graph.json"), &original)?;
            let mut coordinator = Coordinator::new(FaultIo::open(root, fault)?);
            let session = coordinator.load_graph()?.ok_or("missing line graph")?;
            let tx = session.prepare_anchor_upgrade(OperationId::new())?;
            assert_eq!(tx.plan().baseline(), Some(original.as_str()));
            assert!(coordinator.commit_graph(&tx).is_err(), "{fault:?}");
            drop(coordinator);
            let mut reopened = Coordinator::new(HostFs::open(root)?);
            reopened.recover_graph()?;
            assert!(!root.join(".dian/pending.jsonl").exists());
            let loaded = reopened.load_graph()?.ok_or("migration missing")?;
            assert_eq!(loaded.state(), &graph.with_edge_anchors()?);
            assert_eq!(loaded.baseline(), tx.plan().proposed());
            let GraphOutcome::Committed(receipt) = reopened.commit_graph(&tx)? else {
                return Err("anchor migration replay".into());
            };
            assert!(receipt.replayed());
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn relation_preview_never_upgrades_or_refreshes_a_reviewed_graph() -> TestResult {
    with_workspace(|root| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let path = root.join(".dian/graph.json");
        let source = format!(" {}\n", state("preview")?.render()?);
        fs::write(&path, &source)?;
        let session = c.load_graph()?.ok_or("session")?;
        let preview = c.preview_relations(&session)?;
        assert_eq!(preview.graph(), session.state().graph());
        assert_eq!(fs::read_to_string(&path)?, source);
        assert!(!root.join(".dian/pending.jsonl").exists());
        with_workspace(|other| {
            let mut foreign = Coordinator::new(HostFs::open(other)?);
            assert!(matches!(
                foreign.preview_relations(&session),
                Err(dian_application::Error::WorkspaceMismatch { .. })
            ));
            Ok(())
        })?;
        fs::write(&path, source.trim())?;
        assert!(matches!(
            c.preview_relations(&session),
            Err(dian_application::Error::GraphChanged)
        ));
        assert_eq!(session.baseline(), source);
        assert_eq!(fs::read_to_string(&path)?, source.trim());
        fs::remove_file(&path)?;
        assert!(matches!(
            c.preview_relations(&session),
            Err(dian_application::Error::GraphChanged)
        ));
        fs::write(&path, &source)?;
        let tx = session.prepare(
            OperationId::new(),
            [GraphEdit::CreateCanvas(Canvas {
                id: CanvasId::new(),
                title: "pending".into(),
                owner: None,
                narrative: Narrative::Mindmap,
                direction: None,
            })],
        )?;
        let pending = tx.render_journal()?;
        fs::write(root.join(".dian/pending.jsonl"), &pending)?;
        assert!(matches!(
            c.preview_relations(&session),
            Err(dian_application::Error::Pending(_))
        ));
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl"))?,
            pending
        );
        assert_eq!(fs::read_to_string(&path)?, source);
        Ok(())
    })
}

#[test]
fn shared_upgrade_recovers_every_boundary_and_refuses_a_changed_baseline() -> TestResult {
    for fault in [
        Fault::AfterStage,
        Fault::AfterReplace,
        Fault::BeforeSync,
        Fault::AfterCompletion,
        Fault::AfterClear,
    ] {
        with_workspace(|root| {
            let graph = state("shared")?
                .with_geometry(&Default::default())?
                .with_multitrack(&Default::default(), &Default::default())?;
            let original = format!(" {}\n", graph.render()?);
            fs::write(root.join(".dian/graph.json"), &original)?;
            let mut coordinator = Coordinator::new(FaultIo::open(root, fault)?);
            let session = coordinator.load_graph()?.ok_or("missing graph")?;
            let tx = session.prepare_relation_upgrade(OperationId::new())?;
            assert_eq!(tx.plan().baseline(), Some(original.as_str()));
            assert!(coordinator.commit_graph(&tx).is_err(), "{fault:?}");
            drop(coordinator);
            let mut reopened = Coordinator::new(HostFs::open(root)?);
            reopened.recover_graph()?;
            assert!(!root.join(".dian/pending.jsonl").exists());
            let loaded = reopened.load_graph()?.ok_or("missing upgrade")?;
            assert_eq!(loaded.state(), &graph.with_shared_relations()?);
            assert_eq!(loaded.baseline(), tx.plan().proposed());
            assert!(loaded.prepare_relation_upgrade(OperationId::new()).is_err());
            let GraphOutcome::Committed(receipt) = reopened.commit_graph(&tx)? else {
                return Err("migration replay".into());
            };
            assert!(receipt.replayed());
            Ok(())
        })?;
    }
    with_workspace(|root| {
        let graph = state("shared")?
            .with_geometry(&Default::default())?
            .with_multitrack(&Default::default(), &Default::default())?
            .with_edge_anchors()?;
        let path = root.join(".dian/graph.json");
        fs::write(&path, graph.render()?)?;
        let mut coordinator = Coordinator::new(HostFs::open(root)?);
        let session = coordinator.load_graph()?.ok_or("missing graph")?;
        let tx = session.prepare_relation_upgrade(OperationId::new())?;
        let external = format!("{}\n", session.baseline());
        fs::write(&path, &external)?;
        assert!(matches!(
            coordinator.commit_graph(&tx)?,
            GraphOutcome::Conflict { .. }
        ));
        assert_eq!(fs::read_to_string(&path)?, external);
        Ok(())
    })
}

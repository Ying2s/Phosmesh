//! Explicit decisions preserve original intent, raw observations and the durable handoff.
use dian_application::{Error, *};
use dian_core::*;
use dian_host_fs::HostFs;
use std::result::Result;
use std::{fs, path::Path};
mod support;
use support::{Fault, FaultIo};
type TestResult = Result<(), Box<dyn std::error::Error>>;

fn fixture(test: impl FnOnce(&Path, RecycleTransaction, String) -> TestResult) -> TestResult {
    let root = std::env::temp_dir().join(format!("phosmesh-recycle-choice-{}", OperationId::new()));
    fs::create_dir(&root)?;
    let mut c = Coordinator::new(HostFs::create(&root)?);
    let document = Document::new("原正文".into(), "#123456".parse()?);
    let source = document.render()?;
    fs::write(root.join("note.md"), &source)?;
    let canvas = CanvasId::new();
    let state = GraphState::new(Graph::default())?
        .apply(GraphEdit::CreateCanvas(Canvas {
            id: canvas,
            title: "canvas".into(),
            narrative: Narrative::Mindmap,
            owner: None,
            direction: None,
        }))?
        .apply(GraphEdit::AddOccurrence(Occurrence {
            id: OccurrenceId::new(),
            module: document.id(),
            canvas,
            parent: None,
            x: 0.0,
            y: 0.0,
            pinned: false,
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
    c.commit_graph(&GraphTransaction::create(
        c.workspace_id(),
        OperationId::new(),
        &state,
    )?)?;
    let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
    let tx = RecycleTransaction::prepare_removal(
        &view,
        OperationId::new(),
        RecycleTarget::Module(document.id()),
        None,
    )?;
    drop(c);
    let result = test(&root, tx, source);
    let cleanup = fs::remove_dir_all(root);
    result?;
    cleanup?;
    Ok(())
}
fn external(source: &str, body: &str) -> Result<String, Box<dyn std::error::Error>> {
    let mut doc = Document::parse(source)?;
    doc.body = body.into();
    Ok(doc.render()?)
}
fn conflict(c: &mut Coordinator<HostFs>, tx: &RecycleTransaction) -> TestResult {
    assert!(matches!(
        c.commit_recycle(tx)?,
        RecycleOutcome::Conflict { .. }
    ));
    Ok(())
}
fn assert_final(root: &Path, original: &RecycleTransaction, choice: RecycleChoice) -> TestResult {
    for effect in original.effects()? {
        let expected = if choice == RecycleChoice::CompleteOriginal
            || matches!(effect.resource(), RecycleResource::Archive(_))
        {
            effect.proposed()
        } else {
            effect.expected()
        };
        let path = root.join(effect.resource().path());
        if let Some(source) = expected {
            assert_eq!(fs::read_to_string(path)?, source);
        } else {
            assert!(!path.exists(), "{}", path.display());
        }
    }
    Ok(())
}

#[test]
fn both_whole_operation_choices_retain_external_evidence_and_retire_the_original() -> TestResult {
    for choice in [
        RecycleChoice::CompleteOriginal,
        RecycleChoice::RestoreBefore,
    ] {
        fixture(|root, old, source| {
            let observed = external(&source, "external changed body\n")?;
            fs::write(root.join("note.md"), &observed)?;
            let mut c = Coordinator::new(HostFs::open(root)?);
            conflict(&mut c, &old)?;
            let review = c.review_recycle_conflict()?;
            assert_eq!(review.transaction(), &old);
            assert!(
                review
                    .resources()
                    .iter()
                    .any(|r| r.observed.as_deref() == Some(&observed))
            );
            assert_eq!(review.resources().len(), old.effects()?.len());
            let next = review.prepare(OperationId::new(), choice)?;
            assert_eq!(next.resolution_choice(), Some(choice));
            assert_eq!(next.supersedes(), Some(old.operation()));
            let journal = next.render_journal()?;
            assert_eq!(
                TransactionRecord::parse_journal(&journal)?,
                TransactionRecord::Recycle(next.clone())
            );
            next.verify_predecessor(&old.render_journal()?)?;
            assert_eq!(
                fs::read_to_string(root.join(".dian/pending.jsonl"))?,
                old.render_journal()?
            );
            assert!(
                matches!(c.commit_recycle(&next)?, RecycleOutcome::Committed(r) if !r.replayed())
            );
            assert_final(root, &old, choice)?;
            assert_eq!(
                fs::read_to_string(
                    root.join(format!(".dian/completed/{}.jsonl", next.operation()))
                )?,
                journal
            );
            assert_eq!(
                c.into_io().superseded(old.operation())?,
                Some(old.render_journal()?)
            );
            assert!(journal.contains("external changed body"));
            let mut c = Coordinator::new(FaultIo::open(root, Fault::None)?);
            assert!(
                matches!(c.commit_recycle(&old), Err(Error::Superseded(id)) if id == old.operation())
            );
            fs::write(root.join("note.md"), external(&source, "later version")?)?;
            assert!(
                matches!(c.commit_recycle(&next)?, RecycleOutcome::Committed(r) if r.replayed())
            );
            assert!(fs::read_to_string(root.join("note.md"))?.ends_with("later version"));
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn a_partial_deletion_can_be_completed_or_rolled_back_without_losing_the_archive() -> TestResult {
    for choice in [
        RecycleChoice::CompleteOriginal,
        RecycleChoice::RestoreBefore,
    ] {
        fixture(|root, old, source| {
            let mut io = FaultIo::open(root, Fault::BeforeSync)?;
            io.recycle_fault_resource = Some(RecycleResource::Graph);
            assert!(Coordinator::new(io).commit_recycle(&old).is_err());
            assert!(
                root.join(RecycleResource::Archive(old.operation()).path())
                    .is_file()
            );
            fs::write(
                root.join("note.md"),
                external(&source, "external after graph change")?,
            )?;
            let mut c = Coordinator::new(HostFs::open(root)?);
            let next = c
                .review_recycle_conflict()?
                .prepare(OperationId::new(), choice)?;
            assert!(matches!(
                c.commit_recycle(&next)?,
                RecycleOutcome::Committed(_)
            ));
            assert_final(root, &old, choice)
        })?;
    }
    Ok(())
}

#[test]
fn stale_review_cannot_publish_a_successor_or_overwrite_a_later_change() -> TestResult {
    fixture(|root, old, source| {
        let first = external(&source, "first")?;
        fs::write(root.join("note.md"), &first)?;
        let mut c = Coordinator::new(HostFs::open(root)?);
        conflict(&mut c, &old)?;
        let review = c.review_recycle_conflict()?;
        let next = review.prepare(OperationId::new(), RecycleChoice::CompleteOriginal)?;
        let second = external(&source, "second")?;
        fs::write(root.join("note.md"), &second)?;
        assert!(
            matches!(c.commit_recycle(&next)?, RecycleOutcome::Conflict { transaction, .. } if *transaction == old)
        );
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl"))?,
            old.render_journal()?
        );
        assert_eq!(fs::read_to_string(root.join("note.md"))?, second);
        let mut io = c.into_io();
        assert!(io.superseded(old.operation())?.is_none());
        let mut c = Coordinator::new(io);
        assert!(
            review
                .resources()
                .iter()
                .any(|r| r.observed.as_deref() == Some(&first))
        );
        let next = c
            .review_recycle_conflict()?
            .prepare(OperationId::new(), RecycleChoice::CompleteOriginal)?;
        assert!(matches!(
            c.commit_recycle(&next)?,
            RecycleOutcome::Committed(_)
        ));
        assert_final(root, &old, RecycleChoice::CompleteOriginal)
    })
}

#[test]
fn choices_recover_at_resource_receipt_and_pending_boundaries() -> TestResult {
    for choice in [
        RecycleChoice::CompleteOriginal,
        RecycleChoice::RestoreBefore,
    ] {
        for (fault, resource) in [
            (Fault::AfterStage, None),
            (Fault::AfterReplace, Some(RecycleResource::Graph)),
            (Fault::BeforeSync, Some(RecycleResource::Graph)),
            (
                Fault::AfterReplace,
                Some(RecycleResource::Document(DocumentPath::new("note.md")?)),
            ),
            (Fault::BeforeSync, Some(RecycleResource::Catalog)),
            (Fault::AfterCompletion, None),
            (Fault::AfterClear, None),
        ] {
            fixture(|root, old, source| {
                fs::write(root.join("note.md"), external(&source, "reviewed")?)?;
                let mut c = Coordinator::new(HostFs::open(root)?);
                conflict(&mut c, &old)?;
                if choice == RecycleChoice::RestoreBefore {
                    // A fully applied but unreceipted prefix makes rollback mutate graph
                    // and catalog as well as the externally recreated document.
                    for effect in old.effects()? {
                        if !matches!(effect.resource(), RecycleResource::Document(_)) {
                            let path = root.join(effect.resource().path());
                            fs::create_dir_all(path.parent().ok_or("parent")?)?;
                            fs::write(path, effect.proposed().ok_or("proposed")?)?;
                        }
                    }
                }
                let next = c
                    .review_recycle_conflict()?
                    .prepare(OperationId::new(), choice)?;
                drop(c);
                let mut io = FaultIo::open(root, fault)?;
                io.recycle_fault_resource = resource;
                assert!(
                    Coordinator::new(io).commit_recycle(&next).is_err(),
                    "{choice:?} {fault:?}"
                );
                let mut c = Coordinator::new(HostFs::open(root)?);
                c.recover_any()?;
                assert!(
                    matches!(c.commit_recycle(&next)?, RecycleOutcome::Committed(r) if r.replayed())
                );
                assert_final(root, &old, choice)
            })?;
        }
    }
    Ok(())
}

#[test]
fn invalid_or_foreign_observations_are_visible_but_cannot_authorize_writes() -> TestResult {
    fixture(|root, old, source| {
        let foreign = Document::new("occupied".into(), "#ffffff".parse()?).render()?;
        fs::write(root.join("note.md"), &foreign)?;
        let mut c = Coordinator::new(HostFs::open(root)?);
        conflict(&mut c, &old)?;
        for content in [
            foreign,
            "broken markdown".into(),
            source.replace("schema: 1", "schema: 999"),
        ] {
            fs::write(root.join("note.md"), &content)?;
            assert_ne!(content, source);
            let review = c.review_recycle_conflict()?;
            for choice in [
                RecycleChoice::CompleteOriginal,
                RecycleChoice::RestoreBefore,
            ] {
                assert!(review.prepare(OperationId::new(), choice).is_err());
            }
            assert_eq!(fs::read_to_string(root.join("note.md"))?, content);
        }
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl"))?,
            old.render_journal()?
        );
        Ok(())
    })
}

#[test]
fn resolution_parser_rejects_forged_lineage_missing_guards_and_nonconflicts() -> TestResult {
    fixture(|root, original, source| {
        fs::write(root.join("note.md"), external(&source, "external")?)?;
        let mut c = Coordinator::new(HostFs::open(root)?);
        conflict(&mut c, &original)?;
        let review = c.review_recycle_conflict()?;
        assert!(
            review
                .prepare(original.operation(), RecycleChoice::CompleteOriginal)
                .is_err()
        );
        let next = review.prepare(OperationId::new(), RecycleChoice::CompleteOriginal)?;
        let journal = next.render_journal()?;
        let (header, body) = journal.split_once('\n').ok_or("separator")?;
        let header: serde_json::Value = serde_json::from_str(header)?;
        let body: serde_json::Value = serde_json::from_str(body)?;
        for key in ["schema", "workspace", "operation", "target", "supersedes"] {
            let mut bad = header.clone();
            bad.as_object_mut().ok_or("header")?.remove(key);
            assert!(TransactionRecord::parse_journal(&format!("{bad}\n{body}")).is_err());
        }
        for key in ["origin", "intent", "choice", "observed"] {
            let mut bad = body.clone();
            bad.as_object_mut().ok_or("body")?.remove(key);
            assert!(TransactionRecord::parse_journal(&format!("{header}\n{bad}")).is_err());
        }
        for fingerprint in ["0".repeat(64), "x".repeat(64), String::new()] {
            let mut bad = header.clone();
            bad["supersedes"]["fingerprint"] = fingerprint.into();
            let parsed = RecycleTransaction::parse_journal(&format!("{bad}\n{body}"));
            assert!(
                parsed.is_err()
                    || parsed?
                        .verify_predecessor(&original.render_journal()?)
                        .is_err()
            );
        }
        for fingerprint in [
            String::new(),
            "a".into(),
            "A".repeat(64),
            "g".repeat(64),
            "0".repeat(65),
        ] {
            let mut bad = header.clone();
            bad["supersedes"]["fingerprint"] = fingerprint.into();
            assert!(RecycleTransaction::parse_journal(&format!("{bad}\n{body}")).is_err());
        }
        let mut bad = body.clone();
        bad["observed"].as_array_mut().ok_or("guards")?.pop();
        assert!(RecycleTransaction::parse_journal(&format!("{header}\n{bad}")).is_err());
        let mut extra = body.clone();
        extra["observed"]
            .as_array_mut()
            .ok_or("guards")?
            .push(serde_json::Value::Null);
        assert!(RecycleTransaction::parse_journal(&format!("{header}\n{extra}")).is_err());
        let mut unrelated = header.clone();
        unrelated["supersedes"]["operation"] = OperationId::new().to_string().into();
        assert!(
            RecycleTransaction::parse_journal(&format!("{unrelated}\n{body}"))?
                .verify_predecessor(&original.render_journal()?)
                .is_err()
        );
        for key in ["extra", "choice"] {
            let mut bad = body.clone();
            bad[key] = "unknown".into();
            assert!(RecycleTransaction::parse_journal(&format!("{header}\n{bad}")).is_err());
        }
        let mut bad = body.clone();
        bad["observed"] = serde_json::to_value(
            original
                .effects()?
                .iter()
                .map(|e| e.expected())
                .collect::<Vec<_>>(),
        )?;
        assert!(
            RecycleTransaction::parse_journal(&format!("{header}\n{bad}"))?
                .verify_predecessor(&original.render_journal()?)
                .is_err()
        );
        let mut bad = body;
        bad["intent"]["catalog_before"] = TrashCatalog::empty(original.workspace_id())
            .render()?
            .into();
        assert!(
            RecycleTransaction::parse_journal(&format!("{header}\n{bad}"))?
                .verify_predecessor(&original.render_journal()?)
                .is_err()
        );
        assert!(
            next.verify_predecessor(&(original.render_journal()? + " "))
                .is_err()
        );
        Ok(())
    })
}

#[test]
fn resolution_history_requires_all_evidence_and_stops_at_64_predecessors() -> TestResult {
    fixture(|root, original, source| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        fs::write(root.join("note.md"), external(&source, "first")?)?;
        conflict(&mut c, &original)?;
        let mut last = original.clone();
        for index in 0..64 {
            fs::write(
                root.join("note.md"),
                external(&source, &format!("external {index}"))?,
            )?;
            let review = c.review_recycle_conflict()?;
            assert!(
                review
                    .prepare(last.operation(), RecycleChoice::CompleteOriginal)
                    .is_err()
            );
            let next = review.prepare(OperationId::new(), RecycleChoice::CompleteOriginal)?;
            let mut io = c.into_io();
            io.supersede_pending(&last.render_journal()?, &next.render_journal()?)?;
            c = Coordinator::new(io);
            last = next;
        }
        fs::write(root.join("note.md"), external(&source, "next external")?)?;
        let refused = c
            .review_recycle_conflict()?
            .prepare(OperationId::new(), RecycleChoice::CompleteOriginal)?;
        assert!(matches!(
            c.commit_recycle(&refused),
            Err(Error::Protocol(ProtocolError::ResolutionLimit(64)))
        ));
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl"))?,
            last.render_journal()?
        );
        assert!(
            !root
                .join(format!(".dian/superseded/{}.jsonl", last.operation()))
                .exists()
        );
        fs::remove_file(root.join(format!(".dian/superseded/{}.jsonl", original.operation())))?;
        assert!(c.recover_any().is_err());
        assert_eq!(
            fs::read_to_string(root.join("note.md"))?,
            external(&source, "next external")?
        );
        Ok(())
    })
}

#[test]
fn unknown_metadata_versions_and_foreign_catalog_or_archive_routes_are_rejected() -> TestResult {
    for kind in [
        "graph_version",
        "catalog_version",
        "catalog_workspace",
        "archive_route",
        "archive_workspace",
    ] {
        fixture(|root, original, _| {
            let effects = original.effects()?;
            let resource = if kind.starts_with("graph") {
                RecycleResource::Graph
            } else if kind.starts_with("catalog") {
                RecycleResource::Catalog
            } else {
                RecycleResource::Archive(original.operation())
            };
            let source = if resource == RecycleResource::Catalog {
                TrashCatalog::empty(original.workspace_id()).render()?
            } else {
                effects
                    .iter()
                    .find(|e| e.resource() == &resource)
                    .and_then(|e| e.proposed())
                    .ok_or("metadata")?
                    .to_owned()
            };
            let mut value: serde_json::Value = serde_json::from_str(&source)?;
            if kind.ends_with("version") {
                value["schema"] = 99.into();
            } else if kind.ends_with("workspace") {
                value["workspace"] = WorkspaceId::new().to_string().into();
            } else {
                value["operation"] = OperationId::new().to_string().into();
            }
            let observed = value.to_string();
            let path = root.join(resource.path());
            fs::create_dir_all(path.parent().ok_or("parent")?)?;
            fs::write(&path, &observed)?;
            let mut c = Coordinator::new(HostFs::open(root)?);
            conflict(&mut c, &original)?;
            let review = c.review_recycle_conflict()?;
            for choice in [
                RecycleChoice::CompleteOriginal,
                RecycleChoice::RestoreBefore,
            ] {
                assert!(
                    review.prepare(OperationId::new(), choice).is_err(),
                    "{kind}"
                );
            }
            assert_eq!(fs::read_to_string(path)?, observed);
            assert_eq!(
                fs::read_to_string(root.join(".dian/pending.jsonl"))?,
                original.render_journal()?
            );
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn restoration_conflicts_complete_or_return_to_removed_state_after_partial_restore() -> TestResult {
    for choice in [
        RecycleChoice::CompleteOriginal,
        RecycleChoice::RestoreBefore,
    ] {
        for partial in [false, true] {
            fixture(|root, removal, source| {
                let mut c = Coordinator::new(HostFs::open(root)?);
                assert!(matches!(
                    c.commit_recycle(&removal)?,
                    RecycleOutcome::Committed(_)
                ));
                let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
                let restore = RecycleTransaction::prepare_restoration(
                    &view,
                    OperationId::new(),
                    &fs::read_to_string(
                        root.join(RecycleResource::Archive(removal.operation()).path()),
                    )?,
                    &fs::read_to_string(root.join(RecycleResource::Catalog.path()))?,
                    &std::collections::BTreeMap::new(),
                    None,
                )?;
                let mut io = c.into_io();
                io.stage(&restore.render_journal()?)?;
                if partial {
                    for effect in restore.effects()? {
                        if matches!(effect.resource(), RecycleResource::Catalog) {
                            break;
                        }
                        fs::write(
                            root.join(effect.resource().path()),
                            effect.proposed().ok_or("restore proposal")?,
                        )?;
                    }
                    fs::write(
                        root.join("note.md"),
                        external(&source, "external after content restoration")?,
                    )?;
                } else {
                    let graph = fs::read_to_string(root.join(".dian/graph.json"))?;
                    fs::write(root.join(".dian/graph.json"), format!("{graph} "))?;
                }
                let mut c = Coordinator::new(io);
                let next = c
                    .review_recycle_conflict()?
                    .prepare(OperationId::new(), choice)?;
                assert!(next.is_restoration());
                assert!(matches!(
                    c.commit_recycle(&next)?,
                    RecycleOutcome::Committed(_)
                ));
                assert_final(root, &restore, choice)?;
                let catalog =
                    TrashCatalog::parse(&fs::read_to_string(root.join(".dian/trash-index.json"))?)?;
                assert_eq!(
                    catalog.items()[&removal.operation()].status,
                    if choice == RecycleChoice::CompleteOriginal {
                        TrashStatus::Restored {
                            operation: restore.operation(),
                        }
                    } else {
                        TrashStatus::Removed
                    }
                );
                Ok(())
            })?;
        }
    }
    Ok(())
}

#[test]
fn recycle_review_admits_the_exact_document_byte_budget_and_rejects_the_next_byte() -> TestResult {
    fixture(|root, original, source| {
        let mut observed = external(&source, "")?;
        observed.push_str(&"x".repeat(4_194_304 - observed.len()));
        assert_eq!(observed.len(), 4_194_304);
        Document::parse(&observed)?;
        fs::write(root.join("note.md"), &observed)?;
        let mut c = Coordinator::new(HostFs::open(root)?);
        conflict(&mut c, &original)?;
        let review = c.review_recycle_conflict()?;
        for choice in [
            RecycleChoice::CompleteOriginal,
            RecycleChoice::RestoreBefore,
        ] {
            let next = review.prepare(OperationId::new(), choice)?;
            let journal = next.render_journal()?;
            assert_eq!(RecycleTransaction::parse_journal(&journal)?, next);
            let (header, body) = journal.split_once('\n').ok_or("separator")?;
            let mut body: serde_json::Value = serde_json::from_str(body)?;
            let observations = body["observed"].as_array_mut().ok_or("observations")?;
            let large = observations
                .iter_mut()
                .find(|v| v.as_str().is_some_and(|s| s.len() == 4_194_304))
                .ok_or("document guard")?;
            *large = format!("{}x", large.as_str().ok_or("source")?).into();
            assert!(matches!(
                RecycleTransaction::parse_journal(&format!("{header}\n{body}")),
                Err(ProtocolError::Core(dian_core::Error::Limit(4_194_304)))
            ));
        }
        assert_eq!(fs::read_to_string(root.join("note.md"))?, observed);
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl"))?,
            original.render_journal()?
        );
        Ok(())
    })
}

/// The original removal archive is small, but shared documents may have grown before a
/// restoration. Both original restoration guards and reviewed observations count in v7.
fn large_resolution_boundary() -> Result<(String, String), Box<dyn std::error::Error>> {
    let workspace = WorkspaceId::new();
    let removal = OperationId::new();
    let restoration = OperationId::new();
    let resolution = OperationId::new();
    let canvas = CanvasId::new();
    let root = OccurrenceId::new();
    let mut graph = Graph::default();
    graph.canvases.insert(
        canvas,
        Canvas {
            id: canvas,
            title: "budget".into(),
            narrative: Narrative::Mindmap,
            owner: None,
            direction: None,
        },
    );
    let mut documents = Vec::new();
    let mut guards = Vec::new();
    for index in 0..24 {
        let document = Document::new(format!("note{index}"), "#123456".parse()?);
        let path = format!("note{index}.md");
        let id = if index == 0 {
            root
        } else {
            OccurrenceId::new()
        };
        graph.occurrences.insert(
            id,
            Occurrence {
                id,
                module: document.id(),
                canvas,
                parent: if index == 0 { None } else { Some(root) },
                x: 0.0,
                y: 0.0,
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
            },
        );
        documents.push(
            serde_json::json!({"module":document.id(),"path":path,"source":document.render()?}),
        );
        let mut source = document.render()?;
        source.push_str(&"x".repeat(2_097_152 - source.len()));
        Document::parse(&source)?;
        guards.push(serde_json::json!({"module":document.id(),"path":path,"source":source}));
    }
    let state = GraphState::new(graph)?;
    let archive = RecycleArchive::parse(
        &serde_json::json!({
            "schema":1,"workspace":workspace,"operation":removal,"graph_baseline":state.render()?,
            "target":RecycleTarget::Occurrence(root),"documents":documents,"missing":[],
        })
        .to_string(),
    )?;
    drop(documents);
    let archive_source = archive.render()?;
    let catalog = serde_json::json!({"schema":1,"workspace":workspace,"items":[{
        "operation":removal,"archive_sha256":fingerprint(archive_source.as_bytes()),"status":{"kind":"removed"},
    }]}).to_string();
    TrashCatalog::parse(&catalog)?;
    let intent = serde_json::json!({"kind":"restore","archive":archive_source,"catalog_before":catalog,
        "graph_before":archive.plan().remaining().render()?,"placements":[],"guards":guards,"content_path":null});
    drop(guards);
    let previous = format!(
        "{}\n{}",
        serde_json::json!({"schema":6,"workspace":workspace,"operation":restoration,"target":"recycle"}),
        intent
    );
    let original = RecycleTransaction::parse_journal(&previous)?;
    let observed = original
        .effects()?
        .iter()
        .map(|e| e.expected().map(str::to_owned))
        .collect::<Vec<_>>();
    drop(original);
    let mut body = serde_json::json!({"origin":restoration,"intent":intent,"choice":"complete_original","observed":observed});
    drop(intent);
    drop(observed);
    let header = serde_json::json!({"schema":7,"workspace":workspace,"operation":resolution,"target":"recycle",
        "supersedes":{"operation":restoration,"fingerprint":fingerprint(previous.as_bytes())}}).to_string();
    let length = header.len() + 1 + body.to_string().len();
    let excess = length
        .checked_sub(100_668_417)
        .ok_or("fixture must initially exceed budget")?;
    let first = body["observed"]
        .as_array_mut()
        .ok_or("observations")?
        .get_mut(1)
        .ok_or("shared guard")?;
    let source = first.as_str().ok_or("source")?;
    let keep = source
        .len()
        .checked_sub(excess)
        .filter(|n| *n > 1024)
        .ok_or("fixture shared body")?;
    *first = source[..keep].to_owned().into();
    let boundary = format!("{header}\n{body}");
    assert_eq!(boundary.len(), 100_668_417);
    Ok((previous, boundary))
}

#[test]
fn recycle_choice_round_trip_admits_the_exact_total_journal_budget() -> TestResult {
    let (previous, mut boundary) = large_resolution_boundary()?;
    let tx = RecycleTransaction::parse_journal(&boundary)?;
    tx.verify_predecessor(&previous)?;
    assert_eq!(tx.render_journal()?.len(), 100_668_417);
    boundary.push(' ');
    assert!(matches!(
        RecycleTransaction::parse_journal(&boundary),
        Err(ProtocolError::Core(dian_core::Error::Limit(100_668_417)))
    ));
    Ok(())
}

#[test]
fn point_recycle_choices_use_v11_and_preserve_shared_document_bytes() -> TestResult {
    for choice in [
        RecycleChoice::CompleteOriginal,
        RecycleChoice::RestoreBefore,
    ] {
        fixture(|root, _, source| {
            let mut c = Coordinator::new(HostFs::open(root)?);
            let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
            let session = view.session().ok_or("session")?;
            let id = *session
                .state()
                .graph()
                .occurrences
                .keys()
                .next()
                .ok_or("point")?;
            let remove = RecycleTransaction::prepare_removal(
                &view,
                OperationId::new(),
                RecycleTarget::Point(id),
                None,
            )?;
            let changed = session
                .state()
                .apply(GraphEdit::UpdateLayout(vec![NodeLayout {
                    occurrence: id,
                    x: 10.0,
                    y: 20.0,
                    pinned: session.state().graph().occurrences[&id].pinned,
                }]))?;
            fs::write(root.join(".dian/graph.json"), changed.render()?)?;
            conflict(&mut c, &remove)?;
            let next = c
                .review_recycle_conflict()?
                .prepare(OperationId::new(), choice)?;
            let journal = next.render_journal()?;
            let (header, body) = journal.split_once('\n').ok_or("header")?;
            let wire: serde_json::Value = serde_json::from_str(header)?;
            assert_eq!(wire["schema"], 11);
            assert_eq!(RecycleTransaction::parse_journal(&journal)?, next);
            for old in [7, 9] {
                let mut forged = wire.clone();
                forged["schema"] = old.into();
                assert!(RecycleTransaction::parse_journal(&format!("{forged}\n{body}")).is_err());
            }
            assert!(matches!(
                c.commit_recycle(&next)?,
                RecycleOutcome::Committed(_)
            ));
            assert_eq!(fs::read_to_string(root.join("note.md"))?, source);
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn batch_point_recycle_choices_use_v13_recover_and_preserve_all_documents() -> TestResult {
    for choice in [
        RecycleChoice::CompleteOriginal,
        RecycleChoice::RestoreBefore,
    ] {
        for fault in [
            Fault::None,
            Fault::AfterStage,
            Fault::BeforeSync,
            Fault::AfterCompletion,
            Fault::AfterClear,
        ] {
            fixture(|root, _, source| {
                let mut c = Coordinator::new(HostFs::open(root)?);
                let doc2 = Document::new("第二正文".into(), "#654321".parse()?);
                let doc2_source = doc2.render()?;
                fs::write(root.join("note2.md"), &doc2_source)?;
                let session = c.load_graph()?.ok_or("graph")?;
                let canvas = *session
                    .state()
                    .graph()
                    .canvases
                    .keys()
                    .next()
                    .ok_or("canvas")?;
                let first = *session
                    .state()
                    .graph()
                    .occurrences
                    .keys()
                    .next()
                    .ok_or("first")?;
                let second = OccurrenceId::new();
                let child = OccurrenceId::new();
                let make = |id, module, parent| Occurrence {
                    id,
                    module,
                    canvas,
                    parent,
                    x: 10.0,
                    y: 20.0,
                    pinned: false,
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
                };
                let tx = session.prepare(
                    OperationId::new(),
                    [
                        GraphEdit::AddOccurrence(make(second, doc2.id(), Some(first))),
                        GraphEdit::AddOccurrence(make(child, doc2.id(), Some(second))),
                    ],
                )?;
                assert!(matches!(c.commit_graph(&tx)?, GraphOutcome::Committed(_)));
                let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
                let batch = RecycleTarget::points(
                    view.session().ok_or("session")?.state(),
                    [first, second],
                )?;
                let remove =
                    RecycleTransaction::prepare_removal(&view, OperationId::new(), batch, None)?;
                drop(c);

                // Interrupt after archive sync, then externally alter graph to force v12 -> v13 conflict.
                let mut io = FaultIo::open(root, Fault::BeforeSync)?;
                io.recycle_fault_resource = Some(RecycleResource::Graph);
                assert!(Coordinator::new(io).commit_recycle(&remove).is_err());
                let altered = external(&source, "external edit before resolution\n")?;
                fs::write(root.join("note.md"), &altered)?;

                let mut c = Coordinator::new(HostFs::open(root)?);
                let review = c.review_recycle_conflict()?;
                let next = review.prepare(OperationId::new(), choice)?;
                let journal = next.render_journal()?;
                let (header, body) = journal.split_once('\n').ok_or("header")?;
                let wire: serde_json::Value = serde_json::from_str(header)?;
                assert_eq!(wire["schema"], 13);
                assert_eq!(RecycleTransaction::parse_journal(&journal)?, next);
                for wrong in [7u32, 9, 11, 12] {
                    let mut forged = wire.clone();
                    forged["schema"] = wrong.into();
                    assert!(
                        RecycleTransaction::parse_journal(&format!("{forged}\n{body}")).is_err()
                    );
                }
                drop(c);

                if fault == Fault::None {
                    let mut c = Coordinator::new(HostFs::open(root)?);
                    assert!(matches!(
                        c.commit_recycle(&next)?,
                        RecycleOutcome::Committed(r) if !r.replayed()
                    ));
                } else {
                    let mut io = FaultIo::open(root, fault)?;
                    if fault == Fault::BeforeSync {
                        io.recycle_fault_resource =
                            Some(RecycleResource::Archive(remove.operation()));
                    }
                    assert!(
                        Coordinator::new(io).commit_recycle(&next).is_err(),
                        "{choice:?} {fault:?}"
                    );
                    let mut recovered = Coordinator::new(HostFs::open(root)?);
                    if matches!(fault, Fault::AfterClear) {
                        assert!(recovered.recover_any()?.is_none(), "{choice:?} {fault:?}");
                    } else {
                        assert!(
                            matches!(
                                recovered.recover_any()?,
                                Some(RecoveryOutcome::Recycle(RecycleOutcome::Committed(_)))
                            ),
                            "{choice:?} {fault:?}"
                        );
                    }
                    assert!(matches!(
                        recovered.commit_recycle(&next)?,
                        RecycleOutcome::Committed(r) if r.replayed()
                    ));
                }

                let mut final_c = Coordinator::new(HostFs::open(root)?);
                let final_graph = final_c.load_graph()?.ok_or("graph")?;
                assert_eq!(fs::read_to_string(root.join("note.md"))?, altered);
                assert_eq!(fs::read_to_string(root.join("note2.md"))?, doc2_source);
                assert!(
                    root.join(RecycleResource::Archive(remove.operation()).path())
                        .is_file()
                );
                assert!(final_c.into_io().superseded(remove.operation())?.is_some());
                if choice == RecycleChoice::CompleteOriginal {
                    assert!(!final_graph.state().graph().occurrences.contains_key(&first));
                    assert!(
                        !final_graph
                            .state()
                            .graph()
                            .occurrences
                            .contains_key(&second)
                    );
                    assert_eq!(final_graph.state().graph().node(child)?.parent, None);
                } else {
                    assert!(final_graph.state().graph().occurrences.contains_key(&first));
                    assert!(
                        final_graph
                            .state()
                            .graph()
                            .occurrences
                            .contains_key(&second)
                    );
                    assert_eq!(
                        final_graph.state().graph().node(child)?.parent,
                        Some(second)
                    );
                }
                Ok(())
            })?;
        }
    }
    Ok(())
}

#[test]
fn batch_point_v13_missing_guard_requires_existing_docs_for_restore_before_only() -> TestResult {
    // 1. Missing guard on Remove: RestoreBefore must fail with MissingModule and keep pending,
    // while CompleteOriginal succeeds, preserves missing file, and clears pending (with guard check).
    fixture(|root, _, source| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let doc1 = Document::parse(&source)?;
        let doc2 = Document::new("第二正文".into(), "#654321".parse()?);
        let doc2_source = doc2.render()?;
        fs::write(root.join("note2.md"), &doc2_source)?;
        let session = c.load_graph()?.ok_or("graph")?;
        let canvas = *session
            .state()
            .graph()
            .canvases
            .keys()
            .next()
            .ok_or("canvas")?;
        let first = *session
            .state()
            .graph()
            .occurrences
            .keys()
            .next()
            .ok_or("first")?;
        let second = OccurrenceId::new();
        let tx = session.prepare(
            OperationId::new(),
            [GraphEdit::AddOccurrence(Occurrence {
                id: second,
                module: doc2.id(),
                canvas,
                parent: Some(first),
                x: 10.0,
                y: 20.0,
                pinned: false,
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
            })],
        )?;
        assert!(matches!(c.commit_graph(&tx)?, GraphOutcome::Committed(_)));
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let batch =
            RecycleTarget::points(view.session().ok_or("session")?.state(), [first, second])?;
        let remove = RecycleTransaction::prepare_removal(&view, OperationId::new(), batch, None)?;
        fs::remove_file(root.join("note.md"))?;
        conflict(&mut c, &remove)?;
        let pending_before = fs::read_to_string(root.join(".dian/pending.jsonl"))?;

        let review = c.review_recycle_conflict()?;
        assert!(matches!(
            review.prepare(OperationId::new(), RecycleChoice::RestoreBefore),
            Err(ProtocolError::MissingModule(id)) if id == doc1.id()
        ));
        assert!(!root.join("note.md").exists());
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl"))?,
            pending_before
        );

        let complete = review.prepare(OperationId::new(), RecycleChoice::CompleteOriginal)?;
        let journal = complete.render_journal()?;
        // Forging RestoreBefore with missing observation must fail at journal parse boundary.
        let (header, body) = journal.split_once('\n').ok_or("header")?;
        let mut forged_body: serde_json::Value = serde_json::from_str(body)?;
        forged_body["choice"] = "restore_before".into();
        assert!(matches!(
            RecycleTransaction::parse_journal(&format!("{header}\n{forged_body}")),
            Err(ProtocolError::MissingModule(id)) if id == doc1.id()
        ));

        // Exact observation guard verification remains active: recreating note.md after review
        // triggers Conflict instead of silently dropping/ignoring the post-review document.
        fs::write(root.join("note.md"), &source)?;
        assert!(matches!(
            c.commit_recycle(&complete)?,
            RecycleOutcome::Conflict { .. }
        ));
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl"))?,
            pending_before
        );
        fs::remove_file(root.join("note.md"))?;

        let review = c.review_recycle_conflict()?;
        let complete = review.prepare(OperationId::new(), RecycleChoice::CompleteOriginal)?;
        assert!(matches!(
            c.commit_recycle(&complete)?,
            RecycleOutcome::Committed(r) if !r.replayed()
        ));
        assert!(!root.join("note.md").exists());
        assert_eq!(fs::read_to_string(root.join("note2.md"))?, doc2_source);
        assert!(!root.join(".dian/pending.jsonl").exists());
        let final_graph = c.load_graph()?.ok_or("graph")?;
        assert!(!final_graph.state().graph().occurrences.contains_key(&first));
        assert!(
            !final_graph
                .state()
                .graph()
                .occurrences
                .contains_key(&second)
        );
        Ok(())
    })?;

    // 2. Relocated same identity (note.md deleted, same module ID written to moved.md) is
    // rejected by namespace admission even for CompleteOriginal, and foreign module at note.md
    // is rejected for both choices.
    fixture(|root, _, source| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let first = *view
            .session()
            .ok_or("session")?
            .state()
            .graph()
            .occurrences
            .keys()
            .next()
            .ok_or("first")?;
        let batch = RecycleTarget::points(view.session().ok_or("session")?.state(), [first])?;
        let remove = RecycleTransaction::prepare_removal(&view, OperationId::new(), batch, None)?;
        fs::remove_file(root.join("note.md"))?;
        fs::write(root.join("moved.md"), &source)?;
        conflict(&mut c, &remove)?;
        let review = c.review_recycle_conflict()?;
        let complete = review.prepare(OperationId::new(), RecycleChoice::CompleteOriginal)?;
        assert!(matches!(
            c.commit_recycle(&complete),
            Err(Error::ScanRejected { issues })
                if matches!(issues.as_slice(), [ScanIssue::DuplicateIdentity { .. }])
        ));
        assert!(root.join(".dian/pending.jsonl").is_file());

        fs::remove_file(root.join("moved.md"))?;
        let foreign = Document::new("foreign".into(), "#ffffff".parse()?).render()?;
        fs::write(root.join("note.md"), &foreign)?;
        let review = c.review_recycle_conflict()?;
        for choice in [
            RecycleChoice::CompleteOriginal,
            RecycleChoice::RestoreBefore,
        ] {
            assert!(matches!(
                review.prepare(OperationId::new(), choice),
                Err(ProtocolError::Recycle(_))
            ));
        }
        assert_eq!(fs::read_to_string(root.join("note.md"))?, foreign);
        Ok(())
    })?;

    Ok(())
}

#[test]
fn batch_point_v13_restoration_choices_and_missing_guard_contract() -> TestResult {
    // 1. Both v13 Restore directions succeed when external edit preserves module identity,
    // recover across all host boundaries, and never write Markdown.
    for choice in [
        RecycleChoice::CompleteOriginal,
        RecycleChoice::RestoreBefore,
    ] {
        for fault in [
            Fault::None,
            Fault::AfterStage,
            Fault::BeforeSync,
            Fault::AfterCompletion,
            Fault::AfterClear,
        ] {
            fixture(|root, _, source| {
                let mut c = Coordinator::new(HostFs::open(root)?);
                let doc2 = Document::new("第二正文".into(), "#654321".parse()?);
                let doc2_source = doc2.render()?;
                fs::write(root.join("note2.md"), &doc2_source)?;
                let session = c.load_graph()?.ok_or("graph")?;
                let canvas = *session
                    .state()
                    .graph()
                    .canvases
                    .keys()
                    .next()
                    .ok_or("canvas")?;
                let first = *session
                    .state()
                    .graph()
                    .occurrences
                    .keys()
                    .next()
                    .ok_or("first")?;
                let second = OccurrenceId::new();
                let child = OccurrenceId::new();
                let make = |id, module, parent| Occurrence {
                    id,
                    module,
                    canvas,
                    parent,
                    x: 10.0,
                    y: 20.0,
                    pinned: false,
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
                };
                let gtx = session.prepare(
                    OperationId::new(),
                    [
                        GraphEdit::AddOccurrence(make(second, doc2.id(), Some(first))),
                        GraphEdit::AddOccurrence(make(child, doc2.id(), Some(second))),
                    ],
                )?;
                assert!(matches!(c.commit_graph(&gtx)?, GraphOutcome::Committed(_)));
                let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
                let batch = RecycleTarget::points(
                    view.session().ok_or("session")?.state(),
                    [first, second],
                )?;
                let remove =
                    RecycleTransaction::prepare_removal(&view, OperationId::new(), batch, None)?;
                assert!(matches!(
                    c.commit_recycle(&remove)?,
                    RecycleOutcome::Committed(_)
                ));
                let after_remove_view =
                    c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
                let restore = RecycleTransaction::prepare_restoration(
                    &after_remove_view,
                    OperationId::new(),
                    &fs::read_to_string(
                        root.join(RecycleResource::Archive(remove.operation()).path()),
                    )?,
                    &fs::read_to_string(root.join(RecycleResource::Catalog.path()))?,
                    &std::collections::BTreeMap::new(),
                    None,
                )?;
                drop(c);

                // Interrupt restore after staging or graph replacement, then externally edit note.md.
                let mut io = FaultIo::open(root, Fault::BeforeSync)?;
                io.recycle_fault_resource = Some(RecycleResource::Graph);
                assert!(Coordinator::new(io).commit_recycle(&restore).is_err());
                let altered = external(&source, "external edit during restore\n")?;
                fs::write(root.join("note.md"), &altered)?;

                let mut c = Coordinator::new(HostFs::open(root)?);
                let next = c
                    .review_recycle_conflict()?
                    .prepare(OperationId::new(), choice)?;
                assert!(next.is_restoration());
                let journal = next.render_journal()?;
                let (header, body) = journal.split_once('\n').ok_or("header")?;
                let wire: serde_json::Value = serde_json::from_str(header)?;
                assert_eq!(wire["schema"], 13);
                assert_eq!(RecycleTransaction::parse_journal(&journal)?, next);
                for wrong in [7u32, 9, 11, 12] {
                    let mut forged = wire.clone();
                    forged["schema"] = wrong.into();
                    assert!(
                        RecycleTransaction::parse_journal(&format!("{forged}\n{body}")).is_err()
                    );
                }
                drop(c);

                if fault == Fault::None {
                    let mut c = Coordinator::new(HostFs::open(root)?);
                    assert!(matches!(
                        c.commit_recycle(&next)?,
                        RecycleOutcome::Committed(r) if !r.replayed()
                    ));
                } else {
                    let mut io = FaultIo::open(root, fault)?;
                    if fault == Fault::BeforeSync {
                        io.recycle_fault_resource =
                            Some(RecycleResource::Archive(remove.operation()));
                    }
                    assert!(
                        Coordinator::new(io).commit_recycle(&next).is_err(),
                        "{choice:?} {fault:?}"
                    );
                    let mut recovered = Coordinator::new(HostFs::open(root)?);
                    if matches!(fault, Fault::AfterClear) {
                        assert!(recovered.recover_any()?.is_none(), "{choice:?} {fault:?}");
                    } else {
                        assert!(
                            matches!(
                                recovered.recover_any()?,
                                Some(RecoveryOutcome::Recycle(RecycleOutcome::Committed(_)))
                            ),
                            "{choice:?} {fault:?}"
                        );
                    }
                    assert!(matches!(
                        recovered.commit_recycle(&next)?,
                        RecycleOutcome::Committed(r) if r.replayed()
                    ));
                }

                let mut final_c = Coordinator::new(HostFs::open(root)?);
                let final_graph = final_c.load_graph()?.ok_or("graph")?;
                assert_eq!(fs::read_to_string(root.join("note.md"))?, altered);
                assert_eq!(fs::read_to_string(root.join("note2.md"))?, doc2_source);
                let catalog =
                    TrashCatalog::parse(&fs::read_to_string(root.join(".dian/trash-index.json"))?)?;
                assert_eq!(
                    catalog.items()[&remove.operation()].status,
                    if choice == RecycleChoice::CompleteOriginal {
                        TrashStatus::Restored {
                            operation: restore.operation(),
                        }
                    } else {
                        TrashStatus::Removed
                    }
                );
                if choice == RecycleChoice::CompleteOriginal {
                    assert!(final_graph.state().graph().occurrences.contains_key(&first));
                    assert!(
                        final_graph
                            .state()
                            .graph()
                            .occurrences
                            .contains_key(&second)
                    );
                    assert_eq!(
                        final_graph.state().graph().node(child)?.parent,
                        Some(second)
                    );
                } else {
                    assert!(!final_graph.state().graph().occurrences.contains_key(&first));
                    assert!(
                        !final_graph
                            .state()
                            .graph()
                            .occurrences
                            .contains_key(&second)
                    );
                    assert_eq!(final_graph.state().graph().node(child)?.parent, None);
                }
                Ok(())
            })?;
        }
    }

    // 2. Missing guard on Restore v13: CompleteOriginal must reject with MissingModule and keep
    // pending (without writing Markdown), while RestoreBefore preserves deletion and clears pending.
    fixture(|root, _, source| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let doc1 = Document::parse(&source)?;
        let doc2 = Document::new("第二正文".into(), "#654321".parse()?);
        let doc2_source = doc2.render()?;
        fs::write(root.join("note2.md"), &doc2_source)?;
        let session = c.load_graph()?.ok_or("graph")?;
        let canvas = *session
            .state()
            .graph()
            .canvases
            .keys()
            .next()
            .ok_or("canvas")?;
        let first = *session
            .state()
            .graph()
            .occurrences
            .keys()
            .next()
            .ok_or("first")?;
        let second = OccurrenceId::new();
        let gtx = session.prepare(
            OperationId::new(),
            [GraphEdit::AddOccurrence(Occurrence {
                id: second,
                module: doc2.id(),
                canvas,
                parent: Some(first),
                x: 10.0,
                y: 20.0,
                pinned: false,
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
            })],
        )?;
        assert!(matches!(c.commit_graph(&gtx)?, GraphOutcome::Committed(_)));
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let batch =
            RecycleTarget::points(view.session().ok_or("session")?.state(), [first, second])?;
        let remove = RecycleTransaction::prepare_removal(&view, OperationId::new(), batch, None)?;
        assert!(matches!(
            c.commit_recycle(&remove)?,
            RecycleOutcome::Committed(_)
        ));
        let after_remove_view =
            c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let restore = RecycleTransaction::prepare_restoration(
            &after_remove_view,
            OperationId::new(),
            &fs::read_to_string(root.join(RecycleResource::Archive(remove.operation()).path()))?,
            &fs::read_to_string(root.join(RecycleResource::Catalog.path()))?,
            &std::collections::BTreeMap::new(),
            None,
        )?;
        fs::remove_file(root.join("note.md"))?;
        conflict(&mut c, &restore)?;
        let pending_before = fs::read_to_string(root.join(".dian/pending.jsonl"))?;

        let review = c.review_recycle_conflict()?;
        assert!(matches!(
            review.prepare(OperationId::new(), RecycleChoice::CompleteOriginal),
            Err(ProtocolError::MissingModule(id)) if id == doc1.id()
        ));
        assert!(!root.join("note.md").exists());
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl"))?,
            pending_before
        );

        let rollback = review.prepare(OperationId::new(), RecycleChoice::RestoreBefore)?;
        let journal = rollback.render_journal()?;
        let (header, body) = journal.split_once('\n').ok_or("header")?;
        let mut forged_body: serde_json::Value = serde_json::from_str(body)?;
        forged_body["choice"] = "complete_original".into();
        assert!(matches!(
            RecycleTransaction::parse_journal(&format!("{header}\n{forged_body}")),
            Err(ProtocolError::MissingModule(id)) if id == doc1.id()
        ));

        // Exact observation guard verification: recreating note.md after review causes Conflict.
        fs::write(root.join("note.md"), &source)?;
        assert!(matches!(
            c.commit_recycle(&rollback)?,
            RecycleOutcome::Conflict { .. }
        ));
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl"))?,
            pending_before
        );
        fs::remove_file(root.join("note.md"))?;

        // Relocated same identity at moved.md rejects RestoreBefore at namespace check too.
        fs::write(root.join("moved.md"), &source)?;
        let review = c.review_recycle_conflict()?;
        let rollback = review.prepare(OperationId::new(), RecycleChoice::RestoreBefore)?;
        assert!(matches!(
            c.commit_recycle(&rollback),
            Err(Error::ScanRejected { issues })
                if matches!(issues.as_slice(), [ScanIssue::DuplicateIdentity { .. }])
        ));
        assert_eq!(
            fs::read_to_string(root.join(".dian/pending.jsonl"))?,
            pending_before
        );
        fs::remove_file(root.join("moved.md"))?;

        let review = c.review_recycle_conflict()?;
        let rollback = review.prepare(OperationId::new(), RecycleChoice::RestoreBefore)?;
        assert!(matches!(
            c.commit_recycle(&rollback)?,
            RecycleOutcome::Committed(r) if !r.replayed()
        ));
        assert!(!root.join("note.md").exists());
        assert_eq!(fs::read_to_string(root.join("note2.md"))?, doc2_source);
        assert!(!root.join(".dian/pending.jsonl").exists());
        let final_graph = c.load_graph()?.ok_or("graph")?;
        assert!(!final_graph.state().graph().occurrences.contains_key(&first));
        assert!(
            !final_graph
                .state()
                .graph()
                .occurrences
                .contains_key(&second)
        );
        let catalog =
            TrashCatalog::parse(&fs::read_to_string(root.join(".dian/trash-index.json"))?)?;
        assert_eq!(
            catalog.items()[&remove.operation()].status,
            TrashStatus::Removed
        );
        Ok(())
    })?;

    // 3. Occupied guard at note.md on Restore v13 rejects both choices and keeps pending.
    fixture(|root, _, source| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let first = *view
            .session()
            .ok_or("session")?
            .state()
            .graph()
            .occurrences
            .keys()
            .next()
            .ok_or("first")?;
        let batch = RecycleTarget::points(view.session().ok_or("session")?.state(), [first])?;
        let remove = RecycleTransaction::prepare_removal(&view, OperationId::new(), batch, None)?;
        assert!(matches!(
            c.commit_recycle(&remove)?,
            RecycleOutcome::Committed(_)
        ));
        let after_remove_view =
            c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let restore = RecycleTransaction::prepare_restoration(
            &after_remove_view,
            OperationId::new(),
            &fs::read_to_string(root.join(RecycleResource::Archive(remove.operation()).path()))?,
            &fs::read_to_string(root.join(RecycleResource::Catalog.path()))?,
            &std::collections::BTreeMap::new(),
            None,
        )?;
        let foreign = Document::new("foreign".into(), "#ffffff".parse()?).render()?;
        fs::write(root.join("note.md"), &foreign)?;
        conflict(&mut c, &restore)?;
        let review = c.review_recycle_conflict()?;
        for choice in [
            RecycleChoice::CompleteOriginal,
            RecycleChoice::RestoreBefore,
        ] {
            assert!(matches!(
                review.prepare(OperationId::new(), choice),
                Err(ProtocolError::Recycle(_))
            ));
        }
        assert_eq!(fs::read_to_string(root.join("note.md"))?, foreign);
        assert!(root.join(".dian/pending.jsonl").is_file());
        let _ = source;
        Ok(())
    })?;

    Ok(())
}

#[test]
fn legacy_recycle_resolutions_and_missing_diagnostics_stay_preserved() -> TestResult {
    // 1. Legacy v7 (Occurrence) and v11 (Point) keep prior semantics when guard is deleted.
    for point in [false, true] {
        for choice in [
            RecycleChoice::CompleteOriginal,
            RecycleChoice::RestoreBefore,
        ] {
            fixture(|root, _, source| {
                let mut c = Coordinator::new(HostFs::open(root)?);
                let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
                let session = view.session().ok_or("session")?;
                let id = *session
                    .state()
                    .graph()
                    .occurrences
                    .keys()
                    .next()
                    .ok_or("occ")?;
                let target = if point {
                    RecycleTarget::Point(id)
                } else {
                    RecycleTarget::Occurrence(id)
                };
                let remove =
                    RecycleTransaction::prepare_removal(&view, OperationId::new(), target, None)?;
                fs::remove_file(root.join("note.md"))?;
                conflict(&mut c, &remove)?;
                let next = c
                    .review_recycle_conflict()?
                    .prepare(OperationId::new(), choice)?;
                let header: serde_json::Value = serde_json::from_str(
                    next.render_journal()?.split_once('\n').ok_or("header")?.0,
                )?;
                assert_eq!(header["schema"], if point { 11 } else { 7 });
                assert!(matches!(
                    c.commit_recycle(&next)?,
                    RecycleOutcome::Committed(_)
                ));
                assert_eq!(fs::read_to_string(root.join("note.md"))?, source);
                Ok(())
            })?;
        }
    }

    // 2. Legacy v9 (schema1 -> schema2 geometry Restore) keeps prior semantics when guard is deleted.
    fixture(|root, _, source| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let session = view.session().ok_or("session")?;
        let canvas = *session
            .state()
            .graph()
            .canvases
            .keys()
            .next()
            .ok_or("canvas")?;
        let first = *session
            .state()
            .graph()
            .occurrences
            .keys()
            .next()
            .ok_or("first")?;
        let other = OccurrenceId::new();
        let gtx = session.prepare(
            OperationId::new(),
            [GraphEdit::AddOccurrence(Occurrence {
                id: other,
                module: Document::parse(&source)?.id(),
                canvas,
                parent: None,
                x: 20.0,
                y: 20.0,
                pinned: false,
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
            })],
        )?;
        assert!(matches!(c.commit_graph(&gtx)?, GraphOutcome::Committed(_)));
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let remove = RecycleTransaction::prepare_removal(
            &view,
            OperationId::new(),
            RecycleTarget::Occurrence(first),
            None,
        )?;
        assert!(matches!(
            c.commit_recycle(&remove)?,
            RecycleOutcome::Committed(_)
        ));
        let session = c.load_graph()?.ok_or("graph")?;
        let mut upgrade_choices = std::collections::BTreeMap::new();
        for id in session.state().graph().occurrences.keys() {
            upgrade_choices.insert(
                *id,
                NodeGeometry::new(NodeShape::RoundedRectangle, 240.0, 96.0)?,
            );
        }
        let upgrade_tx = session.prepare_geometry_upgrade(OperationId::new(), &upgrade_choices)?;
        assert!(matches!(
            c.commit_graph(&upgrade_tx)?,
            GraphOutcome::Committed(_)
        ));
        let upgraded_view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let restore_geom = std::collections::BTreeMap::from([(
            first,
            NodeGeometry::new(NodeShape::Capsule, 220.0, 96.0)?,
        )]);
        let restore = RecycleTransaction::prepare_restoration_with_geometry(
            &upgraded_view,
            OperationId::new(),
            &fs::read_to_string(root.join(RecycleResource::Archive(remove.operation()).path()))?,
            &fs::read_to_string(root.join(RecycleResource::Catalog.path()))?,
            &std::collections::BTreeMap::new(),
            None,
            &restore_geom,
        )?;
        fs::remove_file(root.join("note.md"))?;
        conflict(&mut c, &restore)?;
        let next = c
            .review_recycle_conflict()?
            .prepare(OperationId::new(), RecycleChoice::CompleteOriginal)?;
        let header: serde_json::Value =
            serde_json::from_str(next.render_journal()?.split_once('\n').ok_or("header")?.0)?;
        assert_eq!(header["schema"], 9);
        assert!(matches!(
            c.commit_recycle(&next)?,
            RecycleOutcome::Committed(_)
        ));
        assert_eq!(fs::read_to_string(root.join("note.md"))?, source);
        Ok(())
    })?;

    // 3. Pre-existing dangling missing-module diagnostics in the old graph remain preserved across
    // both v13 Remove + RestoreBefore and v13 Restore + CompleteOriginal.
    fixture(|root, _, source| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let doc2 = Document::new("第二正文".into(), "#654321".parse()?);
        let doc2_source = doc2.render()?;
        fs::write(root.join("note2.md"), &doc2_source)?;
        let missing_module = ModuleId::new();
        let dangling_occ = OccurrenceId::new();
        let live_occ = OccurrenceId::new();
        let session = c.load_graph()?.ok_or("graph")?;
        let canvas = *session
            .state()
            .graph()
            .canvases
            .keys()
            .next()
            .ok_or("canvas")?;
        let mut raw_graph = session.state().graph().clone();
        let make = |id, module| Occurrence {
            id,
            module,
            canvas,
            parent: None,
            x: 10.0,
            y: 20.0,
            pinned: false,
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
        };
        raw_graph
            .occurrences
            .insert(dangling_occ, make(dangling_occ, missing_module));
        raw_graph
            .occurrences
            .insert(live_occ, make(live_occ, doc2.id()));
        fs::write(
            root.join(".dian/graph.json"),
            GraphState::new(raw_graph)?.render()?,
        )?;

        // Also test removing [live_occ, dangling_occ] where dangling_occ was ALREADY missing
        // in the archive, then rolling back via RestoreBefore: keeps dangling diagnostic!
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        assert!(view.missing_modules().contains_key(&missing_module));
        let batch = RecycleTarget::points(
            view.session().ok_or("session")?.state(),
            [live_occ, dangling_occ],
        )?;
        let remove = RecycleTransaction::prepare_removal(&view, OperationId::new(), batch, None)?;
        assert!(
            remove
                .archive()?
                .missing_modules()
                .contains(&missing_module)
        );
        let edited2 = external(&doc2_source, "edited live doc\n")?;
        fs::write(root.join("note2.md"), &edited2)?;
        conflict(&mut c, &remove)?;
        let rollback = c
            .review_recycle_conflict()?
            .prepare(OperationId::new(), RecycleChoice::RestoreBefore)?;
        assert!(matches!(
            c.commit_recycle(&rollback)?,
            RecycleOutcome::Committed(_)
        ));
        let after_view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        assert_eq!(
            after_view.missing_modules().get(&missing_module),
            Some(&vec![dangling_occ])
        );
        assert_eq!(fs::read_to_string(root.join("note2.md"))?, edited2);

        // And with dangling_occ untouched on canvas, removing & restoring another live node
        // via v13 preserves dangling_occ diagnostic.
        let first = *after_view
            .session()
            .ok_or("session")?
            .state()
            .graph()
            .occurrences
            .keys()
            .find(|id| **id != dangling_occ && **id != live_occ)
            .ok_or("first")?;
        let live_batch =
            RecycleTarget::points(after_view.session().ok_or("session")?.state(), [first])?;
        let rm_first =
            RecycleTransaction::prepare_removal(&after_view, OperationId::new(), live_batch, None)?;
        assert!(matches!(
            c.commit_recycle(&rm_first)?,
            RecycleOutcome::Committed(_)
        ));
        let mid_view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let restore_first = RecycleTransaction::prepare_restoration(
            &mid_view,
            OperationId::new(),
            &fs::read_to_string(root.join(RecycleResource::Archive(rm_first.operation()).path()))?,
            &fs::read_to_string(root.join(RecycleResource::Catalog.path()))?,
            &std::collections::BTreeMap::new(),
            None,
        )?;
        let edited1 = external(&source, "edited first doc\n")?;
        fs::write(root.join("note.md"), &edited1)?;
        conflict(&mut c, &restore_first)?;
        let complete = c
            .review_recycle_conflict()?
            .prepare(OperationId::new(), RecycleChoice::CompleteOriginal)?;
        assert!(matches!(
            c.commit_recycle(&complete)?,
            RecycleOutcome::Committed(_)
        ));
        let final_view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        assert_eq!(
            final_view.missing_modules().get(&missing_module),
            Some(&vec![dangling_occ])
        );
        assert_eq!(fs::read_to_string(root.join("note.md"))?, edited1);
        Ok(())
    })?;

    Ok(())
}

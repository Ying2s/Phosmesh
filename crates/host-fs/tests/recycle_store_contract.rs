//! Real filesystem effects and restart behavior, independent of Android.
use dian_application::Error;
use dian_application::*;
use dian_core::*;
use dian_host_fs::HostFs;
use std::result::Result;
use std::{collections::BTreeMap, fs, path::Path};
mod support;
use support::{Fault, FaultIo};
type TestResult = Result<(), Box<dyn std::error::Error>>;

fn fixture(test: impl FnOnce(&Path, ModuleId, OccurrenceId) -> TestResult) -> TestResult {
    let root = std::env::temp_dir().join(format!("phosmesh-recycle-{}", OperationId::new()));
    fs::create_dir(&root)?;
    let mut c = Coordinator::new(HostFs::create(&root)?);
    let document = Document::new("共享正文".into(), "#123456".parse()?);
    fs::write(root.join("note.md"), document.render()?)?;
    let canvas = CanvasId::new();
    let mut state = GraphState::new(Graph::default())?.apply(GraphEdit::CreateCanvas(Canvas {
        id: canvas,
        title: "图".into(),
        narrative: Narrative::Mindmap,
        owner: None,
        direction: None,
    }))?;
    let occurrence = OccurrenceId::new();
    for id in [occurrence, OccurrenceId::new()] {
        state = state.apply(GraphEdit::AddOccurrence(Occurrence {
            id,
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
    }
    c.commit_graph(&GraphTransaction::create(
        c.workspace_id(),
        OperationId::new(),
        &state,
    )?)?;
    drop(c);
    let result = test(&root, document.id(), occurrence);
    let cleanup = fs::remove_dir_all(root);
    result?;
    cleanup?;
    Ok(())
}
fn removal(
    c: &mut Coordinator<HostFs>,
    target: RecycleTarget,
) -> Result<RecycleTransaction, Box<dyn std::error::Error>> {
    let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
    Ok(RecycleTransaction::prepare_removal(
        &view,
        OperationId::new(),
        target,
        None,
    )?)
}
fn committed(outcome: RecycleOutcome) -> Result<RecycleReceipt, Box<dyn std::error::Error>> {
    match outcome {
        RecycleOutcome::Committed(receipt) => Ok(receipt),
        other => Err(format!("unexpected {other:?}").into()),
    }
}
#[test]
fn durable_local_removal_preserves_shared_content_and_restore_preserves_new_edits() -> TestResult {
    fixture(|root, module, occurrence| {
        let original = fs::read_to_string(root.join("note.md"))?;
        let mut c = Coordinator::new(HostFs::open(root)?);
        let tx = removal(&mut c, RecycleTarget::Occurrence(occurrence))?;
        let receipt = committed(c.commit_recycle(&tx)?)?;
        assert!(!receipt.replayed());
        assert_eq!(receipt.operation(), tx.operation());
        assert_eq!(
            receipt.fingerprint(),
            fingerprint(tx.render_journal()?.as_bytes())
        );
        assert_eq!(fs::read_to_string(root.join("note.md"))?, original);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        assert_eq!(
            view.session()
                .ok_or("graph")?
                .state()
                .graph()
                .occurrences
                .len(),
            1
        );
        let mut changed = Document::parse(&original)?;
        changed.body = "updated shared content".into();
        fs::write(root.join("note.md"), changed.render()?)?;
        let view = c.load_graph_workspace(view.documents())?;
        let io = c.into_io();
        let archive =
            fs::read_to_string(root.join(RecycleResource::Archive(tx.operation()).path()))?;
        let catalog = fs::read_to_string(root.join(RecycleResource::Catalog.path()))?;
        let restore = RecycleTransaction::prepare_restoration(
            &view,
            OperationId::new(),
            &archive,
            &catalog,
            &BTreeMap::new(),
            None,
        )?;
        let mut c = Coordinator::new(io);
        committed(c.commit_recycle(&restore)?)?;
        let view = c.load_graph_workspace(view.documents())?;
        assert_eq!(
            view.documents().get(module).ok_or("shared")?.source(),
            changed.render()?
        );
        assert_eq!(
            view.session()
                .ok_or("graph")?
                .state()
                .graph()
                .occurrences
                .len(),
            2
        );
        assert!(committed(c.commit_recycle(&tx)?)?.replayed());
        assert_eq!(fs::read_to_string(root.join("note.md"))?, changed.render()?);
        Ok(())
    })
}
#[test]
fn global_content_is_archived_then_removed_and_restored_to_a_new_path() -> TestResult {
    fixture(|root, module, _| {
        let original = fs::read_to_string(root.join("note.md"))?;
        let mut c = Coordinator::new(HostFs::open(root)?);
        let tx = removal(&mut c, RecycleTarget::Module(module))?;
        committed(c.commit_recycle(&tx)?)?;
        assert!(!root.join("note.md").exists());
        let archive =
            fs::read_to_string(root.join(RecycleResource::Archive(tx.operation()).path()))?;
        assert_eq!(
            RecycleArchive::parse(&archive)?.documents()[&module].source(),
            original
        );
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let catalog = fs::read_to_string(root.join(RecycleResource::Catalog.path()))?;
        let restore = RecycleTransaction::prepare_restoration(
            &view,
            OperationId::new(),
            &archive,
            &catalog,
            &BTreeMap::new(),
            Some(&DocumentPath::new("restored.md")?),
        )?;
        committed(c.commit_recycle(&restore)?)?;
        assert_eq!(fs::read_to_string(root.join("restored.md"))?, original);
        assert!(!root.join("note.md").exists());
        let catalog = TrashCatalog::parse(&fs::read_to_string(
            root.join(RecycleResource::Catalog.path()),
        )?)?;
        assert_eq!(
            catalog.items()[&tx.operation()].status,
            TrashStatus::Restored {
                operation: restore.operation()
            }
        );
        Ok(())
    })
}
#[test]
fn restart_after_every_host_recycle_mutation_or_sync_finishes_exactly_once() -> TestResult {
    for route in ["archive", "graph", "content", "catalog"] {
        for fault in [Fault::AfterReplace, Fault::BeforeSync] {
            fixture(|root, module, _| {
                let mut c = Coordinator::new(HostFs::open(root)?);
                let tx = removal(&mut c, RecycleTarget::Module(module))?;
                drop(c);
                let resource = match route {
                    "archive" => RecycleResource::Archive(tx.operation()),
                    "graph" => RecycleResource::Graph,
                    "content" => RecycleResource::Document(DocumentPath::new("note.md")?),
                    _ => RecycleResource::Catalog,
                };
                let mut io = FaultIo::open(root, fault)?;
                io.recycle_fault_resource = Some(resource);
                let mut c = Coordinator::new(io);
                assert!(c.commit_recycle(&tx).is_err(), "{route} {fault:?}");
                assert!(matches!(c.load_graph(), Err(Error::Pending(id)) if id == tx.operation()));
                assert!(
                    !root
                        .join(format!(".dian/completed/{}.jsonl", tx.operation()))
                        .exists()
                );
                drop(c);
                let mut c = Coordinator::new(HostFs::open(root)?);
                assert!(matches!(
                    c.recover_any()?,
                    Some(RecoveryOutcome::Recycle(RecycleOutcome::Committed(_)))
                ));
                assert!(!root.join("note.md").exists());
                assert!(committed(c.commit_recycle(&tx)?)?.replayed());
                assert!(c.recover_any()?.is_none());
                Ok(())
            })?;
        }
    }
    Ok(())
}
#[test]
fn stage_receipt_and_cleanup_interruptions_keep_historical_replay_safe() -> TestResult {
    for fault in [Fault::AfterStage, Fault::AfterCompletion, Fault::AfterClear] {
        fixture(|root, module, _| {
            let mut c = Coordinator::new(HostFs::open(root)?);
            let tx = removal(&mut c, RecycleTarget::Module(module))?;
            drop(c);
            let mut c = Coordinator::new(FaultIo::open(root, fault)?);
            assert!(c.commit_recycle(&tx).is_err());
            drop(c);
            let mut c = Coordinator::new(HostFs::open(root)?);
            c.recover_any()?;
            let later = Document::new("later file".into(), "#ffffff".parse()?).render()?;
            fs::write(root.join("note.md"), &later)?;
            assert!(committed(c.commit_recycle(&tx)?)?.replayed());
            assert_eq!(fs::read_to_string(root.join("note.md"))?, later);
            Ok(())
        })?;
    }
    Ok(())
}
#[test]
fn stale_inputs_and_final_guard_races_preserve_versions_and_block_publication() -> TestResult {
    for final_race in [false, true] {
        fixture(|root, module, _| {
            let mut c = Coordinator::new(HostFs::open(root)?);
            let tx = removal(&mut c, RecycleTarget::Module(module))?;
            let graph = fs::read_to_string(root.join(".dian/graph.json"))?;
            drop(c);
            if !final_race {
                fs::write(root.join("note.md"), "external bytes")?;
            }
            let mut io = FaultIo::open(
                root,
                if final_race {
                    Fault::ExternalBeforeReplace
                } else {
                    Fault::None
                },
            )?;
            io.recycle_fault_resource = Some(RecycleResource::Graph);
            let mut c = Coordinator::new(io);
            assert!(matches!(
                c.commit_recycle(&tx)?,
                RecycleOutcome::Conflict { .. }
            ));
            assert!(root.join(".dian/pending.jsonl").exists());
            if final_race {
                assert_eq!(
                    fs::read_to_string(root.join(".dian/graph.json"))?,
                    "external bytes"
                );
                assert!(root.join("note.md").exists());
                assert!(
                    root.join(RecycleResource::Archive(tx.operation()).path())
                        .exists()
                );
            } else {
                assert_eq!(fs::read_to_string(root.join(".dian/graph.json"))?, graph);
                assert_eq!(fs::read_to_string(root.join("note.md"))?, "external bytes");
                assert!(
                    !root
                        .join(RecycleResource::Archive(tx.operation()).path())
                        .exists()
                );
            }
            assert!(matches!(c.load_graph(), Err(Error::Pending(_))));
            assert!(!root.join(RecycleResource::Catalog.path()).exists());
            Ok(())
        })?;
    }
    Ok(())
}

fn geometry_restoration(
    c: &mut Coordinator<HostFs>,
    root: &Path,
    occurrence: OccurrenceId,
) -> Result<(RecycleTransaction, String), Box<dyn std::error::Error>> {
    let remove = removal(c, RecycleTarget::Occurrence(occurrence))?;
    let old_journal = remove.render_journal()?;
    let header: serde_json::Value =
        serde_json::from_str(old_journal.split_once('\n').ok_or("journal")?.0)?;
    assert_eq!(header["schema"], 6);
    assert_eq!(RecycleTransaction::parse_journal(&old_journal)?, remove);
    committed(c.commit_recycle(&remove)?)?;
    let archive =
        fs::read_to_string(root.join(RecycleResource::Archive(remove.operation()).path()))?;
    let session = c.load_graph()?.ok_or("graph")?;
    let sizes = session
        .state()
        .graph()
        .occurrences
        .keys()
        .map(|id| NodeGeometry::new(NodeShape::RoundedRectangle, 240.0, 96.0).map(|g| (*id, g)))
        .collect::<dian_core::Result<BTreeMap<_, _>>>()?;
    let migration = session.prepare_geometry_upgrade(OperationId::new(), &sizes)?;
    assert!(matches!(
        c.commit_graph(&migration)?,
        GraphOutcome::Committed(_)
    ));
    let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
    let catalog = fs::read_to_string(root.join(RecycleResource::Catalog.path()))?;
    assert!(
        RecycleTransaction::prepare_restoration(
            &view,
            OperationId::new(),
            &archive,
            &catalog,
            &BTreeMap::new(),
            None
        )
        .is_err()
    );
    let choices = BTreeMap::from([(
        occurrence,
        NodeGeometry::new(NodeShape::Circle, 160.0, 160.0)?,
    )]);
    let tx = RecycleTransaction::prepare_restoration_with_geometry(
        &view,
        OperationId::new(),
        &archive,
        &catalog,
        &BTreeMap::new(),
        None,
        &choices,
    )?;
    assert_eq!(
        RecycleTransaction::parse_journal(&tx.render_journal()?)?,
        tx
    );
    assert!(matches!(
        TransactionRecord::parse_journal(&tx.render_journal()?)?,
        TransactionRecord::Recycle(_)
    ));
    Ok((tx, archive))
}

#[test]
fn geometry_restoration_recovers_without_rewriting_old_archive_at_each_boundary() -> TestResult {
    for fault in [
        Fault::AfterStage,
        Fault::AfterReplace,
        Fault::BeforeSync,
        Fault::AfterCompletion,
        Fault::AfterClear,
    ] {
        fixture(|root, _, occurrence| {
            let mut c = Coordinator::new(HostFs::open(root)?);
            let (tx, archived) = geometry_restoration(&mut c, root, occurrence)?;
            let before_document = fs::read_to_string(root.join("note.md"))?;
            drop(c);
            let archive_path = RecycleResource::Archive(tx.archive()?.operation()).path();
            let mut io = FaultIo::open(root, fault)?;
            io.recycle_fault_resource = Some(RecycleResource::Graph);
            let mut failing = Coordinator::new(io);
            assert!(failing.commit_recycle(&tx).is_err(), "{fault:?}");
            drop(failing);
            let mut reopened = Coordinator::new(HostFs::open(root)?);
            reopened.recover_any()?;
            assert!(committed(reopened.commit_recycle(&tx)?)?.replayed());
            let state = reopened.load_graph()?.ok_or("graph")?;
            let graph = state.state().graph();
            assert_eq!(graph.schema, 2);
            assert_eq!(
                graph
                    .node(occurrence)?
                    .geometry()?
                    .ok_or("geometry")?
                    .shape(),
                NodeShape::Circle
            );
            assert!(
                graph
                    .occurrences
                    .values()
                    .filter(|n| n.id != occurrence)
                    .all(|n| n.width == Some(240.0))
            );
            assert_eq!(fs::read_to_string(root.join(archive_path))?, archived);
            assert_eq!(fs::read_to_string(root.join("note.md"))?, before_document);
            assert!(!root.join(".dian/pending.jsonl").exists());
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn geometry_journals_reject_downgrade_duplicate_choices_and_missing_evidence() -> TestResult {
    fixture(|root, _, occurrence| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let (tx, _) = geometry_restoration(&mut c, root, occurrence)?;
        let journal = tx.render_journal()?;
        let (header, body) = journal.split_once('\n').ok_or("journal")?;
        let original_header: serde_json::Value = serde_json::from_str(header)?;
        assert_eq!(original_header["schema"], 8);
        for schema in [6, 7, 9, 99] {
            let mut forged = original_header.clone();
            forged["schema"] = schema.into();
            assert!(TransactionRecord::parse_journal(&format!("{forged}\n{body}")).is_err());
        }
        let original: serde_json::Value = serde_json::from_str(body)?;
        for evidence in [
            serde_json::Value::Null,
            serde_json::json!("[]"),
            serde_json::json!("broken"),
        ] {
            let mut changed = original.clone();
            changed["geometry"] = evidence;
            assert!(RecycleTransaction::parse_journal(&format!("{header}\n{changed}")).is_err());
        }
        let mut changed = original.clone();
        changed.as_object_mut().ok_or("intent")?.remove("geometry");
        assert!(RecycleTransaction::parse_journal(&format!("{header}\n{changed}")).is_err());
        let mut duplicate: serde_json::Value =
            serde_json::from_str(original["geometry"].as_str().ok_or("geometry")?)?;
        let first = duplicate[0].clone();
        duplicate.as_array_mut().ok_or("choices")?.push(first);
        let mut changed = original;
        changed["geometry"] = duplicate.to_string().into();
        assert!(RecycleTransaction::parse_journal(&format!("{header}\n{changed}")).is_err());
        Ok(())
    })
}

#[test]
fn geometry_conflict_successor_keeps_versioned_predecessor_and_exact_geometry_evidence()
-> TestResult {
    fixture(|root, _, occurrence| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let (tx, archived) = geometry_restoration(&mut c, root, occurrence)?;
        let graph_path = root.join(".dian/graph.json");
        fs::write(
            &graph_path,
            format!(" {}\n", fs::read_to_string(&graph_path)?),
        )?;
        assert!(matches!(
            c.commit_recycle(&tx)?,
            RecycleOutcome::Conflict { .. }
        ));
        assert!(c.load_graph().is_err());
        let review = c.review_recycle_conflict()?;
        let successor = review.prepare(OperationId::new(), RecycleChoice::CompleteOriginal)?;
        let source = successor.render_journal()?;
        let (header, body) = source.split_once('\n').ok_or("journal")?;
        let mut value: serde_json::Value = serde_json::from_str(header)?;
        assert_eq!(value["schema"], 9);
        value["schema"] = 7.into();
        assert!(RecycleTransaction::parse_journal(&format!("{value}\n{body}")).is_err());
        assert_eq!(RecycleTransaction::parse_journal(&source)?, successor);
        successor.verify_predecessor(&tx.render_journal()?)?;
        committed(c.commit_recycle(&successor)?)?;
        assert!(
            c.load_graph()?
                .ok_or("graph")?
                .state()
                .graph()
                .occurrences
                .contains_key(&occurrence)
        );
        assert_eq!(
            fs::read_to_string(
                root.join(RecycleResource::Archive(tx.archive()?.operation()).path())
            )?,
            archived
        );
        Ok(())
    })
}

#[test]
fn geometry_evidence_header_and_total_reader_budgets_are_exact() -> TestResult {
    fixture(|root, _, occurrence| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let (tx, _) = geometry_restoration(&mut c, root, occurrence)?;
        let source = tx.render_journal()?;
        let (header, body) = source.split_once('\n').ok_or("journal")?;
        let mut value: serde_json::Value = serde_json::from_str(body)?;
        let mut evidence = value["geometry"].as_str().ok_or("geometry")?.to_owned();
        evidence.extend(std::iter::repeat_n(' ', 4_194_304 - evidence.len()));
        value["geometry"] = evidence.clone().into();
        RecycleTransaction::parse_journal(&format!("{header}\n{value}"))?;
        evidence.push(' ');
        value["geometry"] = evidence.into();
        assert!(matches!(
            RecycleTransaction::parse_journal(&format!("{header}\n{value}")),
            Err(ProtocolError::Core(dian_core::Error::Limit(4_194_304)))
        ));
        let padded = format!("{header}{}\n{body}", " ".repeat(4096 - header.len()));
        assert_eq!(RecycleTransaction::parse_journal(&padded)?, tx);
        assert!(matches!(
            RecycleTransaction::parse_journal(&format!(
                "{header}{}\n{body}",
                " ".repeat(4097 - header.len())
            )),
            Err(ProtocolError::Core(dian_core::Error::Limit(4096)))
        ));
        let mut padded = source;
        padded.extend(std::iter::repeat_n(' ', 100_668_417 - padded.len()));
        assert_eq!(RecycleTransaction::parse_journal(&padded)?, tx);
        padded.push(' ');
        assert!(matches!(
            RecycleTransaction::parse_journal(&padded),
            Err(ProtocolError::Core(dian_core::Error::Limit(100_668_417)))
        ));
        Ok(())
    })
}

#[test]
fn geometry_restoration_writer_accepts_the_exact_total_journal_budget() -> TestResult {
    let workspace = WorkspaceId::new();
    let removal = OperationId::new();
    let canvas = CanvasId::new();
    let root = OccurrenceId::new();
    let mut graph = Graph::default();
    graph.canvases.insert(
        canvas,
        Canvas {
            id: canvas,
            title: "boundary".into(),
            narrative: Narrative::Mindmap,
            owner: None,
            direction: None,
        },
    );
    let mut documents = Vec::new();
    let mut guards = Vec::new();
    let mut geometry = Vec::new();
    for index in 0..24 {
        let document = Document::new(format!("note{index}"), "#123456".parse()?);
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
        let path = format!("note{index}.md");
        let source = document.render()?;
        documents.push(serde_json::json!({"module":document.id(),"path":path,"source":source}));
        let mut source = source;
        source.extend(std::iter::repeat_n('\t', 2_097_152 - source.len()));
        guards.push(serde_json::json!({"module":document.id(),"path":path,"source":source}));
        geometry.push(serde_json::json!({"occurrence":id,"geometry":{"shape":"circle","width":160,"height":160}}));
    }
    let graph = GraphState::new(graph)?;
    let archive_source = serde_json::json!({"schema":1,"workspace":workspace,"operation":removal,
        "graph_baseline":graph.render()?,"target":RecycleTarget::Occurrence(root),"documents":documents,"missing":[]}).to_string();
    let archive = RecycleArchive::parse(&archive_source)?;
    let before = archive.plan().remaining().with_geometry(&BTreeMap::new())?;
    let catalog =
        serde_json::json!({"schema":1,"workspace":workspace,"items":[{"operation":removal,
        "archive_sha256":fingerprint(archive_source.as_bytes()),"status":{"kind":"removed"}}]})
        .to_string();
    let mut intent = serde_json::json!({"kind":"restore","archive":archive_source,"catalog_before":catalog,
        "graph_before":before.render()?,"placements":[],"guards":guards,"geometry":serde_json::to_string(&geometry)?,"content_path":null});
    drop(guards);
    drop(documents);
    let header = serde_json::json!({"schema":8,"workspace":workspace,"operation":OperationId::new(),"target":"recycle"}).to_string();
    let length = header.len() + 1 + intent.to_string().len();
    let excess = length
        .checked_sub(100_668_417)
        .ok_or("fixture must exceed budget")?;
    let source = intent["guards"][0]["source"].as_str().ok_or("source")?;
    let keep = source
        .len()
        .checked_sub(excess.div_ceil(2))
        .filter(|n| *n > 1024)
        .ok_or("fixture document")?;
    let mut shortened = source[..keep].to_owned();
    if excess % 2 == 1 {
        shortened.push('x');
    }
    intent["guards"][0]["source"] = shortened.into();
    let boundary = format!("{header}\n{intent}");
    assert_eq!(boundary.len(), 100_668_417);
    drop(intent);
    let tx = RecycleTransaction::parse_journal(&boundary)?;
    assert_eq!(tx.render_journal()?.len(), 100_668_417);
    Ok(())
}

#[test]
fn created_empty_point_cleanup_and_restore_recover_as_one_operation_with_creation_receipt_guard()
-> TestResult {
    for (fault, resource) in [
        (Fault::AfterStage, None),
        (Fault::AfterReplace, Some(RecycleResource::Graph)),
        (Fault::BeforeSync, Some(RecycleResource::Graph)),
        (
            Fault::AfterReplace,
            Some(RecycleResource::Document(DocumentPath::new("empty.md")?)),
        ),
        (Fault::BeforeSync, Some(RecycleResource::Catalog)),
        (Fault::AfterCompletion, None),
        (Fault::AfterClear, None),
    ] {
        fixture(|root, _, _| {
            let mut c = Coordinator::new(HostFs::open(root)?);
            let original = fs::read_to_string(root.join("note.md"))?;
            let doc = Document::new("".into(), "#123456".parse()?);
            let operation = OperationId::new();
            let create = Transaction::new(
                c.workspace_id(),
                DocumentPath::new("empty.md")?,
                WritePlan::new(operation, None, doc.render()?)?,
            );
            assert!(matches!(c.commit(&create)?, Outcome::Committed(_)));
            let session = c.load_graph()?.ok_or("graph")?;
            let canvas = *session
                .state()
                .graph()
                .canvases
                .keys()
                .next()
                .ok_or("canvas")?;
            let id = OccurrenceId::new();
            let node = Occurrence {
                id,
                module: doc.id(),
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
            };
            let tx = session.prepare(OperationId::new(), [GraphEdit::AddOccurrence(node)])?;
            assert!(matches!(c.commit_graph(&tx)?, GraphOutcome::Committed(_)));
            let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
            let proof = c.creation_receipt(operation)?.ok_or("receipt")?;
            let target = RecycleTarget::CreatedPoint {
                occurrence: id,
                module: doc.id(),
            };
            assert!(
                RecycleTransaction::prepare_removal(
                    &view,
                    OperationId::new(),
                    target.clone(),
                    None
                )
                .is_err()
            );
            let remove = RecycleTransaction::prepare_removal_created(
                &view,
                OperationId::new(),
                target.clone(),
                None,
                proof,
            )?;
            let unissued = Transaction::new(
                c.workspace_id(),
                DocumentPath::new("empty.md")?,
                WritePlan::new(OperationId::new(), None, doc.render()?)?,
            );
            let forged = RecycleTransaction::prepare_removal_created(
                &view,
                OperationId::new(),
                target,
                None,
                unissued.render_journal()?,
            )?;
            assert!(c.commit_recycle(&forged).is_err());
            assert!(root.join("empty.md").exists());
            assert!(!root.join(".dian/pending.jsonl").exists());
            let archive = remove.archive()?.render()?;
            let journal = remove.render_journal()?;
            let (header, intent) = journal.split_once('\n').ok_or("journal separator")?;
            let wire: serde_json::Value = serde_json::from_str(header)?;
            assert_eq!(wire["schema"], 10);
            assert_eq!(
                serde_json::from_str::<serde_json::Value>(&archive)?["schema"],
                2
            );
            assert_eq!(
                RecycleTransaction::parse_journal(&journal)?.render_journal()?,
                journal
            );
            for old_schema in [6, 8] {
                let mut forged = wire.clone();
                forged["schema"] = old_schema.into();
                assert!(
                    RecycleTransaction::parse_journal(&format!(
                        "{}\n{intent}",
                        serde_json::to_string(&forged)?
                    ))
                    .is_err()
                );
            }
            drop(c);
            let mut io = FaultIo::open(root, fault)?;
            io.recycle_fault_resource = resource.clone();
            let mut failing = Coordinator::new(io);
            assert!(failing.commit_recycle(&remove).is_err(), "{fault:?}");
            drop(failing);
            let mut recovered = Coordinator::new(HostFs::open(root)?);
            recovered.recover_any()?;
            assert!(!root.join("empty.md").exists());
            assert!(
                !recovered
                    .load_graph()?
                    .ok_or("graph")?
                    .state()
                    .graph()
                    .occurrences
                    .contains_key(&id)
            );
            assert_eq!(fs::read_to_string(root.join("note.md"))?, original);
            let view = recovered
                .load_graph_workspace(&WorkspaceSnapshot::empty(recovered.workspace_id()))?;
            let catalog = fs::read_to_string(root.join(RecycleResource::Catalog.path()))?;
            let restore = RecycleTransaction::prepare_restoration(
                &view,
                OperationId::new(),
                &archive,
                &catalog,
                &BTreeMap::new(),
                None,
            )?;
            committed(recovered.commit_recycle(&restore)?)?;
            assert_eq!(fs::read_to_string(root.join("empty.md"))?, doc.render()?);
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn batch_points_recycle_and_restore_recover_at_every_host_boundary_without_deleting_content()
-> TestResult {
    for (fault, use_archive, resource) in [
        (Fault::AfterStage, false, None),
        (Fault::BeforeSync, true, None),
        (Fault::AfterReplace, false, Some(RecycleResource::Graph)),
        (Fault::BeforeSync, false, Some(RecycleResource::Graph)),
        (Fault::AfterReplace, false, Some(RecycleResource::Catalog)),
        (Fault::BeforeSync, false, Some(RecycleResource::Catalog)),
        (Fault::AfterCompletion, false, None),
        (Fault::AfterClear, false, None),
    ] {
        fixture(|root, shared_mod, first| {
            let mut c = Coordinator::new(HostFs::open(root)?);
            let doc_b = Document::new("batch_b".into(), "#654321".parse()?);
            let b_source = doc_b.render()?;
            fs::write(root.join("batch_b.md"), &b_source)?;
            let doc_c = Document::new("child_c".into(), "#abcdef".parse()?);
            let c_source = doc_c.render()?;
            fs::write(root.join("child_c.md"), &c_source)?;

            let session = c.load_graph()?.ok_or("graph")?;
            let canvas = *session
                .state()
                .graph()
                .canvases
                .keys()
                .next()
                .ok_or("canvas")?;
            let sub = CanvasId::new();
            let b = OccurrenceId::new();
            let child = OccurrenceId::new();
            let sub_node = OccurrenceId::new();
            let make_node = |id, module, parent, c_id| Occurrence {
                id,
                module,
                canvas: c_id,
                parent,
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
            };
            let tx = session.prepare(
                OperationId::new(),
                [
                    GraphEdit::AddOccurrence(make_node(b, doc_b.id(), Some(first), canvas)),
                    GraphEdit::AddOccurrence(make_node(child, doc_c.id(), Some(b), canvas)),
                    GraphEdit::CreateCanvas(Canvas {
                        id: sub,
                        title: "sub".into(),
                        narrative: Narrative::Mindmap,
                        owner: Some(first),
                        direction: None,
                    }),
                    GraphEdit::AddOccurrence(make_node(sub_node, shared_mod, None, sub)),
                ],
            )?;
            assert!(matches!(c.commit_graph(&tx)?, GraphOutcome::Committed(_)));
            let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
            let batch =
                RecycleTarget::points(view.session().ok_or("session")?.state(), [first, b])?;
            let remove =
                RecycleTransaction::prepare_removal(&view, OperationId::new(), batch, None)?;
            let journal = remove.render_journal()?;
            let (header, intent) = journal.split_once('\n').ok_or("separator")?;
            let wire: serde_json::Value = serde_json::from_str(header)?;
            assert_eq!(wire["schema"], 12);
            let archive_source = remove.archive()?.render()?;
            assert_eq!(
                serde_json::from_str::<serde_json::Value>(&archive_source)?["schema"],
                3
            );
            for wrong in [6u32, 8, 10] {
                let mut bad = wire.clone();
                bad["schema"] = wrong.into();
                assert!(RecycleTransaction::parse_journal(&format!("{bad}\n{intent}")).is_err());
            }
            drop(c);

            let mut io = FaultIo::open(root, fault)?;
            io.recycle_fault_resource = if use_archive {
                Some(RecycleResource::Archive(remove.operation()))
            } else {
                resource.clone()
            };
            assert!(
                Coordinator::new(io).commit_recycle(&remove).is_err(),
                "{fault:?}"
            );

            let mut reopened = Coordinator::new(HostFs::open(root)?);
            if matches!(fault, Fault::AfterClear) {
                assert!(reopened.recover_any()?.is_none());
            } else {
                assert!(matches!(
                    reopened.load_graph(),
                    Err(Error::Pending(id)) if id == remove.operation()
                ));
                assert!(matches!(
                    reopened.recover_any()?,
                    Some(RecoveryOutcome::Recycle(RecycleOutcome::Committed(_)))
                ));
            }
            assert!(matches!(
                reopened.commit_recycle(&remove)?,
                RecycleOutcome::Committed(r) if r.replayed()
            ));
            assert_eq!(fs::read_to_string(root.join("batch_b.md"))?, b_source);
            assert_eq!(fs::read_to_string(root.join("child_c.md"))?, c_source);
            let after_graph = reopened.load_graph()?.ok_or("graph")?;
            assert_eq!(after_graph.state().graph().node(child)?.parent, None);
            assert!(!after_graph.state().graph().canvases.contains_key(&sub));

            let view = reopened
                .load_graph_workspace(&WorkspaceSnapshot::empty(reopened.workspace_id()))?;
            let catalog = fs::read_to_string(root.join(RecycleResource::Catalog.path()))?;
            let restore = RecycleTransaction::prepare_restoration(
                &view,
                OperationId::new(),
                &archive_source,
                &catalog,
                &BTreeMap::new(),
                None,
            )?;
            drop(reopened);

            let mut io = FaultIo::open(root, fault)?;
            io.recycle_fault_resource = if use_archive {
                Some(RecycleResource::Archive(remove.operation()))
            } else {
                resource
            };
            assert!(
                Coordinator::new(io).commit_recycle(&restore).is_err(),
                "restore {fault:?}"
            );

            let mut recovered = Coordinator::new(HostFs::open(root)?);
            if matches!(fault, Fault::AfterClear) {
                assert!(recovered.recover_any()?.is_none());
            } else {
                assert!(matches!(
                    recovered.recover_any()?,
                    Some(RecoveryOutcome::Recycle(RecycleOutcome::Committed(_)))
                ));
            }
            assert!(matches!(
                recovered.commit_recycle(&restore)?,
                RecycleOutcome::Committed(r) if r.replayed()
            ));
            let final_graph = recovered.load_graph()?.ok_or("graph")?;
            assert_eq!(final_graph.state().graph().node(child)?.parent, Some(b));
            assert_eq!(final_graph.state().graph().node(b)?.parent, Some(first));
            assert!(final_graph.state().graph().canvases.contains_key(&sub));
            assert_eq!(fs::read_to_string(root.join("batch_b.md"))?, b_source);
            Ok(())
        })?;
    }
    Ok(())
}

#[test]
fn purge_trash_empties_catalog_deletes_archives_and_unblocks_orphan_media() -> TestResult {
    fixture(|root, _shared_mod, _first| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let img_id = OperationId::new();
        let asset_path = allocate_asset_path(MediaKind::Image, "webp", img_id)?;
        let webp = vec![
            b'R', b'I', b'F', b'F', 0x1a, 0x00, 0x00, 0x00, b'W', b'E', b'B', b'P', b'V', b'P',
            b'8', b' ', 0x0e, 0x00, 0x00, 0x00, 1, 0, 0, 0, 0, 0, 0, 0,
        ];
        c.publish_asset(&asset_path, MediaKind::Image, "webp", &webp)?;

        let mut doomed = Document::new("待清理笔记".into(), "#654321".parse()?);
        doomed.body = format!("![pic]({})\n", asset_path.as_str());
        let doomed_path = DocumentPath::new("doomed.md")?;
        let tx = Transaction::new(
            c.workspace_id(),
            doomed_path.clone(),
            WritePlan::new(OperationId::new(), None, doomed.render()?)?,
        );
        assert!(matches!(c.commit(&tx)?, Outcome::Committed(_)));

        let session = c.load_graph()?.ok_or("graph")?;
        let canvas = *session
            .state()
            .graph()
            .canvases
            .keys()
            .next()
            .ok_or("canvas")?;
        let doomed_occ = OccurrenceId::new();
        let add_tx = session.prepare(
            OperationId::new(),
            [GraphEdit::AddOccurrence(Occurrence {
                id: doomed_occ,
                module: doomed.id(),
                canvas,
                parent: None,
                x: 80.0,
                y: 80.0,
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
        assert!(matches!(
            c.commit_graph(&add_tx)?,
            GraphOutcome::Committed(_)
        ));

        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let remove_tx = c
            .review_removal(&view, RecycleTarget::Module(doomed.id()))?
            .prepare(OperationId::new())?;
        let remove_op = remove_tx.operation();
        committed(c.commit_recycle(&remove_tx)?)?;
        assert!(!root.join("doomed.md").exists());
        let archive_file = root.join(RecycleResource::Archive(remove_op).path());
        assert!(archive_file.is_file());
        let expected_archive_bytes = fs::read_to_string(&archive_file)?.len();

        // While entry remains in trash, its referenced asset must stay protected.
        let orphan_before = c.review_orphan_assets(&[], false)?;
        assert!(orphan_before.blocked_reason.is_none());
        assert!(orphan_before.candidates.is_empty());

        let trash_review = c.review_trash()?;
        assert_eq!(trash_review.catalog().items().len(), 1);
        let receipt = c.purge_trash(&trash_review)?;
        assert_eq!(receipt.purged_entries, 1);
        assert_eq!(receipt.deleted_archives, 1);
        assert!(receipt.skipped_archives.is_empty());
        assert_eq!(receipt.freed_bytes, expected_archive_bytes);

        assert!(!archive_file.exists());
        let empty_catalog = TrashCatalog::parse(&fs::read_to_string(
            root.join(RecycleResource::Catalog.path()),
        )?)?;
        assert!(empty_catalog.items().is_empty());
        assert!(c.review_trash()?.catalog().items().is_empty());

        // After permanent trash purge, the unreferenced asset becomes an orphan candidate.
        let orphan_after = c.review_orphan_assets(&[], false)?;
        assert!(orphan_after.blocked_reason.is_none());
        assert!(orphan_after.candidates.contains_key(&asset_path));

        // Subsequent removal continues to work cleanly against the purged empty catalog.
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        assert!(
            c.review_removal(&view, RecycleTarget::Module(doomed.id()))
                .is_err()
        );
        let surviving_occ = *view
            .session()
            .ok_or("graph")?
            .state()
            .graph()
            .occurrences
            .keys()
            .next()
            .ok_or("occ")?;
        let shared_tx = c
            .review_removal(&view, RecycleTarget::Occurrence(surviving_occ))?
            .prepare(OperationId::new())?;
        committed(c.commit_recycle(&shared_tx)?)?;
        assert_eq!(c.review_trash()?.catalog().items().len(), 1);
        Ok(())
    })
}

#[test]
fn purge_trash_rejects_empty_partial_changed_and_pending() -> TestResult {
    fixture(|root, _shared_mod, first| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let empty_review = c.review_trash()?;
        assert!(c.purge_trash(&empty_review).is_err());

        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let remove_tx = c
            .review_removal(&view, RecycleTarget::Occurrence(first))?
            .prepare(OperationId::new())?;
        let op = remove_tx.operation();
        committed(c.commit_recycle(&remove_tx)?)?;

        let partial_review = c.review_trash_entry(op)?;
        let full_review = c.review_trash()?;

        // Partial review must be rejected before touching catalog or archive.
        let second_doc = Document::new("second".into(), "#123456".parse()?);
        fs::write(root.join("second.md"), second_doc.render()?)?;
        let session = c.load_graph()?.ok_or("graph")?;
        let canvas = *session
            .state()
            .graph()
            .canvases
            .keys()
            .next()
            .ok_or("canvas")?;
        let second_occ = OccurrenceId::new();
        let add_tx = session.prepare(
            OperationId::new(),
            [GraphEdit::AddOccurrence(Occurrence {
                id: second_occ,
                module: second_doc.id(),
                canvas,
                parent: None,
                x: 40.0,
                y: 40.0,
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
        assert!(matches!(
            c.commit_graph(&add_tx)?,
            GraphOutcome::Committed(_)
        ));

        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let second_remove = c
            .review_removal(&view, RecycleTarget::Occurrence(second_occ))?
            .prepare(OperationId::new())?;
        committed(c.commit_recycle(&second_remove)?)?;
        let two_entry_review = c.review_trash()?;
        assert_eq!(two_entry_review.catalog().items().len(), 2);

        // Stale full_review sees catalog changed and returns ReviewChanged without deleting.
        assert!(matches!(
            c.purge_trash(&full_review),
            Err(Error::ReviewChanged)
        ));
        assert!(c.purge_trash(&partial_review).is_err());
        assert_eq!(c.review_trash()?.catalog().items().len(), 2);

        // Pending transaction blocks purge_trash fail-closed.
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let third_occ = *view
            .session()
            .ok_or("s")?
            .state()
            .graph()
            .occurrences
            .keys()
            .next()
            .ok_or("occ")?;
        let pending_tx = RecycleTransaction::prepare_removal(
            &view,
            OperationId::new(),
            RecycleTarget::Occurrence(third_occ),
            Some(&fs::read_to_string(
                root.join(RecycleResource::Catalog.path()),
            )?),
        )?;
        drop(c);
        let fault_io = FaultIo::open(root, Fault::AfterStage)?;
        assert!(
            Coordinator::new(fault_io)
                .commit_recycle(&pending_tx)
                .is_err()
        );
        let mut reopened = Coordinator::new(HostFs::open(root)?);
        assert!(matches!(
            reopened.purge_trash(&two_entry_review),
            Err(Error::Pending(_))
        ));
        assert!(reopened.recover_any()?.is_some());

        // Tampered archive bytes fail closed with ReviewChanged before modifying catalog.
        let latest_review = reopened.review_trash()?;
        let archive_path = root.join(RecycleResource::Archive(op).path());
        let original_archive = fs::read_to_string(&archive_path)?;
        fs::write(&archive_path, format!("{original_archive} "))?;
        assert!(matches!(
            reopened.purge_trash(&latest_review),
            Err(Error::ReviewChanged)
        ));
        fs::write(&archive_path, original_archive)?;
        assert_eq!(reopened.review_trash()?.catalog().items().len(), 3);
        let final_review = reopened.review_trash()?;
        let receipt = reopened.purge_trash(&final_review)?;
        assert_eq!(receipt.purged_entries, 3);
        assert_eq!(receipt.deleted_archives, 3);
        Ok(())
    })
}

#[test]
fn canvas_deletion_rechecks_scope_and_recovers_without_trash() -> TestResult {
    fixture(|root, shared, occurrence| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let graph = view.session().ok_or("graph")?.state().graph();
        let node = graph.occurrences[&occurrence].clone();
        let root_canvas = node.canvas;
        let (old, _, _) = CanvasDeletion::review(&view, OperationId::new(), root_canvas)?;
        let second = Canvas {
            id: CanvasId::new(),
            ..graph.canvases[&root_canvas].clone()
        };
        let child = Canvas {
            id: CanvasId::new(),
            owner: Some(occurrence),
            ..second.clone()
        };
        let private = Document::new("exclusive paper".into(), "#abcdef".parse()?);
        fs::write(root.join("private.md"), private.render()?)?;
        let view = c.load_graph_workspace(view.documents())?;
        let edits = [
            GraphEdit::CreateCanvas(second.clone()),
            GraphEdit::CreateCanvas(child.clone()),
            GraphEdit::AddOccurrence(Occurrence {
                id: OccurrenceId::new(),
                canvas: second.id,
                ..node.clone()
            }),
            GraphEdit::AddOccurrence(Occurrence {
                id: OccurrenceId::new(),
                canvas: child.id,
                module: private.id(),
                ..node
            }),
        ];
        c.commit_graph(&view.prepare(OperationId::new(), edits)?)?;
        assert!(matches!(
            c.commit_canvas_deletion(&old),
            Err(Error::ReviewChanged)
        ));
        assert!(!root.join(".dian/pending.jsonl").exists());
        let view = c.load_graph_workspace(view.documents())?;
        let (tx, canvases, shared_count) =
            CanvasDeletion::review(&view, OperationId::new(), root_canvas)?;
        assert_eq!((canvases, shared_count, tx.exclusive_count()), (2, 1, 1));
        let mut changed = private.clone();
        changed.body = "new external edit".into();
        fs::write(root.join("private.md"), changed.render()?)?;
        assert!(matches!(
            c.commit_canvas_deletion(&tx),
            Err(Error::ReviewChanged)
        ));
        assert!(!root.join(".dian/pending.jsonl").exists());
        fs::write(root.join("private.md"), private.render()?)?;
        drop(c);
        let mut io = FaultIo::open(root, Fault::AfterReplace)?;
        io.recycle_fault_resource =
            Some(RecycleResource::Document(DocumentPath::new("private.md")?));
        let mut c = Coordinator::new(io);
        assert!(c.commit_canvas_deletion(&tx).is_err());
        drop(c);
        let mut c = Coordinator::new(HostFs::open(root)?);
        assert!(
            matches!(c.recover_any()?,Some(RecoveryOutcome::CanvasDeleted(op)) if op == tx.operation())
        );
        c.commit_canvas_deletion(&tx)?;
        let after = c.load_graph_workspace(view.documents())?;
        assert!(after.documents().get(shared).is_some());
        assert!(after.documents().get(private.id()).is_none());
        assert_eq!(
            after
                .session()
                .ok_or("graph")?
                .state()
                .graph()
                .canvases
                .keys()
                .copied()
                .collect::<Vec<_>>(),
            vec![second.id]
        );
        assert!(!root.join(".dian/trash-index.json").exists());
        assert!(!root.join(".dian/pending.jsonl").exists());
        Ok(())
    })
}

#[test]
fn shared_relation_trash_survives_restart_and_canvas_deletion_protects_hidden_endpoints()
-> TestResult {
    fixture(|root, module, first| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let old = c.load_graph()?.ok_or("graph")?;
        let second = *old
            .state()
            .graph()
            .occurrences
            .keys()
            .find(|id| **id != first)
            .ok_or("second")?;
        let dimensions = NodeGeometry::new(NodeShape::Circle, 160., 160.)?;
        let edge = EdgeId::new();
        let graph = old
            .state()
            .with_geometry(&BTreeMap::from([(first, dimensions), (second, dimensions)]))?
            .with_multitrack(&BTreeMap::new(), &BTreeMap::new())?
            .apply(GraphEdit::AddRelationship(Relationship {
                id: edge,
                from: first,
                to: second,
            }))?
            .with_shared_relations()?
            .apply(GraphEdit::RenameRelation {
                edge,
                name: "跨图".into(),
            })?;
        let relation = graph.graph().relation_bindings[&edge];
        let canvas = graph.graph().node(first)?.canvas;
        fs::write(root.join(".dian/graph.json"), graph.render()?)?;
        let note = fs::read(root.join("note.md"))?;
        let tx = removal(&mut c, RecycleTarget::Relation(relation))?;
        committed(c.commit_recycle(&tx)?)?;
        drop(c);
        let mut c = Coordinator::new(HostFs::open(root)?);
        let archive =
            fs::read_to_string(root.join(RecycleResource::Archive(tx.operation()).path()))?;
        let catalog = fs::read_to_string(root.join(RecycleResource::Catalog.path()))?;
        assert!(RecycleArchive::parse(&archive)?.documents().is_empty());
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        assert!(
            view.session()
                .ok_or("graph")?
                .state()
                .graph()
                .shared_relations
                .is_empty()
        );
        let restore = RecycleTransaction::prepare_restoration(
            &view,
            OperationId::new(),
            &archive,
            &catalog,
            &BTreeMap::new(),
            None,
        )?;
        committed(c.commit_recycle(&restore)?)?;
        assert_eq!(c.load_graph()?.ok_or("restored")?.state(), &graph);
        let view = c.load_graph_workspace(view.documents())?;
        let (delete, _, kept) = CanvasDeletion::review(&view, OperationId::new(), canvas)?;
        assert_eq!((kept, delete.exclusive_count()), (1, 0));
        c.commit_canvas_deletion(&delete)?;
        let view = c.load_graph_workspace(view.documents())?;
        let after = view.session().ok_or("graph")?.state().graph();
        assert!(after.canvases.is_empty() && after.relation_bindings.is_empty());
        assert_eq!(after.shared_relations, graph.graph().shared_relations);
        assert!(!view.unreferenced_modules().contains(&module));
        assert_eq!(fs::read(root.join("note.md"))?, note);
        Ok(())
    })
}

#[test]
fn global_module_removal_retires_visible_and_hidden_relations_until_restore_or_purge() -> TestResult
{
    fixture(|root, module, first| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let peer = Document::new("保留端点".into(), "#335577".parse()?);
        fs::write(root.join("peer.md"), peer.render()?)?;
        let old = c.load_graph()?.ok_or("graph")?;
        let mut graph = old.state().graph().clone();
        let second = *graph
            .occurrences
            .keys()
            .find(|id| **id != first)
            .ok_or("second")?;
        let mut node = graph.node(first)?.clone();
        let other = OccurrenceId::new();
        node.id = other;
        node.module = peer.id();
        node.x = 500.;
        graph.occurrences.insert(other, node);
        let dims = NodeGeometry::new(NodeShape::Circle, 160., 160.)?;
        let visible = EdgeId::new();
        let hidden = EdgeId::new();
        let original = GraphState::new(graph)?
            .with_geometry(&BTreeMap::from([
                (first, dims),
                (second, dims),
                (other, dims),
            ]))?
            .with_multitrack(&BTreeMap::new(), &BTreeMap::new())?
            .apply(GraphEdit::AddRelationship(Relationship {
                id: visible,
                from: first,
                to: other,
            }))?
            .apply(GraphEdit::AddRelationship(Relationship {
                id: hidden,
                from: other,
                to: second,
            }))?
            .with_shared_relations()?
            .apply(GraphEdit::RemoveRelationship { edge: hidden })?;
        fs::write(root.join(".dian/graph.json"), original.render()?)?;
        let note = fs::read(root.join("note.md"))?;
        let tx = removal(&mut c, RecycleTarget::Module(module))?;
        committed(c.commit_recycle(&tx)?)?;
        drop(c);
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let after = view.session().ok_or("session")?.state().graph();
        assert_eq!(after.occurrences.len(), 1);
        assert!(after.shared_relations.is_empty() && after.relationships.is_empty());
        assert!(view.documents().get(module).is_none());
        assert!(view.documents().get(peer.id()).is_some());
        let archive =
            fs::read_to_string(root.join(RecycleResource::Archive(tx.operation()).path()))?;
        let catalog = fs::read_to_string(root.join(RecycleResource::Catalog.path()))?;
        let restore = RecycleTransaction::prepare_restoration(
            &view,
            OperationId::new(),
            &archive,
            &catalog,
            &BTreeMap::new(),
            None,
        )?;
        committed(c.commit_recycle(&restore)?)?;
        assert_eq!(c.load_graph()?.ok_or("restored")?.state(), &original);
        assert_eq!(fs::read(root.join("note.md"))?, note);
        let reloaded = c.load_graph_workspace(view.documents())?;
        let next = RecycleTransaction::prepare_removal(
            &reloaded,
            OperationId::new(),
            RecycleTarget::Module(module),
            Some(&fs::read_to_string(
                root.join(RecycleResource::Catalog.path()),
            )?),
        )?;
        committed(c.commit_recycle(&next)?)?;
        let trash = c.review_trash()?;
        c.purge_trash(&trash)?;
        let final_view = c.load_graph_workspace(reloaded.documents())?;
        assert!(final_view.documents().get(module).is_none());
        assert!(
            final_view
                .session()
                .ok_or("graph")?
                .state()
                .graph()
                .shared_relations
                .is_empty()
        );
        assert!(c.review_trash()?.catalog().items().is_empty());
        Ok(())
    })
}

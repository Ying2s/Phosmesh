/* The platform executes exact resource actions. Portable Rust owns record routing,
predecessor validation and pending publication for document and graph transactions. */
use dian_application::*;
use dian_core::*;
use std::result::Result;
use std::{collections::BTreeMap, io};
type TestResult = std::result::Result<(), Box<dyn std::error::Error>>;
#[derive(Default)]
struct MemoryResources {
    files: BTreeMap<String, String>,
    assets: BTreeMap<String, Vec<u8>>,
    stages: BTreeMap<String, Vec<u8>>,
    fail_after_part: bool,
    fail: Option<(String, String)>,
    fail_skip: usize,
    actions: Vec<(String, String)>,
    mutate: Option<(String, String, String, Option<String>)>,
    listed: Option<Vec<DocumentPath>>,
    corrupt_asset_readback: bool,
    vanish_asset_after_first_chunk: Option<String>,
    disallow_guarded_delete: bool,
    reads: Vec<String>,
    probe_requests: usize,
    probe_executions: usize,
    post_probe_mutate: Option<(String, Option<String>)>,
}
impl MemoryResources {
    fn fault(&mut self, action: &str, path: &str) -> io::Result<()> {
        self.actions.push((action.into(), path.into()));
        if self
            .mutate
            .as_ref()
            .is_some_and(|(a, p, _, _)| a == action && p == path)
            && let Some((_, _, target, source)) = self.mutate.take()
        {
            match source {
                Some(source) => {
                    self.files.insert(target, source);
                }
                None => {
                    self.files.remove(&target);
                }
            }
        }
        if self
            .fail
            .as_ref()
            .is_some_and(|(a, p)| a == action && p == path)
        {
            if self.fail_skip > 0 {
                self.fail_skip -= 1;
                return Ok(());
            }
            self.fail = None;
            return Err(io::Error::other(format!("after {action}: {path}")));
        }
        Ok(())
    }
}

#[test]
fn recycle_choices_recover_after_every_portable_durable_action() -> TestResult {
    for choice in [
        RecycleChoice::CompleteOriginal,
        RecycleChoice::RestoreBefore,
    ] {
        let (mut c, module, _) = recycle_fixture()?;
        let original = remove_request(&mut c, RecycleTarget::Module(module))?;
        let mut store = c.into_io();
        store.stage(&original.render_journal()?)?;
        let mut document = Document::parse(&store.resource_io_mut().files["note.md"])?;
        document.body = "reviewed external version".into();
        store
            .resource_io_mut()
            .files
            .insert("note.md".into(), document.render()?);
        if choice == RecycleChoice::RestoreBefore {
            for effect in original.effects()? {
                if !matches!(effect.resource(), RecycleResource::Document(_)) {
                    store.resource_io_mut().files.insert(
                        effect.resource().path(),
                        effect.proposed().ok_or("proposed")?.into(),
                    );
                }
            }
        }
        let mut c = Coordinator::new(store);
        let next = c
            .review_recycle_conflict()?
            .prepare(OperationId::new(), choice)?;
        let image = c.into_io().into_inner().files;
        let mut c = Coordinator::new(ResourceWorkspace::open(MemoryResources {
            files: image.clone(),
            ..Default::default()
        })?);
        assert!(matches!(
            c.commit_recycle(&next)?,
            RecycleOutcome::Committed(_)
        ));
        let baseline = c.into_io().into_inner();
        let mut occurrences = BTreeMap::new();
        for (action, path) in &baseline.actions {
            let skip = occurrences
                .entry((action.clone(), path.clone()))
                .or_insert(0);
            let memory = MemoryResources {
                files: image.clone(),
                fail: Some((action.clone(), path.clone())),
                fail_skip: *skip,
                ..Default::default()
            };
            *skip += 1;
            let mut c = Coordinator::new(ResourceWorkspace::open(memory)?);
            assert!(
                c.commit_recycle(&next).is_err(),
                "{choice:?}: {action} {path} occurrence {skip}"
            );
            let resources = c.into_io().into_inner();
            assert!(resources.fail.is_none(), "fault must fire");
            let mut c = Coordinator::new(ResourceWorkspace::open(resources)?);
            c.recover_any()?;
            // An archive alone is not accepted successor intent: interruption before
            // pending.part may leave the original conflict for explicit retry.
            assert!(matches!(
                c.commit_recycle(&next)?,
                RecycleOutcome::Committed(_)
            ));
            assert!(
                matches!(c.commit_recycle(&next)?, RecycleOutcome::Committed(r) if r.replayed())
            );
            assert_eq!(
                c.into_io().into_inner().files,
                baseline.files,
                "{choice:?}: {action} {path}"
            );
        }
        assert!(
            baseline.actions.len() >= 20,
            "exercise real archive/publication/resource/receipt actions"
        );
    }
    Ok(())
}

#[test]
fn fresh_recycle_submission_and_new_choice_require_all_reviewed_guards_even_for_a_legal_prefix()
-> TestResult {
    for resolving in [false, true] {
        let (mut c, module, _) = recycle_fixture()?;
        let original = remove_request(&mut c, RecycleTarget::Module(module))?;
        let archive = original
            .effects()?
            .into_iter()
            .find(|e| matches!(e.resource(), RecycleResource::Archive(_)))
            .ok_or("archive")?;
        let mut store = c.into_io();
        let (tx, expected_pending) = if resolving {
            store.stage(&original.render_journal()?)?;
            let mut document = Document::parse(&store.resource_io_mut().files["note.md"])?;
            document.body = "reviewed external content".into();
            store
                .resource_io_mut()
                .files
                .insert("note.md".into(), document.render()?);
            let mut c = Coordinator::new(store);
            let tx = c
                .review_recycle_conflict()?
                .prepare(OperationId::new(), RecycleChoice::CompleteOriginal)?;
            store = c.into_io();
            // This change happens after the successor is published, before its first
            // execution. It is a valid recovery prefix, but was not the reviewed guard.
            store.resource_io_mut().mutate = Some((
                "sync".into(),
                ".dian/pending.jsonl".into(),
                archive.resource().path(),
                archive.proposed().map(str::to_owned),
            ));
            let pending = tx.render_journal()?;
            (tx, pending)
        } else {
            store.resource_io_mut().files.insert(
                archive.resource().path(),
                archive.proposed().ok_or("archive source")?.into(),
            );
            (original.clone(), original.render_journal()?)
        };
        let graph = store.resource_io_mut().files[".dian/graph.json"].clone();
        let content = store.resource_io_mut().files["note.md"].clone();
        let mut c = Coordinator::new(store);
        assert!(matches!(
            c.commit_recycle(&tx)?,
            RecycleOutcome::Conflict { .. }
        ));
        let mut store = c.into_io();
        assert!(store.resource_io_mut().mutate.is_none());
        assert_eq!(store.resource_io_mut().files[".dian/graph.json"], graph);
        assert_eq!(store.resource_io_mut().files["note.md"], content);
        assert_eq!(
            store.resource_io_mut().files[".dian/pending.jsonl"],
            expected_pending
        );
        assert!(
            !store
                .resource_io_mut()
                .files
                .contains_key(".dian/trash-index.json")
        );
        // Once the exact intent is pending, a later explicit recovery may finish it.
        let mut c = Coordinator::new(store);
        assert!(matches!(
            c.recover_any()?,
            Some(RecoveryOutcome::Recycle(RecycleOutcome::Committed(_)))
        ));
    }
    Ok(())
}

#[test]
fn changed_recycle_ancestor_after_archive_sync_prevents_remaining_changes_and_receipt() -> TestResult
{
    let (mut c, module, _) = recycle_fixture()?;
    let original = remove_request(&mut c, RecycleTarget::Module(module))?;
    let original_journal = original.render_journal()?;
    let mut store = c.into_io();
    store.stage(&original_journal)?;
    let graph = store.resource_io_mut().files[".dian/graph.json"].clone();
    let mut document = Document::parse(&store.resource_io_mut().files["note.md"])?;
    document.body = "external".into();
    let external = document.render()?;
    store
        .resource_io_mut()
        .files
        .insert("note.md".into(), external.clone());
    let mut c = Coordinator::new(store);
    let next = c
        .review_recycle_conflict()?
        .prepare(OperationId::new(), RecycleChoice::CompleteOriginal)?;
    let mut store = c.into_io();
    let ancestor = format!(".dian/superseded/{}.jsonl", original.operation());
    store.resource_io_mut().mutate = Some((
        "sync".into(),
        RecycleResource::Archive(original.operation()).path(),
        ancestor.clone(),
        Some(format!("{original_journal} ")),
    ));
    let mut c = Coordinator::new(store);
    assert!(c.commit_recycle(&next).is_err());
    let resources = c.into_io().into_inner();
    assert!(resources.mutate.is_none());
    assert_eq!(resources.files["note.md"], external);
    assert_eq!(resources.files[".dian/graph.json"], graph);
    assert_eq!(resources.files[&ancestor], format!("{original_journal} "));
    assert!(
        !resources
            .files
            .contains_key(&format!(".dian/completed/{}.jsonl", next.operation()))
    );
    assert_eq!(
        resources.files[".dian/pending.jsonl"],
        next.render_journal()?
    );
    Ok(())
}

type MemoryCoordinator = Coordinator<ResourceWorkspace<MemoryResources>>;
fn recycle_fixture()
-> Result<(MemoryCoordinator, ModuleId, OccurrenceId), Box<dyn std::error::Error>> {
    let mut c = Coordinator::new(ResourceWorkspace::create(MemoryResources::default())?);
    let document = Document::new("shared".into(), "#123456".parse()?);
    let module = document.id();
    c.commit(&Transaction::new(
        c.workspace_id(),
        DocumentPath::new("note.md")?,
        WritePlan::new(OperationId::new(), None, document.render()?)?,
    ))?;
    let canvas = CanvasId::new();
    let occurrence = OccurrenceId::new();
    let graph = GraphState::new(Graph::default())?
        .apply(GraphEdit::CreateCanvas(Canvas {
            id: canvas,
            title: "canvas".into(),
            narrative: Narrative::Mindmap,
            owner: None,
            direction: None,
        }))?
        .apply(GraphEdit::AddOccurrence(Occurrence {
            id: occurrence,
            module,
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
        &graph,
    )?)?;
    Ok((c, module, occurrence))
}
fn remove_request(
    c: &mut MemoryCoordinator,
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
fn restore_request(
    c: &mut MemoryCoordinator,
    removal: &RecycleTransaction,
) -> Result<RecycleTransaction, Box<dyn std::error::Error>> {
    let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
    let effects = removal.effects()?;
    let archive = effects
        .iter()
        .find(|e| matches!(e.resource(), RecycleResource::Archive(_)))
        .and_then(|e| e.proposed())
        .ok_or("archive")?;
    let catalog = effects
        .iter()
        .find(|e| *e.resource() == RecycleResource::Catalog)
        .and_then(|e| e.proposed())
        .ok_or("catalog")?;
    Ok(RecycleTransaction::prepare_restoration(
        &view,
        OperationId::new(),
        archive,
        catalog,
        &BTreeMap::new(),
        None,
    )?)
}

#[test]
fn recycle_reopens_after_each_portable_publication_deletion_and_restoration_boundary() -> TestResult
{
    for restoration in [false, true] {
        for (action, route) in [
            ("create", "pending_part"),
            ("replace", "pending"),
            ("sync", "pending"),
            ("remove", "pending_part"),
            ("replace", "graph"),
            ("sync", "graph"),
            ("replace", "catalog"),
            ("sync", "catalog"),
            ("create", "receipt_part"),
            ("replace", "receipt"),
            ("sync", "receipt"),
            ("remove", "receipt_part"),
            ("remove", "pending"),
            ("sync", "archive"),
        ]
        .into_iter()
        .chain(if restoration {
            vec![("replace", "content"), ("sync", "content")]
        } else {
            vec![
                ("replace", "archive"),
                ("remove", "content"),
                ("sync_absent", "content"),
            ]
        }) {
            let (mut c, module, _) = recycle_fixture()?;
            let removal = remove_request(&mut c, RecycleTarget::Module(module))?;
            let tx = if restoration {
                assert!(matches!(
                    c.commit_recycle(&removal)?,
                    RecycleOutcome::Committed(_)
                ));
                restore_request(&mut c, &removal)?
            } else {
                removal.clone()
            };
            let receipt = format!(".dian/completed/{}.jsonl", tx.operation());
            let path = match route {
                "pending_part" => ".dian/pending.jsonl.part".into(),
                "pending" => ".dian/pending.jsonl".into(),
                "graph" => RecycleResource::Graph.path(),
                "catalog" => RecycleResource::Catalog.path(),
                "archive" => RecycleResource::Archive(removal.operation()).path(),
                "content" => "note.md".into(),
                "receipt_part" => format!("{receipt}.part"),
                _ => receipt.clone(),
            };
            let mut store = c.into_io();
            store.resource_io_mut().fail = Some((action.into(), path.clone()));
            let mut c = Coordinator::new(store);
            assert!(
                c.commit_recycle(&tx).is_err(),
                "{restoration} {action} {route}"
            );
            let mut store = c.into_io().into_inner();
            assert!(store.fail.is_none(), "fault must actually fire");
            store.actions.clear();
            let mut c = Coordinator::new(ResourceWorkspace::open(store)?);
            c.recover_any()?;
            assert!(matches!(c.commit_recycle(&tx)?, RecycleOutcome::Committed(r) if r.replayed()));
            assert!(c.recover_any()?.is_none());
            let store = c.into_io().into_inner();
            for effect in tx.effects()? {
                assert_eq!(
                    store
                        .files
                        .get(&effect.resource().path())
                        .map(String::as_str),
                    effect.proposed()
                );
            }
            if !restoration && route == "content" {
                assert!(
                    store
                        .actions
                        .iter()
                        .any(|(a, p)| a == "sync_absent" && p == "note.md")
                );
            }
        }
    }
    Ok(())
}

#[test]
fn recycle_archive_is_synced_before_graph_or_content_and_catalog_is_last() -> TestResult {
    let (mut c, module, _) = recycle_fixture()?;
    let tx = remove_request(&mut c, RecycleTarget::Module(module))?;
    let mut store = c.into_io();
    store.resource_io_mut().actions.clear();
    let mut c = Coordinator::new(store);
    c.commit_recycle(&tx)?;
    let store = c.into_io().into_inner();
    let position = |action: &str, path: &str| {
        store
            .actions
            .iter()
            .position(|(a, p)| a == action && p == path)
            .ok_or("missing action")
    };
    let archive_sync = position("sync", &RecycleResource::Archive(tx.operation()).path())?;
    let graph = position("replace", ".dian/graph.json")?;
    let deletion = position("remove", "note.md")?;
    let absence_sync = position("sync_absent", "note.md")?;
    let catalog = position("replace", ".dian/trash-index.json")?;
    let completion = position(
        "replace",
        &format!(".dian/completed/{}.jsonl", tx.operation()),
    )?;
    assert!(
        archive_sync < graph
            && graph < deletion
            && deletion < absence_sync
            && absence_sync < catalog
            && catalog < completion
    );
    Ok(())
}

#[test]
fn recycle_rejects_out_of_order_partial_states_without_mutating_any_resource() -> TestResult {
    for missing_archive in [false, true] {
        let (mut c, module, _) = recycle_fixture()?;
        let tx = remove_request(&mut c, RecycleTarget::Module(module))?;
        let mut store = c.into_io();
        store.stage(&tx.render_journal()?)?;
        let effects = tx.effects()?;
        for effect in &effects {
            let resource = effect.resource();
            if (missing_archive && *resource == RecycleResource::Graph)
                || (!missing_archive
                    && matches!(
                        resource,
                        RecycleResource::Archive(_) | RecycleResource::Catalog
                    ))
            {
                store
                    .resource_io_mut()
                    .files
                    .insert(resource.path(), effect.proposed().ok_or("proposed")?.into());
            }
        }
        let before = store.resource_io_mut().files.clone();
        let mut c = Coordinator::new(store);
        assert!(matches!(
            c.recover_any()?,
            Some(RecoveryOutcome::Recycle(RecycleOutcome::Conflict { .. }))
        ));
        assert_eq!(c.into_io().into_inner().files, before);
    }
    Ok(())
}

#[test]
fn restore_detects_module_identity_created_elsewhere_after_review() -> TestResult {
    let (mut c, module, _) = recycle_fixture()?;
    let removal = remove_request(&mut c, RecycleTarget::Module(module))?;
    c.commit_recycle(&removal)?;
    let tx = restore_request(&mut c, &removal)?;
    let content = removal.archive()?.documents()[&module].source().to_owned();
    let mut store = c.into_io();
    store
        .resource_io_mut()
        .files
        .insert("elsewhere.md".into(), content.clone());
    let graph = store.resource_io_mut().files[".dian/graph.json"].clone();
    let mut c = Coordinator::new(store);
    assert!(matches!(
        c.commit_recycle(&tx),
        Err(dian_application::Error::ScanRejected { .. })
    ));
    let mut store = c.into_io();
    assert_eq!(store.resource_io_mut().files["elsewhere.md"], content);
    assert_eq!(store.resource_io_mut().files[".dian/graph.json"], graph);
    assert!(!store.resource_io_mut().files.contains_key("note.md"));
    assert!(store.pending()?.is_some());
    Ok(())
}

#[test]
fn recycle_shares_pending_and_operation_identity_with_document_and_graph_writes() -> TestResult {
    let (mut c, module, _) = recycle_fixture()?;
    let tx = remove_request(&mut c, RecycleTarget::Module(module))?;
    let journal = tx.render_journal()?;
    assert_eq!(
        TransactionRecord::parse_journal(&journal)?,
        TransactionRecord::Recycle(tx.clone())
    );
    let mut store = c.into_io();
    store.stage(&journal)?;
    let mut c = Coordinator::new(store);
    let graph = GraphTransaction::create(
        c.workspace_id(),
        OperationId::new(),
        &GraphState::new(Graph::default())?,
    )?;
    assert!(
        matches!(c.commit_graph(&graph), Err(dian_application::Error::Pending(id)) if id == tx.operation())
    );
    let graph = GraphTransaction::create(
        c.workspace_id(),
        tx.operation(),
        &GraphState::new(Graph::default())?,
    )?;
    assert!(
        matches!(c.commit_graph(&graph), Err(dian_application::Error::OperationReuse(id)) if id == tx.operation())
    );
    c.recover_any()?;
    assert!(
        matches!(c.commit_graph(&graph), Err(dian_application::Error::OperationReuse(id)) if id == tx.operation())
    );
    let mut foreign: serde_json::Value =
        serde_json::from_str(journal.split_once('\n').ok_or("header")?.0)?;
    foreign["workspace"] = serde_json::to_value(WorkspaceId::new())?;
    let foreign = RecycleTransaction::parse_journal(&format!(
        "{foreign}\n{}",
        journal.split_once('\n').ok_or("body")?.1
    ));
    assert!(foreign.is_err());
    Ok(())
}

#[test]
fn recycle_rejects_a_different_pending_request_and_distinguishes_operation_reuse() -> TestResult {
    let (mut c, module, occurrence) = recycle_fixture()?;
    let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
    let pending = RecycleTransaction::prepare_removal(
        &view,
        OperationId::new(),
        RecycleTarget::Module(module),
        None,
    )?;
    let mut store = c.into_io();
    store.stage(&pending.render_journal()?)?;
    let before = store.resource_io_mut().files.clone();
    let mut c = Coordinator::new(store);
    for same_operation in [false, true] {
        let request = RecycleTransaction::prepare_removal(
            &view,
            if same_operation {
                pending.operation()
            } else {
                OperationId::new()
            },
            RecycleTarget::Occurrence(occurrence),
            None,
        )?;
        let result = c.commit_recycle(&request);
        if same_operation {
            assert!(
                matches!(result, Err(dian_application::Error::OperationReuse(id)) if id == pending.operation())
            );
        } else {
            assert!(
                matches!(result, Err(dian_application::Error::Pending(id)) if id == pending.operation())
            );
        }
    }
    assert_eq!(c.into_io().into_inner().files, before);
    Ok(())
}

#[test]
fn recycle_document_count_budget_admits_the_limit_before_validating_duplicate_paths() -> TestResult
{
    for count in [20_000, 20_001] {
        let (mut c, module, _) = recycle_fixture()?;
        let tx = remove_request(&mut c, RecycleTarget::Module(module))?;
        let mut store = c.into_io();
        store.stage(&tx.render_journal()?)?;
        store.resource_io_mut().listed = Some(vec![DocumentPath::new("note.md")?; count]);
        let before = store.resource_io_mut().files.clone();
        let mut c = Coordinator::new(store);
        let result = c.commit_recycle(&tx);
        if count == 20_000 {
            assert!(
                matches!(result, Err(dian_application::Error::ScanRejected { issues })
                if issues.len() == 19_999 && issues.iter().all(|issue| matches!(issue, ScanIssue::DuplicatePath { .. })))
            );
        } else {
            assert!(matches!(
                result,
                Err(dian_application::Error::ScanLimit {
                    kind: "document count",
                    limit: 20_000
                })
            ));
        }
        assert_eq!(c.into_io().into_inner().files, before);
    }
    Ok(())
}

#[test]
fn recycle_preserves_all_resources_when_unrelated_documents_are_invalid_or_duplicated() -> TestResult
{
    for duplicate in [false, true] {
        let (mut c, module, _) = recycle_fixture()?;
        let tx = remove_request(&mut c, RecycleTarget::Module(module))?;
        let mut store = c.into_io();
        store.stage(&tx.render_journal()?)?;
        let source = if duplicate {
            Document::new("unrelated".into(), "#ffffff".parse()?).render()?
        } else {
            "invalid document".into()
        };
        store
            .resource_io_mut()
            .files
            .insert("unrelated.md".into(), source.clone());
        if duplicate {
            store
                .resource_io_mut()
                .files
                .insert("duplicate.md".into(), source);
        }
        let before = store.resource_io_mut().files.clone();
        let mut c = Coordinator::new(store);
        assert!(
            matches!(c.commit_recycle(&tx), Err(dian_application::Error::ScanRejected { issues })
            if issues.iter().any(|issue| if duplicate {
                matches!(issue, ScanIssue::DuplicateIdentity { .. })
            } else {
                matches!(issue, ScanIssue::Parse { .. })
            }))
        );
        assert_eq!(c.into_io().into_inner().files, before);
    }
    Ok(())
}

#[test]
fn recycle_rechecks_pending_and_all_guards_after_archive_and_catalog_publication() -> TestResult {
    for point in ["archive", "catalog", "shared"] {
        let (mut c, module, occurrence) = recycle_fixture()?;
        let tx = remove_request(
            &mut c,
            if point == "shared" {
                RecycleTarget::Occurrence(occurrence)
            } else {
                RecycleTarget::Module(module)
            },
        )?;
        let mut store = c.into_io();
        let original_graph = store.resource_io_mut().files[".dian/graph.json"].clone();
        let archive_path = RecycleResource::Archive(tx.operation()).path();
        let (action_path, target, source) = match point {
            "archive" => (
                archive_path.clone(),
                ".dian/pending.jsonl",
                Some(format!("{} ", tx.render_journal()?)),
            ),
            "catalog" => (
                RecycleResource::Catalog.path(),
                ".dian/graph.json",
                Some("external graph".into()),
            ),
            _ => (
                RecycleResource::Graph.path(),
                "note.md",
                Some("external shared bytes".into()),
            ),
        };
        store.resource_io_mut().mutate = Some(("sync".into(), action_path, target.into(), source));
        let mut c = Coordinator::new(store);
        let outcome = c.commit_recycle(&tx);
        if point == "archive" {
            assert!(
                matches!(outcome, Err(dian_application::Error::JournalVerification(id)) if id == tx.operation())
            );
        } else {
            assert!(matches!(outcome?, RecycleOutcome::Conflict { .. }));
        }
        let store = c.into_io().into_inner();
        assert!(store.mutate.is_none(), "mutation hook must fire");
        assert!(store.files.contains_key(".dian/pending.jsonl"));
        assert!(
            !store
                .files
                .contains_key(&format!(".dian/completed/{}.jsonl", tx.operation()))
        );
        assert_eq!(store.files[&archive_path], tx.archive()?.render()?);
        if point == "archive" {
            assert_eq!(store.files[".dian/graph.json"], original_graph);
            assert!(store.files.contains_key("note.md"));
        } else if point == "shared" {
            assert_eq!(store.files["note.md"], "external shared bytes");
            assert!(!store.files.contains_key(".dian/trash-index.json"));
        } else {
            assert_eq!(store.files[".dian/graph.json"], "external graph");
            assert!(!store.files.contains_key("note.md"));
        }
    }
    Ok(())
}

#[test]
fn recycle_corrupt_archive_blocks_remaining_deletion_and_preserves_both_versions() -> TestResult {
    let (mut c, module, _) = recycle_fixture()?;
    let tx = remove_request(&mut c, RecycleTarget::Module(module))?;
    let mut store = c.into_io();
    store.resource_io_mut().fail = Some(("sync".into(), ".dian/graph.json".into()));
    let mut c = Coordinator::new(store);
    assert!(c.commit_recycle(&tx).is_err());
    let mut store = c.into_io();
    let content = store.resource_io_mut().files["note.md"].clone();
    let archive = RecycleResource::Archive(tx.operation()).path();
    store
        .resource_io_mut()
        .files
        .insert(archive.clone(), "damaged archive".into());
    let before = store.resource_io_mut().files.clone();
    let mut c = Coordinator::new(store);
    assert!(matches!(
        c.recover_any()?,
        Some(RecoveryOutcome::Recycle(RecycleOutcome::Conflict { .. }))
    ));
    let store = c.into_io().into_inner();
    assert_eq!(store.files, before);
    assert_eq!(store.files["note.md"], content);
    assert_eq!(
        TransactionRecord::parse_journal(&store.files[".dian/pending.jsonl"])?,
        TransactionRecord::Recycle(tx)
    );
    Ok(())
}
impl ResourceIo for MemoryResources {
    type Error = io::Error;
    fn read_resource(&mut self, path: &str, _limit: usize) -> io::Result<Option<String>> {
        self.reads.push(path.into());
        Ok(self.files.get(path).cloned())
    }
    fn create_resource(&mut self, path: &str, source: &str) -> io::Result<()> {
        if self.files.contains_key(path) {
            return Err(io::Error::new(
                io::ErrorKind::AlreadyExists,
                "existing resource",
            ));
        }
        self.files.insert(path.into(), source.into());
        if self.fail_after_part && path == ".dian/pending.jsonl.part" {
            self.fail_after_part = false;
            return Err(io::Error::other("after durable preparation"));
        }
        self.fault("create", path)
    }
    fn replace_resource(
        &mut self,
        path: &str,
        expected: Option<&str>,
        proposed: &str,
    ) -> io::Result<Replacement> {
        if self.files.get(path).map(String::as_str) != expected {
            return Ok(Replacement::Changed {
                observed: self.files.get(path).cloned(),
            });
        }
        self.files.insert(path.into(), proposed.into());
        self.fault("replace", path)?;
        Ok(Replacement::Written)
    }
    fn sync_resource(&mut self, path: &str) -> io::Result<()> {
        if self.files.contains_key(path) {
            self.fault("sync", path)
        } else {
            Err(io::Error::new(
                io::ErrorKind::NotFound,
                "missing sync target",
            ))
        }
    }
    fn sync_absent_resource(&mut self, path: &str) -> io::Result<()> {
        if self.files.contains_key(path) {
            return Err(io::Error::other("sync absence target exists"));
        }
        self.fault("sync_absent", path)
    }
    fn remove_resource(&mut self, path: &str, expected: &str) -> io::Result<()> {
        if self.files.get(path).map(String::as_str) != Some(expected) {
            return Err(io::Error::other("changed removal guard"));
        }
        self.files.remove(path);
        self.fault("remove", path)
    }
    fn list_documents(&mut self) -> io::Result<Vec<DocumentPath>> {
        if let Some(paths) = &self.listed {
            return Ok(paths.clone());
        }
        self.files
            .keys()
            .filter(|p| !p.starts_with(".dian/"))
            .map(|p| DocumentPath::new(p).map_err(io::Error::other))
            .collect()
    }
    fn list_metadata(&mut self) -> io::Result<Vec<String>> {
        Ok(self
            .files
            .keys()
            .filter_map(|p| p.strip_prefix(".dian/").map(str::to_owned))
            .collect())
    }
    fn list_assets(&mut self) -> io::Result<Vec<AssetEntry>> {
        self.fault("list_assets", "assets")?;
        Ok(self
            .assets
            .iter()
            .map(|(path, bytes)| AssetEntry {
                path: path.clone(),
                bytes: bytes.len(),
            })
            .collect())
    }
    fn read_asset_chunk(
        &mut self,
        path: &str,
        offset: usize,
        limit: usize,
    ) -> io::Result<Option<Vec<u8>>> {
        self.fault("read_asset_chunk", path)?;
        if offset > 0 && self.vanish_asset_after_first_chunk.as_deref() == Some(path) {
            return Ok(None);
        }
        let Some(bytes) = self.assets.get(path) else {
            return Ok(None);
        };
        let end = offset.saturating_add(limit).min(bytes.len());
        let mut chunk = bytes.get(offset..end).unwrap_or(&[]).to_vec();
        if self.corrupt_asset_readback && !chunk.is_empty() {
            chunk[0] ^= 0xff;
        }
        Ok(Some(chunk))
    }
    fn write_asset_stage(
        &mut self,
        token: &str,
        path: &str,
        offset: usize,
        bytes: &[u8],
    ) -> io::Result<()> {
        self.fault("write_asset_stage", path)?;
        let entry = self.stages.entry(format!("{token}:{path}")).or_default();
        if entry.len() != offset {
            return Err(io::Error::other("asset stage offset mismatch"));
        }
        entry.extend_from_slice(bytes);
        Ok(())
    }
    fn publish_asset_stage(
        &mut self,
        token: &str,
        path: &str,
        expected_len: usize,
        expected_sha256: &str,
    ) -> io::Result<()> {
        self.fault("publish_asset_stage", path)?;
        let bytes = self
            .stages
            .remove(&format!("{token}:{path}"))
            .ok_or_else(|| io::Error::other("missing asset stage"))?;
        if bytes.len() != expected_len || fingerprint(&bytes) != expected_sha256 {
            return Err(io::Error::other("asset stage checksum mismatch"));
        }
        if self.assets.contains_key(path) {
            return Err(io::Error::new(
                io::ErrorKind::AlreadyExists,
                "existing asset",
            ));
        }
        self.assets.insert(path.into(), bytes);
        Ok(())
    }
    fn replace_asset_stage(
        &mut self,
        token: &str,
        path: &str,
        expected_sha256: &str,
        expected_len: usize,
        proposed_len: usize,
        proposed_sha256: &str,
    ) -> io::Result<bool> {
        self.fault("replace_asset_stage", path)?;
        let proposed = self
            .stages
            .remove(&format!("{token}:{path}"))
            .ok_or_else(|| io::Error::other("missing asset stage"))?;
        if proposed.len() != proposed_len || fingerprint(&proposed) != proposed_sha256 {
            return Err(io::Error::other("proposed asset stage checksum mismatch"));
        }
        let Some(current) = self.assets.get(path) else {
            return Ok(false);
        };
        if current.len() != expected_len || fingerprint(current) != expected_sha256 {
            return Ok(false);
        }
        self.assets.insert(path.into(), proposed);
        Ok(true)
    }
    fn discard_asset_stage(&mut self, token: &str, path: &str) -> io::Result<()> {
        self.actions
            .push(("discard_asset_stage".into(), path.into()));
        self.stages.remove(&format!("{token}:{path}"));
        Ok(())
    }
    fn remove_asset(
        &mut self,
        path: &str,
        expected_sha256: &str,
        expected_len: usize,
    ) -> io::Result<bool> {
        if self.disallow_guarded_delete {
            return Err(io::Error::other("guarded delete unsupported"));
        }
        self.fault("remove_asset", path)?;
        let Some(current) = self.assets.get(path) else {
            return Ok(false);
        };
        if current.len() != expected_len || fingerprint(current) != expected_sha256 {
            return Ok(false);
        }
        self.assets.remove(path);
        Ok(true)
    }
    fn supports_guarded_asset_delete(&self) -> bool {
        !self.disallow_guarded_delete
    }
    fn verify_capabilities_guarded(
        &mut self,
        manifest: Option<&str>,
        staged_manifest: Option<&str>,
    ) -> io::Result<bool> {
        self.probe_requests += 1;
        if self
            .mutate
            .as_ref()
            .is_some_and(|(a, p, _, _)| a == "verify_capabilities_guarded" && p == ".dian")
            && let Some((_, _, target, source)) = self.mutate.take()
        {
            match source {
                Some(source) => {
                    self.files.insert(target, source);
                }
                None => {
                    self.files.remove(&target);
                }
            }
        }
        let restore_present = self.files.contains_key(dian_core::RESTORE_MARKER);
        let actual_manifest = self.files.get(".dian/workspace.json").map(String::as_str);
        let actual_staged = self
            .files
            .get(".dian/workspace.json.part")
            .map(String::as_str);
        if restore_present || actual_manifest != manifest || actual_staged != staged_manifest {
            return Ok(false);
        }
        self.probe_executions += 1;
        self.fault("verify_capabilities_guarded", ".dian")?;
        if let Some((target, replacement)) = self.post_probe_mutate.take() {
            match replacement {
                Some(source) => {
                    self.files.insert(target, source);
                }
                None => {
                    self.files.remove(&target);
                }
            }
        }
        Ok(true)
    }
}
#[test]
fn portable_resource_executor_commits_both_domains_and_preserves_graph_resolution_evidence()
-> TestResult {
    let workspace = ResourceWorkspace::create(MemoryResources::default())?;
    let mut c = Coordinator::new(workspace);
    let doc = Document::new("shared".into(), "#123456".parse()?).render()?;
    let tx = Transaction::new(
        c.workspace_id(),
        DocumentPath::new("note.md")?,
        WritePlan::new(OperationId::new(), None, doc.clone())?,
    );
    assert!(matches!(c.commit(&tx)?, Outcome::Committed(_)));
    assert_eq!(c.read(tx.target())?, Some(doc));
    let graph = GraphState::new(Graph::default())?;
    let initial = GraphTransaction::create(c.workspace_id(), OperationId::new(), &graph)?;
    c.commit_graph(&initial)?;
    let old = GraphTransaction::new(
        c.workspace_id(),
        GraphWritePlan::new(
            OperationId::new(),
            Some(initial.plan().proposed().into()),
            format!("{} ", initial.plan().proposed()),
        )?,
    );
    let mut store = c.into_io();
    store.resource_io_mut().files.insert(
        ".dian/graph.json".into(),
        format!(" {}", initial.plan().proposed()),
    );
    let mut c = Coordinator::new(store);
    assert!(matches!(
        c.commit_graph(&old)?,
        GraphOutcome::Conflict { .. }
    ));
    let next = c
        .review_graph_conflict()?
        .prepare(OperationId::new(), old.plan().proposed().into())?;
    assert!(matches!(c.commit_graph(&next)?, GraphOutcome::Committed(_)));
    assert_eq!(
        c.into_io().superseded(old.plan().operation())?,
        Some(old.render_journal()?)
    );
    Ok(())
}
#[test]
fn completed_preparation_recovers_after_executor_is_reopened() -> TestResult {
    let mut workspace = ResourceWorkspace::create(MemoryResources::default())?;
    workspace.resource_io_mut().fail_after_part = true;
    let tx = GraphTransaction::create(
        workspace.workspace_id(),
        OperationId::new(),
        &GraphState::new(Graph::default())?,
    )?;
    let mut c = Coordinator::new(workspace);
    assert!(c.commit_graph(&tx).is_err());
    let store = c.into_io().into_inner();
    assert!(store.files.contains_key(".dian/pending.jsonl.part"));
    let mut c = Coordinator::new(ResourceWorkspace::open(store)?);
    assert!(matches!(
        c.recover_graph()?,
        Some(GraphOutcome::Committed(_))
    ));
    assert_eq!(
        c.load_graph()?.ok_or("graph")?.baseline(),
        tx.plan().proposed()
    );
    Ok(())
}
#[test]
fn foreign_preparations_and_workspace_replacement_fail_without_publishing_records() -> TestResult {
    let mut workspace = ResourceWorkspace::create(MemoryResources::default())?;
    let foreign = GraphTransaction::create(
        WorkspaceId::new(),
        OperationId::new(),
        &GraphState::new(Graph::default())?,
    )?;
    workspace
        .resource_io_mut()
        .files
        .insert(".dian/pending.jsonl.part".into(), foreign.render_journal()?);
    assert!(workspace.pending().is_err());
    assert!(
        !workspace
            .resource_io_mut()
            .files
            .contains_key(".dian/pending.jsonl")
    );
    workspace
        .resource_io_mut()
        .files
        .remove(".dian/pending.jsonl.part");
    workspace.resource_io_mut().files.insert(
        ".dian/workspace.json".into(),
        WorkspaceManifest::new().render()?,
    );
    assert!(workspace.read_graph().is_err());
    assert!(workspace.list_documents().is_err());
    Ok(())
}

#[test]
fn reopening_after_every_resource_publication_boundary_preserves_recovery_and_receipts()
-> TestResult {
    for (action, route) in [
        ("create", "pending_part"),
        ("replace", "pending"),
        ("sync", "pending"),
        ("remove", "pending_part"),
        ("replace", "graph"),
        ("sync", "graph"),
        ("create", "receipt_part"),
        ("replace", "receipt"),
        ("sync", "receipt"),
        ("remove", "receipt_part"),
        ("remove", "pending"),
    ] {
        let mut workspace = ResourceWorkspace::create(MemoryResources::default())?;
        let tx = GraphTransaction::create(
            workspace.workspace_id(),
            OperationId::new(),
            &GraphState::new(Graph::default())?,
        )?;
        let receipt = format!(".dian/completed/{}.jsonl", tx.plan().operation());
        let path = match route {
            "pending_part" => ".dian/pending.jsonl.part".into(),
            "pending" => ".dian/pending.jsonl".into(),
            "graph" => ".dian/graph.json".into(),
            "receipt_part" => format!("{receipt}.part"),
            "receipt" => receipt,
            _ => unreachable!(),
        };
        workspace.resource_io_mut().fail = Some((action.into(), path));
        let mut c = Coordinator::new(workspace);
        assert!(
            c.commit_graph(&tx).is_err(),
            "fault was not exercised: {action} {route}"
        );
        let resources = c.into_io().into_inner();
        assert!(resources.fail.is_none());
        let mut c = Coordinator::new(ResourceWorkspace::open(resources)?);
        c.recover_any()?;
        let receipt = c.commit_graph(&tx)?;
        assert!(
            matches!(receipt,GraphOutcome::Committed(r) if r.replayed()),
            "{action} {route}"
        );
        assert_eq!(
            c.load_graph()?.ok_or("graph")?.baseline(),
            tx.plan().proposed()
        );
        assert_eq!(c.into_io().pending()?, None);
    }
    Ok(())
}

#[test]
fn corrupt_or_conflicting_preparations_and_misrouted_receipts_are_retained() -> TestResult {
    let mut workspace = ResourceWorkspace::create(MemoryResources::default())?;
    let tx = GraphTransaction::create(
        workspace.workspace_id(),
        OperationId::new(),
        &GraphState::new(Graph::default())?,
    )?;
    let source = tx.render_journal()?;
    workspace.stage(&source)?;
    let mut resources = workspace.into_inner();
    resources
        .files
        .insert(".dian/pending.jsonl.part".into(), "truncated".into());
    let mut reopened = ResourceWorkspace::open(resources)?;
    assert!(reopened.pending().is_err());
    assert_eq!(
        reopened.resource_io_mut().files.get(".dian/pending.jsonl"),
        Some(&source)
    );
    assert_eq!(
        reopened
            .resource_io_mut()
            .files
            .get(".dian/pending.jsonl.part")
            .map(String::as_str),
        Some("truncated")
    );
    reopened
        .resource_io_mut()
        .files
        .remove(".dian/pending.jsonl.part");
    let other = OperationId::new();
    reopened
        .resource_io_mut()
        .files
        .insert(format!(".dian/completed/{other}.jsonl"), source.clone());
    assert!(reopened.completed(other).is_err());
    assert!(
        reopened
            .resource_io_mut()
            .files
            .contains_key(&format!(".dian/completed/{other}.jsonl"))
    );
    let unknown = GraphTransaction::create(
        reopened.workspace_id(),
        OperationId::new(),
        &GraphState::new(Graph::default())?,
    )?;
    reopened
        .resource_io_mut()
        .files
        .insert(".dian/pending.jsonl.part".into(), unknown.render_journal()?);
    assert!(reopened.pending().is_err());
    assert_eq!(
        reopened.resource_io_mut().files.get(".dian/pending.jsonl"),
        Some(&source)
    );
    Ok(())
}

#[test]
fn prepared_successor_cannot_publish_after_either_operation_was_retired() -> TestResult {
    for retired in [
        "completed_parent",
        "completed_successor",
        "superseded_successor",
        "wrong_route",
    ] {
        let workspace = ResourceWorkspace::create(MemoryResources::default())?;
        let mut c = Coordinator::new(workspace);
        let graph = GraphState::new(Graph::default())?;
        let initial = GraphTransaction::create(c.workspace_id(), OperationId::new(), &graph)?;
        c.commit_graph(&initial)?;
        let parent = GraphTransaction::new(
            c.workspace_id(),
            GraphWritePlan::new(
                OperationId::new(),
                Some(initial.plan().proposed().into()),
                format!("{} ", initial.plan().proposed()),
            )?,
        );
        let mut workspace = c.into_io();
        workspace.resource_io_mut().files.insert(
            ".dian/graph.json".into(),
            format!(" {}", initial.plan().proposed()),
        );
        let mut c = Coordinator::new(workspace);
        assert!(matches!(
            c.commit_graph(&parent)?,
            GraphOutcome::Conflict { .. }
        ));
        let next = c
            .review_graph_conflict()?
            .prepare(OperationId::new(), parent.plan().proposed().into())?;
        let parent_source = parent.render_journal()?;
        let next_source = next.render_journal()?;
        let mut workspace = c.into_io();
        workspace.resource_io_mut().fail_after_part = true;
        assert!(
            workspace
                .supersede_pending(&parent_source, &next_source)
                .is_err()
        );
        let io = workspace.resource_io_mut();
        match retired {
            "completed_parent" => {
                io.files.insert(
                    format!(".dian/completed/{}.jsonl", parent.plan().operation()),
                    parent_source.clone(),
                );
            }
            "completed_successor" => {
                io.files.insert(
                    format!(".dian/completed/{}.jsonl", next.plan().operation()),
                    next_source.clone(),
                );
            }
            "superseded_successor" => {
                io.files.insert(
                    format!(".dian/superseded/{}.jsonl", next.plan().operation()),
                    next_source.clone(),
                );
            }
            "wrong_route" => {
                let route = format!(".dian/completed/{}.jsonl", parent.plan().operation());
                io.files.insert(route.clone(), parent_source.clone());
                io.files
                    .insert(format!("{route}.part"), next_source.clone());
            }
            _ => unreachable!(),
        }
        if retired == "wrong_route" {
            assert!(workspace.completed(parent.plan().operation()).is_err());
        } else {
            assert!(workspace.pending().is_err(), "{retired}");
        }
        assert_eq!(
            workspace.resource_io_mut().files.get(".dian/pending.jsonl"),
            Some(&parent_source)
        );
        assert_eq!(
            workspace
                .resource_io_mut()
                .files
                .get(".dian/pending.jsonl.part"),
            Some(&next_source)
        );
    }
    Ok(())
}

#[test]
fn records_reject_stage_and_supersession_when_pending_or_completion_guards_change() -> TestResult {
    let mut workspace = ResourceWorkspace::create(MemoryResources::default())?;
    let graph = GraphState::new(Graph::default())?;
    let parent = GraphTransaction::create(workspace.workspace_id(), OperationId::new(), &graph)?;
    let source = parent.render_journal()?;
    workspace.stage(&source)?;
    let ordinary = GraphTransaction::create(workspace.workspace_id(), OperationId::new(), &graph)?;
    assert!(workspace.stage(&ordinary.render_journal()?).is_err());
    assert_eq!(workspace.pending()?, Some(source.clone()));
    let mut c = Coordinator::new(workspace);
    // Force a conflict without changing identity, then bind an explicit successor.
    let mut workspace = c.into_io();
    workspace.resource_io_mut().files.insert(
        ".dian/graph.json".into(),
        format!(" {}", parent.plan().proposed()),
    );
    c = Coordinator::new(workspace);
    let next = c
        .review_graph_conflict()?
        .prepare(OperationId::new(), parent.plan().proposed().into())?;
    let successor = next.render_journal()?;
    let mut workspace = c.into_io();
    workspace
        .resource_io_mut()
        .files
        .remove(".dian/pending.jsonl");
    assert!(workspace.stage(&successor).is_err());
    assert!(workspace.supersede_pending(&source, &successor).is_err());
    workspace
        .resource_io_mut()
        .files
        .insert(".dian/pending.jsonl.part".into(), successor.clone());
    assert!(workspace.pending().is_err());
    assert_eq!(
        workspace
            .resource_io_mut()
            .files
            .get(".dian/pending.jsonl.part"),
        Some(&successor)
    );
    workspace
        .resource_io_mut()
        .files
        .remove(".dian/pending.jsonl.part");
    workspace
        .resource_io_mut()
        .files
        .insert(".dian/pending.jsonl".into(), source.clone());
    for (operation, journal, kind) in [
        (parent.plan().operation(), &source, "completed"),
        (next.plan().operation(), &successor, "completed"),
        (next.plan().operation(), &successor, "superseded"),
    ] {
        let path = format!(".dian/{kind}/{operation}.jsonl");
        workspace
            .resource_io_mut()
            .files
            .insert(path.clone(), journal.clone());
        assert!(
            workspace.supersede_pending(&source, &successor).is_err(),
            "{kind} {operation}"
        );
        assert_eq!(
            workspace.resource_io_mut().files.get(".dian/pending.jsonl"),
            Some(&source)
        );
        workspace.resource_io_mut().files.remove(&path);
    }
    let bad_archive = format!(".dian/superseded/{}.jsonl", parent.plan().operation());
    let altered = source.replace("\n", " \n");
    workspace
        .resource_io_mut()
        .files
        .insert(bad_archive.clone(), altered.clone());
    assert!(workspace.supersede_pending(&source, &successor).is_err());
    assert_eq!(
        workspace.resource_io_mut().files.get(&bad_archive),
        Some(&altered)
    );
    workspace.resource_io_mut().files.remove(&bad_archive);
    workspace.supersede_pending(&source, &successor)?;
    assert_eq!(workspace.pending()?, Some(successor));
    Ok(())
}

#[test]
fn completion_replay_accepts_only_identical_bytes_and_manifest_failures_are_retained() -> TestResult
{
    let mut workspace = ResourceWorkspace::create(MemoryResources::default())?;
    let tx = GraphTransaction::create(
        workspace.workspace_id(),
        OperationId::new(),
        &GraphState::new(Graph::default())?,
    )?;
    let source = tx.render_journal()?;
    workspace.record_completed(tx.plan().operation(), &source)?;
    workspace.record_completed(tx.plan().operation(), &source)?;
    let different = GraphTransaction::new(
        workspace.workspace_id(),
        GraphWritePlan::new(
            tx.plan().operation(),
            None,
            format!(" {}", tx.plan().proposed()),
        )?,
    );
    assert!(
        workspace
            .record_completed(tx.plan().operation(), &different.render_journal()?)
            .is_err()
    );
    assert_eq!(workspace.completed(tx.plan().operation())?, Some(source));
    let mut io = workspace.into_inner();
    let original = io
        .files
        .get(".dian/workspace.json")
        .ok_or("manifest")?
        .clone();
    io.files.insert(
        ".dian/workspace.json.part".into(),
        WorkspaceManifest::new().render()?,
    );
    assert!(ResourceWorkspace::open(io).is_err());
    let mut io = MemoryResources::default();
    io.files.insert(".dian/unknown".into(), "preserve".into());
    assert!(ResourceWorkspace::create(io).is_err());
    let mut io = MemoryResources::default();
    io.files
        .insert(".dian/workspace.json.part".into(), original);
    assert!(ResourceWorkspace::open(io).is_ok());
    Ok(())
}

#[test]
fn incomplete_restore_blocks_android_resource_open_and_existing_handle_reads() -> TestResult {
    let mut resources = MemoryResources::default();
    let manifest = WorkspaceManifest::new();
    resources
        .files
        .insert(".dian/workspace.json".into(), manifest.render()?);
    resources
        .files
        .insert(RESTORE_MARKER.into(), "restore not committed".into());
    assert!(matches!(
        ResourceWorkspace::open(resources),
        Err(ResourceError::RestoreIncomplete)
    ));
    let mut resources = MemoryResources::default();
    resources
        .files
        .insert(".dian/workspace.json".into(), manifest.render()?);
    let mut workspace = ResourceWorkspace::open(resources)?;
    workspace
        .resource_io_mut()
        .files
        .insert(RESTORE_MARKER.into(), "interrupted".into());
    assert!(matches!(
        workspace.pending(),
        Err(ResourceError::RestoreIncomplete)
    ));
    Ok(())
}

#[test]
fn portable_batch_recycle_v12_and_v13_recover_across_all_boundaries_and_reject_replay_reuse()
-> TestResult {
    type BatchSetup = std::result::Result<
        (
            MemoryCoordinator,
            OccurrenceId,
            OccurrenceId,
            OccurrenceId,
            ModuleId,
        ),
        Box<dyn std::error::Error>,
    >;
    let setup = || -> BatchSetup {
        let mut c = Coordinator::new(ResourceWorkspace::create(MemoryResources::default())?);
        let doc1 = Document::new("shared".into(), "#123456".parse()?);
        let doc2 = Document::new("other".into(), "#654321".parse()?);
        for (path, doc) in [("a.md", &doc1), ("b.md", &doc2)] {
            c.commit(&Transaction::new(
                c.workspace_id(),
                DocumentPath::new(path)?,
                WritePlan::new(OperationId::new(), None, doc.render()?)?,
            ))?;
        }
        let canvas = CanvasId::new();
        let p1 = OccurrenceId::new();
        let p2 = OccurrenceId::new();
        let child = OccurrenceId::new();
        let node = |id, module, parent| Occurrence {
            id,
            module,
            canvas,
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
        let graph = GraphState::new(Graph::default())?
            .apply(GraphEdit::CreateCanvas(Canvas {
                id: canvas,
                title: "canvas".into(),
                narrative: Narrative::Mindmap,
                owner: None,
                direction: None,
            }))?
            .apply(GraphEdit::AddOccurrence(node(p1, doc1.id(), None)))?
            .apply(GraphEdit::AddOccurrence(node(p2, doc2.id(), Some(p1))))?
            .apply(GraphEdit::AddOccurrence(node(child, doc1.id(), Some(p2))))?;
        c.commit_graph(&GraphTransaction::create(
            c.workspace_id(),
            OperationId::new(),
            &graph,
        )?)?;
        Ok((c, p1, p2, child, doc2.id()))
    };

    for (action, route) in [
        ("create", "pending_part"),
        ("replace", "pending"),
        ("sync", "pending"),
        ("remove", "pending_part"),
        ("replace", "archive"),
        ("sync", "archive"),
        ("replace", "graph"),
        ("sync", "graph"),
        ("replace", "catalog"),
        ("sync", "catalog"),
        ("create", "completed_part"),
        ("replace", "completed"),
        ("sync", "completed"),
        ("remove", "completed_part"),
        ("remove", "pending"),
    ] {
        let (mut c, p1, p2, child, unref_mod) = setup()?;
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let batch = RecycleTarget::points(view.session().ok_or("session")?.state(), [p1, p2])?;
        let tx = RecycleTransaction::prepare_removal(&view, OperationId::new(), batch, None)?;
        let journal = tx.render_journal()?;
        let (header, intent) = journal.split_once('\n').ok_or("separator")?;
        let header_json: serde_json::Value = serde_json::from_str(header)?;
        assert_eq!(header_json["schema"], 12);
        assert_eq!(
            TransactionRecord::parse_journal(&journal)?,
            TransactionRecord::Recycle(tx.clone())
        );
        for wrong in [6u32, 8, 10, 14] {
            let mut bad = header_json.clone();
            bad["schema"] = wrong.into();
            assert!(TransactionRecord::parse_journal(&format!("{bad}\n{intent}")).is_err());
        }

        let mut store = c.into_io();
        let fail_path = match route {
            "pending_part" => ".dian/pending.jsonl.part".to_owned(),
            "pending" => ".dian/pending.jsonl".to_owned(),
            "archive" => RecycleResource::Archive(tx.operation()).path(),
            "graph" => RecycleResource::Graph.path(),
            "catalog" => RecycleResource::Catalog.path(),
            "completed_part" => format!(".dian/completed/{}.jsonl.part", tx.operation()),
            _ => format!(".dian/completed/{}.jsonl", tx.operation()),
        };
        store.resource_io_mut().fail = Some((action.into(), fail_path));
        let mut c = Coordinator::new(store);
        assert!(c.commit_recycle(&tx).is_err(), "{action} {route}");
        let mut reopened = Coordinator::new(ResourceWorkspace::open(c.into_io().into_inner())?);
        if action != "remove" || route != "pending" {
            assert!(reopened.read(&DocumentPath::new("b.md")?).is_err());
            let outcome = reopened.recover_any()?.ok_or("recovery outcome")?;
            assert!(matches!(
                outcome,
                RecoveryOutcome::Recycle(RecycleOutcome::Committed(_))
            ));
        } else {
            assert!(reopened.recover_any()?.is_none());
        }
        // Duplicate/replayed submission returns replayed: true without rewriting files.
        assert!(matches!(
            reopened.commit_recycle(&tx)?,
            RecycleOutcome::Committed(r) if r.replayed()
        ));
        // Different operation using same identity is rejected.
        let reused = RecycleTransaction::prepare_removal(
            &reopened.load_graph_workspace(&WorkspaceSnapshot::empty(reopened.workspace_id()))?,
            tx.operation(),
            RecycleTarget::Point(child),
            None,
        )?;
        assert!(matches!(
            reopened.commit_recycle(&reused),
            Err(dian_application::Error::OperationReuse(id)) if id == tx.operation()
        ));
        // Markdown files stay preserved on disk even for unreferenced `b.md`.
        assert!(reopened.read(&DocumentPath::new("b.md")?)?.is_some());
        let after_view =
            reopened.load_graph_workspace(&WorkspaceSnapshot::empty(reopened.workspace_id()))?;
        assert!(after_view.unreferenced_modules().contains(&unref_mod));
        let after_graph = after_view.session().ok_or("session")?.state().graph();
        assert_eq!(after_graph.node(child)?.parent, None);
    }

    // Conflict resolution uses v13 successor on portable ResourceWorkspace too.
    let (mut c, p1, p2, _, _) = setup()?;
    let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
    let batch = RecycleTarget::points(view.session().ok_or("session")?.state(), [p1, p2])?;
    let tx = RecycleTransaction::prepare_removal(&view, OperationId::new(), batch, None)?;
    let mut store = c.into_io();
    let updated_b = {
        let mut d = Document::parse(&store.resource_io_mut().files["b.md"])?;
        d.body = "external edit\n".into();
        d.render()?
    };
    store
        .resource_io_mut()
        .files
        .insert("b.md".into(), updated_b.clone());
    let mut c = Coordinator::new(store);
    assert!(matches!(
        c.commit_recycle(&tx)?,
        RecycleOutcome::Conflict { .. }
    ));
    let review = c.review_recycle_conflict()?;
    let v13 = review.prepare(OperationId::new(), RecycleChoice::CompleteOriginal)?;
    let v13_journal = v13.render_journal()?;
    let (h13, b13) = v13_journal.split_once('\n').ok_or("separator")?;
    let h13_json: serde_json::Value = serde_json::from_str(h13)?;
    assert_eq!(h13_json["schema"], 13);
    assert_eq!(
        TransactionRecord::parse_journal(&v13_journal)?,
        TransactionRecord::Recycle(v13.clone())
    );
    for wrong in [7u32, 9, 11, 12] {
        let mut forged = h13_json.clone();
        forged["schema"] = wrong.into();
        assert!(TransactionRecord::parse_journal(&format!("{forged}\n{b13}")).is_err());
    }
    assert!(matches!(
        c.commit_recycle(&v13)?,
        RecycleOutcome::Committed(r) if !r.replayed()
    ));
    assert_eq!(c.read(&DocumentPath::new("b.md")?)?, Some(updated_b));
    Ok(())
}

#[test]
fn portable_batch_recycle_v13_remove_and_restore_missing_guard_boundaries() -> TestResult {
    let setup = || -> std::result::Result<
        (MemoryCoordinator, OccurrenceId, ModuleId, String),
        Box<dyn std::error::Error>,
    > {
        let mut c = Coordinator::new(ResourceWorkspace::create(MemoryResources::default())?);
        let doc = Document::new("batch".into(), "#123456".parse()?);
        let source = doc.render()?;
        c.commit(&Transaction::new(
            c.workspace_id(),
            DocumentPath::new("a.md")?,
            WritePlan::new(OperationId::new(), None, source.clone())?,
        ))?;
        let canvas = CanvasId::new();
        let occ = OccurrenceId::new();
        let graph = GraphState::new(Graph::default())?
            .apply(GraphEdit::CreateCanvas(Canvas {
                id: canvas,
                title: "canvas".into(),
                narrative: Narrative::Mindmap,
                owner: None,
                direction: None,
            }))?
            .apply(GraphEdit::AddOccurrence(Occurrence {
                id: occ,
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
            }))?;
        c.commit_graph(&GraphTransaction::create(
            c.workspace_id(),
            OperationId::new(),
            &graph,
        )?)?;
        Ok((c, occ, doc.id(), source))
    };

    // 1. Portable v13 Remove with deleted guard: RestoreBefore -> MissingModule; CompleteOriginal -> ok.
    let (mut c, occ, module, _) = setup()?;
    let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
    let batch = RecycleTarget::points(view.session().ok_or("session")?.state(), [occ])?;
    let rm = RecycleTransaction::prepare_removal(&view, OperationId::new(), batch, None)?;
    let mut store = c.into_io();
    store.resource_io_mut().files.remove("a.md");
    let mut c = Coordinator::new(store);
    assert!(matches!(
        c.commit_recycle(&rm)?,
        RecycleOutcome::Conflict { .. }
    ));
    let review = c.review_recycle_conflict()?;
    assert!(matches!(
        review.prepare(OperationId::new(), RecycleChoice::RestoreBefore),
        Err(ProtocolError::MissingModule(id)) if id == module
    ));
    let complete = review.prepare(OperationId::new(), RecycleChoice::CompleteOriginal)?;
    assert!(matches!(
        c.commit_recycle(&complete)?,
        RecycleOutcome::Committed(r) if !r.replayed()
    ));
    let mut store = c.into_io();
    assert!(!store.resource_io_mut().files.contains_key("a.md"));
    assert!(
        !store
            .resource_io_mut()
            .files
            .contains_key(".dian/pending.jsonl")
    );

    // 2. Portable v13 Restore with deleted guard: CompleteOriginal -> MissingModule; RestoreBefore -> ok.
    let (mut c, occ, module, _) = setup()?;
    let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
    let batch = RecycleTarget::points(view.session().ok_or("session")?.state(), [occ])?;
    let rm = RecycleTransaction::prepare_removal(&view, OperationId::new(), batch, None)?;
    assert!(matches!(
        c.commit_recycle(&rm)?,
        RecycleOutcome::Committed(_)
    ));
    let restore = restore_request(&mut c, &rm)?;
    let mut store = c.into_io();
    store.resource_io_mut().files.remove("a.md");
    let mut c = Coordinator::new(store);
    assert!(matches!(
        c.commit_recycle(&restore)?,
        RecycleOutcome::Conflict { .. }
    ));
    let review = c.review_recycle_conflict()?;
    assert!(matches!(
        review.prepare(OperationId::new(), RecycleChoice::CompleteOriginal),
        Err(ProtocolError::MissingModule(id)) if id == module
    ));
    let rollback = review.prepare(OperationId::new(), RecycleChoice::RestoreBefore)?;
    assert!(matches!(
        c.commit_recycle(&rollback)?,
        RecycleOutcome::Committed(r) if !r.replayed()
    ));
    let mut store = c.into_io();
    assert!(!store.resource_io_mut().files.contains_key("a.md"));
    assert!(
        !store
            .resource_io_mut()
            .files
            .contains_key(".dian/pending.jsonl")
    );
    Ok(())
}

#[test]
fn prepare_inverse_removal_rejects_removals_resolutions_and_non_batch_targets() -> TestResult {
    // 1. Positive control: unresolved Restore + Points succeeds and builds a Points Remove tx.
    {
        let (mut c, _, occ) = recycle_fixture()?;
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let batch = RecycleTarget::points(view.session().ok_or("session")?.state(), [occ])?;
        let rm = RecycleTransaction::prepare_removal(&view, OperationId::new(), batch, None)?;
        assert!(matches!(
            rm.prepare_inverse_removal(&view, OperationId::new()),
            Err(ProtocolError::Recycle(_))
        ));
        assert!(matches!(
            c.commit_recycle(&rm)?,
            RecycleOutcome::Committed(_)
        ));
        let restore = restore_request(&mut c, &rm)?;
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let (next_view, inverse_rm) = restore.prepare_inverse_removal(&view, OperationId::new())?;
        assert!(!inverse_rm.is_restoration());
        assert!(matches!(
            inverse_rm.archive()?.plan().target(),
            RecycleTarget::Points(_)
        ));
        assert!(
            next_view
                .session()
                .ok_or("session")?
                .state()
                .graph()
                .occurrences
                .contains_key(&occ)
        );
    }

    // 2. Non-Points unresolved Restore targets (Occurrence, Point, Module, CreatedPoint) reject.
    for kind in ["occurrence", "point", "module", "created_point"] {
        let mut c = Coordinator::new(ResourceWorkspace::create(MemoryResources::default())?);
        let document = if kind == "created_point" {
            Document::new(String::new(), "#123456".parse()?)
        } else {
            Document::new("shared".into(), "#123456".parse()?)
        };
        let module = document.id();
        let creation_tx = Transaction::new(
            c.workspace_id(),
            DocumentPath::new("note.md")?,
            WritePlan::new(OperationId::new(), None, document.render()?)?,
        );
        c.commit(&creation_tx)?;
        let canvas = CanvasId::new();
        let occ = OccurrenceId::new();
        let graph = GraphState::new(Graph::default())?
            .apply(GraphEdit::CreateCanvas(Canvas {
                id: canvas,
                title: "canvas".into(),
                narrative: Narrative::Mindmap,
                owner: None,
                direction: None,
            }))?
            .apply(GraphEdit::AddOccurrence(Occurrence {
                id: occ,
                module,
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
            &graph,
        )?)?;
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let rm = match kind {
            "occurrence" => RecycleTransaction::prepare_removal(
                &view,
                OperationId::new(),
                RecycleTarget::Occurrence(occ),
                None,
            )?,
            "point" => RecycleTransaction::prepare_removal(
                &view,
                OperationId::new(),
                RecycleTarget::Point(occ),
                None,
            )?,
            "module" => RecycleTransaction::prepare_removal(
                &view,
                OperationId::new(),
                RecycleTarget::Module(module),
                None,
            )?,
            _ => RecycleTransaction::prepare_removal_created(
                &view,
                OperationId::new(),
                RecycleTarget::CreatedPoint {
                    occurrence: occ,
                    module,
                },
                None,
                creation_tx.render_journal()?,
            )?,
        };
        assert!(matches!(
            c.commit_recycle(&rm)?,
            RecycleOutcome::Committed(_)
        ));
        let restore = restore_request(&mut c, &rm)?;
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        assert!(
            matches!(
                restore.prepare_inverse_removal(&view, OperationId::new()),
                Err(ProtocolError::Recycle(_))
            ),
            "{kind}"
        );
    }

    // 3. Superseded (resolution) Restore + Points rejects for both resolution choices.
    for choice in [
        RecycleChoice::CompleteOriginal,
        RecycleChoice::RestoreBefore,
    ] {
        let (mut c, _, occ) = recycle_fixture()?;
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let batch = RecycleTarget::points(view.session().ok_or("session")?.state(), [occ])?;
        let rm = RecycleTransaction::prepare_removal(&view, OperationId::new(), batch, None)?;
        assert!(matches!(
            c.commit_recycle(&rm)?,
            RecycleOutcome::Committed(_)
        ));
        let restore = restore_request(&mut c, &rm)?;
        let restore_view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let mut store = c.into_io();
        let mut altered = Document::parse(&store.resource_io_mut().files["note.md"])?;
        altered.body = "externally modified".into();
        store
            .resource_io_mut()
            .files
            .insert("note.md".into(), altered.render()?);
        let mut c = Coordinator::new(store);
        assert!(matches!(
            c.commit_recycle(&restore)?,
            RecycleOutcome::Conflict { .. }
        ));
        let resolved = c
            .review_recycle_conflict()?
            .prepare(OperationId::new(), choice)?;
        assert!(matches!(
            resolved.prepare_inverse_removal(&restore_view, OperationId::new()),
            Err(ProtocolError::Recycle(_))
        ));
    }
    Ok(())
}

#[test]
fn portable_resource_workspace_chunks_verifies_guards_and_discards_failed_asset_stages()
-> TestResult {
    let mut store = ResourceWorkspace::create(MemoryResources::default())?;
    let mut payload = b"RIFF\x00\x00\x00\x00WEBPVP8 ".to_vec();
    payload.extend(std::iter::repeat_n(0x42u8, ASSET_CHUNK_BYTES * 2 + 17));
    let img = AssetPath::new("assets/images/11111111-1111-4111-8111-111111111111.webp")?;

    // Multi-chunk publish & readback succeed and clean up staging state.
    store.create_asset(&img, &payload)?;
    assert_eq!(
        store.read_asset(&img, MAX_IMAGE_ASSET_BYTES)?,
        Some(payload.clone())
    );
    assert!(store.resource_io_mut().stages.is_empty());
    assert_eq!(
        store.list_assets()?,
        vec![AssetEntry {
            path: img.as_str().into(),
            bytes: payload.len(),
        }]
    );
    assert_eq!(
        store.read_asset(&img, payload.len())?,
        Some(payload.clone())
    );
    assert!(store.read_asset(&img, payload.len() - 1).is_err());
    store.resource_io_mut().vanish_asset_after_first_chunk = Some(img.as_str().into());
    assert!(matches!(
        store.read_asset(&img, MAX_IMAGE_ASSET_BYTES),
        Err(ResourceError::RecordChanged(_))
    ));
    store.resource_io_mut().vanish_asset_after_first_chunk = None;

    // Staging failure discards incomplete stage.
    let img2 = AssetPath::new("assets/images/22222222-2222-4222-8222-222222222222.webp")?;
    store.resource_io_mut().fail = Some(("write_asset_stage".into(), img2.as_str().into()));
    store.resource_io_mut().fail_skip = 1;
    assert!(store.create_asset(&img2, &payload).is_err());
    assert!(store.resource_io_mut().stages.is_empty());
    assert!(store.read_asset(&img2, MAX_IMAGE_ASSET_BYTES)?.is_none());
    assert!(
        store
            .resource_io_mut()
            .actions
            .iter()
            .any(|(a, p)| a == "discard_asset_stage" && p == img2.as_str())
    );

    // Publish failure discards stage; corrupt readback fails publish.
    store.resource_io_mut().fail = Some(("publish_asset_stage".into(), img2.as_str().into()));
    assert!(store.create_asset(&img2, b"RIFF1234WEBPVP8 ").is_err());
    assert!(store.resource_io_mut().stages.is_empty());
    store.resource_io_mut().corrupt_asset_readback = true;
    assert!(matches!(
        store.create_asset(&img2, b"RIFF1234WEBPVP8 "),
        Err(ResourceError::RecordChanged(_))
    ));
    store.resource_io_mut().corrupt_asset_readback = false;

    // Guarded replace checks expected bytes, discards stage on mismatch, and rejects corrupt readback.
    let vid = AssetPath::new("assets/videos/33333333-3333-4333-8333-333333333333.video.json")?;
    store.create_asset(&vid, b"{\"v\":1}")?;
    assert!(!store.replace_asset(&vid, b"wrong", b"{\"v\":2}")?);
    assert!(store.resource_io_mut().stages.is_empty());
    assert!(store.replace_asset(&vid, b"{\"v\":1}", b"{\"v\":2}")?);
    assert_eq!(
        store.read_asset(&vid, MAX_VIDEO_DESCRIPTOR_BYTES)?,
        Some(b"{\"v\":2}".to_vec())
    );

    // Guarded remove verifies length & sha256 and respects supports_guarded_asset_delete.
    assert!(!store.remove_asset(&img, &"0".repeat(64), payload.len())?);
    assert!(!store.remove_asset(&img, &fingerprint(&payload), payload.len() + 1)?);
    assert!(store.read_asset(&img, MAX_IMAGE_ASSET_BYTES)?.is_some());

    store.resource_io_mut().disallow_guarded_delete = true;
    let mut c = Coordinator::new(store);
    let ro_review = c.review_orphan_assets(&[], false)?;
    assert!(!ro_review.deletion_supported);
    assert!(
        c.delete_orphan_assets(&ro_review, std::slice::from_ref(&img), &[], false)
            .is_err()
    );

    let mut store = c.into_io();
    store.resource_io_mut().disallow_guarded_delete = false;
    let mut c = Coordinator::new(store);
    let review = c.review_orphan_assets(&[], false)?;
    assert!(review.deletion_supported);
    assert!(review.candidates.contains_key(&img));
    assert!(review.candidates.contains_key(&vid));

    let receipt = c.delete_orphan_assets(&review, std::slice::from_ref(&img), &[], false)?;
    assert_eq!(receipt.deleted, vec![img.clone()]);
    assert!(
        c.into_io()
            .read_asset(&vid, MAX_VIDEO_DESCRIPTOR_BYTES)?
            .is_some()
    );
    Ok(())
}

#[derive(Clone, Default)]
struct SharedMemory(std::rc::Rc<std::cell::RefCell<MemoryResources>>);

impl ResourceIo for SharedMemory {
    type Error = io::Error;
    fn read_resource(&mut self, path: &str, limit: usize) -> io::Result<Option<String>> {
        self.0.borrow_mut().read_resource(path, limit)
    }
    fn create_resource(&mut self, path: &str, source: &str) -> io::Result<()> {
        self.0.borrow_mut().create_resource(path, source)
    }
    fn replace_resource(
        &mut self,
        path: &str,
        expected: Option<&str>,
        proposed: &str,
    ) -> io::Result<Replacement> {
        self.0
            .borrow_mut()
            .replace_resource(path, expected, proposed)
    }
    fn sync_resource(&mut self, path: &str) -> io::Result<()> {
        self.0.borrow_mut().sync_resource(path)
    }
    fn sync_absent_resource(&mut self, path: &str) -> io::Result<()> {
        self.0.borrow_mut().sync_absent_resource(path)
    }
    fn remove_resource(&mut self, path: &str, expected: &str) -> io::Result<()> {
        self.0.borrow_mut().remove_resource(path, expected)
    }
    fn list_documents(&mut self) -> io::Result<Vec<DocumentPath>> {
        self.0.borrow_mut().list_documents()
    }
    fn list_metadata(&mut self) -> io::Result<Vec<String>> {
        self.0.borrow_mut().list_metadata()
    }
    fn list_assets(&mut self) -> io::Result<Vec<AssetEntry>> {
        self.0.borrow_mut().list_assets()
    }
    fn read_asset_chunk(
        &mut self,
        path: &str,
        offset: usize,
        limit: usize,
    ) -> io::Result<Option<Vec<u8>>> {
        self.0.borrow_mut().read_asset_chunk(path, offset, limit)
    }
    fn write_asset_stage(
        &mut self,
        token: &str,
        path: &str,
        offset: usize,
        bytes: &[u8],
    ) -> io::Result<()> {
        self.0
            .borrow_mut()
            .write_asset_stage(token, path, offset, bytes)
    }
    fn publish_asset_stage(
        &mut self,
        token: &str,
        path: &str,
        expected_len: usize,
        expected_sha256: &str,
    ) -> io::Result<()> {
        self.0
            .borrow_mut()
            .publish_asset_stage(token, path, expected_len, expected_sha256)
    }
    fn replace_asset_stage(
        &mut self,
        token: &str,
        path: &str,
        expected_sha256: &str,
        expected_len: usize,
        proposed_len: usize,
        proposed_sha256: &str,
    ) -> io::Result<bool> {
        self.0.borrow_mut().replace_asset_stage(
            token,
            path,
            expected_sha256,
            expected_len,
            proposed_len,
            proposed_sha256,
        )
    }
    fn discard_asset_stage(&mut self, token: &str, path: &str) -> io::Result<()> {
        self.0.borrow_mut().discard_asset_stage(token, path)
    }
    fn remove_asset(
        &mut self,
        path: &str,
        expected_sha256: &str,
        expected_len: usize,
    ) -> io::Result<bool> {
        self.0
            .borrow_mut()
            .remove_asset(path, expected_sha256, expected_len)
    }
    fn verify_capabilities_guarded(
        &mut self,
        manifest: Option<&str>,
        staged_manifest: Option<&str>,
    ) -> io::Result<bool> {
        self.0
            .borrow_mut()
            .verify_capabilities_guarded(manifest, staged_manifest)
    }
}

#[test]
fn portable_constrained_mount_validates_identity_manifest_budgets_and_race_guards() -> TestResult {
    let manifest_a = WorkspaceManifest::new();
    let id_a = manifest_a.id();
    let json_a = manifest_a.render()?;
    let manifest_b = WorkspaceManifest::new();
    let id_b = manifest_b.id();
    let json_b = manifest_b.render()?;

    // 1. Formal manifest match runs one guarded probe and mounts expected workspace;
    //    verify_expected enforces identity without writing.
    let formal = SharedMemory(std::rc::Rc::new(std::cell::RefCell::new(MemoryResources {
        files: BTreeMap::from([(".dian/workspace.json".into(), json_a.clone())]),
        ..Default::default()
    })));
    assert!(matches!(
        ResourceWorkspace::verify_expected(formal.clone(), id_b),
        Err(ResourceError::WorkspaceChanged { .. })
    ));
    assert_eq!(formal.0.borrow().probe_requests, 0);
    let ws = ResourceWorkspace::open_expected(formal.clone(), id_a)?;
    assert_eq!(ws.workspace_id(), id_a);
    assert_eq!(formal.0.borrow().probe_requests, 1);
    assert_eq!(formal.0.borrow().probe_executions, 1);

    // 2. Matching .part-only manifest mounts expected workspace, promotes formal manifest, removes .part.
    let staged = SharedMemory(std::rc::Rc::new(std::cell::RefCell::new(MemoryResources {
        files: BTreeMap::from([(".dian/workspace.json.part".into(), json_a.clone())]),
        ..Default::default()
    })));
    let ws = ResourceWorkspace::open_expected(staged.clone(), id_a)?;
    assert_eq!(ws.workspace_id(), id_a);
    {
        let inner = staged.0.borrow();
        assert_eq!(inner.probe_requests, 1);
        assert_eq!(inner.probe_executions, 1);
        assert_eq!(inner.files.get(".dian/workspace.json"), Some(&json_a));
        assert!(!inner.files.contains_key(".dian/workspace.json.part"));
    }

    // 3. Rejects mismatch, missing, corrupt JSON, over-4096 bytes, formal/part divergence, and restore marker
    //    with ONLY reads (zero probe requests, zero write actions, original files intact).
    let reject_cases: Vec<(BTreeMap<String, String>, &str)> = vec![
        (
            BTreeMap::from([(".dian/workspace.json.part".into(), json_b.clone())]),
            "identity mismatch",
        ),
        (BTreeMap::new(), "missing manifest"),
        (
            BTreeMap::from([(".dian/workspace.json".into(), "{broken".into())]),
            "corrupt json",
        ),
        (
            BTreeMap::from([(
                ".dian/workspace.json".into(),
                format!("{}{}", json_a, " ".repeat(MAX_WORKSPACE_BYTES + 1)),
            )]),
            "over max workspace bytes",
        ),
        (
            BTreeMap::from([
                (".dian/workspace.json".into(), json_a.clone()),
                (".dian/workspace.json.part".into(), json_b.clone()),
            ]),
            "formal and staged byte conflict",
        ),
        (
            BTreeMap::from([
                (".dian/workspace.json".into(), json_a.clone()),
                (dian_core::RESTORE_MARKER.into(), "1".into()),
            ]),
            "restore incomplete marker present",
        ),
    ];
    for (files, label) in reject_cases {
        let before = files.clone();
        let adapter = SharedMemory(std::rc::Rc::new(std::cell::RefCell::new(MemoryResources {
            files,
            ..Default::default()
        })));
        let err = match ResourceWorkspace::open_expected(adapter.clone(), id_a) {
            Ok(_) => return Err(format!("expected rejection for {label}").into()),
            Err(err) => err,
        };
        let expected_match = match label {
            "identity mismatch" => matches!(err, ResourceError::WorkspaceChanged { .. }),
            "missing manifest" => matches!(err, ResourceError::MissingManifest),
            "corrupt json" => matches!(err, ResourceError::Core(_)),
            "over max workspace bytes" => matches!(err, ResourceError::Core(_)),
            "formal and staged byte conflict" => matches!(err, ResourceError::RecordChanged(_)),
            "restore incomplete marker present" => matches!(err, ResourceError::RestoreIncomplete),
            _ => false,
        };
        assert!(expected_match, "{label}: unexpected error {err}");
        let inner = adapter.0.borrow();
        assert!(!inner.reads.is_empty(), "{label}: expected read calls");
        assert!(
            inner.actions.is_empty(),
            "{label}: unexpected write actions"
        );
        assert_eq!(inner.probe_requests, 0, "{label}: unexpected probe");
        assert_eq!(inner.probe_executions, 0, "{label}: unexpected probe exec");
        assert_eq!(inner.files, before, "{label}: files mutated");
    }

    // 4. Mutation between initial read and guarded probe stops probe execution and formal publication.
    let pre_probe = SharedMemory(std::rc::Rc::new(std::cell::RefCell::new(MemoryResources {
        files: BTreeMap::from([(".dian/workspace.json.part".into(), json_a.clone())]),
        mutate: Some((
            "verify_capabilities_guarded".into(),
            ".dian".into(),
            ".dian/workspace.json.part".into(),
            Some(json_b.clone()),
        )),
        ..Default::default()
    })));
    assert!(matches!(
        ResourceWorkspace::open_expected(pre_probe.clone(), id_a),
        Err(ResourceError::RecordChanged(_))
    ));
    {
        let inner = pre_probe.0.borrow();
        assert_eq!(inner.probe_requests, 1);
        assert_eq!(inner.probe_executions, 0);
        assert!(inner.actions.is_empty());
        assert!(!inner.files.contains_key(".dian/workspace.json"));
        assert_eq!(inner.files.get(".dian/workspace.json.part"), Some(&json_b));
    }

    // 5. Mutation after guarded probe returns is caught by Rust re-read before formal publication.
    let post_probe = SharedMemory(std::rc::Rc::new(std::cell::RefCell::new(MemoryResources {
        files: BTreeMap::from([(".dian/workspace.json.part".into(), json_a)]),
        post_probe_mutate: Some((".dian/workspace.json.part".into(), Some(json_b.clone()))),
        ..Default::default()
    })));
    assert!(matches!(
        ResourceWorkspace::open_expected(post_probe.clone(), id_a),
        Err(ResourceError::RecordChanged(_))
    ));
    {
        let inner = post_probe.0.borrow();
        assert_eq!(inner.probe_requests, 1);
        assert_eq!(inner.probe_executions, 1);
        assert_eq!(
            inner.actions,
            vec![("verify_capabilities_guarded".into(), ".dian".into())]
        );
        assert!(!inner.files.contains_key(".dian/workspace.json"));
        assert_eq!(inner.files.get(".dian/workspace.json.part"), Some(&json_b));
    }
    Ok(())
}

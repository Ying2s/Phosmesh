/* A workspace view must not publish a good graph paired with a failed document scan.
Dangling references remain diagnosable; only introducing new missing references is rejected. */
use dian_application::{
    Coordinator, DocumentPath, Error, GraphTransaction, ScanResult, WorkspaceSnapshot,
};
use dian_core::*;
use dian_host_fs::HostFs;
use std::{fs, path::Path};
mod support;
use support::{Fault, FaultIo};
type TestResult = std::result::Result<(), Box<dyn std::error::Error>>;
fn with_workspace(test: impl FnOnce(&Path, GraphState, ModuleId) -> TestResult) -> TestResult {
    let root = std::env::temp_dir().join(format!("dian-graph-workspace-{}", OperationId::new()));
    fs::create_dir(&root)?;
    let mut c = Coordinator::new(HostFs::create(&root)?);
    let doc = Document::new("共享正文".into(), "#123456".parse()?);
    let module = doc.id();
    fs::write(root.join("note.md"), doc.render()?)?;
    let canvas = CanvasId::new();
    let mut graph = GraphState::new(Graph::default())?.apply(GraphEdit::CreateCanvas(Canvas {
        id: canvas,
        title: "图".into(),
        narrative: Narrative::Mindmap,
        owner: None,
        direction: None,
    }))?;
    for _ in 0..2 {
        graph = graph.apply(GraphEdit::AddOccurrence(node(canvas, module)))?;
    }
    c.commit_graph(&GraphTransaction::create(
        c.workspace_id(),
        OperationId::new(),
        &graph,
    )?)?;
    drop(c);
    let result = test(&root, graph, module);
    let cleanup = fs::remove_dir_all(root);
    result?;
    cleanup?;
    Ok(())
}
fn node(canvas: CanvasId, module: ModuleId) -> Occurrence {
    Occurrence {
        id: OccurrenceId::new(),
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
    }
}

#[test]
fn tag_queries_keep_hidden_shared_and_lost_targets_in_checked_scope() -> TestResult {
    use dian_application::{TagMatch, TagQuery};
    use std::collections::BTreeSet;
    with_workspace(|root, mut graph, module| {
        let canvas = *graph.graph().canvases.keys().next().ok_or("canvas")?;
        let ids: Vec<_> = graph.graph().occurrences.keys().copied().collect();
        let child = CanvasId::new();
        let other = CanvasId::new();
        let a = TagId::new();
        let b = TagId::new();
        for (id, title) in [(a, "Alpha"), (b, "Beta")] {
            graph = graph.apply(GraphEdit::CreateTag(Tag {
                id,
                title: title.into(),
                color: "#abcdef".parse()?,
            }))?;
        }
        graph = graph
            .apply(GraphEdit::Reparent {
                occurrence: ids[1],
                parent: Some(ids[0]),
            })?
            .apply(GraphEdit::SetCollapsed {
                occurrence: ids[0],
                collapsed: true,
            })?
            .apply(GraphEdit::CreateCanvas(Canvas {
                id: child,
                title: "Hidden child".into(),
                narrative: Narrative::Mindmap,
                owner: Some(ids[0]),
                direction: None,
            }))?
            .apply(GraphEdit::SetSubcanvasHidden {
                occurrence: ids[0],
                hidden: true,
            })?
            .apply(GraphEdit::CreateCanvas(Canvas {
                id: other,
                title: "Other".into(),
                narrative: Narrative::Mindmap,
                owner: None,
                direction: None,
            }))?
            .apply(GraphEdit::AddOccurrence(node(child, module)))?
            .apply(GraphEdit::AddOccurrence(node(other, module)))?;
        let mut doc = Document::parse(&fs::read_to_string(root.join("note.md"))?)?;
        let paragraph = BlockId::new();
        let missing = BlockId::new();
        doc.body = format!("<!-- dian:block:{paragraph} -->\nUnique needle α\n");
        doc.front.dian.tags.insert(a);
        doc.front
            .dian
            .paragraph_tags
            .insert(paragraph, BTreeSet::from([b]));
        doc.front
            .dian
            .paragraph_tags
            .insert(missing, BTreeSet::from([b]));
        let mut orphan = Document::new("Library only".into(), "#123456".parse()?);
        orphan.front.dian.tags.insert(b);
        fs::write(root.join("orphan.md"), orphan.render()?)?;
        fs::write(root.join("note.md"), doc.render()?)?;
        fs::write(root.join(".dian/graph.json"), graph.render()?)?;
        let before = fs::read_to_string(root.join(".dian/graph.json"))?;
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let mut query = TagQuery {
            canvas: Some(canvas),
            tags: BTreeSet::from([a, b]),
            mode: TagMatch::All,
            text: String::new(),
        };
        let result = view.query_tags(&query)?;
        assert_eq!(result.hits.len(), 6); // Live and lost paragraph, each of three scoped occurrences.
        assert_eq!(result.hits.iter().filter(|h| h.missing).count(), 3);
        assert!(
            result
                .hits
                .iter()
                .all(|h| h.module == module && h.canvas != Some(other))
        );
        assert!(
            result
                .hits
                .iter()
                .any(|h| h.canvas == Some(child) && h.path == vec![canvas, child])
        );
        assert_eq!(result.highlights[&ids[1]], BTreeSet::from([a, b]));
        let count = result.cloud.iter().find(|t| t.id == b).ok_or("cloud")?;
        assert_eq!(
            (count.modules, count.paragraphs, count.missing_targets),
            (1, 1, 1)
        );
        query.text = "NEEDLE Α".into();
        let filtered = view.query_tags(&query)?;
        assert_eq!(filtered.hits.len(), 3);
        assert!(
            filtered
                .hits
                .iter()
                .all(|h| h.paragraph == Some(paragraph) && !h.missing)
        );
        query.text.clear();
        query.canvas = None;
        query.mode = TagMatch::Any;
        let all = view.query_tags(&query)?;
        assert_eq!(all.hits.len(), 13);
        assert!(
            all.hits
                .iter()
                .any(|h| h.module == orphan.id() && h.occurrence.is_none() && h.path.is_empty())
        );
        assert_eq!(
            all.cloud.iter().find(|t| t.id == b).ok_or("cloud")?.modules,
            2
        );
        query.canvas = Some(CanvasId::new());
        assert!(view.query_tags(&query).is_err());
        query.canvas = None;
        query.text = "x".repeat(1025);
        assert!(view.query_tags(&query).is_err());
        query.text.clear();
        query.tags = (0..65).map(|_| TagId::new()).collect();
        assert!(view.query_tags(&query).is_err());
        assert_eq!(fs::read_to_string(root.join(".dian/graph.json"))?, before);
        assert_eq!(fs::read_to_string(root.join("note.md"))?, doc.render()?);
        assert!(!root.join(".dian/pending.jsonl").exists());
        Ok(())
    })
}
#[test]
fn shared_content_and_dangling_references_are_reported_without_erasing_occurrences() -> TestResult {
    with_workspace(|root, graph, module| {
        let mut c = Coordinator::new(FaultIo::open(root, Fault::None)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        assert!(view.missing_modules().is_empty());
        assert_eq!(view.documents().documents().len(), 1);
        assert_eq!(view.session().ok_or("session")?.state(), &graph);
        fs::rename(root.join("note.md"), root.join("renamed.md"))?;
        let renamed = c.load_graph_workspace(view.documents())?;
        assert_eq!(
            renamed
                .documents()
                .get(module)
                .ok_or("document")?
                .path()
                .as_str(),
            "renamed.md"
        );
        fs::remove_file(root.join("renamed.md"))?;
        let missing = c.load_graph_workspace(renamed.documents())?;
        assert_eq!(
            missing
                .missing_modules()
                .get(&module)
                .ok_or("diagnostic")?
                .len(),
            2
        );
        assert_eq!(missing.session().ok_or("graph")?.state(), &graph);
        let occurrence = *graph.graph().occurrences.keys().next().ok_or("node")?;
        missing.prepare(
            OperationId::new(),
            [GraphEdit::SetCollapsed {
                occurrence,
                collapsed: true,
            }],
        )?;
        let canvas = *graph.graph().canvases.keys().next().ok_or("canvas")?;
        assert!(
            matches!(missing.prepare(OperationId::new(),[GraphEdit::AddOccurrence(node(canvas,module))]),Err(dian_application::ProtocolError::MissingModule(id)) if id==module)
        );
        assert!(!root.join(".dian/pending.jsonl").exists());
        Ok(())
    })
}
#[test]
fn failed_document_scan_keeps_prior_workspace_and_cannot_publish_an_empty_pair() -> TestResult {
    with_workspace(|root, _, module| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        fs::write(root.join("note.md"), "partial external write")?;
        assert!(matches!(
            c.load_graph_workspace(view.documents()),
            Err(Error::ScanRejected { .. })
        ));
        assert_eq!(
            view.documents()
                .get(module)
                .ok_or("retained")?
                .document()
                .front
                .dian
                .title,
            "共享正文"
        );
        let foreign = WorkspaceSnapshot::empty(WorkspaceId::new());
        assert!(matches!(
            c.load_graph_workspace(&foreign),
            Err(Error::WorkspaceMismatch { .. })
        ));
        Ok(())
    })
}
#[test]
fn graph_changes_during_pairing_and_foreign_document_bindings_are_rejected() -> TestResult {
    with_workspace(|root, _, _| {
        fs::remove_file(root.join("note.md"))?;
        let mut c = Coordinator::new(FaultIo::open(root, Fault::ExternalAtReadback)?);
        assert!(matches!(
            c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id())),
            Err(Error::GraphChanged)
        ));
        drop(c);
        let mut c = Coordinator::new(HostFs::open(root)?);
        let session = c.load_graph()?.ok_or("session")?;
        assert!(
            session
                .with_documents(WorkspaceSnapshot::empty(WorkspaceId::new()))
                .is_err()
        );
        let outcome = c.scan(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let ScanResult::Published { snapshot, .. } = outcome else {
            return Err("scan".into());
        };
        assert_eq!(
            session.with_documents(snapshot)?.session().ok_or("graph")?,
            &session
        );
        Ok(())
    })
}

#[test]
fn graph_creation_requires_explicit_choice_and_all_referenced_modules() -> TestResult {
    with_workspace(|root, graph, module| {
        fs::remove_file(root.join(".dian/graph.json"))?;
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        assert!(view.session().is_none());
        assert!(view.unreferenced_modules().contains(&module));
        assert!(matches!(
            view.prepare(OperationId::new(), []),
            Err(dian_application::ProtocolError::MissingGraph)
        ));
        let canvas = *graph.graph().canvases.keys().next().ok_or("canvas")?;
        let missing = ModuleId::new();
        let invalid = graph.apply(GraphEdit::AddOccurrence(node(canvas, missing)))?;
        assert!(
            matches!(view.prepare_create(OperationId::new(),&invalid),Err(dian_application::ProtocolError::MissingModule(id)) if id==missing)
        );
        let tx = view.prepare_create(OperationId::new(), &graph)?;
        c.commit_graph(&tx)?;
        let created = c.load_graph_workspace(view.documents())?;
        assert!(created.unreferenced_modules().is_empty());
        assert!(matches!(
            created.prepare_create(OperationId::new(), &graph),
            Err(dian_application::ProtocolError::GraphExists)
        ));
        created.prepare(
            OperationId::new(),
            [GraphEdit::AddOccurrence(node(canvas, module))],
        )?;
        Ok(())
    })
}

#[test]
fn refreshed_shared_content_does_not_refresh_the_displayed_graph_guard() -> TestResult {
    with_workspace(|root, graph, module| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let old = view.session().ok_or("session")?;
        let source = view.documents().get(module).ok_or("document")?.source();
        fs::write(
            root.join("note.md"),
            source.replace("共享正文", "所有位置的新名称"),
        )?;
        fs::write(
            root.join(".dian/graph.json"),
            format!("{} ", old.baseline()),
        )?;
        let ScanResult::Published { snapshot, .. } = c.scan(view.documents())? else {
            return Err("scan".into());
        };
        let rebound = old.with_documents(snapshot)?;
        assert_eq!(
            rebound
                .documents()
                .get(module)
                .ok_or("shared")?
                .document()
                .front
                .dian
                .title,
            "所有位置的新名称"
        );
        assert_eq!(
            view.documents()
                .get(module)
                .ok_or("old")?
                .document()
                .front
                .dian
                .title,
            "共享正文"
        );
        let canvas = *graph.graph().canvases.keys().next().ok_or("canvas")?;
        let tx = rebound.prepare(
            OperationId::new(),
            [GraphEdit::RenameCanvas {
                canvas,
                title: "重命名".into(),
            }],
        )?;
        assert_eq!(tx.plan().baseline(), Some(old.baseline()));
        assert!(matches!(
            c.commit_graph(&tx)?,
            dian_application::GraphOutcome::Conflict { .. }
        ));
        assert_eq!(
            fs::read_to_string(root.join(".dian/graph.json"))?,
            format!("{} ", old.baseline())
        );
        Ok(())
    })
}

#[test]
fn module_navigation_rechecks_identity_at_the_snapshot_path() -> TestResult {
    with_workspace(|root, _, module| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        assert_eq!(
            c.begin_module_edit(view.documents(), module)?.module(),
            module
        );
        let foreign = Document::new("different module".into(), "#654321".parse()?);
        fs::write(root.join("note.md"), foreign.render()?)?;
        assert!(
            matches!(c.begin_module_edit(view.documents(),module),Err(Error::ModuleIdentityChanged{expected,actual}) if expected==module && actual==foreign.id())
        );
        assert!(matches!(
            c.begin_module_edit(view.documents(), ModuleId::new()),
            Err(Error::Protocol(
                dian_application::ProtocolError::MissingModule(_)
            ))
        ));
        Ok(())
    })
}

#[test]
fn recycle_review_binds_original_graph_bytes_and_shared_document_without_writing() -> TestResult {
    with_workspace(|root, graph, module| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let source = fs::read_to_string(root.join("note.md"))?;
        let baseline = fs::read_to_string(root.join(".dian/graph.json"))?;
        let first = *graph.graph().occurrences.keys().next().ok_or("no node")?;
        let operation = OperationId::new();
        let review = view.review_recycle(operation, RecycleTarget::Occurrence(first))?;
        assert_eq!(review.operation(), operation);
        assert_eq!(review.workspace_id(), c.workspace_id());
        assert_eq!(review.graph_baseline(), baseline);
        assert_eq!(review.documents()[&module].source(), source);
        assert_eq!(review.documents()[&module].path().as_str(), "note.md");
        assert_eq!(review.plan().impact().occurrences.len(), 1);
        assert!(review.plan().impact().shared_modules.contains(&module));
        assert_eq!(
            dian_application::RecycleArchive::parse(&review.render()?)?,
            review
        );
        review.require_workspace(c.workspace_id())?;
        assert!(matches!(
            review.require_workspace(WorkspaceId::new()),
            Err(dian_application::RecycleArchiveError::Workspace { .. })
        ));
        fs::rename(root.join("note.md"), root.join("renamed.md"))?;
        fs::write(root.join("renamed.md"), "external content after review")?;
        assert_eq!(review.documents()[&module].source(), source);
        assert_eq!(fs::read_to_string(root.join(".dian/graph.json"))?, baseline);
        assert!(!root.join(".dian/pending.jsonl").exists());
        assert!(!root.join(".dian/trash").exists());
        Ok(())
    })
}
#[test]
fn global_review_admits_unreferenced_markdown_but_rejects_an_unknown_module() -> TestResult {
    with_workspace(|root, _, module| {
        let unreferenced = Document::new("Unreferenced".into(), "#aabbcc".parse()?);
        fs::write(root.join("unreferenced.md"), unreferenced.render()?)?;
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let existing = view.review_recycle(OperationId::new(), RecycleTarget::Module(module))?;
        assert_eq!(existing.plan().impact().occurrences.len(), 2);
        let review =
            view.review_recycle(OperationId::new(), RecycleTarget::Module(unreferenced.id()))?;
        assert!(review.plan().impact().occurrences.is_empty());
        assert_eq!(
            review.plan().impact().content_target,
            Some(unreferenced.id())
        );
        assert_eq!(
            review.documents()[&unreferenced.id()].source(),
            unreferenced.render()?
        );
        assert_eq!(
            dian_application::RecycleArchive::parse(&review.render()?)?,
            review
        );
        assert!(matches!(
            view.review_recycle(OperationId::new(), RecycleTarget::Module(ModuleId::new())),
            Err(dian_application::RecycleArchiveError::MissingModule(_))
        ));
        Ok(())
    })
}
#[test]
fn missing_content_is_recorded_explicitly_for_local_removal_and_blocks_global_removal() -> TestResult
{
    with_workspace(|root, graph, module| {
        fs::remove_file(root.join("note.md"))?;
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let first = *graph.graph().occurrences.keys().next().ok_or("no node")?;
        let review = view.review_recycle(OperationId::new(), RecycleTarget::Occurrence(first))?;
        assert_eq!(review.missing_modules(), &[module].into());
        assert!(review.documents().is_empty());
        assert_eq!(
            dian_application::RecycleArchive::parse(&review.render()?)?,
            review
        );
        assert!(
            matches!(view.review_recycle(OperationId::new(), RecycleTarget::Module(module)), Err(dian_application::RecycleArchiveError::MissingModule(id)) if id == module)
        );
        Ok(())
    })
}
#[test]
fn archive_rejects_omitted_duplicate_misrouted_and_excess_content_records() -> TestResult {
    with_workspace(|root, _, module| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let review = view.review_recycle(OperationId::new(), RecycleTarget::Module(module))?;
        let value: serde_json::Value = serde_json::from_str(&review.render()?)?;
        let invalid_document = Document::new("Other".into(), "#aabbcc".parse()?);
        for field in ["omit", "duplicate", "misroute", "path", "extra", "missing"] {
            let mut changed = value.clone();
            match field {
                "omit" => changed["documents"] = serde_json::json!([]),
                "duplicate" => changed["documents"]
                    .as_array_mut()
                    .ok_or("documents")?
                    .push(value["documents"][0].clone()),
                "misroute" => changed["documents"][0]["source"] = invalid_document.render()?.into(),
                "path" => changed["documents"][0]["path"] = "../outside.md".into(),
                "extra" => changed["missing"] = serde_json::json!([ModuleId::new()]),
                "missing" => changed["missing"] = serde_json::json!([module]),
                _ => return Err("unknown test case".into()),
            }
            assert!(
                dian_application::RecycleArchive::parse(&changed.to_string()).is_err(),
                "{field}"
            );
        }
        let mut changed = value.clone();
        changed["schema"] = 99.into();
        assert!(matches!(
            dian_application::RecycleArchive::parse(&changed.to_string()),
            Err(dian_application::RecycleArchiveError::Core(
                dian_core::Error::Schema(99)
            ))
        ));
        let mut changed = value;
        changed["extra"] = true.into();
        assert!(dian_application::RecycleArchive::parse(&changed.to_string()).is_err());
        assert!(
            dian_application::RecycleArchive::parse(
                &" ".repeat(dian_application::MAX_RECYCLE_ARCHIVE_BYTES + 1)
            )
            .is_err()
        );
        Ok(())
    })
}

fn planned(
    tx: &dian_application::RecycleTransaction,
    resource: dian_application::RecycleResource,
) -> std::result::Result<dian_application::RecycleEffect, Box<dyn std::error::Error>> {
    tx.effects()?
        .into_iter()
        .find(|e| e.resource() == &resource)
        .ok_or_else(|| "missing planned resource".into())
}
fn planned_source(
    tx: &dian_application::RecycleTransaction,
    resource: dian_application::RecycleResource,
) -> std::result::Result<String, Box<dyn std::error::Error>> {
    Ok(planned(tx, resource)?
        .proposed()
        .ok_or("no proposed source")?
        .into())
}
#[test]
fn local_recycle_transaction_archives_before_graph_and_never_removes_shared_content() -> TestResult
{
    use dian_application::{RecycleResource as R, RecycleTransaction, TrashCatalog, TrashStatus};
    with_workspace(|root, graph, module| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let occurrence = *graph.graph().occurrences.keys().next().ok_or("node")?;
        let op = OperationId::new();
        let tx = RecycleTransaction::prepare_removal(
            &view,
            op,
            RecycleTarget::Occurrence(occurrence),
            None,
        )?;
        let effects = tx.effects()?;
        assert_eq!(
            effects.first().ok_or("archive")?.resource(),
            &R::Archive(op)
        );
        assert_eq!(effects.last().ok_or("catalog")?.resource(), &R::Catalog);
        assert!(effects.iter().all(|e| e.proposed().is_some()));
        let document = planned(
            &tx,
            R::Document(dian_application::DocumentPath::new("note.md")?),
        )?;
        assert_eq!(
            document.expected(),
            Some(fs::read_to_string(root.join("note.md"))?.as_str())
        );
        assert_eq!(document.expected(), document.proposed());
        let catalog = TrashCatalog::parse(&planned_source(&tx, R::Catalog)?)?;
        let archive = planned_source(&tx, R::Archive(op))?;
        assert_eq!(
            catalog.items()[&op].archive_sha256,
            fingerprint(archive.as_bytes())
        );
        assert_eq!(catalog.items()[&op].status, TrashStatus::Removed);
        assert_eq!(
            RecycleTransaction::parse_journal(&tx.render_journal()?)?,
            tx
        );
        assert_eq!(
            tx.archive()?.documents()[&module].source(),
            document.expected().ok_or("source")?
        );
        assert!(!root.join(".dian/trash").exists());
        assert_eq!(
            GraphState::parse(&planned_source(&tx, R::Graph)?)?
                .graph()
                .occurrences
                .len(),
            1
        );
        Ok(())
    })
}
#[test]
fn global_recycle_and_restore_bind_new_catalog_status_without_overwriting_existing_content()
-> TestResult {
    use dian_application::{RecycleResource as R, RecycleTransaction, TrashCatalog, TrashStatus};
    with_workspace(|root, _, module| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let removal = OperationId::new();
        let tx = RecycleTransaction::prepare_removal(
            &view,
            removal,
            RecycleTarget::Module(module),
            None,
        )?;
        let archive = planned_source(&tx, R::Archive(removal))?;
        let catalog = planned_source(&tx, R::Catalog)?;
        let path = dian_application::DocumentPath::new("note.md")?;
        let deletion = planned(&tx, R::Document(path.clone()))?;
        assert!(deletion.expected().is_some());
        assert!(deletion.proposed().is_none());
        // Simulate the plan's resulting workspace; this helper is not the durable executor.
        fs::write(
            root.join(".dian/graph.json"),
            planned_source(&tx, R::Graph)?,
        )?;
        fs::remove_file(root.join("note.md"))?;
        let after = c.load_graph_workspace(view.documents())?;
        let restored = RecycleTransaction::prepare_restoration(
            &after,
            OperationId::new(),
            &archive,
            &catalog,
            &std::collections::BTreeMap::new(),
            None,
        )?;
        let content = planned(&restored, R::Document(path))?;
        assert_eq!(content.expected(), None);
        assert_eq!(content.proposed(), deletion.expected());
        assert_eq!(
            planned(&restored, R::Archive(removal))?.expected(),
            Some(archive.as_str())
        );
        let next_catalog = planned_source(&restored, R::Catalog)?;
        assert_eq!(
            TrashCatalog::parse(&next_catalog)?.items()[&removal].status,
            TrashStatus::Restored {
                operation: restored.operation()
            }
        );
        assert!(
            RecycleTransaction::prepare_restoration(
                &after,
                OperationId::new(),
                &archive,
                &next_catalog,
                &std::collections::BTreeMap::new(),
                None
            )
            .is_err()
        );
        assert_eq!(
            RecycleTransaction::parse_journal(&restored.render_journal()?)?,
            restored
        );
        let occupied = Document::new("new file".into(), "#aabbcc".parse()?);
        fs::write(root.join("note.md"), occupied.render()?)?;
        let occupied_view = c.load_graph_workspace(after.documents())?;
        assert!(
            RecycleTransaction::prepare_restoration(
                &occupied_view,
                OperationId::new(),
                &archive,
                &catalog,
                &std::collections::BTreeMap::new(),
                None
            )
            .is_err()
        );
        let alternate = dian_application::DocumentPath::new("recovered.md")?;
        let choice = RecycleTransaction::prepare_restoration(
            &occupied_view,
            OperationId::new(),
            &archive,
            &catalog,
            &std::collections::BTreeMap::new(),
            Some(&alternate),
        )?;
        assert_eq!(planned(&choice, R::Document(alternate))?.expected(), None);
        assert_eq!(
            fs::read_to_string(root.join("note.md"))?,
            occupied.render()?
        );
        Ok(())
    })
}
#[test]
fn restoring_local_structure_uses_current_shared_body_and_retains_unrelated_graph_edits()
-> TestResult {
    use dian_application::{RecycleResource as R, RecycleTransaction};
    with_workspace(|root, graph, module| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let occurrence = *graph.graph().occurrences.keys().next().ok_or("node")?;
        let op = OperationId::new();
        let removal = RecycleTransaction::prepare_removal(
            &view,
            op,
            RecycleTarget::Occurrence(occurrence),
            None,
        )?;
        let remaining = GraphState::parse(&planned_source(&removal, R::Graph)?)?;
        let canvas = *remaining.graph().canvases.keys().next().ok_or("canvas")?;
        let renamed = remaining.apply(GraphEdit::RenameCanvas {
            canvas,
            title: "keep intervening title".into(),
        })?;
        fs::write(root.join(".dian/graph.json"), renamed.render()?)?;
        let current_body = Document::edit_source(
            &fs::read_to_string(root.join("note.md"))?,
            "updated".into(),
            "#123456".parse()?,
            "current shared text".into(),
        )?;
        fs::write(root.join("note.md"), &current_body)?;
        let current = c.load_graph_workspace(view.documents())?;
        let restored = RecycleTransaction::prepare_restoration(
            &current,
            OperationId::new(),
            &planned_source(&removal, R::Archive(op))?,
            &planned_source(&removal, R::Catalog)?,
            &std::collections::BTreeMap::new(),
            None,
        )?;
        let guard = planned(
            &restored,
            R::Document(dian_application::DocumentPath::new("note.md")?),
        )?;
        assert_eq!(guard.expected(), Some(current_body.as_str()));
        assert_eq!(guard.expected(), guard.proposed());
        let state = GraphState::parse(&planned_source(&restored, R::Graph)?)?;
        assert_eq!(
            state.graph().canvases[&canvas].title,
            "keep intervening title"
        );
        assert_eq!(state.graph().occurrences.len(), 2);
        assert_eq!(
            Document::parse(guard.proposed().ok_or("source")?)?.id(),
            module
        );
        Ok(())
    })
}
#[test]
fn recycle_transaction_and_catalog_reject_foreign_routes_omitted_guards_and_reused_operations()
-> TestResult {
    use dian_application::{RecycleResource as R, RecycleTransaction, TrashCatalog};
    with_workspace(|root, graph, module| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let op = OperationId::new();
        let tx =
            RecycleTransaction::prepare_removal(&view, op, RecycleTarget::Module(module), None)?;
        let source = tx.render_journal()?;
        let (header, body) = source.split_once('\n').ok_or("envelope")?;
        let mut changed: serde_json::Value = serde_json::from_str(header)?;
        changed["workspace"] = serde_json::json!(WorkspaceId::new());
        assert!(RecycleTransaction::parse_journal(&format!("{changed}\n{body}")).is_err());
        let mut omitted: serde_json::Value = serde_json::from_str(body)?;
        omitted
            .as_object_mut()
            .ok_or("intent")?
            .remove("catalog_before");
        assert!(RecycleTransaction::parse_journal(&format!("{header}\n{omitted}")).is_err());
        let mut forged: serde_json::Value = serde_json::from_str(body)?;
        forged["effects"] = serde_json::json!([{"path":".dian/workspace.json","delete":true}]);
        assert!(RecycleTransaction::parse_journal(&format!("{header}\n{forged}")).is_err());
        let catalog = planned_source(&tx, R::Catalog)?;
        assert!(
            RecycleTransaction::prepare_removal(
                &view,
                op,
                RecycleTarget::Module(module),
                Some(&catalog)
            )
            .is_err()
        );
        let foreign = TrashCatalog::empty(WorkspaceId::new()).render()?;
        assert!(
            RecycleTransaction::prepare_removal(
                &view,
                OperationId::new(),
                RecycleTarget::Module(module),
                Some(&foreign)
            )
            .is_err()
        );
        let mut duplicate: serde_json::Value = serde_json::from_str(&catalog)?;
        let item = duplicate["items"][0].clone();
        duplicate["items"].as_array_mut().ok_or("items")?.push(item);
        assert!(TrashCatalog::parse(&duplicate.to_string()).is_err());
        duplicate["items"] = serde_json::json!([]);
        duplicate["schema"] = 99.into();
        assert!(TrashCatalog::parse(&duplicate.to_string()).is_err());
        assert_eq!(
            fs::read_to_string(root.join(".dian/graph.json"))?,
            graph.render()?
        );
        Ok(())
    })
}

#[test]
fn recycling_unreferenced_content_keeps_graph_bytes_and_rejects_recreated_module_identity()
-> TestResult {
    use dian_application::{RecycleResource as R, RecycleTransaction};
    with_workspace(|root, _, _| {
        let orphan = Document::new("library only".into(), "#123456".parse()?);
        fs::write(root.join("orphan.md"), orphan.render()?)?;
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let tx = RecycleTransaction::prepare_removal(
            &view,
            OperationId::new(),
            RecycleTarget::Module(orphan.id()),
            None,
        )?;
        let graph = planned(&tx, R::Graph)?;
        assert_eq!(graph.expected(), graph.proposed());
        let archive = tx.archive()?.render()?;
        let catalog = planned_source(&tx, R::Catalog)?;
        fs::rename(root.join("orphan.md"), root.join("renamed-orphan.md"))?;
        let renamed = c.load_graph_workspace(view.documents())?;
        let target = dian_application::DocumentPath::new("new-name.md")?;
        assert!(
            RecycleTransaction::prepare_restoration(
                &renamed,
                OperationId::new(),
                &archive,
                &catalog,
                &std::collections::BTreeMap::new(),
                Some(&target)
            )
            .is_err()
        );
        assert!(!root.join("new-name.md").exists());
        assert_eq!(
            fs::read_to_string(root.join("renamed-orphan.md"))?,
            orphan.render()?
        );
        Ok(())
    })
}

#[test]
fn tag_edit_admission_and_empty_text_queries_keep_exact_scope() -> TestResult {
    use dian_application::{TagMatch, TagQuery};
    use std::collections::BTreeSet;
    with_workspace(|root, graph, module| {
        let tag = TagId::new();
        let graph = graph.apply(GraphEdit::CreateTag(Tag {
            id: tag,
            title: "tag".into(),
            color: "#123456".parse()?,
        }))?;
        let mut doc = Document::parse(&fs::read_to_string(root.join("note.md"))?)?;
        let live = BlockId::new();
        let lost = BlockId::new();
        doc.body = format!("<!-- dian:block:{live} -->\nneedle\n");
        doc.front.dian.tags.insert(tag);
        let paragraph_tag = TagId::new();
        doc.front
            .dian
            .paragraph_tags
            .insert(lost, [paragraph_tag].into());
        fs::write(root.join("note.md"), doc.render()?)?;
        let absent = ModuleId::new();
        let canvas = *graph.graph().canvases.keys().next().ok_or("canvas")?;
        let mut raw = graph.graph().clone();
        let missing = node(canvas, absent);
        raw.occurrences.insert(missing.id, missing);
        fs::write(
            root.join(".dian/graph.json"),
            GraphState::new(raw)?.render()?,
        )?;
        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let edit = c.begin_edit(DocumentPath::new("note.md")?)?;
        let changed = view.tag_source(&edit, TagTarget::Paragraph(live), tag, true)?;
        assert!(Document::parse(&changed)?.front.dian.paragraph_tags[&live].contains(&tag));
        assert!(
            view.tag_source(&edit, TagTarget::Module, TagId::new(), true)
                .is_err()
        );
        view.tag_source(&edit, TagTarget::Module, TagId::new(), false)?;
        with_workspace(|other, _, _| {
            let mut foreign = Coordinator::new(HostFs::open(other)?);
            let edit = foreign.begin_edit(DocumentPath::new("note.md")?)?;
            assert!(
                view.tag_source(&edit, TagTarget::Module, tag, true)
                    .is_err()
            );
            Ok(())
        })?;
        let mut query = TagQuery {
            canvas: None,
            tags: BTreeSet::new(),
            mode: TagMatch::All,
            text: String::new(),
        };
        let all = view.query_tags(&query)?;
        assert_eq!(all.hits.len(), 4); // two module locations and two lost targets; no unselected live paragraph.
        assert!(all.missing_modules.contains(&absent));
        query.canvas = Some(canvas);
        assert!(view.query_tags(&query)?.missing_modules.contains(&absent));
        query.text = "共享正文".into();
        let title = view.query_tags(&query)?;
        assert_eq!(title.hits.len(), 4);
        assert!(title.hits.iter().all(|h| !h.missing));
        query.text = "needle".into();
        assert_eq!(view.query_tags(&query)?.hits.len(), 4);
        query.tags = [tag].into();
        query.text.clear();
        assert_eq!(view.query_tags(&query)?.hits.len(), 2);
        query.tags = [TagId::new()].into();
        query.text = "needle".into();
        assert!(view.query_tags(&query)?.hits.is_empty());
        query.tags.clear();
        query.text = "no match".into();
        assert!(view.query_tags(&query)?.hits.is_empty());
        query.tags = (0..64).map(|_| TagId::new()).collect();
        query.text = "x".repeat(1024);
        view.query_tags(&query)?;
        query.tags.insert(TagId::new());
        assert!(view.query_tags(&query).is_err());
        assert_eq!(fs::read_to_string(root.join("note.md"))?, doc.render()?);
        assert_eq!(module, doc.id());
        Ok(())
    })
}

#[test]
fn tag_search_projects_keyword_centered_excerpts_spans_and_matched_tags() -> TestResult {
    use dian_application::{TagMatch, TagQuery, TextSpan};
    use std::collections::BTreeSet;
    with_workspace(|root, graph, _module| {
        let tag_a = TagId::new();
        let tag_b = TagId::new();
        let graph = graph
            .apply(GraphEdit::CreateTag(Tag {
                id: tag_a,
                title: "A".into(),
                color: "#123456".parse()?,
            }))?
            .apply(GraphEdit::CreateTag(Tag {
                id: tag_b,
                title: "B".into(),
                color: "#654321".parse()?,
            }))?;
        fs::write(root.join(".dian/graph.json"), graph.render()?)?;
        let mut doc = Document::parse(&fs::read_to_string(root.join("note.md"))?)?;
        doc.front.dian.title = "Alpha标题🎉Beta İI".into();
        doc.front.dian.tags = [tag_a].into();
        let live = BlockId::new();
        let lost = BlockId::new();
        let pad_long = "甲".repeat(700);
        let pad_para = "字".repeat(40);
        doc.body = format!(
            "{pad_long}TailKeyword🌟End\n<!-- dian:block:{live} -->\n{pad_para}前置🎉关键词Middle{pad_para}\n"
        );
        doc.front.dian.paragraph_tags.insert(live, [tag_b].into());
        doc.front.dian.paragraph_tags.insert(lost, [tag_b].into());
        fs::write(root.join("note.md"), doc.render()?)?;

        let mut c = Coordinator::new(HostFs::open(root)?);
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;

        let slice_chars = |text: &str, span: &TextSpan| -> String {
            text.chars()
                .skip(span.start)
                .take(span.end - span.start)
                .collect()
        };

        // Long tail match -> keyword-centered cropped excerpt with valid Unicode char spans.
        let tail = view.query_tags(&TagQuery {
            canvas: None,
            tags: BTreeSet::new(),
            mode: TagMatch::All,
            text: "tailkeyword".into(),
        })?;
        assert_eq!(tail.hits.len(), 2);
        let module_hit = tail
            .hits
            .iter()
            .find(|h| h.paragraph.is_none())
            .ok_or("module hit")?;
        let ex = module_hit.excerpt.as_deref().ok_or("excerpt")?;
        assert!(ex.starts_with('…'));
        assert!(ex.chars().count() < 260);
        assert_eq!(
            module_hit
                .excerpt_spans
                .iter()
                .map(|s| slice_chars(ex, s))
                .collect::<Vec<_>>(),
            vec!["TailKeyword"]
        );
        assert!(module_hit.title_spans.is_empty());

        // CJK + multi-byte emoji highlight in paragraph hit.
        let para_query = view.query_tags(&TagQuery {
            canvas: None,
            tags: BTreeSet::new(),
            mode: TagMatch::All,
            text: "关键词".into(),
        })?;
        let para_hit = para_query
            .hits
            .iter()
            .find(|h| h.paragraph == Some(live))
            .ok_or("para hit")?;
        let p_ex = para_hit.excerpt.as_deref().ok_or("p excerpt")?;
        assert_eq!(
            para_hit
                .excerpt_spans
                .iter()
                .map(|s| slice_chars(p_ex, s))
                .collect::<Vec<_>>(),
            vec!["关键词"]
        );

        // Title-only hit highlights title_spans without false excerpt_spans.
        let title_query = view.query_tags(&TagQuery {
            canvas: None,
            tags: BTreeSet::new(),
            mode: TagMatch::All,
            text: "alpha标题🎉".into(),
        })?;
        let title_hit = title_query
            .hits
            .iter()
            .find(|h| h.paragraph.is_none())
            .ok_or("title hit")?;
        assert_eq!(
            title_hit
                .title_spans
                .iter()
                .map(|s| slice_chars(&doc.front.dian.title, s))
                .collect::<Vec<_>>(),
            vec!["Alpha标题🎉"]
        );
        assert!(title_hit.excerpt_spans.is_empty());

        // Both lowercase scalars of İ map to one original character.
        let dotted = view.query_tags(&TagQuery {
            canvas: None,
            tags: [tag_a].into(),
            mode: TagMatch::All,
            text: "i\u{307}i".into(),
        })?;
        assert!(dotted.hits.iter().any(|hit| {
            hit.paragraph.is_none()
                && hit.title_spans == vec![TextSpan { start: 13, end: 15 }]
                && hit.excerpt_spans.is_empty()
        }));

        // Tag-only query populates matched_tags and retains missing target diagnostics.
        let tag_only = view.query_tags(&TagQuery {
            canvas: None,
            tags: [tag_a, tag_b].into(),
            mode: TagMatch::Any,
            text: String::new(),
        })?;
        assert!(
            tag_only
                .hits
                .iter()
                .any(|h| h.paragraph.is_none() && h.matched_tags == vec![tag_a])
        );
        let mut expected_both = vec![tag_a, tag_b];
        expected_both.sort();
        assert!(
            tag_only
                .hits
                .iter()
                .any(|h| h.paragraph == Some(live) && h.matched_tags == expected_both)
        );
        assert!(
            tag_only
                .hits
                .iter()
                .any(|h| h.missing && h.paragraph == Some(lost) && h.excerpt.is_none())
        );
        Ok(())
    })
}

#[test]
fn tag_cloud_and_search_hit_budgets_admit_exact_limits_and_reject_growth() -> TestResult {
    use dian_application::{TagMatch, TagQuery};
    with_workspace(|root, graph, module| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let mut doc = Document::parse(&fs::read_to_string(root.join("note.md"))?)?;
        doc.front.dian.tags = (0..20000).map(|_| TagId::new()).collect();
        fs::write(root.join("note.md"), doc.render()?)?;
        let mut view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let query = TagQuery {
            canvas: None,
            tags: Default::default(),
            mode: TagMatch::All,
            text: String::new(),
        };
        assert_eq!(view.query_tags(&query)?.cloud.len(), 20000);
        doc.front.dian.tags.insert(TagId::new());
        fs::write(root.join("note.md"), doc.render()?)?;
        view = c.load_graph_workspace(view.documents())?;
        assert!(view.query_tags(&query).is_err());
        doc.front.dian.tags.clear();
        let tag = TagId::new();
        doc.front.dian.tags.insert(tag);
        for _ in 0..999 {
            let id = BlockId::new();
            doc.body
                .push_str(&format!("<!-- dian:block:{id} -->\ntext\n"));
            doc.front.dian.paragraph_tags.insert(id, [tag].into());
        }
        let mut raw = graph.graph().clone();
        let canvas = *raw.canvases.keys().next().ok_or("canvas")?;
        raw.occurrences.clear();
        for _ in 0..100 {
            let n = node(canvas, module);
            raw.occurrences.insert(n.id, n);
        }
        fs::write(
            root.join(".dian/graph.json"),
            GraphState::new(raw)?.render()?,
        )?;
        fs::write(root.join("note.md"), doc.render()?)?;
        view = c.load_graph_workspace(view.documents())?;
        let query = TagQuery {
            tags: [tag].into(),
            ..query
        };
        assert_eq!(view.query_tags(&query)?.hits.len(), 100000);
        let id = BlockId::new();
        doc.body
            .push_str(&format!("<!-- dian:block:{id} -->\nnext\n"));
        doc.front.dian.paragraph_tags.insert(id, [tag].into());
        fs::write(root.join("note.md"), doc.render()?)?;
        view = c.load_graph_workspace(view.documents())?;
        assert!(view.query_tags(&query).is_err());
        Ok(())
    })
}

use super::*;

struct SyncFailure {
    inner: Arc<MemoryPlatform>,
    path: Mutex<Option<String>>,
}
impl PlatformStorage for SyncFailure {
    fn perform(&self, request: String) -> Result<String, String> {
        let value: Value = serde_json::from_str(&request).map_err(|e| e.to_string())?;
        let mut path = self.path.lock().map_err(|_| "failure lock")?;
        if value["action"]["kind"] == "sync" && value["action"]["path"].as_str() == path.as_deref()
        {
            path.take();
            return Err("injected durable-sync interruption".into());
        }
        self.inner.perform(request)
    }
}

#[test]
fn interrupted_file_and_graph_publications_recover_then_retry_without_duplicate_identities()
-> TestResult {
    let GeometryRuntime {
        platform,
        runtime,
        canvas,
        ..
    } = geometry_runtime()?;
    drop(runtime);
    let fault = Arc::new(SyncFailure {
        inner: platform.clone(),
        path: Mutex::new(None),
    });
    let runtime = WorkspaceRuntime::new(fault.clone(), false)?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let point = prepare(&runtime, &scene, canvas, None)?;
    let operation = OperationId::new();
    let create = || {
        runtime.execute(json!({"schema":1,"operation":operation,"view":scene["view"],"command":{
        "kind":"create_module","value":{"module":point["module"],"title":"","body":"","color":point["color"]}
    }}).to_string())
    };
    *fault.path.lock().map_err(|_| "fault")? =
        Some(format!("{}.md", point["module"].as_str().ok_or("module")?));
    assert!(create().is_err());
    assert!(
        platform
            .files
            .lock()
            .map_err(|_| "files")?
            .contains_key(".dian/pending.jsonl")
    );
    assert_eq!(
        request(&runtime, None, "recover", Value::Null)?["kind"],
        "committed"
    );
    let replay: Value = serde_json::from_str(&create()?)?;
    assert_eq!(replay["result"]["replayed"], true);
    let scene = request(
        &runtime,
        scene["view"].as_str(),
        "rebind_documents",
        json!({"canvas":canvas}),
    )?;
    *fault.path.lock().map_err(|_| "fault")? = Some(".dian/graph.json".into());
    assert!(
        request(
            &runtime,
            scene["view"].as_str(),
            "points",
            json!({"kind":"place","prepared":point["prepared"]})
        )
        .is_err()
    );
    assert_eq!(
        request(&runtime, None, "recover", Value::Null)?["kind"],
        "committed"
    );
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let done = request(
        &runtime,
        scene["view"].as_str(),
        "points",
        json!({"kind":"place","prepared":point["prepared"]}),
    )?;
    assert_eq!(done["kind"], "committed");
    assert_eq!(done["replayed"], true);
    let files = platform.files.lock().map_err(|_| "files")?;
    assert!(!files.contains_key(".dian/pending.jsonl"));
    assert_eq!(files.keys().filter(|p| p.ends_with(".md")).count(), 2);
    let graph = dian_core::GraphState::parse(files.get(".dian/graph.json").ok_or("graph")?)?;
    assert_eq!(graph.graph().occurrences.len(), 3);
    Ok(())
}

#[test]
fn parent_and_timechain_disconnection_keep_nodes_and_allocate_a_real_segment() -> TestResult {
    for timeline in [false, true] {
        let GeometryRuntime {
            platform,
            runtime,
            canvas,
            occurrence,
        } = geometry_runtime()?;
        let source = platform
            .files
            .lock()
            .map_err(|_| "files")?
            .get(".dian/graph.json")
            .ok_or("graph")?
            .clone();
        let mut graph: dian_core::Graph = serde_json::from_str(&source)?;
        let other = *graph
            .occurrences
            .keys()
            .find(|id| **id != occurrence)
            .ok_or("other")?;
        if timeline {
            graph.canvases.get_mut(&canvas).ok_or("canvas")?.narrative =
                dian_core::Narrative::Timeline;
            let segment = dian_core::SegmentId::new();
            for node in graph.occurrences.values_mut() {
                node.date = Some(dian_core::EventDate::new("2026-11-15", None)?);
                node.segment = Some(segment);
                node.order = u64::from(node.id == other);
            }
        } else {
            graph.occurrences.get_mut(&other).ok_or("other")?.parent = Some(occurrence);
        }
        let state = dian_core::GraphState::new(graph)?;
        platform
            .files
            .lock()
            .map_err(|_| "files")?
            .insert(".dian/graph.json".into(), state.render()?);
        let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
        request(
            &runtime,
            scene["view"].as_str(),
            "points",
            json!({"kind":"disconnect","connection":{
                "kind":if timeline {"time"} else {"parent"},"from":occurrence,"to":other
            }}),
        )?;
        let graph = dian_core::GraphState::parse(
            platform
                .files
                .lock()
                .map_err(|_| "files")?
                .get(".dian/graph.json")
                .ok_or("graph")?,
        )?;
        assert_eq!(graph.graph().occurrences.len(), 2);
        assert!(graph.graph().node(other)?.parent.is_none());
        if timeline {
            assert_ne!(
                graph.graph().node(other)?.segment,
                graph.graph().node(occurrence)?.segment
            );
        }
    }
    Ok(())
}

fn prepare(
    runtime: &WorkspaceRuntime,
    scene: &Value,
    canvas: CanvasId,
    parent: Option<OccurrenceId>,
) -> Result<Value, Box<dyn std::error::Error>> {
    request(
        runtime,
        scene["view"].as_str(),
        "points",
        json!({"kind":"prepare","canvas":canvas,"parent":parent,
        "x":400.0,"y":100.0,"geometry":{"shape":"circle","width":160.0,"height":160.0},"color":"#ABCDEF","date":null}),
    )
}
fn create(
    runtime: &WorkspaceRuntime,
    scene: &Value,
    point: &Value,
) -> Result<Value, Box<dyn std::error::Error>> {
    request(
        runtime,
        scene["view"].as_str(),
        "create_module",
        json!({"module":point["module"],"title":"","body":"","color":point["color"]}),
    )
}

#[test]
fn point_preparation_is_read_only_and_document_and_graph_are_separate_guarded_transactions()
-> TestResult {
    let GeometryRuntime {
        platform,
        runtime,
        canvas,
        occurrence,
    } = geometry_runtime()?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let before = platform.files.lock().map_err(|_| "files")?.clone();
    let point = prepare(&runtime, &scene, canvas, Some(occurrence))?;
    assert_eq!(point["color"], "#123456");
    assert_eq!(*platform.files.lock().map_err(|_| "files")?, before);
    let mut tampered = point.clone();
    tampered["color"] = json!("#abcdef");
    assert!(create(&runtime, &scene, &tampered).is_err());
    assert_eq!(*platform.files.lock().map_err(|_| "files")?, before);
    assert!(
        request(
            &runtime,
            scene["view"].as_str(),
            "points",
            json!({"kind":"place","prepared":point["prepared"]})
        )
        .is_err()
    );
    assert_eq!(create(&runtime, &scene, &point)?["kind"], "committed");
    let path = format!("{}.md", point["module"].as_str().ok_or("module")?);
    assert!(
        platform
            .files
            .lock()
            .map_err(|_| "files")?
            .contains_key(&path)
    );
    assert_eq!(
        platform
            .files
            .lock()
            .map_err(|_| "files")?
            .get(".dian/graph.json"),
        before.get(".dian/graph.json")
    );
    // Reference admission needs an actual refreshed document snapshot.
    assert!(
        request(
            &runtime,
            scene["view"].as_str(),
            "points",
            json!({"kind":"place","prepared":point["prepared"]})
        )
        .is_err()
    );
    let scene = request(
        &runtime,
        scene["view"].as_str(),
        "rebind_documents",
        json!({"canvas":canvas}),
    )?;
    let result = request(
        &runtime,
        scene["view"].as_str(),
        "points",
        json!({"kind":"place","prepared":point["prepared"]}),
    )?;
    assert_eq!(result["kind"], "committed");
    let after = platform.files.lock().map_err(|_| "files")?.clone();
    let again = request(
        &runtime,
        scene["view"].as_str(),
        "points",
        json!({"kind":"place","prepared":point["prepared"]}),
    )?;
    assert_eq!(result, again);
    assert_eq!(*platform.files.lock().map_err(|_| "files")?, after);
    let graph = dian_core::GraphState::parse(after.get(".dian/graph.json").ok_or("graph")?)?;
    assert_eq!(graph.graph().occurrences.len(), 3);
    let node = graph
        .graph()
        .node(point["occurrence"].as_str().ok_or("occurrence")?.parse()?)?;
    assert_eq!(node.parent, Some(occurrence));
    assert_eq!((node.x, node.y), (330.0, 62.0));
    Ok(())
}

#[test]
fn historical_creation_replay_never_revives_retired_empty_file_cleanup_proof() -> TestResult {
    let GeometryRuntime {
        platform,
        runtime,
        canvas,
        ..
    } = geometry_runtime()?;
    let mut scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let point = prepare(&runtime, &scene, canvas, None)?;
    let operation = OperationId::new();
    let create = |view: &Value| {
        runtime.execute(json!({"schema":1,"operation":operation,"view":view["view"],"command":{
        "kind":"create_module","value":{"module":point["module"],"title":"","body":"","color":point["color"]}
    }}).to_string())
    };
    create(&scene)?;
    scene = request(
        &runtime,
        scene["view"].as_str(),
        "rebind_documents",
        json!({"canvas":canvas}),
    )?;
    request(
        &runtime,
        scene["view"].as_str(),
        "points",
        json!({"kind":"place","prepared":point["prepared"]}),
    )?;
    let path = format!("{}.md", point["module"].as_str().ok_or("module")?);
    let original = platform
        .files
        .lock()
        .map_err(|_| "files")?
        .get(&path)
        .ok_or("document")?
        .clone();
    for body in ["user edited this file", ""] {
        scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
        let editor = request(
            &runtime,
            scene["view"].as_str(),
            "begin_edit",
            json!({"module":point["module"]}),
        )?;
        request(
            &runtime,
            scene["view"].as_str(),
            "save_edit",
            json!({"edit":editor["edit"],"title":"","body":body,"color":point["color"]}),
        )?;
    }
    assert_eq!(
        platform.files.lock().map_err(|_| "files")?.get(&path),
        Some(&original)
    );
    scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let replay: Value = serde_json::from_str(&create(&scene)?)?;
    assert_eq!(replay["result"]["replayed"], true);
    // A later quick-create proposal may replace the ephemeral record. Neither a replay
    // nor a fresh no-op publication may reclassify an observed existing file as new.
    prepare(&runtime, &scene, canvas, None)?;
    super::request(
        &runtime,
        scene["view"].as_str(),
        "create_module",
        json!({
            "module":point["module"],"title":"","body":"","color":point["color"]
        }),
    )?;
    scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    request(
        &runtime,
        scene["view"].as_str(),
        "history",
        json!({"redo":false}),
    )?;
    let files = platform.files.lock().map_err(|_| "files")?;
    assert_eq!(files.get(&path), Some(&original));
    let graph = dian_core::GraphState::parse(files.get(".dian/graph.json").ok_or("graph")?)?;
    assert!(
        !graph
            .graph()
            .occurrences
            .contains_key(&point["occurrence"].as_str().ok_or("id")?.parse()?)
    );
    Ok(())
}

#[test]
fn existing_directed_links_are_read_only_reverse_links_survive_and_disconnection_is_local()
-> TestResult {
    let GeometryRuntime {
        platform,
        runtime,
        canvas,
        occurrence,
    } = geometry_runtime()?;
    let mut scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let graph: dian_core::Graph = serde_json::from_value(scene["graph"].clone())?;
    let other = *graph
        .occurrences
        .keys()
        .find(|id| **id != occurrence)
        .ok_or("other")?;
    let link = |scene: &Value, from, to| {
        request(
            &runtime,
            scene["view"].as_str(),
            "points",
            json!({"kind":"link","from":from,"to":to}),
        )
    };
    assert!(link(&scene, occurrence, occurrence).is_err());
    let first = link(&scene, occurrence, other)?;
    assert_eq!(first["result"]["kind"], "committed");
    scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let before = platform.files.lock().map_err(|_| "files")?.clone();
    let duplicate = link(&scene, occurrence, other)?;
    assert_eq!(duplicate["kind"], "existing_relation");
    assert_eq!(duplicate["edge"], first["edge"]);
    assert_eq!(*platform.files.lock().map_err(|_| "files")?, before);
    link(&scene, other, occurrence)?;
    scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    request(
        &runtime,
        scene["view"].as_str(),
        "points",
        json!({"kind":"disconnect","connection":{"kind":"relation","edge":first["edge"]}}),
    )?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let graph: dian_core::Graph = serde_json::from_value(scene["graph"].clone())?;
    assert_eq!(graph.occurrences.len(), 2);
    assert_eq!(graph.relationships.len(), 1);
    let edge = graph.relationships.values().next().ok_or("reverse")?;
    assert_eq!((edge.from, edge.to), (other, occurrence));
    Ok(())
}

#[test]
fn external_graph_change_never_attaches_a_point_and_keeps_created_file_for_recovery() -> TestResult
{
    let GeometryRuntime {
        platform,
        runtime,
        canvas,
        ..
    } = geometry_runtime()?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let point = prepare(&runtime, &scene, canvas, None)?;
    create(&runtime, &scene, &point)?;
    let scene = request(
        &runtime,
        scene["view"].as_str(),
        "rebind_documents",
        json!({"canvas":canvas}),
    )?;
    let external = platform
        .files
        .lock()
        .map_err(|_| "files")?
        .get(".dian/graph.json")
        .ok_or("graph")?
        .replace("图", "外部");
    assert!(external.contains("外部"));
    platform
        .files
        .lock()
        .map_err(|_| "files")?
        .insert(".dian/graph.json".into(), external.clone());
    let result = request(
        &runtime,
        scene["view"].as_str(),
        "points",
        json!({"kind":"place","prepared":point["prepared"]}),
    )?;
    assert_eq!(result["kind"], "pending_conflict");
    let files = platform.files.lock().map_err(|_| "files")?;
    assert_eq!(files.get(".dian/graph.json"), Some(&external));
    assert!(files.contains_key(&format!("{}.md", point["module"].as_str().ok_or("module")?)));
    Ok(())
}

#[test]
fn point_placement_with_pushed_neighbors_history_undoes_and_redoes_in_one_step() -> TestResult {
    let GeometryRuntime {
        platform,
        runtime,
        canvas,
        occurrence,
    } = geometry_runtime()?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let point = prepare(&runtime, &scene, canvas, None)?;
    let point_id: OccurrenceId = point["occurrence"].as_str().ok_or("id")?.parse()?;
    create(&runtime, &scene, &point)?;
    let scene = request(
        &runtime,
        scene["view"].as_str(),
        "rebind_documents",
        json!({"canvas":canvas}),
    )?;
    assert!(
        request(
            &runtime,
            scene["view"].as_str(),
            "points",
            json!({
                "kind":"place",
                "prepared":point["prepared"],
                "layout":[{"occurrence":point_id,"x":0.0,"y":0.0,"pinned":false}]
            })
        )
        .is_err()
    );
    request(
        &runtime,
        scene["view"].as_str(),
        "points",
        json!({
            "kind":"place",
            "prepared":point["prepared"],
            "layout":[{"occurrence":occurrence,"x":240.0,"y":-20.0,"pinned":true}]
        }),
    )?;
    let loaded = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(loaded["history"]["undo"], 1);
    assert_eq!(
        loaded["graph"]["occurrences"][occurrence.to_string()]["x"],
        240.0
    );
    let path = format!("{}.md", point["module"].as_str().ok_or("module")?);
    assert!(
        platform
            .files
            .lock()
            .map_err(|_| "files")?
            .contains_key(&path)
    );
    request(
        &runtime,
        loaded["view"].as_str(),
        "history",
        json!({"redo":false}),
    )?;
    let undone = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(undone["history"]["undo"], 0);
    assert_eq!(undone["history"]["redo"], 1);
    assert_eq!(
        undone["graph"]["occurrences"][occurrence.to_string()]["x"],
        12.0
    );
    assert!(
        !platform
            .files
            .lock()
            .map_err(|_| "files")?
            .contains_key(&path)
    );
    request(
        &runtime,
        undone["view"].as_str(),
        "history",
        json!({"redo":true}),
    )?;
    let redone = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(
        redone["graph"]["occurrences"][occurrence.to_string()]["x"],
        240.0
    );
    assert!(
        platform
            .files
            .lock()
            .map_err(|_| "files")?
            .contains_key(&path)
    );
    Ok(())
}

#[test]
fn history_undo_created_point_with_companion_stops_at_recycle_conflict() -> TestResult {
    let GeometryRuntime {
        platform,
        runtime,
        canvas,
        occurrence,
    } = geometry_runtime()?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let point = prepare(&runtime, &scene, canvas, None)?;
    create(&runtime, &scene, &point)?;
    let scene = request(
        &runtime,
        scene["view"].as_str(),
        "rebind_documents",
        json!({"canvas":canvas}),
    )?;
    request(
        &runtime,
        scene["view"].as_str(),
        "points",
        json!({
            "kind":"place",
            "prepared":point["prepared"],
            "layout":[{"occurrence":occurrence,"x":240.0,"y":-20.0,"pinned":true}]
        }),
    )?;
    let loaded = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(loaded["history"]["undo"], 1);
    assert_eq!(
        loaded["graph"]["occurrences"][occurrence.to_string()]["x"],
        240.0
    );
    let path = format!("{}.md", point["module"].as_str().ok_or("module")?);
    let (graph_before, edited_source) = {
        let mut files = platform.files.lock().map_err(|_| "files")?;
        let mut doc = dian_core::Document::parse(files.get(&path).ok_or("created point")?)?;
        doc.body = "external edit after the displayed snapshot\n".into();
        let edited = doc.render()?;
        files.insert(path.clone(), edited.clone());
        (files[".dian/graph.json"].clone(), edited)
    };

    let history = request(
        &runtime,
        loaded["view"].as_str(),
        "history",
        json!({"redo":false}),
    )?;
    assert_eq!(history["kind"], "history_result");
    assert_eq!(history["result"]["kind"], "pending_conflict");
    assert_eq!(history["result"]["target"], "recycle");
    assert_eq!(history["history"]["undo"], 0);
    assert_eq!(history["history"]["redo"], 0);
    let files = platform.files.lock().map_err(|_| "files")?;
    assert!(matches!(
        dian_application::TransactionRecord::parse_journal(&files[".dian/pending.jsonl"])?,
        dian_application::TransactionRecord::Recycle(_)
    ));
    assert_eq!(files.get(".dian/graph.json"), Some(&graph_before));
    assert_eq!(files.get(&path), Some(&edited_source));
    Ok(())
}

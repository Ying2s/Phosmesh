use super::*;
use dian_core::{FreeLineId, GraphState, LINE_GRAPH_SCHEMA, NodeGeometry, NodeShape};

#[test]
fn line_upgrade_has_a_separate_receipt_and_first_line_is_undoable() -> TestResult {
    let GeometryRuntime {
        platform,
        runtime,
        canvas,
        occurrence,
    } = geometry_runtime()?;
    let other_canvas = CanvasId::new();
    let fixture = {
        let mut files = platform.files.lock().map_err(|_| "files")?;
        let legacy = GraphState::parse(files.get(".dian/graph.json").ok_or("graph")?)?;
        let geometry = NodeGeometry::new(NodeShape::Circle, 160., 160.)?;
        let choices = legacy
            .graph()
            .occurrences
            .keys()
            .map(|id| (*id, geometry))
            .collect();
        let graph = legacy
            .with_geometry(&choices)?
            .with_multitrack(&Default::default(), &Default::default())?
            .apply(dian_core::GraphEdit::CreateCanvas(dian_core::Canvas {
                id: other_canvas,
                title: "Other mindmap".into(),
                narrative: dian_core::Narrative::Mindmap,
                owner: None,
                direction: None,
            }))?;
        let from = *graph
            .graph()
            .occurrences
            .keys()
            .find(|id| **id != occurrence)
            .ok_or("node")?;
        files.insert(".dian/graph.json".into(), graph.render()?);
        from
    };
    let load = || request(&runtime, None, "load", json!({"canvas":canvas}));
    let scene = load()?;
    let linked = request(
        &runtime,
        scene["view"].as_str(),
        "points",
        json!({"kind":"link","from":fixture,"to":occurrence}),
    )?;
    let scene = load()?;
    assert_eq!(scene["history"]["undo"], 1);
    let before = platform
        .files
        .lock()
        .map_err(|_| "files")?
        .get(".dian/graph.json")
        .ok_or("graph")?
        .clone();
    let line = FreeLineId::new();
    let free = json!({"kind":"line","value":{"kind":"add_free","value":{
        "id":line,"canvas":canvas,"start":{"x":10,"y":20},"end":{"x":40,"y":50}}}});
    assert!(
        request(
            &runtime,
            scene["view"].as_str(),
            "graph",
            json!({"create":false,"edits":[&free]})
        )
        .is_err()
    );
    assert!(
        request(
            &runtime,
            scene["view"].as_str(),
            "upgrade_lines",
            json!({"canvas":CanvasId::new()})
        )
        .is_err()
    );
    assert_eq!(
        platform
            .files
            .lock()
            .map_err(|_| "files")?
            .get(".dian/graph.json"),
        Some(&before)
    );
    let upgraded = request(
        &runtime,
        scene["view"].as_str(),
        "upgrade_lines",
        json!({"canvas":canvas}),
    )?;
    assert_eq!(upgraded["kind"], "scene");
    assert_eq!(upgraded["graph"]["schema"], LINE_GRAPH_SCHEMA);
    assert_eq!(upgraded["history"]["undo"], 0);
    let mut redirected = free.clone();
    redirected["value"]["value"]["canvas"] = json!(other_canvas);
    assert!(
        request(
            &runtime,
            upgraded["view"].as_str(),
            "graph",
            json!({"create":false,"edits":[redirected]}),
        )
        .is_err()
    );
    assert_eq!(
        upgraded["graph"]["occurrences"],
        scene["graph"]["occurrences"]
    );
    assert!(
        request(
            &runtime,
            scene["view"].as_str(),
            "graph",
            json!({"create":false,"edits":[&free]})
        )
        .is_err()
    );
    let curve = json!({"kind":"line","value":{"kind":"set_curve","value":{
        "edge":linked["edge"],"canvas":canvas,"points":[{"ratio":0.5,"perpendicular_offset":100}]}}});
    let committed = request(
        &runtime,
        upgraded["view"].as_str(),
        "graph",
        json!({"create":false,"edits":[curve]}),
    )?;
    assert_eq!(committed["kind"], "committed");
    let scene = load()?;
    assert_eq!(scene["history"]["undo"], 1);
    assert_eq!(
        scene["canvas_view"]["relationship_curves"][linked["edge"].as_str().ok_or("edge")?][0]["ratio"],
        0.5
    );
    assert_eq!(
        request(
            &runtime,
            scene["view"].as_str(),
            "history",
            json!({"redo":false})
        )?["result"]["kind"],
        "committed"
    );
    let scene = load()?;
    assert_eq!(scene["graph"]["schema"], LINE_GRAPH_SCHEMA);
    assert_eq!(scene["graph"]["relationship_curves"], json!({}));
    assert_eq!(
        request(
            &runtime,
            scene["view"].as_str(),
            "history",
            json!({"redo":true})
        )?["result"]["kind"],
        "committed"
    );
    let scene = load()?;
    assert_eq!(
        request(
            &runtime,
            scene["view"].as_str(),
            "graph",
            json!({"create":false,"edits":[free]})
        )?["kind"],
        "committed"
    );
    let reopened = WorkspaceRuntime::new(platform, false)?;
    let scene = request(&reopened, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(scene["canvas_view"]["free_lines"][0]["id"], json!(line));
    assert_eq!(scene["history"]["undo"], 0);
    let anchors = request(
        &reopened,
        scene["view"].as_str(),
        "upgrade_lines",
        json!({"canvas":canvas,"anchors":true}),
    )?;
    assert_eq!(anchors["graph"]["schema"], dian_core::ANCHOR_GRAPH_SCHEMA);
    assert_eq!(
        anchors["graph"]["relationship_curves"],
        scene["graph"]["relationship_curves"]
    );
    assert_eq!(anchors["graph"]["free_lines"], scene["graph"]["free_lines"]);
    let edit = json!({"create":false,"edits":[{"kind":"line","value":{"kind":"set_anchors","value":{
        "canvas":canvas,"edge":linked["edge"],"anchors":[270,null]}}}]});
    assert!(request(&reopened, scene["view"].as_str(), "graph", edit.clone()).is_err());
    let saved = request(&reopened, anchors["view"].as_str(), "graph", edit)?;
    assert_eq!(saved["kind"], "committed");
    let after = request(&reopened, None, "load", json!({"canvas":canvas}))?;
    let edge = linked["edge"].as_str().ok_or("edge")?;
    assert_eq!(
        after["canvas_view"]["relationship_anchors"][edge],
        json!([270, null])
    );
    assert_eq!(after["history"]["undo"], 1);
    request(
        &reopened,
        after["view"].as_str(),
        "history",
        json!({"redo":false}),
    )?;
    let undone = request(&reopened, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(undone["graph"], anchors["graph"]);
    let shared = request(
        &reopened,
        undone["view"].as_str(),
        "upgrade_relations",
        json!({"canvas":canvas}),
    )?;
    assert_eq!(shared["graph"]["schema"], dian_core::SHARED_GRAPH_SCHEMA);
    assert_eq!(shared["graph"]["relation_bindings"][edge], edge);
    assert_eq!(shared["history"]["undo"], 0);
    let rename = json!({"create":false,"edits":[{"kind":"rename_relation","value":{"edge":edge,"name":"引用"}}]});
    assert!(request(&reopened, undone["view"].as_str(), "graph", rename.clone()).is_err());
    assert_eq!(
        request(&reopened, shared["view"].as_str(), "graph", rename)?["kind"],
        "committed"
    );
    let named = request(&reopened, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(named["graph"]["shared_relations"][edge]["name"], "引用");
    request(
        &reopened,
        named["view"].as_str(),
        "history",
        json!({"redo":false}),
    )?;
    let restored = request(&reopened, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(restored["graph"], shared["graph"]);
    let upgraded = request(
        &reopened,
        restored["view"].as_str(),
        "upgrade_relations",
        json!({"canvas":canvas,"presets":true}),
    )?;
    assert_eq!(
        upgraded["graph"]["schema"],
        dian_core::SEMANTIC_GRAPH_SCHEMA
    );
    let link = json!({"kind":"link","from":fixture,"to":occurrence,"preset":"weak"});
    let created = request(&reopened, upgraded["view"].as_str(), "points", link.clone())?;
    let updated = request(&reopened, None, "load", json!({"canvas":canvas}))?;
    let weak = created["edge"].as_str().ok_or("missing weak edge")?;
    assert_eq!(updated["graph"]["shared_relations"][weak]["preset"], "weak");
    let duplicate = request(&reopened, updated["view"].as_str(), "points", link)?;
    assert_eq!(duplicate, json!({"kind":"existing_relation","edge":weak}));
    Ok(())
}

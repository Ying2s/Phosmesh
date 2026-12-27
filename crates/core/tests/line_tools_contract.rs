use dian_core::*;

type TestResult = std::result::Result<(), Box<dyn std::error::Error>>;

struct Fixture {
    graph: GraphState,
    main: CanvasId,
    child: CanvasId,
    owner: OccurrenceId,
    edge: EdgeId,
}

fn fixture() -> dian_core::Result<Fixture> {
    let main = CanvasId::new();
    let child = CanvasId::new();
    let owner = OccurrenceId::new();
    let from = OccurrenceId::new();
    let to = OccurrenceId::new();
    let edge = EdgeId::new();
    let mut graph = Graph {
        schema: MULTITRACK_GRAPH_SCHEMA,
        ..Graph::default()
    };
    for (id, owner) in [(main, None), (child, Some(owner))] {
        graph.canvases.insert(
            id,
            Canvas {
                id,
                owner,
                title: "导图".into(),
                narrative: Narrative::Mindmap,
                direction: None,
            },
        );
    }
    for (id, canvas, parent, x) in [
        (owner, main, None, 0.),
        (from, child, None, 0.),
        (to, child, Some(from), 500.),
    ] {
        graph.occurrences.insert(
            id,
            Occurrence {
                id,
                canvas,
                parent,
                x,
                y: 0.,
                module: ModuleId::new(),
                pinned: false,
                collapsed: false,
                hide_subcanvas: false,
                date: None,
                segment: None,
                order: 0,
                shape: Some(NodeShape::Circle),
                width: Some(160.),
                height: Some(160.),
                track: None,
                schedule: Some(ScheduleStatus::Normal),
            },
        );
    }
    graph
        .relationships
        .insert(edge, Relationship { id: edge, from, to });
    Ok(Fixture {
        graph: GraphState::new(graph)?,
        main,
        child,
        owner,
        edge,
    })
}

fn point(ratio: f64, perpendicular_offset: f64) -> CurvePoint {
    CurvePoint {
        ratio,
        perpendicular_offset,
    }
}

fn free_line(canvas: CanvasId) -> FreeLine {
    FreeLine {
        canvas,
        id: FreeLineId::new(),
        start: LinePoint { x: -50., y: 15. },
        end: LinePoint { x: 300., y: 90. },
    }
}

#[test]
fn versioned_line_maps_round_trip_and_reject_unknown_or_illegal_inputs() -> TestResult {
    let Fixture {
        graph,
        main,
        child,
        edge,
        ..
    } = fixture()?;
    let old = graph.render()?;
    let mut with_unknown_field: serde_json::Value = serde_json::from_str(&old)?;
    with_unknown_field["free_lines"] = serde_json::json!({});
    assert!(GraphState::parse(&with_unknown_field.to_string()).is_err());
    assert_eq!(GraphState::parse(&old)?.render()?, old);
    assert!(!old.contains("relationship_curves"));
    let line = free_line(child);
    assert!(
        graph
            .apply(GraphEdit::Line(LineEdit::AddFree(line)))
            .is_err()
    );
    let upgraded = graph.with_line_tools()?;
    let exact_limit: Vec<_> = (1..=16).map(|i| point(f64::from(i) / 20., 30.)).collect();
    let set_curve = |canvas, points| {
        GraphEdit::Line(LineEdit::SetCurve {
            canvas,
            edge,
            points,
        })
    };
    let with_lines = upgraded
        .apply(set_curve(child, exact_limit.clone()))?
        .apply(GraphEdit::Line(LineEdit::AddFree(line)))?;
    assert_eq!(with_lines.graph().occurrences, graph.graph().occurrences);
    assert_eq!(
        with_lines.graph().relationships,
        graph.graph().relationships
    );
    assert_eq!(with_lines.graph().schema, LINE_GRAPH_SCHEMA);
    let encoded = with_lines.render()?;
    assert_eq!(GraphState::parse(&encoded)?.render()?, encoded);
    let mut missing_map: serde_json::Value = serde_json::from_str(&encoded)?;
    missing_map
        .as_object_mut()
        .ok_or("graph object")?
        .remove("relationship_curves");
    assert!(GraphState::parse(&missing_map.to_string()).is_err());
    assert!(
        with_lines
            .apply(GraphEdit::Line(LineEdit::AddFree(line)))
            .is_err()
    );
    assert!(
        with_lines
            .apply(set_curve(main, exact_limit.clone()))
            .is_err()
    );
    assert!(
        with_lines
            .apply(set_curve(
                child,
                [exact_limit, vec![point(0.9, 3.)]].concat()
            ))
            .is_err()
    );
    assert!(
        with_lines
            .apply(set_curve(child, vec![point(0.4, 0.), point(0.3, 0.)]))
            .is_err()
    );
    assert!(
        with_lines
            .apply(set_curve(child, vec![point(f64::NAN, 0.)]))
            .is_err()
    );
    assert!(
        with_lines
            .apply(set_curve(child, vec![point(0.5, f64::INFINITY)]))
            .is_err()
    );
    for point in [
        LinePoint {
            x: f64::INFINITY,
            y: 0.,
        },
        LinePoint {
            x: MAX_NODE_COORDINATE + 1.,
            y: 0.,
        },
        line.start,
    ] {
        assert!(
            with_lines
                .apply(GraphEdit::Line(LineEdit::MoveFree {
                    canvas: child,
                    id: line.id,
                    end: LineEnd::End,
                    point,
                }))
                .is_err()
        );
    }
    let moved = with_lines.apply(GraphEdit::Line(LineEdit::MoveFree {
        canvas: child,
        id: line.id,
        end: LineEnd::End,
        point: LinePoint { x: 120., y: 500. },
    }))?;
    let delta = GraphDelta::between(&with_lines, &moved)?;
    assert_eq!(delta.apply(&moved, true)?.render()?, encoded);
    assert_eq!(delta.apply(&with_lines, false)?.render()?, moved.render()?);
    assert!(delta.apply(&with_lines, true).is_err());
    let cleared = with_lines.apply(set_curve(child, vec![]))?;
    assert!(!cleared.graph().relationship_curves.contains_key(&edge));
    Ok(())
}

#[test]
fn canvas_recycle_and_association_undo_keep_line_geometry() -> TestResult {
    let Fixture {
        graph,
        main,
        child,
        edge,
        owner,
    } = fixture()?;
    let legacy_recycle = GraphRecyclePlan::new(&graph, RecycleTarget::Occurrence(owner))?;
    let graph = graph
        .with_line_tools()?
        .apply(GraphEdit::Line(LineEdit::SetCurve {
            canvas: child,
            edge,
            points: vec![point(0.5, 90.)],
        }))?;
    let line = free_line(child);
    let keep = free_line(main);
    let graph = graph
        .apply(GraphEdit::Line(LineEdit::AddFree(line)))?
        .apply(GraphEdit::Line(LineEdit::AddFree(keep)))?;
    let view = graph.canvas_view(child)?;
    assert_eq!(view.free_lines, vec![line]);
    assert_eq!(view.relationship_curves[&edge], vec![point(0.5, 90.)]);
    assert_eq!(view.parents.len(), 1);
    let removed = graph.apply(GraphEdit::RemoveRelationship { edge })?;
    assert!(removed.graph().relationship_curves.is_empty());
    let undone = GraphDelta::between(&graph, &removed)?.apply(&removed, true)?;
    assert_eq!(undone.render()?, graph.render()?);
    let plan = GraphRecyclePlan::new(&graph, RecycleTarget::Occurrence(owner))?;
    assert_eq!(plan.impact().free_lines.len(), 1);
    assert!(plan.remaining().graph().free_lines.contains_key(&keep.id));
    assert!(plan.remaining().graph().relationship_curves.is_empty());
    let plan = GraphRecyclePlan::parse(&plan.render()?)?;
    assert_eq!(
        plan.restore_into(plan.remaining(), &Default::default())?
            .render()?,
        graph.render()?
    );
    let after_legacy = legacy_recycle.remaining().with_line_tools()?;
    let restored = legacy_recycle.restore_into(&after_legacy, &Default::default())?;
    assert!(restored.graph().relationships.contains_key(&edge));
    assert!(restored.graph().relationship_curves.is_empty());
    Ok(())
}

#[test]
fn anchors_are_versioned_guarded_and_reversible() -> TestResult {
    let Fixture {
        graph,
        edge,
        child,
        main,
        owner,
    } = fixture()?;
    let set = |canvas, anchors| {
        GraphEdit::Line(LineEdit::SetAnchors {
            canvas,
            edge,
            anchors,
        })
    };
    let legacy = graph
        .with_line_tools()?
        .apply(GraphEdit::Line(LineEdit::SetCurve {
            canvas: child,
            edge,
            points: vec![point(0.5, 20.)],
        }))?;
    let angles = [Some(0), Some(359)];
    assert!(legacy.apply(set(child, angles)).is_err());
    assert!(!legacy.render()?.contains("relationship_anchors"));
    let current = legacy.with_edge_anchors()?;
    assert_eq!(
        graph.with_edge_anchors()?,
        graph.with_line_tools()?.with_edge_anchors()?
    );
    assert!(current.with_edge_anchors().is_err());
    assert!(current.apply(set(main, angles)).is_err());
    assert!(current.apply(set(child, [Some(360), None])).is_err());
    let saved = current.apply(set(child, angles))?;
    let source = saved.render()?;
    assert_eq!(GraphState::parse(&source)?, saved);
    assert_eq!(
        saved.canvas_view(child)?.relationship_anchors[&edge],
        angles
    );
    assert!(saved.canvas_view(main)?.relationship_anchors.is_empty());
    assert_eq!(
        saved.graph().relationship_curves,
        legacy.graph().relationship_curves
    );
    assert_eq!(saved.apply(set(child, [None, None]))?, current);
    let removed = saved.apply(GraphEdit::RemoveRelationship { edge })?;
    assert!(removed.graph().relationship_anchors.is_empty());
    assert_eq!(
        GraphDelta::between(&saved, &removed)?.apply(&removed, true)?,
        saved
    );
    let plan = GraphRecyclePlan::new(&saved, RecycleTarget::Occurrence(owner))?;
    let plan = GraphRecyclePlan::parse(&plan.render()?)?;
    assert!(plan.remaining().graph().relationship_anchors.is_empty());
    assert_eq!(
        plan.restore_into(plan.remaining(), &Default::default())?
            .render()?,
        source
    );
    Ok(())
}

#[test]
fn invalid_anchor_maps_do_not_load() -> TestResult {
    let Fixture { graph, edge, .. } = fixture()?;
    let source = graph.with_edge_anchors()?.render()?;
    let mut value: serde_json::Value = serde_json::from_str(&source)?;
    for invalid in [
        serde_json::json!(null),
        serde_json::json!({edge.to_string():[null,null]}),
        serde_json::json!({edge.to_string():[0,360]}),
        serde_json::json!({edge.to_string():[0]}),
        serde_json::json!({edge.to_string():[1.5,null]}),
        serde_json::json!({EdgeId::new().to_string():[0,null]}),
    ] {
        value["relationship_anchors"] = invalid;
        assert!(GraphState::parse(&value.to_string()).is_err());
    }
    value
        .as_object_mut()
        .ok_or("graph object")?
        .remove("relationship_anchors");
    assert!(GraphState::parse(&value.to_string()).is_err());
    assert!(GraphState::parse(&source.replace("\"schema\":5", "\"schema\":4")).is_err());
    Ok(())
}

#[test]
fn relation_preview_keeps_hidden_endpoints_and_local_geometry_across_recycle() -> TestResult {
    let Fixture {
        graph,
        child,
        edge,
        owner,
        ..
    } = fixture()?;
    let graph = graph
        .with_edge_anchors()?
        .apply(GraphEdit::Line(LineEdit::SetCurve {
            canvas: child,
            edge,
            points: vec![point(0.4, 42.)],
        }))?
        .apply(GraphEdit::Line(LineEdit::SetAnchors {
            canvas: child,
            edge,
            anchors: [Some(270), None],
        }))?;
    let mut raw = graph.graph().clone();
    let from = raw.relationships[&edge].from;
    raw.occurrences.get_mut(&from).ok_or("missing")?.collapsed = true;
    let graph = GraphState::new(raw)?;
    let workspace = WorkspaceId::new();
    let preview = RelationPreview::migrate(workspace, &graph)?;
    let id = preview.bindings()[&edge];
    assert_eq!(preview.relations()[&id].source, child);
    assert_eq!(preview.graph(), graph.graph());
    assert_eq!(preview.summary().control_points, 1);
    assert_eq!(preview.summary().fixed_ends, 1);
    let (removed, archive) = preview.recycle_occurrence(owner)?;
    assert_eq!(removed.summary().hidden, 1);
    assert!(!removed.graph().canvases.contains_key(&child));
    assert_eq!(removed.relations(), preview.relations());
    let reopened = RelationPreview::parse(workspace, &removed.render()?)?;
    assert_eq!(reopened.restore_occurrence(&archive)?, preview);
    assert!(preview.restore_occurrence(&archive).is_err());
    let renamed = reopened.rename(id, Some("关联名称".into()))?;
    let restored = renamed.restore_occurrence(&archive)?;
    assert_eq!(restored.relations()[&id].name.as_deref(), Some("关联名称"));
    assert_eq!(restored.graph(), graph.graph());
    Ok(())
}

#[test]
fn preview_projects_each_legacy_edge_even_between_occurrences_of_one_module() -> TestResult {
    let Fixture { graph, edge, .. } = fixture()?;
    let workspace = WorkspaceId::new();
    let mut base = graph.graph().clone();
    let old = base.relationships[&edge].clone();
    let module = base.node(old.from)?.module;
    base.occurrences.get_mut(&old.to).ok_or("missing")?.module = module;
    for (from, to) in [(old.to, old.from), (old.from, old.to)] {
        let id = EdgeId::new();
        base.relationships.insert(id, Relationship { id, from, to });
    }
    for schema in GRAPH_SCHEMA..=ANCHOR_GRAPH_SCHEMA {
        let mut raw = base.clone();
        raw.schema = schema;
        for node in raw.occurrences.values_mut() {
            if schema < MULTITRACK_GRAPH_SCHEMA {
                node.schedule = None;
            }
            if schema == GRAPH_SCHEMA {
                node.width = None;
                node.height = None;
                node.shape = None;
            }
        }
        let original = GraphState::new(raw)?.render()?;
        let state = GraphState::parse(&original)?;
        let preview = RelationPreview::migrate(workspace, &state)?;
        let encoded = preview.render()?;
        assert_eq!(preview.summary().relations, 3);
        assert_eq!(preview.summary().displays, 3);
        assert_eq!(preview.graph(), state.graph());
        assert_eq!(state.render()?, original);
        assert_eq!(preview, RelationPreview::parse(workspace, &encoded)?);
        assert_eq!(
            encoded,
            RelationPreview::migrate(workspace, &state)?.render()?
        );
        assert!(GraphState::parse(&encoded).is_err());
        for (key, id) in preview.bindings() {
            assert_eq!(key.to_string(), id.to_string());
            assert_eq!(preview.relations()[id].from, module);
            assert_eq!(preview.relations()[id].to, module);
        }
    }
    Ok(())
}

#[test]
fn shared_references_are_idempotent_and_independent_copies_survive_removal() -> TestResult {
    let Fixture {
        graph,
        child,
        main,
        edge,
        owner,
    } = fixture()?;
    let state = graph
        .with_line_tools()?
        .apply(GraphEdit::Line(LineEdit::SetCurve {
            canvas: child,
            edge,
            points: vec![point(0.3, 14.), point(0.7, -15.)],
        }))?;
    let old = &state.graph().relationships[&edge];
    let new = Relationship {
        id: EdgeId::new(),
        from: OccurrenceId::new(),
        to: OccurrenceId::new(),
    };
    let mut raw = state.graph().clone();
    for (id, source) in [(new.from, old.from), (new.to, old.to)] {
        let mut node = raw.node(source)?.clone();
        node.canvas = main;
        node.id = id;
        node.parent = None;
        raw.occurrences.insert(id, node);
    }
    let preview = RelationPreview::migrate(WorkspaceId::new(), &GraphState::new(raw)?)?;
    let id = preview.bindings()[&edge];
    assert!(
        preview
            .show(
                id,
                Relationship {
                    from: new.to,
                    to: new.from,
                    ..new.clone()
                }
            )
            .is_err()
    );
    assert!(
        preview
            .show(
                id,
                Relationship {
                    from: old.from,
                    ..new.clone()
                }
            )
            .is_err()
    );
    assert!(
        preview
            .show(
                id,
                Relationship {
                    id: edge,
                    ..new.clone()
                }
            )
            .is_err()
    );
    assert!(preview.show(RelationId::new(), new.clone()).is_err());
    let (shared, key) = preview.show(id, new.clone())?;
    assert_eq!(key, new.id);
    let retry = Relationship {
        id: EdgeId::new(),
        ..new.clone()
    };
    assert_eq!(shared.show(id, retry.clone())?, (shared.clone(), key));
    assert_eq!(shared.summary().control_points, 2);
    assert!(!shared.graph().relationship_curves.contains_key(&key));
    let review = preview.review_removal(id)?;
    assert!(review.remove(&shared).is_err());
    let (no_source, archive) = shared.recycle_occurrence(owner)?;
    assert_eq!(no_source.bindings()[&key], id);
    assert_eq!(no_source.relations()[&id].source, child);
    assert!(!no_source.graph().canvases.contains_key(&child));
    assert_eq!(no_source.restore_occurrence(&archive)?, shared);
    let hidden = no_source.hide(key)?;
    assert_eq!(hidden.summary().hidden, 1);
    assert_eq!(hidden.show(id, new.clone())?.0, no_source);
    let purged = hidden.review_removal(id)?.remove(&hidden)?;
    assert!(purged.restore_occurrence(&archive).is_err());

    let copy_id = RelationId::new();
    let copied = shared.copy_to(id, copy_id, retry.clone())?;
    assert_eq!(copied.relations()[&copy_id].source, main);
    assert_eq!(copied.graph().occurrences, shared.graph().occurrences);
    assert!(shared.copy_to(id, id, retry.clone()).is_err());
    assert!(shared.copy_to(id, copy_id, new).is_err());
    let removal = copied.review_removal(id)?;
    assert_eq!(removal.displays(), 2);
    assert_eq!(removal.canvases().len(), 2);
    let renamed = copied.rename(id, Some("新名称".into()))?;
    assert!(removal.remove(&renamed).is_err());
    let removed = removal.remove(&copied)?;
    assert_eq!(removed.bindings().len(), 1);
    assert_eq!(removed.bindings()[&retry.id], copy_id);
    assert_eq!(removed.graph().occurrences, copied.graph().occurrences);
    assert!(removed.graph().relationship_curves.is_empty());
    assert_eq!(removal.restore(&removed)?, copied);
    assert!(removal.restore(&copied).is_err());
    let later = removed.rename(copy_id, Some("独立修改".into()))?;
    let restored = removal.restore(&later)?;
    assert_eq!(
        restored.relations()[&copy_id].name.as_deref(),
        Some("独立修改")
    );
    assert_eq!(restored.graph(), copied.graph());
    let delta = RelationDelta::between(&copied, &renamed)?;
    assert_eq!(delta.apply(&renamed, true)?, copied);
    assert_eq!(delta.apply(&copied, false)?, renamed);
    assert!(delta.apply(&renamed, false).is_err());
    assert!(delta.apply(&removed, true).is_err());
    Ok(())
}

#[test]
fn preview_codec_rejects_dangling_bindings_duplicates_and_budget_overflow() -> TestResult {
    let Fixture { graph, edge, .. } = fixture()?;
    let workspace = WorkspaceId::new();
    let preview = RelationPreview::migrate(workspace, &graph)?;
    let id = preview.bindings()[&edge];
    let encoded = preview.render()?;
    assert!(RelationPreview::parse(WorkspaceId::new(), &encoded).is_err());
    let other = RelationPreview::migrate(WorkspaceId::new(), &graph)?;
    assert!(RelationDelta::between(&preview, &other).is_err());
    for bad in ["  ".into(), "x\ny".into(), "a".repeat(257)] {
        assert!(preview.rename(id, Some(bad)).is_err());
    }
    let named = preview.rename(id, Some("a".repeat(256)))?;
    assert_eq!(named.rename(id, None)?, preview);
    let raw: serde_json::Value = serde_json::from_str(&encoded)?;
    for (field, value) in [
        ("preview_version", serde_json::json!(2)),
        ("bindings", serde_json::json!({})),
        ("relations", serde_json::json!({})),
        ("unexpected", serde_json::json!(true)),
    ] {
        let mut bad = raw.clone();
        bad[field] = value;
        assert!(RelationPreview::parse(workspace, &bad.to_string()).is_err());
    }
    let mut bad = raw.clone();
    bad["relations"][id.to_string()]["from"] = serde_json::json!(ModuleId::new());
    assert!(RelationPreview::parse(workspace, &bad.to_string()).is_err());
    let pair = format!(r#""{edge}":"{id}""#);
    let duplicate = encoded.replacen(&pair, &format!("{pair},{pair}"), 1);
    assert!(RelationPreview::parse(workspace, &duplicate).is_err());
    let padded = format!("{encoded}{}", " ".repeat(MAX_GRAPH_BYTES - encoded.len()));
    assert_eq!(RelationPreview::parse(workspace, &padded)?, preview);
    assert!(matches!(
        RelationPreview::parse(workspace, &(padded + " ")),
        Err(Error::Limit(MAX_GRAPH_BYTES))
    ));
    let mut dense = graph.graph().clone();
    let link = dense.relationships[&edge].clone();
    for _ in 0..12000 {
        let id = EdgeId::new();
        dense
            .relationships
            .insert(id, Relationship { id, ..link.clone() });
    }
    let crowded = GraphState::new(dense)?;
    let before = crowded.render()?;
    assert!(matches!(
        RelationPreview::migrate(workspace, &crowded),
        Err(Error::Limit(MAX_GRAPH_BYTES))
    ));
    assert_eq!(crowded.render()?, before);
    Ok(())
}

#[test]
fn group_reference_preserves_only_internal_structure_and_undo_is_atomic() -> TestResult {
    use std::collections::BTreeMap;
    let Fixture {
        graph,
        edge,
        main,
        child,
        owner,
    } = fixture()?;
    let old = &graph.graph().relationships[&edge];
    let mut raw = graph.graph().clone();
    let mut third = raw.node(old.to)?.clone();
    third.id = OccurrenceId::new();
    third.x += 500.;
    let outside = Relationship {
        id: EdgeId::new(),
        from: old.to,
        to: third.id,
    };
    raw.occurrences.insert(third.id, third);
    raw.relationships.insert(outside.id, outside.clone());
    let before = RelationPreview::migrate(WorkspaceId::new(), &GraphState::new(raw)?)?;
    let a = NodeLayout {
        occurrence: OccurrenceId::new(),
        x: 500.,
        y: 50.,
        pinned: false,
    };
    let b = NodeLayout {
        occurrence: OccurrenceId::new(),
        x: 900.,
        y: 50.,
        pinned: false,
    };
    let selection = BTreeMap::from([(old.from, a.clone()), (old.to, b.clone())]);
    let after = before.reference_group(main, &selection)?;
    assert_eq!(after.summary().relations, 2);
    assert_eq!(after.summary().displays, 3);
    assert_eq!(after.graph().node(b.occurrence)?.parent, Some(a.occurrence));
    assert_eq!(
        after.graph().node(a.occurrence)?.module,
        before.graph().node(old.from)?.module
    );
    assert_eq!(after.graph().node(old.from)?.canvas, child);
    let referenced = after
        .graph()
        .relationships
        .values()
        .find(|e| e.from == a.occurrence)
        .ok_or("no display")?;
    assert_eq!(referenced.to, b.occurrence);
    assert_eq!(after.bindings()[&referenced.id], before.bindings()[&edge]);
    assert_eq!(after.reference_group(main, &selection)?, after);
    let change = RelationDelta::between(&before, &after)?;
    assert_eq!(change.apply(&after, true)?, before);
    assert_eq!(change.apply(&before, false)?, after);
    for invalid in [
        BTreeMap::new(),
        BTreeMap::from([(old.from, a.clone()), (old.to, a.clone())]),
        BTreeMap::from([(old.from, a.clone()), (owner, b.clone())]),
        BTreeMap::from([(
            old.from,
            NodeLayout {
                occurrence: owner,
                ..a.clone()
            },
        )]),
        BTreeMap::from([(
            old.from,
            NodeLayout {
                x: f64::NAN,
                ..a.clone()
            },
        )]),
    ] {
        assert!(before.reference_group(main, &invalid).is_err());
    }
    assert_eq!(before.summary().displays, 2);
    Ok(())
}

#[test]
fn shared_schema_preserves_hidden_relations_geometry_history_and_trash() -> TestResult {
    let Fixture {
        graph,
        edge,
        child,
        owner,
        main,
    } = fixture()?;
    let before = graph
        .with_edge_anchors()?
        .apply(GraphEdit::Line(LineEdit::SetAnchors {
            canvas: child,
            edge,
            anchors: [Some(100), None],
        }))?
        .apply(GraphEdit::Line(LineEdit::SetCurve {
            canvas: child,
            edge,
            points: vec![point(0.25, 40.)],
        }))?;
    let upgraded = before.with_shared_relations()?;
    assert_eq!(GraphState::parse(&upgraded.render()?)?, upgraded);
    assert!(GraphDelta::between(&before, &upgraded).is_err());
    let mut bad: serde_json::Value = serde_json::from_str(&upgraded.render()?)?;
    for name in [
        "shared_relations",
        "relation_bindings",
        "relationship_anchors",
        "relationship_curves",
        "free_lines",
    ] {
        let mut missing = bad.clone();
        missing.as_object_mut().ok_or("object")?.remove(name);
        assert!(GraphState::parse(&missing.to_string()).is_err());
        missing[name] = serde_json::Value::Null;
        assert!(GraphState::parse(&missing.to_string()).is_err());
    }
    bad["schema"] = serde_json::json!(5);
    assert!(GraphState::parse(&bad.to_string()).is_err());
    let relation = upgraded.graph().relation_bindings[&edge];
    let original = upgraded.graph().relationships[&edge].clone();
    let reversed = Relationship {
        id: edge,
        from: original.to,
        to: original.from,
    };
    let named = upgraded.apply(GraphEdit::RenameRelation {
        edge,
        name: "参考".into(),
    })?;
    let changed = named.apply(GraphEdit::ReconnectRelation(reversed.clone()))?;
    assert_eq!(
        changed.graph().relationship_curves[&edge],
        vec![point(0.75, -40.)]
    );
    assert_eq!(
        changed.graph().relationship_anchors[&edge],
        [None, Some(100)]
    );
    assert_eq!(
        changed.graph().shared_relations[&relation].name.as_deref(),
        Some("参考")
    );
    let placements = [(original.from, 100.), (original.to, 400.)]
        .map(|(source, x)| {
            (
                source,
                NodeLayout {
                    occurrence: OccurrenceId::new(),
                    x,
                    y: 100.,
                    pinned: false,
                },
            )
        })
        .into_iter()
        .collect();
    let shared = named.apply(GraphEdit::ReferenceGroup {
        canvas: main,
        placements,
    })?;
    assert_eq!(shared.graph().shared_relations.len(), 1);
    assert_eq!(shared.graph().relation_bindings.len(), 2);
    assert!(
        shared
            .apply(GraphEdit::ReconnectRelation(reversed))
            .is_err()
    );
    let removed = GraphRecyclePlan::new(&shared, RecycleTarget::Occurrence(owner))?;
    let archived = GraphRecyclePlan::parse(&removed.render()?)?;
    let other = *archived
        .remaining()
        .graph()
        .relationships
        .keys()
        .next()
        .ok_or("other")?;
    let later = archived.remaining().apply(GraphEdit::RenameRelation {
        edge: other,
        name: "新名称".into(),
    })?;
    let restored = archived.restore_into(&later, &Default::default())?;
    assert_eq!(
        restored.graph().shared_relations[&relation].name.as_deref(),
        Some("新名称")
    );
    assert_eq!(
        restored.graph().relationship_curves,
        shared.graph().relationship_curves
    );
    let trash = GraphRecyclePlan::new(&shared, RecycleTarget::Relation(relation))?;
    assert_eq!(trash.impact().relationships.len(), 2);
    assert!(trash.impact().occurrences.is_empty());
    assert!(trash.remaining().graph().shared_relations.is_empty());
    assert_eq!(
        trash.remaining().graph().occurrences,
        shared.graph().occurrences
    );
    assert_eq!(
        GraphRecyclePlan::parse(&trash.render()?)?
            .restore_into(trash.remaining(), &Default::default())?,
        shared
    );
    assert!(trash.restore_into(&shared, &Default::default()).is_err());
    let hidden = named.apply(GraphEdit::RemoveRelationship { edge })?;
    assert!(hidden.graph().relationships.is_empty());
    assert_eq!(
        hidden.graph().shared_relations,
        named.graph().shared_relations
    );
    let module = hidden.graph().node(original.to)?.module;
    for state in [&hidden, &shared] {
        let removal = GraphRecyclePlan::new(state, RecycleTarget::Module(module))?;
        let remaining = removal.remaining().graph();
        assert!(remaining.occurrences.values().all(|n| n.module != module));
        assert!(remaining.relation_modules().all(|other| other != module));
        assert!(remaining.relation_bindings.is_empty());
        assert_eq!(removal.archived_relations().count(), 1);
        assert_eq!(
            GraphRecyclePlan::parse(&removal.render()?)?
                .restore_into(removal.remaining(), &Default::default())?,
            *state
        );
        assert!(removal.restore_into(state, &Default::default()).is_err());
    }
    let revived = hidden.apply(GraphEdit::ShowRelation {
        relation,
        display: original.clone(),
    })?;
    assert_eq!(revived.graph().relationships, named.graph().relationships);
    assert_eq!(
        revived.apply(GraphEdit::ShowRelation {
            relation,
            display: Relationship {
                id: EdgeId::new(),
                ..original
            }
        })?,
        revived
    );
    let delta = GraphDelta::between(&upgraded, &shared)?;
    assert_eq!(delta.apply(&shared, true)?, upgraded);
    assert_eq!(delta.apply(&upgraded, false)?, shared);
    let old = GraphRecyclePlan::new(&before, RecycleTarget::Occurrence(owner))?;
    assert_eq!(
        old.restore_into(
            &old.remaining().with_shared_relations()?,
            &Default::default()
        )?,
        upgraded
    );
    Ok(())
}

#[test]
fn presets_are_independent_of_names_and_round_trip_through_trash() -> TestResult {
    let Fixture { graph, edge, .. } = fixture()?;
    let old = graph.with_shared_relations()?;
    let pair = old.graph().relationships[&edge].clone();
    let weak = RelationPreset::Weak;
    assert!(old.propose_preset(pair.from, pair.to, Some(&weak)).is_err());
    let mut state = old.with_relation_presets()?;
    assert!(state.with_relation_presets().is_err());
    for preset in [
        weak,
        RelationPreset::Directed,
        RelationPreset::Opposed,
        RelationPreset::Subordinate,
        RelationPreset::Bidirectional,
        RelationPreset::Custom("同学".into()),
    ] {
        let RelationProposal::New(display) =
            state.propose_preset(pair.from, pair.to, Some(&preset))?
        else {
            return Err("not new".into());
        };
        let id = display.id;
        let edit = GraphEdit::AddSemanticRelation {
            display,
            preset: preset.clone(),
        };
        state = state
            .apply(edit.clone())?
            .apply(GraphEdit::RenameRelation {
                edge: id,
                name: "同名".into(),
            })?;
        assert!(state.apply(edit).is_err());
        assert!(
            matches!(state.propose_preset(pair.from,pair.to,Some(&preset))?,RelationProposal::Existing(found) if found==id)
        );
        let relation = state.graph().relation_bindings[&id];
        assert_eq!(
            state.graph().shared_relations[&relation].preset.as_ref(),
            Some(&preset)
        );
        let trash = GraphRecyclePlan::new(&state, RecycleTarget::Relation(relation))?;
        let archived = GraphRecyclePlan::parse(&trash.render()?)?;
        assert_eq!(
            archived.restore_into(archived.remaining(), &Default::default())?,
            state
        );
    }
    assert_eq!(state.graph().relationships.len(), 7);
    assert_eq!(state.graph().occurrences, old.graph().occurrences);
    assert!(
        state
            .propose_preset(
                pair.from,
                pair.to,
                Some(&RelationPreset::Custom(" ".into()))
            )
            .is_err()
    );
    let mut bad: serde_json::Value = serde_json::from_str(&state.render()?)?;
    bad["schema"] = serde_json::json!(6);
    assert!(GraphState::parse(&bad.to_string()).is_err());
    Ok(())
}

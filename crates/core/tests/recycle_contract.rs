/* Removal evidence groups branches/owned subcanvases without cloning shared content.
Restore merges only removed structure, rejects occupied IDs and asks for missing destinations. */
use dian_core::*;
use std::collections::BTreeMap;
type TestResult = std::result::Result<(), Box<dyn std::error::Error>>;
struct Fixture {
    state: GraphState,
    main: CanvasId,
    other: CanvasId,
    child: CanvasId,
    independent: CanvasId,
    first: OccurrenceId,
    second: OccurrenceId,
    branch: OccurrenceId,
    leaf: OccurrenceId,
    peer: OccurrenceId,
    shared: ModuleId,
    edge: EdgeId,
}
fn canvas(id: CanvasId, owner: Option<OccurrenceId>) -> Canvas {
    Canvas {
        id,
        title: "Graph".into(),
        narrative: Narrative::Mindmap,
        owner,
        direction: None,
    }
}
fn node(canvas: CanvasId, module: ModuleId, parent: Option<OccurrenceId>) -> Occurrence {
    Occurrence {
        id: OccurrenceId::new(),
        module,
        canvas,
        parent,
        x: 12.0,
        y: -8.0,
        pinned: true,
        collapsed: true,
        hide_subcanvas: true,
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
fn fixture() -> std::result::Result<Fixture, Box<dyn std::error::Error>> {
    let (main, other, child, independent) = (
        CanvasId::new(),
        CanvasId::new(),
        CanvasId::new(),
        CanvasId::new(),
    );
    let shared = ModuleId::new();
    let first = node(main, shared, None);
    let second = node(other, shared, None);
    let branch = node(main, ModuleId::new(), Some(first.id));
    let leaf = node(child, ModuleId::new(), None);
    let peer = node(main, leaf.module, None);
    let independent_node = node(independent, ModuleId::new(), None);
    let edge = Relationship {
        id: EdgeId::new(),
        from: branch.id,
        to: peer.id,
    };
    let result = Fixture {
        state: GraphState::new(Graph::default())?,
        main,
        other,
        child,
        independent,
        first: first.id,
        second: second.id,
        branch: branch.id,
        leaf: leaf.id,
        peer: peer.id,
        shared,
        edge: edge.id,
    };
    let mut graph = Graph::default();
    for c in [
        canvas(main, None),
        canvas(other, None),
        canvas(child, Some(branch.id)),
        canvas(independent, Some(second.id)),
    ] {
        graph.canvases.insert(c.id, c);
    }
    for n in [first, second, branch, leaf, peer, independent_node] {
        graph.occurrences.insert(n.id, n);
    }
    graph.relationships.insert(edge.id, edge);
    Ok(Fixture {
        state: GraphState::new(graph)?,
        ..result
    })
}
#[test]
fn local_removal_keeps_other_shared_occurrence_and_its_independent_subcanvas() -> TestResult {
    let f = fixture()?;
    let original = f.state.render()?;
    let plan = GraphRecyclePlan::new(&f.state, RecycleTarget::Occurrence(f.first))?;
    assert_eq!(plan.impact().occurrences.len(), 3);
    assert_eq!(plan.impact().canvases, [f.child].into());
    assert_eq!(plan.impact().relationships, [f.edge].into());
    assert!(plan.impact().shared_modules.contains(&f.shared));
    assert!(
        plan.impact()
            .shared_modules
            .contains(&f.state.graph().node(f.leaf)?.module)
    );
    assert_eq!(plan.impact().content_target, None);
    assert!(plan.remaining().graph().occurrences.contains_key(&f.second));
    assert!(
        plan.remaining()
            .graph()
            .canvases
            .contains_key(&f.independent)
    );
    assert!(plan.remaining().graph().canvases.contains_key(&f.main));
    assert_eq!(f.state.render()?, original);
    assert_eq!(
        plan.restore_into(plan.remaining(), &BTreeMap::new())?,
        f.state
    );
    Ok(())
}
#[test]
fn global_target_collects_all_locations_but_only_the_selected_module_content() -> TestResult {
    let f = fixture()?;
    let plan = GraphRecyclePlan::new(&f.state, RecycleTarget::Module(f.shared))?;
    assert_eq!(plan.impact().occurrences.len(), 5);
    assert_eq!(plan.impact().canvases, [f.child, f.independent].into());
    assert_eq!(plan.impact().content_target, Some(f.shared));
    assert!(!plan.impact().shared_modules.contains(&f.shared));
    assert!(plan.remaining().graph().occurrences.contains_key(&f.peer));
    assert!(plan.remaining().graph().canvases.contains_key(&f.other));
    assert_eq!(
        plan.restore_into(plan.remaining(), &BTreeMap::new())?,
        f.state
    );
    Ok(())
}
#[test]
fn unreferenced_global_target_is_explicit_and_requires_later_document_admission() -> TestResult {
    let state = GraphState::new(Graph::default())?;
    let module = ModuleId::new();
    let plan = GraphRecyclePlan::new(&state, RecycleTarget::Module(module))?;
    assert!(plan.impact().occurrences.is_empty());
    assert_eq!(plan.impact().content_target, Some(module));
    assert_eq!(plan.remaining(), &state);
    assert!(matches!(
        GraphRecyclePlan::new(&state, RecycleTarget::Occurrence(OccurrenceId::new())),
        Err(RecycleError::Core(Error::Missing(_)))
    ));
    Ok(())
}
#[test]
fn restore_preserves_intervening_edits_and_rejects_even_identical_occupied_ids() -> TestResult {
    let f = fixture()?;
    let plan = GraphRecyclePlan::new(&f.state, RecycleTarget::Occurrence(f.first))?;
    let current = plan.remaining().apply(GraphEdit::RenameCanvas {
        canvas: f.main,
        title: "Renamed".into(),
    })?;
    let restored = plan.restore_into(&current, &BTreeMap::new())?;
    assert_eq!(restored.graph().canvases[&f.main].title, "Renamed");
    assert_eq!(
        restored.graph().node(f.branch)?,
        f.state.graph().node(f.branch)?
    );
    assert!(matches!(
        plan.restore_into(&f.state, &BTreeMap::new()),
        Err(RecycleError::Occupied { .. })
    ));
    assert_eq!(current.graph().occurrences.len(), 3);
    Ok(())
}
#[test]
fn missing_original_parent_requires_explicit_destination_and_moves_entire_branch() -> TestResult {
    let f = fixture()?;
    // Remove the edge first so moving this branch cannot invent a cross-canvas association.
    let state = f
        .state
        .apply(GraphEdit::RemoveRelationship { edge: f.edge })?;
    let plan = GraphRecyclePlan::new(&state, RecycleTarget::Occurrence(f.branch))?;
    let parent_removed =
        GraphRecyclePlan::new(plan.remaining(), RecycleTarget::Occurrence(f.first))?;
    assert!(
        matches!(plan.restore_into(parent_removed.remaining(), &BTreeMap::new()), Err(RecycleError::DestinationRequired { occurrence }) if occurrence == f.branch)
    );
    let placements = BTreeMap::from([(
        f.branch,
        RestorePlacement {
            canvas: f.other,
            parent: Some(f.second),
        },
    )]);
    let restored = plan.restore_into(parent_removed.remaining(), &placements)?;
    assert_eq!(restored.graph().node(f.branch)?.canvas, f.other);
    assert_eq!(restored.graph().node(f.branch)?.parent, Some(f.second));
    assert_eq!(restored.graph().canvases[&f.child].owner, Some(f.branch));
    assert_eq!(restored.graph().node(f.leaf)?.canvas, f.child);
    Ok(())
}
#[test]
fn placement_cannot_silently_drop_relationships_or_create_cycles() -> TestResult {
    let f = fixture()?;
    let plan = GraphRecyclePlan::new(&f.state, RecycleTarget::Occurrence(f.first))?;
    let cycle = BTreeMap::from([(
        f.first,
        RestorePlacement {
            canvas: f.main,
            parent: Some(f.branch),
        },
    )]);
    assert!(matches!(
        plan.restore_into(plan.remaining(), &cycle),
        Err(RecycleError::Core(Error::Graph(_)))
    ));
    let cross_canvas = BTreeMap::from([(
        f.first,
        RestorePlacement {
            canvas: f.other,
            parent: None,
        },
    )]);
    assert!(matches!(
        plan.restore_into(plan.remaining(), &cross_canvas),
        Err(RecycleError::Core(Error::Graph(_)))
    ));
    let unknown = BTreeMap::from([(
        f.peer,
        RestorePlacement {
            canvas: f.main,
            parent: None,
        },
    )]);
    assert!(
        matches!(plan.restore_into(plan.remaining(), &unknown), Err(RecycleError::UnexpectedPlacement(id)) if id == f.peer)
    );
    assert!(!plan.remaining().graph().occurrences.contains_key(&f.first));
    Ok(())
}
#[test]
fn missing_original_canvas_requires_choice_and_old_child_canvas_ids_cannot_be_overwritten()
-> TestResult {
    let f = fixture()?;
    let plan = GraphRecyclePlan::new(&f.state, RecycleTarget::Occurrence(f.first))?;
    let mut graph = plan.remaining().graph().clone();
    graph.relationships.clear();
    graph.occurrences.remove(&f.peer);
    graph.canvases.remove(&f.main);
    let current = GraphState::new(graph)?;
    assert!(matches!(
        plan.restore_into(&current, &BTreeMap::new()),
        Err(RecycleError::DestinationRequired { .. })
    ));
    let occupied = plan
        .remaining()
        .apply(GraphEdit::CreateCanvas(canvas(f.child, None)))?;
    assert!(matches!(
        plan.restore_into(&occupied, &BTreeMap::new()),
        Err(RecycleError::Occupied { kind: "canvas", .. })
    ));
    Ok(())
}
#[test]
fn checked_record_roundtrips_and_rejects_unknown_versions_fields_identities_and_graphs()
-> TestResult {
    let f = fixture()?;
    let plan = GraphRecyclePlan::new(&f.state, RecycleTarget::Occurrence(f.first))?;
    let source = plan.render()?;
    assert_eq!(GraphRecyclePlan::parse(&source)?, plan);
    let mut value: serde_json::Value = serde_json::from_str(&source)?;
    value["schema"] = 99.into();
    assert!(matches!(
        GraphRecyclePlan::parse(&value.to_string()),
        Err(RecycleError::Core(Error::Schema(99)))
    ));
    value["schema"] = 1.into();
    value["unexpected"] = true.into();
    assert!(GraphRecyclePlan::parse(&value.to_string()).is_err());
    assert!(
        GraphRecyclePlan::parse(
            &source.replace(&f.first.to_string(), "00000000-0000-0000-0000-000000000000")
        )
        .is_err()
    );
    let mut invalid: serde_json::Value = serde_json::from_str(&source)?;
    invalid["original"]["occurrences"][f.branch.to_string()]["parent"] =
        f.branch.to_string().into();
    assert!(GraphRecyclePlan::parse(&invalid.to_string()).is_err());
    assert!(GraphRecyclePlan::parse(&format!("{{\"schema\":1,{}", &source[1..])).is_err());
    Ok(())
}
#[test]
fn timeline_segment_order_and_date_survive_removal_and_restore() -> TestResult {
    let id = CanvasId::new();
    let segment = SegmentId::new();
    let mut graph = Graph::default();
    graph.canvases.insert(
        id,
        Canvas {
            narrative: Narrative::Timeline,
            ..canvas(id, None)
        },
    );
    for index in 0..3 {
        let mut n = node(id, ModuleId::new(), None);
        n.date = Some(EventDate::new("2026-11-13", Some("12:34"))?);
        n.segment = Some(segment);
        n.order = index;
        graph.occurrences.insert(n.id, n);
    }
    let state = GraphState::new(graph)?;
    let middle = state
        .graph()
        .occurrences
        .values()
        .find(|n| n.order == 1)
        .ok_or("missing event")?
        .id;
    let plan = GraphRecyclePlan::new(&state, RecycleTarget::Occurrence(middle))?;
    assert_eq!(plan.remaining().graph().timechain(id).len(), 1);
    assert_eq!(
        plan.restore_into(plan.remaining(), &BTreeMap::new())?,
        state
    );
    let mut wrong = plan.remaining().graph().clone();
    wrong
        .canvases
        .get_mut(&id)
        .ok_or("missing canvas")?
        .narrative = Narrative::Mindmap;
    wrong.occurrences.clear();
    assert!(matches!(
        plan.restore_into(&GraphState::new(wrong)?, &BTreeMap::new()),
        Err(RecycleError::DestinationRequired { .. })
    ));
    Ok(())
}
#[test]
fn record_byte_budget_is_enforced_before_decoding_or_creating_a_plan() -> TestResult {
    assert!(matches!(
        GraphRecyclePlan::parse(&" ".repeat(MAX_RECYCLE_BYTES + 1)),
        Err(RecycleError::Core(Error::Limit(MAX_RECYCLE_BYTES)))
    ));
    let mut graph = Graph::default();
    let id = CanvasId::new();
    graph.canvases.insert(
        id,
        Canvas {
            title: "x".repeat(MAX_GRAPH_BYTES),
            ..canvas(id, None)
        },
    );
    let state = GraphState::new(graph)?;
    assert!(matches!(
        GraphRecyclePlan::new(&state, RecycleTarget::Module(ModuleId::new())),
        Err(RecycleError::Core(Error::Limit(MAX_GRAPH_BYTES)))
    ));
    Ok(())
}

#[test]
fn explicit_relocation_moves_all_branch_nodes_while_owned_subcanvas_remains_independent()
-> TestResult {
    let f = fixture()?;
    let state = f
        .state
        .apply(GraphEdit::RemoveRelationship { edge: f.edge })?;
    let plan = GraphRecyclePlan::new(&state, RecycleTarget::Occurrence(f.first))?;
    let placement = BTreeMap::from([(
        f.first,
        RestorePlacement {
            canvas: f.other,
            parent: Some(f.second),
        },
    )]);
    let restored = plan.restore_into(plan.remaining(), &placement)?;
    assert_eq!(restored.graph().node(f.first)?.canvas, f.other);
    assert_eq!(restored.graph().node(f.branch)?.canvas, f.other);
    assert_eq!(restored.graph().node(f.branch)?.parent, Some(f.first));
    assert_eq!(restored.graph().node(f.leaf)?.canvas, f.child);
    assert_eq!(restored.graph().canvases[&f.child].owner, Some(f.branch));
    assert_eq!(
        restored.graph().node(f.second)?,
        state.graph().node(f.second)?
    );
    Ok(())
}

#[test]
fn serialized_record_exact_byte_limit_is_accepted_and_next_byte_is_rejected() -> TestResult {
    let id = CanvasId::new();
    let mut graph = Graph::default();
    graph.canvases.insert(
        id,
        Canvas {
            title: String::new(),
            ..canvas(id, None)
        },
    );
    let target = RecycleTarget::Module(ModuleId::new());
    let overhead = GraphRecyclePlan::new(&GraphState::new(graph.clone())?, target.clone())?
        .render()?
        .len();
    graph.canvases.get_mut(&id).ok_or("canvas")?.title = "x".repeat(MAX_RECYCLE_BYTES - overhead);
    let plan = GraphRecyclePlan::new(&GraphState::new(graph.clone())?, target.clone())?;
    let source = plan.render()?;
    assert_eq!(source.len(), MAX_RECYCLE_BYTES);
    assert_eq!(GraphRecyclePlan::parse(&source)?, plan);
    graph.canvases.get_mut(&id).ok_or("canvas")?.title.push('x');
    let too_large = GraphRecyclePlan::new(&GraphState::new(graph)?, target)?;
    assert!(matches!(
        too_large.render(),
        Err(RecycleError::Core(Error::Limit(MAX_RECYCLE_BYTES)))
    ));
    Ok(())
}
#[test]
fn original_parent_is_restored_when_valid_and_changed_parent_canvas_requires_choice() -> TestResult
{
    let f = fixture()?;
    let plan = GraphRecyclePlan::new(&f.state, RecycleTarget::Occurrence(f.branch))?;
    assert_eq!(
        plan.restore_into(plan.remaining(), &BTreeMap::new())?,
        f.state
    );
    let mut changed = plan.remaining().graph().clone();
    changed
        .occurrences
        .get_mut(&f.first)
        .ok_or("parent")?
        .canvas = f.other;
    let changed = GraphState::new(changed)?;
    assert!(
        matches!(plan.restore_into(&changed, &BTreeMap::new()), Err(RecycleError::DestinationRequired { occurrence }) if occurrence == f.branch)
    );
    Ok(())
}

#[test]
fn point_removal_reparents_children_and_restores_them_without_moving_or_deleting_shared_content()
-> TestResult {
    let f = fixture()?;
    let plan = GraphRecyclePlan::new(&f.state, RecycleTarget::Point(f.first))?;
    assert_eq!(plan.impact().occurrences, [f.first].into());
    assert!(plan.impact().canvases.is_empty());
    assert_eq!(plan.remaining().graph().node(f.branch)?.parent, None);
    assert_eq!(
        plan.remaining().graph().node(f.branch)?.x,
        f.state.graph().node(f.branch)?.x
    );
    assert!(plan.remaining().graph().canvases.contains_key(&f.child));
    assert_eq!(
        plan.restore_into(plan.remaining(), &BTreeMap::new())?,
        f.state
    );
    assert_eq!(GraphRecyclePlan::parse(&plan.render()?)?, plan);
    let changed = plan.remaining().apply(GraphEdit::Reparent {
        occurrence: f.branch,
        parent: Some(f.peer),
    })?;
    assert!(
        matches!(plan.restore_into(&changed, &BTreeMap::new()), Err(RecycleError::ReparentConflict(id)) if id == f.branch)
    );
    let mut rebound = plan.remaining().graph().clone();
    rebound
        .occurrences
        .get_mut(&f.branch)
        .ok_or("branch")?
        .module = ModuleId::new();
    let rebound = GraphState::new(rebound)?;
    assert!(
        matches!(plan.restore_into(&rebound, &BTreeMap::new()), Err(RecycleError::ReparentConflict(id)) if id == f.branch)
    );
    let owned = GraphRecyclePlan::new(&f.state, RecycleTarget::Point(f.branch))?;
    assert_eq!(owned.impact().occurrences, [f.branch, f.leaf].into());
    assert_eq!(owned.impact().canvases, [f.child].into());
    assert_eq!(
        owned.restore_into(owned.remaining(), &BTreeMap::new())?,
        f.state
    );
    Ok(())
}
#[test]
fn graph_history_deltas_merge_unrelated_records_and_reject_collisions_without_mutating_state()
-> TestResult {
    let f = fixture()?;
    let changed = f.state.apply(GraphEdit::SetCollapsed {
        occurrence: f.first,
        collapsed: false,
    })?;
    let delta = GraphDelta::between(&f.state, &changed)?;
    assert_eq!(delta.evidence_bytes()?, serde_json::to_vec(&delta)?.len());
    let unrelated = changed.apply(GraphEdit::RenameCanvas {
        canvas: f.other,
        title: "Later".into(),
    })?;
    let undone = delta.apply(&unrelated, true)?;
    assert!(undone.graph().node(f.first)?.collapsed);
    assert_eq!(undone.graph().canvases[&f.other].title, "Later");
    assert_eq!(delta.apply(&undone, false)?, unrelated);
    assert!(delta.apply(&f.state, true).is_err());
    let plan = GraphRecyclePlan::new(&f.state, RecycleTarget::Point(f.first))?;
    let removal = GraphDelta::between(&f.state, plan.remaining())?;
    assert_eq!(removal.apply(plan.remaining(), true)?, f.state);
    Ok(())
}

#[test]
fn compound_creation_deltas_are_not_misclassified_as_a_single_recyclable_point() -> TestResult {
    let f = fixture()?;
    let added = node(f.main, f.shared, None);
    let base = f.state.apply(GraphEdit::AddOccurrence(added.clone()))?;
    assert_eq!(
        GraphDelta::between(&f.state, &base)?.added_occurrence(),
        Some(added.id)
    );
    for (index, edit) in [
        GraphEdit::CreateCanvas(canvas(CanvasId::new(), None)),
        GraphEdit::AddRelationship(Relationship {
            id: EdgeId::new(),
            from: f.first,
            to: f.peer,
        }),
        GraphEdit::CreateTag(Tag {
            id: TagId::new(),
            title: "History".into(),
            color: "#123456".parse()?,
        }),
        GraphEdit::SetCollapsed {
            occurrence: f.first,
            collapsed: false,
        },
    ]
    .into_iter()
    .enumerate()
    {
        let after = base.apply(edit)?;
        let delta = GraphDelta::between(&f.state, &after)?;
        assert_eq!(delta.added_occurrence(), None);
        if index < 3 {
            assert!(delta.single_added_occurrence().is_none());
        } else {
            let (id, companion) = delta.single_added_occurrence().ok_or("companion")?;
            assert_eq!(id, added.id);
            assert!(!companion.is_empty());
            assert!(
                companion
                    .apply(&after, true)?
                    .graph()
                    .node(f.first)?
                    .collapsed
            );
        }
        assert_eq!(delta.apply(&after, true)?, f.state);
    }
    let two_added = base.apply(GraphEdit::AddOccurrence(node(f.main, f.shared, None)))?;
    assert!(
        GraphDelta::between(&f.state, &two_added)?
            .single_added_occurrence()
            .is_none()
    );
    let updated = f.state.apply(GraphEdit::SetCollapsed {
        occurrence: f.first,
        collapsed: false,
    })?;
    let update_delta = GraphDelta::between(&f.state, &updated)?;
    assert_eq!(update_delta.added_occurrence(), None);
    assert!(update_delta.single_added_occurrence().is_none());
    let removed = GraphRecyclePlan::new(&f.state, RecycleTarget::Point(f.leaf))?;
    let remove_delta = GraphDelta::between(&f.state, removed.remaining())?;
    assert_eq!(remove_delta.added_occurrence(), None);
    assert!(remove_delta.single_added_occurrence().is_none());
    Ok(())
}

#[test]
fn batch_target_rejects_empty_duplicate_unknown_cross_canvas_and_over_limit_with_canonical_set()
-> TestResult {
    let f = fixture()?;
    assert!(matches!(
        PointBatch::new(&f.state, []),
        Err(RecycleError::EmptyBatch)
    ));
    assert!(matches!(
        PointBatch::new(&f.state, [f.first, f.first]),
        Err(RecycleError::Core(Error::Duplicate(_)))
    ));
    assert!(matches!(
        PointBatch::new(&f.state, [OccurrenceId::new()]),
        Err(RecycleError::Core(Error::Missing(_)))
    ));
    assert!(matches!(
        PointBatch::new(&f.state, [f.first, f.second]),
        Err(RecycleError::CrossCanvasBatch)
    ));

    let forward = PointBatch::new(&f.state, [f.first, f.branch])?;
    let reversed = PointBatch::new(&f.state, [f.branch, f.first])?;
    assert_eq!(forward, reversed);
    assert_eq!(forward.ids().len(), 2);

    let plan = GraphRecyclePlan::new(&f.state, RecycleTarget::Points(forward.clone()))?;
    let rendered = plan.render()?;
    let json: serde_json::Value = serde_json::from_str(&rendered)?;
    assert_eq!(json["schema"], 3);
    let ids = json["target"]["id"].as_array().ok_or("batch ids")?;
    let expected_ids: Vec<_> = forward.ids().iter().map(ToString::to_string).collect();
    let actual_ids: Vec<_> = ids
        .iter()
        .map(|v| v.as_str().ok_or("id"))
        .collect::<std::result::Result<_, _>>()?;
    assert_eq!(actual_ids, expected_ids);

    // Reject non-canonical ordering, empty, duplicates, nil/invalid UUIDs, unknown and cross-canvas JSON.
    if actual_ids.len() == 2 && actual_ids[0] != actual_ids[1] {
        let mut non_canonical = json.clone();
        non_canonical["target"]["id"] = serde_json::json!([actual_ids[1], actual_ids[0]]);
        assert!(GraphRecyclePlan::parse(&non_canonical.to_string()).is_err());
    }
    let mut empty = json.clone();
    empty["target"]["id"] = serde_json::json!([]);
    assert!(GraphRecyclePlan::parse(&empty.to_string()).is_err());
    let mut dup = json.clone();
    dup["target"]["id"] = serde_json::json!([f.first, f.first]);
    assert!(GraphRecyclePlan::parse(&dup.to_string()).is_err());
    let mut nil_id = json.clone();
    nil_id["target"]["id"] = serde_json::json!(["00000000-0000-0000-0000-000000000000"]);
    assert!(GraphRecyclePlan::parse(&nil_id.to_string()).is_err());
    let mut missing = json.clone();
    missing["target"]["id"] = serde_json::json!([OccurrenceId::new()]);
    assert!(matches!(
        GraphRecyclePlan::parse(&missing.to_string()),
        Err(RecycleError::Core(Error::Missing(_)))
    ));
    let mut cross = json;
    let mut pair = vec![f.first, f.second];
    pair.sort();
    cross["target"]["id"] = serde_json::to_value(pair)?;
    assert!(matches!(
        GraphRecyclePlan::parse(&cross.to_string()),
        Err(RecycleError::CrossCanvasBatch)
    ));

    // Exact MAX_RECYCLE_BATCH_POINTS boundary.
    let limit_canvas = CanvasId::new();
    let shared = ModuleId::new();
    let mut graph = Graph::default();
    graph
        .canvases
        .insert(limit_canvas, canvas(limit_canvas, None));
    let mut ids = Vec::with_capacity(MAX_RECYCLE_BATCH_POINTS + 1);
    for _ in 0..=MAX_RECYCLE_BATCH_POINTS {
        let n = node(limit_canvas, shared, None);
        ids.push(n.id);
        graph.occurrences.insert(n.id, n);
    }
    let limit_state = GraphState::new(graph)?;
    let exact = PointBatch::new(
        &limit_state,
        ids[..MAX_RECYCLE_BATCH_POINTS].iter().copied(),
    )?;
    assert_eq!(exact.ids().len(), MAX_RECYCLE_BATCH_POINTS);
    let exact_plan = GraphRecyclePlan::new(&limit_state, RecycleTarget::Points(exact))?;
    assert_eq!(exact_plan.impact().selected.len(), MAX_RECYCLE_BATCH_POINTS);
    assert_eq!(exact_plan.remaining().graph().occurrences.len(), 1);
    assert!(matches!(
        PointBatch::new(&limit_state, ids.clone()),
        Err(RecycleError::BatchLimit(MAX_RECYCLE_BATCH_POINTS))
    ));
    ids.sort();
    let mut over_json = serde_json::from_str::<serde_json::Value>(&exact_plan.render()?)?;
    over_json["target"]["id"] = serde_json::to_value(&ids)?;
    assert!(GraphRecyclePlan::parse(&over_json.to_string()).is_err());
    Ok(())
}

#[test]
fn batch_point_removal_computes_union_deduplicates_intersections_reparents_to_nearest_surviving_ancestor_and_preserves_shared_content()
-> TestResult {
    let main = CanvasId::new();
    let other = CanvasId::new();
    let sub1 = CanvasId::new();
    let sub2 = CanvasId::new();
    let sub3 = CanvasId::new();
    let kept_sub = CanvasId::new();

    let shared_mod = ModuleId::new();
    let unreferenced_mod = ModuleId::new();
    let sub_mod = ModuleId::new();

    let root = node(main, ModuleId::new(), None);
    let a = node(main, shared_mod, Some(root.id));
    let b = node(main, shared_mod, Some(a.id));
    let c = node(main, shared_mod, Some(b.id));
    let d = node(main, unreferenced_mod, Some(c.id));
    let e = node(main, ModuleId::new(), Some(d.id));
    let m = node(main, ModuleId::new(), Some(a.id));
    let f_node = node(main, unreferenced_mod, Some(m.id));
    let g = node(main, ModuleId::new(), Some(f_node.id));
    let peer = node(other, ModuleId::new(), None);

    let x = node(sub1, sub_mod, None);
    let y = node(sub1, sub_mod, Some(x.id));
    let z = node(sub2, ModuleId::new(), None);
    let w = node(sub3, ModuleId::new(), None);
    let kept_node = node(kept_sub, sub_mod, None);

    let edge_bd = Relationship {
        id: EdgeId::new(),
        from: b.id,
        to: d.id,
    };
    let edge_dc = Relationship {
        id: EdgeId::new(),
        from: d.id,
        to: c.id,
    };
    let edge_root_e = Relationship {
        id: EdgeId::new(),
        from: root.id,
        to: e.id,
    };

    let mut graph = Graph::default();
    for item in [
        canvas(main, None),
        canvas(other, None),
        canvas(sub1, Some(a.id)),
        canvas(sub2, Some(y.id)),
        canvas(sub3, Some(b.id)),
        canvas(kept_sub, Some(m.id)),
    ] {
        graph.canvases.insert(item.id, item);
    }
    for item in [
        root.clone(),
        a.clone(),
        b.clone(),
        c.clone(),
        d.clone(),
        e.clone(),
        m.clone(),
        f_node.clone(),
        g.clone(),
        peer.clone(),
        x.clone(),
        y.clone(),
        z.clone(),
        w.clone(),
        kept_node.clone(),
    ] {
        graph.occurrences.insert(item.id, item);
    }
    for edge in [edge_bd.clone(), edge_dc.clone(), edge_root_e.clone()] {
        graph.relationships.insert(edge.id, edge);
    }
    let state = GraphState::new(graph)?;
    let target = RecycleTarget::points(&state, [f_node.id, b.id, a.id, d.id])?;
    let plan = GraphRecyclePlan::new(&state, target)?;
    let impact = plan.impact();

    assert_eq!(impact.selected, [a.id, b.id, d.id, f_node.id].into());
    assert_eq!(
        impact.occurrences,
        [a.id, b.id, d.id, f_node.id, x.id, y.id, z.id, w.id].into()
    );
    assert_eq!(impact.canvases, [sub1, sub2, sub3].into());
    assert_eq!(impact.relationships, [edge_bd.id, edge_dc.id].into());
    assert_eq!(
        impact.parent_edges,
        [
            (root.id, a.id),
            (a.id, b.id),
            (b.id, c.id),
            (c.id, d.id),
            (d.id, e.id),
            (a.id, m.id),
            (m.id, f_node.id),
            (f_node.id, g.id),
            (x.id, y.id),
        ]
        .into()
    );
    assert_eq!(impact.reparented, [c.id, e.id, m.id, g.id].into());
    assert!(impact.timechain_links.is_empty());
    assert_eq!(impact.content_target, None);
    assert!(impact.shared_modules.contains(&shared_mod));
    assert!(impact.shared_modules.contains(&sub_mod));
    assert!(!impact.shared_modules.contains(&unreferenced_mod));
    assert_eq!(
        impact.modules,
        [shared_mod, unreferenced_mod, sub_mod, z.module, w.module].into()
    );

    let remaining = plan.remaining().graph();
    assert_eq!(remaining.node(c.id)?.parent, Some(root.id));
    assert_eq!(remaining.node(m.id)?.parent, Some(root.id));
    assert_eq!(remaining.node(e.id)?.parent, Some(c.id));
    assert_eq!(remaining.node(g.id)?.parent, Some(m.id));
    assert!(remaining.canvases.contains_key(&kept_sub));
    assert!(remaining.occurrences.contains_key(&kept_node.id));
    assert!(remaining.relationships.contains_key(&edge_root_e.id));
    assert_eq!(plan.roots(), [a.id, d.id, f_node.id].into());
    assert_eq!(
        plan.restore_into(plan.remaining(), &BTreeMap::new())?,
        state
    );
    Ok(())
}

#[test]
fn batch_timeline_removal_deduplicates_timechain_links_and_restores_order() -> TestResult {
    let timeline = CanvasId::new();
    let seg1 = SegmentId::new();
    let seg2 = SegmentId::new();
    let mut graph = Graph::default();
    graph.canvases.insert(
        timeline,
        Canvas {
            narrative: Narrative::Timeline,
            ..canvas(timeline, None)
        },
    );
    let mut events = Vec::new();
    for index in 0..5u64 {
        let mut n = node(timeline, ModuleId::new(), None);
        n.date = Some(EventDate::new("2026-11-18", Some("19:30"))?);
        n.segment = Some(if index < 4 { seg1 } else { seg2 });
        n.order = index;
        events.push(n.id);
        graph.occurrences.insert(n.id, n);
    }
    let state = GraphState::new(graph)?;
    let target = RecycleTarget::points(&state, [events[1], events[2], events[4]])?;
    let plan = GraphRecyclePlan::new(&state, target)?;
    assert_eq!(
        plan.impact().timechain_links,
        [
            (events[0], events[1]),
            (events[1], events[2]),
            (events[2], events[3]),
        ]
        .into()
    );
    assert!(plan.impact().parent_edges.is_empty());
    assert!(plan.impact().reparented.is_empty());
    assert_eq!(
        plan.remaining().graph().timechain(timeline),
        vec![(events[0], events[3])]
    );
    assert_eq!(
        plan.restore_into(plan.remaining(), &BTreeMap::new())?,
        state
    );
    Ok(())
}

#[test]
fn batch_schema3_record_roundtrip_version_isolation_and_exact_byte_budget() -> TestResult {
    let f = fixture()?;
    let target = RecycleTarget::points(&f.state, [f.first, f.peer])?;
    let plan = GraphRecyclePlan::new(&f.state, target)?;
    let rendered = plan.render()?;
    assert_eq!(GraphRecyclePlan::parse(&rendered)?, plan);

    let value: serde_json::Value = serde_json::from_str(&rendered)?;
    assert_eq!(value["schema"], 3);
    for wrong_schema in [1, 2, 99] {
        let mut forged = value.clone();
        forged["schema"] = wrong_schema.into();
        assert!(matches!(
            GraphRecyclePlan::parse(&forged.to_string()),
            Err(RecycleError::Core(Error::Schema(s))) if s == wrong_schema
        ));
    }
    let single = serde_json::from_str::<serde_json::Value>(
        &GraphRecyclePlan::new(&f.state, RecycleTarget::Point(f.first))?.render()?,
    )?;
    let mut forged_single = single;
    forged_single["schema"] = 3.into();
    assert!(matches!(
        GraphRecyclePlan::parse(&forged_single.to_string()),
        Err(RecycleError::Core(Error::Schema(3)))
    ));

    let id = CanvasId::new();
    let mut graph = Graph::default();
    graph.canvases.insert(
        id,
        Canvas {
            title: String::new(),
            ..canvas(id, None)
        },
    );
    let n1 = node(id, ModuleId::new(), None);
    let n2 = node(id, ModuleId::new(), None);
    let (id1, id2) = (n1.id, n2.id);
    graph.occurrences.insert(id1, n1);
    graph.occurrences.insert(id2, n2);
    let base_state = GraphState::new(graph.clone())?;
    let batch_target = RecycleTarget::points(&base_state, [id1, id2])?;
    let overhead = GraphRecyclePlan::new(&base_state, batch_target.clone())?
        .render()?
        .len();
    graph.canvases.get_mut(&id).ok_or("canvas")?.title = "x".repeat(MAX_RECYCLE_BYTES - overhead);
    let exact_state = GraphState::new(graph.clone())?;
    let exact_plan = GraphRecyclePlan::new(&exact_state, batch_target.clone())?;
    let exact_source = exact_plan.render()?;
    assert_eq!(exact_source.len(), MAX_RECYCLE_BYTES);
    assert_eq!(GraphRecyclePlan::parse(&exact_source)?, exact_plan);
    graph.canvases.get_mut(&id).ok_or("canvas")?.title.push('x');
    let over_plan = GraphRecyclePlan::new(&GraphState::new(graph)?, batch_target)?;
    assert!(matches!(
        over_plan.render(),
        Err(RecycleError::Core(Error::Limit(MAX_RECYCLE_BYTES)))
    ));
    Ok(())
}

#[test]
fn batch_restore_guards_reparent_conflicts_and_validates_multi_root_placements() -> TestResult {
    let main = CanvasId::new();
    let other = CanvasId::new();
    let sub = CanvasId::new();

    let a = node(main, ModuleId::new(), None);
    let m = node(main, ModuleId::new(), Some(a.id));
    let b = node(main, ModuleId::new(), Some(m.id));
    let peer = node(main, ModuleId::new(), None);
    let r1 = node(main, ModuleId::new(), None);
    let r2 = node(main, ModuleId::new(), None);
    let r1_child = node(sub, ModuleId::new(), None);
    let other_host = node(other, ModuleId::new(), None);

    let edge_r1_r2 = Relationship {
        id: EdgeId::new(),
        from: r1.id,
        to: r2.id,
    };

    let mut graph = Graph::default();
    for item in [
        canvas(main, None),
        canvas(other, None),
        canvas(sub, Some(r1.id)),
    ] {
        graph.canvases.insert(item.id, item);
    }
    for item in [
        a.clone(),
        m.clone(),
        b.clone(),
        peer.clone(),
        r1.clone(),
        r2.clone(),
        r1_child.clone(),
        other_host.clone(),
    ] {
        graph.occurrences.insert(item.id, item);
    }
    graph
        .relationships
        .insert(edge_r1_r2.id, edge_r1_r2.clone());
    let state = GraphState::new(graph)?;

    // Multi-root batch with an unselected intermediate child `m`.
    let bridge_plan = GraphRecyclePlan::new(&state, RecycleTarget::points(&state, [a.id, b.id])?)?;
    assert_eq!(bridge_plan.roots(), [a.id, b.id].into());

    let reparented_m = bridge_plan.remaining().apply(GraphEdit::Reparent {
        occurrence: m.id,
        parent: Some(peer.id),
    })?;
    assert!(matches!(
        bridge_plan.restore_into(&reparented_m, &BTreeMap::new()),
        Err(RecycleError::ReparentConflict(id)) if id == m.id
    ));

    let mut rebound_m = bridge_plan.remaining().graph().clone();
    rebound_m.occurrences.get_mut(&m.id).ok_or("m")?.module = ModuleId::new();
    assert!(matches!(
        bridge_plan.restore_into(&GraphState::new(rebound_m)?, &BTreeMap::new()),
        Err(RecycleError::ReparentConflict(id)) if id == m.id
    ));

    let m_deleted = GraphRecyclePlan::new(bridge_plan.remaining(), RecycleTarget::Point(m.id))?;
    assert!(matches!(
        bridge_plan.restore_into(m_deleted.remaining(), &BTreeMap::new()),
        Err(RecycleError::DestinationRequired { occurrence }) if occurrence == b.id
    ));

    // Moving `a` to `other` while unselected `m` remains on `main` triggers ReparentConflict(m).
    let move_a_only = BTreeMap::from([(
        a.id,
        RestorePlacement {
            canvas: other,
            parent: Some(other_host.id),
        },
    )]);
    assert!(matches!(
        bridge_plan.restore_into(bridge_plan.remaining(), &move_a_only),
        Err(RecycleError::ReparentConflict(id)) if id == m.id
    ));

    // Externally moving surviving reparented `m` to `other` (parent stays None == expected.parent)
    // must STILL report ReparentConflict(m), even when both `a` and `b` are placed onto `other`.
    let mut moved_m_graph = bridge_plan.remaining().graph().clone();
    moved_m_graph.occurrences.get_mut(&m.id).ok_or("m")?.canvas = other;
    let moved_m = GraphState::new(moved_m_graph)?;
    let move_a_and_b_to_other = BTreeMap::from([
        (
            a.id,
            RestorePlacement {
                canvas: other,
                parent: Some(other_host.id),
            },
        ),
        (
            b.id,
            RestorePlacement {
                canvas: other,
                parent: Some(m.id),
            },
        ),
    ]);
    assert!(matches!(
        bridge_plan.restore_into(&moved_m, &move_a_and_b_to_other),
        Err(RecycleError::ReparentConflict(id)) if id == m.id
    ));

    // Independently editing geometry on surviving reparented `m` stays allowed.
    let mut geom_m_graph = bridge_plan.remaining().graph().clone();
    {
        let m_node = geom_m_graph.occurrences.get_mut(&m.id).ok_or("m")?;
        m_node.x = 42.0;
        m_node.y = 84.0;
    }
    let geom_restored =
        bridge_plan.restore_into(&GraphState::new(geom_m_graph)?, &BTreeMap::new())?;
    assert_eq!(geom_restored.graph().node(m.id)?.parent, Some(a.id));
    assert_eq!(geom_restored.graph().node(m.id)?.x, 42.0);
    assert_eq!(geom_restored.graph().node(m.id)?.y, 84.0);

    // Multi-root batch `{r1, r2}` with edge `(r1, r2)` and subcanvas `sub` owned by `r1`.
    let roots_plan = GraphRecyclePlan::new(&state, RecycleTarget::points(&state, [r1.id, r2.id])?)?;
    assert_eq!(roots_plan.roots(), [r1.id, r2.id].into());
    let mut no_main_graph = roots_plan.remaining().graph().clone();
    no_main_graph
        .occurrences
        .retain(|_, node| node.canvas != main);
    no_main_graph.canvases.remove(&main);
    let no_main = GraphState::new(no_main_graph)?;

    // Omitting one root when `main` is gone fails with DestinationRequired.
    let only_r1 = BTreeMap::from([(
        r1.id,
        RestorePlacement {
            canvas: other,
            parent: None,
        },
    )]);
    assert!(matches!(
        roots_plan.restore_into(&no_main, &only_r1),
        Err(RecycleError::DestinationRequired { occurrence }) if occurrence == r2.id
    ));

    // Placing both roots onto `other` preserves edge `(r1, r2)` and subcanvas `sub`.
    let both_on_other = BTreeMap::from([
        (
            r1.id,
            RestorePlacement {
                canvas: other,
                parent: Some(other_host.id),
            },
        ),
        (
            r2.id,
            RestorePlacement {
                canvas: other,
                parent: Some(r1.id),
            },
        ),
    ]);
    let relocated = roots_plan.restore_into(&no_main, &both_on_other)?;
    assert_eq!(relocated.graph().node(r1.id)?.canvas, other);
    assert_eq!(relocated.graph().node(r1.id)?.parent, Some(other_host.id));
    assert_eq!(relocated.graph().node(r2.id)?.canvas, other);
    assert_eq!(relocated.graph().node(r2.id)?.parent, Some(r1.id));
    assert_eq!(relocated.graph().canvases[&sub].owner, Some(r1.id));
    assert_eq!(relocated.graph().node(r1_child.id)?.canvas, sub);
    assert!(relocated.graph().relationships.contains_key(&edge_r1_r2.id));

    // Splitting connected roots across canvases fails graph validation rather than dropping the edge.
    let split_roots = BTreeMap::from([
        (
            r1.id,
            RestorePlacement {
                canvas: other,
                parent: None,
            },
        ),
        (
            r2.id,
            RestorePlacement {
                canvas: main,
                parent: None,
            },
        ),
    ]);
    assert!(matches!(
        roots_plan.restore_into(roots_plan.remaining(), &split_roots),
        Err(RecycleError::CrossCanvasBatch)
    ));

    // Two DISCONNECTED batch roots split onto different canvases must also fail with CrossCanvasBatch.
    let canvas_b = CanvasId::new();
    let d1 = node(main, ModuleId::new(), None);
    let d2 = node(main, ModuleId::new(), None);
    let mut disconn_graph = state.graph().clone();
    disconn_graph
        .canvases
        .insert(canvas_b, canvas(canvas_b, None));
    disconn_graph.occurrences.insert(d1.id, d1.clone());
    disconn_graph.occurrences.insert(d2.id, d2.clone());
    let disconn_state = GraphState::new(disconn_graph)?;
    let disconn_plan = GraphRecyclePlan::new(
        &disconn_state,
        RecycleTarget::points(&disconn_state, [d1.id, d2.id])?,
    )?;
    let split_disconn = BTreeMap::from([
        (
            d1.id,
            RestorePlacement {
                canvas: other,
                parent: None,
            },
        ),
        (
            d2.id,
            RestorePlacement {
                canvas: canvas_b,
                parent: None,
            },
        ),
    ]);
    assert!(matches!(
        disconn_plan.restore_into(disconn_plan.remaining(), &split_disconn),
        Err(RecycleError::CrossCanvasBatch)
    ));
    let move_only_one_disconn = BTreeMap::from([(
        d1.id,
        RestorePlacement {
            canvas: other,
            parent: None,
        },
    )]);
    assert!(matches!(
        disconn_plan.restore_into(disconn_plan.remaining(), &move_only_one_disconn),
        Err(RecycleError::CrossCanvasBatch)
    ));
    let both_disconn_on_other = BTreeMap::from([
        (
            d1.id,
            RestorePlacement {
                canvas: other,
                parent: None,
            },
        ),
        (
            d2.id,
            RestorePlacement {
                canvas: other,
                parent: None,
            },
        ),
    ]);
    let restored_other =
        disconn_plan.restore_into(disconn_plan.remaining(), &both_disconn_on_other)?;
    assert_eq!(restored_other.graph().node(d1.id)?.canvas, other);
    assert_eq!(restored_other.graph().node(d2.id)?.canvas, other);
    // Re-selecting the restored batch on `other` succeeds cleanly on single canvas.
    RecycleTarget::points(&restored_other, [d1.id, d2.id])?;

    // Cross-version schema1 -> schema2 geometry restoration for batch points.
    let geom = NodeGeometry::new(NodeShape::Circle, 160.0, 160.0)?;
    let surviving_choices: BTreeMap<_, _> = roots_plan
        .remaining()
        .graph()
        .occurrences
        .keys()
        .map(|id| (*id, geom))
        .collect();
    let upgraded = roots_plan.remaining().with_geometry(&surviving_choices)?;
    assert!(matches!(
        roots_plan.restore_into(&upgraded, &BTreeMap::new()),
        Err(RecycleError::GeometryRequired(_))
    ));
    let restore_choices: BTreeMap<_, _> = roots_plan
        .impact()
        .occurrences
        .iter()
        .map(|id| (*id, geom))
        .collect();
    let restored_v2 =
        roots_plan.restore_into_with_geometry(&upgraded, &BTreeMap::new(), &restore_choices)?;
    assert_eq!(restored_v2.graph().schema, 2);
    assert!(
        restored_v2
            .graph()
            .relationships
            .contains_key(&edge_r1_r2.id)
    );
    assert_eq!(
        restored_v2.graph().node(r1_child.id)?.geometry()?,
        Some(geom)
    );
    Ok(())
}

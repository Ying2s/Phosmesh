/* Behavior: immutable checked graph edits preserve shared module identity while occurrence
presentation stays independent. Invalid references, duplicates and cycles never change prior state. */
use dian_core::{
    Canvas, CanvasId, EdgeId, Graph, GraphEdit, GraphState, ModuleId, Narrative, NodeLayout,
    Occurrence, OccurrenceId, Relationship,
};
type TestResult = Result<(), Box<dyn std::error::Error>>;
fn canvas(id: CanvasId, owner: Option<OccurrenceId>) -> Canvas {
    Canvas {
        id,
        title: "学习".into(),
        narrative: Narrative::Mindmap,
        owner,
        direction: None,
    }
}
fn occurrence(
    id: OccurrenceId,
    module: ModuleId,
    canvas: CanvasId,
    parent: Option<OccurrenceId>,
) -> Occurrence {
    Occurrence {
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
    }
}
fn fixture() -> dian_core::Result<(GraphState, CanvasId, OccurrenceId, OccurrenceId)> {
    let canvas_id = CanvasId::new();
    let a = OccurrenceId::new();
    let b = OccurrenceId::new();
    let state = GraphState::new(Graph::default())?
        .apply(GraphEdit::CreateCanvas(canvas(canvas_id, None)))?
        .apply(GraphEdit::AddOccurrence(occurrence(
            a,
            ModuleId::new(),
            canvas_id,
            None,
        )))?
        .apply(GraphEdit::AddOccurrence(occurrence(
            b,
            ModuleId::new(),
            canvas_id,
            Some(a),
        )))?;
    Ok((state, canvas_id, a, b))
}
#[test]
fn canvas_and_branch_creation_preserve_original_immutable_state() -> TestResult {
    let empty = GraphState::new(Graph::default())?;
    let root = CanvasId::new();
    let created = empty.apply(GraphEdit::CreateCanvas(canvas(root, None)))?;
    assert!(empty.graph().canvases.is_empty());
    assert_eq!(created.graph().canvases[&root], canvas(root, None));
    let a = OccurrenceId::new();
    let b = OccurrenceId::new();
    let module = ModuleId::new();
    let first = created.apply(GraphEdit::AddOccurrence(occurrence(a, module, root, None)))?;
    let branch = first.apply(GraphEdit::AddOccurrence(occurrence(
        b,
        ModuleId::new(),
        root,
        Some(a),
    )))?;
    assert_eq!(branch.graph().node(b)?.parent, Some(a));
    assert!(!first.graph().occurrences.contains_key(&b));
    branch.graph().validate()?;
    Ok(())
}
#[test]
fn shared_content_occurrences_own_independent_subcanvases_and_presentation() -> TestResult {
    let (state, root, a, _) = fixture()?;
    let module = state.graph().node(a)?.module;
    let other_root = CanvasId::new();
    let other = OccurrenceId::new();
    let child_a = CanvasId::new();
    let child_b = CanvasId::new();
    let next = state
        .apply(GraphEdit::CreateCanvas(canvas(other_root, None)))?
        .apply(GraphEdit::AddOccurrence(occurrence(
            other, module, other_root, None,
        )))?
        .apply(GraphEdit::CreateCanvas(canvas(child_a, Some(a))))?
        .apply(GraphEdit::CreateCanvas(canvas(child_b, Some(other))))?
        .apply(GraphEdit::SetCollapsed {
            occurrence: a,
            collapsed: true,
        })?
        .apply(GraphEdit::SetSubcanvasHidden {
            occurrence: a,
            hidden: true,
        })?
        .apply(GraphEdit::UpdateLayout(vec![NodeLayout {
            occurrence: a,
            x: 12.5,
            y: -8.0,
            pinned: true,
        }]))?;
    assert_eq!(
        next.graph().node(a)?.module,
        next.graph().node(other)?.module
    );
    assert!(next.graph().node(a)?.collapsed);
    assert!(next.graph().node(a)?.hide_subcanvas);
    assert!(next.graph().node(a)?.pinned);
    assert_eq!(next.graph().node(a)?.x, 12.5);
    assert_eq!(next.graph().node(a)?.y, -8.0);
    assert!(!next.graph().node(other)?.collapsed);
    assert!(!next.graph().node(other)?.hide_subcanvas);
    assert!(!next.graph().node(other)?.pinned);
    assert_eq!(next.graph().node(other)?.x, 0.0);
    assert_eq!(
        next.graph().descendant_canvases(root)?,
        [root, child_a].into()
    );
    assert_eq!(
        next.graph().descendant_canvases(other_root)?,
        [other_root, child_b].into()
    );
    assert_eq!(state.graph().node(a)?.x, 0.0);
    Ok(())
}
#[test]
fn reparenting_rejects_cycles_and_cross_canvas_moves_without_touching_prior_state() -> TestResult {
    let (state, root, a, b) = fixture()?;
    let before = state.graph().clone();
    for parent in [Some(b), Some(a), Some(OccurrenceId::new())] {
        assert!(
            state
                .apply(GraphEdit::Reparent {
                    occurrence: a,
                    parent
                })
                .is_err()
        );
        assert_eq!(state.graph(), &before);
    }
    let detached = state.apply(GraphEdit::Reparent {
        occurrence: b,
        parent: None,
    })?;
    assert_eq!(detached.graph().node(b)?.parent, None);
    let moved = detached.apply(GraphEdit::Reparent {
        occurrence: a,
        parent: Some(b),
    })?;
    assert_eq!(moved.graph().node(a)?.parent, Some(b));
    let other = CanvasId::new();
    let foreign = OccurrenceId::new();
    let expanded = state
        .apply(GraphEdit::CreateCanvas(canvas(other, None)))?
        .apply(GraphEdit::AddOccurrence(occurrence(
            foreign,
            ModuleId::new(),
            other,
            None,
        )))?;
    assert!(
        expanded
            .apply(GraphEdit::Reparent {
                occurrence: a,
                parent: Some(foreign)
            })
            .is_err()
    );
    assert_eq!(state.graph().node(a)?.canvas, root);
    Ok(())
}
#[test]
fn ordinary_relationship_cycles_are_allowed_but_bad_endpoints_are_rejected() -> TestResult {
    let (state, _, a, b) = fixture()?;
    let forward = EdgeId::new();
    let reverse = EdgeId::new();
    let next = state
        .apply(GraphEdit::AddRelationship(Relationship {
            id: forward,
            from: a,
            to: b,
        }))?
        .apply(GraphEdit::AddRelationship(Relationship {
            id: reverse,
            from: b,
            to: a,
        }))?;
    assert_eq!(next.graph().relationships.len(), 2);
    assert!(state.graph().relationships.is_empty());
    for to in [a, OccurrenceId::new()] {
        assert!(
            next.apply(GraphEdit::AddRelationship(Relationship {
                id: EdgeId::new(),
                from: a,
                to
            }))
            .is_err()
        );
    }
    Ok(())
}
#[test]
fn duplicate_identities_never_replace_existing_graph_facts() -> TestResult {
    let (state, root, a, b) = fixture()?;
    let edge = EdgeId::new();
    let state = state.apply(GraphEdit::AddRelationship(Relationship {
        id: edge,
        from: a,
        to: b,
    }))?;
    let before = state.graph().clone();
    for edit in [
        GraphEdit::CreateCanvas(Canvas {
            title: "overwrite".into(),
            ..canvas(root, None)
        }),
        GraphEdit::AddOccurrence(occurrence(a, ModuleId::new(), root, None)),
        GraphEdit::AddRelationship(Relationship {
            id: edge,
            from: b,
            to: a,
        }),
    ] {
        assert!(state.apply(edit).is_err());
        assert_eq!(state.graph(), &before);
    }
    Ok(())
}
#[test]
fn layout_is_atomic_and_rejects_duplicate_targets_missing_nodes_and_nonfinite_values() -> TestResult
{
    let (state, _, a, b) = fixture()?;
    let before = state.graph().clone();
    let first = NodeLayout {
        occurrence: a,
        x: 3.0,
        y: -4.0,
        pinned: true,
    };
    for second in [
        NodeLayout {
            occurrence: a,
            x: 5.0,
            y: 6.0,
            pinned: false,
        },
        NodeLayout {
            occurrence: OccurrenceId::new(),
            ..first.clone()
        },
        NodeLayout {
            occurrence: b,
            x: f64::NAN,
            ..first.clone()
        },
        NodeLayout {
            occurrence: b,
            y: f64::INFINITY,
            ..first.clone()
        },
    ] {
        assert!(
            state
                .apply(GraphEdit::UpdateLayout(vec![first.clone(), second]))
                .is_err()
        );
        assert_eq!(state.graph(), &before);
    }
    let moved = state.apply(GraphEdit::UpdateLayout(vec![
        first,
        NodeLayout {
            occurrence: b,
            x: -2.0,
            y: 5.0,
            pinned: true,
        },
    ]))?;
    assert_eq!(moved.graph().node(a)?.x, 3.0);
    assert_eq!(moved.graph().node(b)?.y, 5.0);
    let reset = moved.apply(GraphEdit::UpdateLayout(vec![NodeLayout {
        occurrence: a,
        x: 0.0,
        y: 0.0,
        pinned: false,
    }]))?;
    assert!(!reset.graph().node(a)?.pinned);
    Ok(())
}
#[test]
fn child_canvas_ownership_is_unique_and_cycles_are_rejected_at_admission() -> TestResult {
    let (state, root, a, b) = fixture()?;
    let child = CanvasId::new();
    let state = state.apply(GraphEdit::CreateCanvas(canvas(child, Some(a))))?;
    assert!(
        state
            .apply(GraphEdit::CreateCanvas(canvas(CanvasId::new(), Some(a))))
            .is_err()
    );
    assert!(
        state
            .apply(GraphEdit::CreateCanvas(canvas(
                CanvasId::new(),
                Some(OccurrenceId::new())
            )))
            .is_err()
    );
    let mut cyclic = state.graph().clone();
    cyclic.canvases.get_mut(&root).ok_or("root")?.owner = Some(b);
    assert!(GraphState::new(cyclic).is_err());
    let mut future = state.graph().clone();
    future.schema = 99;
    assert!(GraphState::new(future).is_err());
    Ok(())
}

#[test]
fn presentation_changes_can_be_reversed_and_missing_targets_fail() -> TestResult {
    let (state, _, a, _) = fixture()?;
    let changed = state
        .apply(GraphEdit::SetCollapsed {
            occurrence: a,
            collapsed: true,
        })?
        .apply(GraphEdit::SetSubcanvasHidden {
            occurrence: a,
            hidden: true,
        })?;
    let reset = changed
        .apply(GraphEdit::SetCollapsed {
            occurrence: a,
            collapsed: false,
        })?
        .apply(GraphEdit::SetSubcanvasHidden {
            occurrence: a,
            hidden: false,
        })?;
    assert_eq!(reset, state);
    for edit in [
        GraphEdit::SetCollapsed {
            occurrence: OccurrenceId::new(),
            collapsed: true,
        },
        GraphEdit::SetSubcanvasHidden {
            occurrence: OccurrenceId::new(),
            hidden: true,
        },
        GraphEdit::Reparent {
            occurrence: OccurrenceId::new(),
            parent: Some(a),
        },
    ] {
        assert!(state.apply(edit).is_err());
    }
    assert_eq!(state.apply(GraphEdit::UpdateLayout(vec![]))?, state);
    Ok(())
}
#[test]
fn invalid_inputs_are_rejected_before_any_graph_state_is_published() -> TestResult {
    let (state, root, a, b) = fixture()?;
    let other_root = CanvasId::new();
    let foreign = OccurrenceId::new();
    let expanded = state
        .apply(GraphEdit::CreateCanvas(canvas(other_root, None)))?
        .apply(GraphEdit::AddOccurrence(occurrence(
            foreign,
            ModuleId::new(),
            other_root,
            None,
        )))?;
    assert!(
        expanded
            .apply(GraphEdit::AddRelationship(Relationship {
                id: EdgeId::new(),
                from: a,
                to: foreign
            }))
            .is_err()
    );
    assert!(
        state
            .apply(GraphEdit::AddOccurrence(occurrence(
                OccurrenceId::new(),
                ModuleId::new(),
                CanvasId::new(),
                None
            )))
            .is_err()
    );
    for kind in [
        "canvas_key",
        "occurrence_key",
        "edge_key",
        "tag_key",
        "x",
        "y",
        "missing_canvas",
        "cross_parent",
        "missing_owner",
        "timeline_missing_date",
        "timeline_missing_segment",
        "timeline_parent",
        "mindmap_date",
        "mindmap_segment",
    ] {
        let mut invalid = expanded.graph().clone();
        match kind {
            "canvas_key" => invalid.canvases.get_mut(&root).ok_or("canvas")?.id = CanvasId::new(),
            "occurrence_key" => {
                invalid.occurrences.get_mut(&a).ok_or("node")?.id = OccurrenceId::new()
            }
            "edge_key" => {
                let key = EdgeId::new();
                invalid.relationships.insert(
                    key,
                    Relationship {
                        id: EdgeId::new(),
                        from: a,
                        to: b,
                    },
                );
            }
            "tag_key" => {
                let key = dian_core::TagId::new();
                invalid.tags.insert(
                    key,
                    dian_core::Tag {
                        id: dian_core::TagId::new(),
                        title: "tag".into(),
                        color: "#123456".parse()?,
                    },
                );
            }
            "x" => invalid.occurrences.get_mut(&a).ok_or("node")?.x = f64::NEG_INFINITY,
            "y" => invalid.occurrences.get_mut(&a).ok_or("node")?.y = f64::NAN,
            "missing_canvas" => {
                invalid.occurrences.get_mut(&a).ok_or("node")?.canvas = CanvasId::new()
            }
            "cross_parent" => invalid.occurrences.get_mut(&a).ok_or("node")?.parent = Some(foreign),
            "missing_owner" => {
                invalid.canvases.get_mut(&root).ok_or("canvas")?.owner = Some(OccurrenceId::new())
            }
            "timeline_missing_date" | "timeline_missing_segment" | "timeline_parent" => {
                invalid.canvases.get_mut(&root).ok_or("canvas")?.narrative = Narrative::Timeline;
                for id in [a, b] {
                    let node = invalid.occurrences.get_mut(&id).ok_or("node")?;
                    node.parent = None;
                    node.date = Some(dian_core::EventDate::new("2026-11-12", None)?);
                    node.segment = Some(dian_core::SegmentId::new());
                }
                let node = invalid.occurrences.get_mut(&a).ok_or("node")?;
                match kind {
                    "timeline_missing_date" => node.date = None,
                    "timeline_missing_segment" => node.segment = None,
                    _ => node.parent = Some(b),
                }
            }
            "mindmap_date" => {
                invalid.occurrences.get_mut(&a).ok_or("node")?.date =
                    Some(dian_core::EventDate::new("2026-11-12", None)?)
            }
            "mindmap_segment" => {
                invalid.occurrences.get_mut(&a).ok_or("node")?.segment =
                    Some(dian_core::SegmentId::new())
            }
            _ => return Err("unknown fixture".into()),
        }
        assert!(GraphState::new(invalid).is_err(), "{kind}");
    }
    Ok(())
}
#[test]
fn nested_canvas_cycles_are_rejected_and_visible_flags_do_not_remove_descendants() -> TestResult {
    let (state, root, a, _) = fixture()?;
    let child = CanvasId::new();
    let nested = OccurrenceId::new();
    let state = state
        .apply(GraphEdit::CreateCanvas(canvas(child, Some(a))))?
        .apply(GraphEdit::AddOccurrence(occurrence(
            nested,
            ModuleId::new(),
            child,
            None,
        )))?;
    let mut cycle = state.graph().clone();
    cycle.canvases.get_mut(&root).ok_or("root")?.owner = Some(nested);
    assert!(GraphState::new(cycle).is_err());
    let hidden = state
        .apply(GraphEdit::SetCollapsed {
            occurrence: a,
            collapsed: true,
        })?
        .apply(GraphEdit::SetSubcanvasHidden {
            occurrence: a,
            hidden: true,
        })?;
    assert_eq!(
        hidden.graph().descendant_canvases(root)?,
        [root, child].into()
    );
    assert_eq!(
        hidden.graph().occurrences.len(),
        state.graph().occurrences.len()
    );
    Ok(())
}
#[test]
fn timeline_admission_retains_event_fields_and_presentation_does_not_change_timechain() -> TestResult
{
    let state = GraphState::new(Graph::default())?;
    let root = CanvasId::new();
    let a = OccurrenceId::new();
    let b = OccurrenceId::new();
    let segment = dian_core::SegmentId::new();
    let state = state.apply(GraphEdit::CreateCanvas(Canvas {
        narrative: Narrative::Timeline,
        ..canvas(root, None)
    }))?;
    let mut first = occurrence(a, ModuleId::new(), root, None);
    first.date = Some(dian_core::EventDate::new("2026-11-12", Some("08:00"))?);
    first.segment = Some(segment);
    let mut second = occurrence(b, ModuleId::new(), root, None);
    second.date = Some(dian_core::EventDate::new("2026-11-13", None)?);
    second.segment = Some(segment);
    let state = state
        .apply(GraphEdit::AddOccurrence(first.clone()))?
        .apply(GraphEdit::AddOccurrence(second.clone()))?;
    let moved = state.apply(GraphEdit::UpdateLayout(vec![NodeLayout {
        occurrence: a,
        x: -20.0,
        y: 11.0,
        pinned: true,
    }]))?;
    assert_eq!(moved.graph().node(a)?.date, first.date);
    assert_eq!(moved.graph().node(b)?, &second);
    assert_eq!(moved.graph().timechain(root), vec![(a, b)]);
    assert!(
        state
            .apply(GraphEdit::Reparent {
                occurrence: b,
                parent: Some(a)
            })
            .is_err()
    );
    Ok(())
}

#[test]
fn undo_preserves_unrelated_fractional_coordinates() -> TestResult {
    let (initial, _, a, b) = fixture()?;
    let before = initial.apply(GraphEdit::UpdateLayout(vec![NodeLayout {
        occurrence: a,
        x: -188.532_509_278_581_33,
        y: 98.158_737_182_617_19,
        pinned: false,
    }]))?;
    let source = before.render()?;
    let opened = GraphState::parse(&source)?;
    assert_eq!(
        opened.graph().node(a)?.y.to_bits(),
        before.graph().node(a)?.y.to_bits()
    );
    let changed = opened.apply(GraphEdit::UpdateLayout(vec![NodeLayout {
        occurrence: b,
        x: -320.190_483_093_261_7,
        y: 0.0,
        pinned: false,
    }]))?;
    let delta = dian_core::GraphDelta::between(&opened, &changed)?;
    let saved = GraphState::parse(&changed.render()?)?;
    assert_eq!(delta.apply(&saved, true)?.render()?, source);
    Ok(())
}

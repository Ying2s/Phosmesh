/* Timeline segments retain identity across date edits; explicit cuts and joins do not
alter ordinary relationships. Collapsing controls visibility, never durable content. */
use dian_core::*;
type TestResult = std::result::Result<(), Box<dyn std::error::Error>>;
fn timeline() -> dian_core::Result<(GraphState, CanvasId)> {
    let canvas = CanvasId::new();
    Ok((
        GraphState::new(Graph::default())?.apply(GraphEdit::CreateCanvas(Canvas {
            id: canvas,
            title: "历史".into(),
            narrative: Narrative::Timeline,
            owner: None,
            direction: None,
        }))?,
        canvas,
    ))
}
fn event(canvas: CanvasId, day: &str) -> dian_core::Result<Occurrence> {
    Ok(Occurrence {
        id: OccurrenceId::new(),
        module: ModuleId::new(),
        canvas,
        parent: None,
        x: 0.0,
        y: 0.0,
        pinned: false,
        collapsed: false,
        hide_subcanvas: false,
        date: Some(EventDate::new(day, None)?),
        segment: None,
        order: 0,
        shape: None,
        width: None,
        height: None,
        track: None,
        schedule: None,
    })
}
#[test]
fn timeline_cut_insert_reorder_and_restore_keep_segment_intent_and_relationships() -> TestResult {
    let (mut state, canvas) = timeline()?;
    let a = event(canvas, "2026-01-01")?;
    let b = event(canvas, "2026-01-03")?;
    let c = event(canvas, "2026-01-05")?;
    for node in [&a, &b, &c] {
        state = state.apply(GraphEdit::InsertTimeline(node.clone()))?;
    }
    assert_eq!(
        state.graph().timechain(canvas),
        vec![(a.id, b.id), (b.id, c.id)]
    );
    let relation = EdgeId::new();
    state = state.apply(GraphEdit::AddRelationship(Relationship {
        id: relation,
        from: a.id,
        to: c.id,
    }))?;
    let segment = SegmentId::new();
    state = state.apply(GraphEdit::SplitTimeline {
        from: a.id,
        to: b.id,
        segment,
    })?;
    let between = event(canvas, "2026-01-02")?;
    state = state.apply(GraphEdit::InsertTimeline(between.clone()))?;
    assert_eq!(
        state.graph().node(between.id)?.segment,
        state.graph().node(a.id)?.segment
    );
    assert_eq!(state.graph().node(c.id)?.segment, Some(segment));
    assert!(
        !state
            .graph()
            .timechain(canvas)
            .contains(&(between.id, b.id))
    );
    state = state.apply(GraphEdit::SetEvent {
        occurrence: c.id,
        date: EventDate::new("2025-12-01", None)?,
        order: 7,
    })?;
    assert_eq!(state.graph().node(c.id)?.segment, Some(segment));
    assert!(state.graph().timechain(canvas).contains(&(c.id, b.id)));
    state = state.apply(GraphEdit::SetEvent {
        occurrence: c.id,
        date: EventDate::new("2026-01-05", None)?,
        order: 0,
    })?;
    state = state.apply(GraphEdit::JoinTimeline {
        from: between.id,
        to: b.id,
    })?;
    assert!(
        state
            .graph()
            .timechain(canvas)
            .contains(&(between.id, b.id))
    );
    assert!(state.graph().relationships.contains_key(&relation));
    Ok(())
}
#[test]
fn invalid_timeline_commands_leave_the_original_state_unchanged() -> TestResult {
    let (mut state, canvas) = timeline()?;
    let a = event(canvas, "2026-01-01")?;
    let b = event(canvas, "2026-01-02")?;
    let c = event(canvas, "2026-01-03")?;
    for node in [&a, &b, &c] {
        state = state.apply(GraphEdit::InsertTimeline(node.clone()))?;
    }
    let original = state.clone();
    for edit in [
        GraphEdit::SplitTimeline {
            from: a.id,
            to: c.id,
            segment: SegmentId::new(),
        },
        GraphEdit::JoinTimeline {
            from: a.id,
            to: b.id,
        },
        GraphEdit::SetEvent {
            occurrence: OccurrenceId::new(),
            date: EventDate::new("2026-01-01", None)?,
            order: 0,
        },
    ] {
        assert!(state.apply(edit).is_err());
    }
    let existing = state.graph().node(a.id)?.segment.ok_or("segment")?;
    assert!(
        state
            .apply(GraphEdit::SplitTimeline {
                from: a.id,
                to: b.id,
                segment: existing
            })
            .is_err()
    );
    assert_eq!(state, original);
    Ok(())
}
#[test]
fn visible_graph_counts_hidden_descendants_and_keeps_navigation_to_hidden_entrances() -> TestResult
{
    let (mut graph, root) = timeline()?;
    let mut raw = graph.graph().clone();
    raw.canvases.get_mut(&root).ok_or("canvas")?.narrative = Narrative::Mindmap;
    graph = GraphState::new(raw)?;
    let mut a = event(root, "2026-01-01")?;
    a.date = None;
    let mut b = a.clone();
    b.id = OccurrenceId::new();
    b.parent = Some(a.id);
    let mut c = b.clone();
    c.id = OccurrenceId::new();
    c.parent = Some(b.id);
    for node in [&a, &b, &c] {
        graph = graph.apply(GraphEdit::AddOccurrence(node.clone()))?;
    }
    let edge = EdgeId::new();
    graph = graph.apply(GraphEdit::AddRelationship(Relationship {
        id: edge,
        from: a.id,
        to: b.id,
    }))?;
    let child = CanvasId::new();
    graph = graph.apply(GraphEdit::CreateCanvas(Canvas {
        id: child,
        title: "独立子图".into(),
        narrative: Narrative::Mindmap,
        owner: Some(a.id),
        direction: None,
    }))?;
    graph = graph
        .apply(GraphEdit::SetCollapsed {
            occurrence: a.id,
            collapsed: true,
        })?
        .apply(GraphEdit::SetSubcanvasHidden {
            occurrence: a.id,
            hidden: true,
        })?;
    let view = graph.canvas_view(root)?;
    assert_eq!(view.nodes.len(), 1);
    assert_eq!(view.nodes[0].hidden_descendants, 2);
    assert_eq!(view.nodes[0].subcanvas, Some(child));
    assert!(view.relationships.is_empty());
    assert_eq!(graph.canvas_view(child)?.breadcrumbs, vec![root, child]);
    assert_eq!(graph.graph().occurrences.len(), 3);
    assert!(graph.canvas_view(CanvasId::new()).is_err());
    let nested = graph.apply(GraphEdit::SetCollapsed {
        occurrence: b.id,
        collapsed: true,
    })?;
    let focused = nested.focused_view(b.id, b.module)?;
    let focused_parent = focused.nodes.iter().find(|node| node.occurrence.id == a.id);
    let focused_child = focused.nodes.iter().find(|node| node.occurrence.id == b.id);
    assert_eq!(focused.nodes.len(), 2);
    assert_eq!(
        focused_parent.ok_or("focused ancestor")?.hidden_descendants,
        0
    );
    assert_eq!(focused_child.ok_or("focused node")?.hidden_descendants, 1);
    assert!(nested.graph().node(a.id)?.collapsed);
    assert_eq!(nested.focused_view(c.id, c.module)?.nodes.len(), 3);

    graph = graph.apply(GraphEdit::SetCollapsed {
        occurrence: a.id,
        collapsed: false,
    })?;
    assert_eq!(graph.canvas_view(root)?.nodes.len(), 3);
    assert_eq!(graph.canvas_view(root)?.relationships.len(), 1);
    Ok(())
}

#[test]
fn same_day_time_and_manual_order_sort_deterministically_and_do_not_change_names() -> TestResult {
    let (mut graph, canvas) = timeline()?;
    let mut a = event(canvas, "2026-01-01")?;
    a.date = Some(EventDate::new("2026-01-01", Some("09:30"))?);
    a.order = 2;
    let mut b = a.clone();
    b.id = OccurrenceId::new();
    b.order = 1;
    let mut c = a.clone();
    c.id = OccurrenceId::new();
    c.date = Some(EventDate::new("2026-01-01", Some("12:00"))?);
    for n in [&a, &b, &c] {
        graph = graph.apply(GraphEdit::InsertTimeline(n.clone()))?;
    }
    assert_eq!(
        graph.graph().timechain(canvas),
        vec![(b.id, a.id), (a.id, c.id)]
    );
    graph = graph.apply(GraphEdit::RenameCanvas {
        canvas,
        title: "日期独立于名称".into(),
    })?;
    assert_eq!(
        graph.graph().timechain(canvas),
        vec![(b.id, a.id), (a.id, c.id)]
    );
    graph = graph.apply(GraphEdit::SetEvent {
        occurrence: a.id,
        date: EventDate::new("2026-01-01", Some("09:30"))?,
        order: 0,
    })?;
    assert_eq!(
        graph.graph().timechain(canvas),
        vec![(a.id, b.id), (b.id, c.id)]
    );
    assert_eq!(graph.canvas_view(canvas)?.nodes[0].occurrence.id, a.id);
    Ok(())
}

#[test]
fn native_edit_codec_rejects_unknown_fields_and_missing_targets_without_mutating_state()
-> TestResult {
    let (mut graph, canvas) = timeline()?;
    let a = event(canvas, "2026-01-01")?;
    let b = event(canvas, "2026-01-02")?;
    for n in [&a, &b] {
        graph = graph.apply(GraphEdit::InsertTimeline(n.clone()))?;
    }
    let edge = EdgeId::new();
    graph = graph.apply(GraphEdit::AddRelationship(Relationship {
        id: edge,
        from: a.id,
        to: b.id,
    }))?;
    let edit = GraphEdit::RemoveRelationship { edge };
    assert_eq!(
        serde_json::from_str::<GraphEdit>(&serde_json::to_string(&edit)?)?,
        edit
    );
    let original = graph.clone();
    assert!(
        serde_json::from_str::<GraphEdit>(&format!(
            r#"{{"kind":"remove_relationship","value":{{"edge":"{edge}","unknown":true}}}}"#
        ))
        .is_err()
    );
    graph = graph.apply(edit)?;
    assert!(graph.graph().relationships.is_empty());
    assert!(graph.apply(GraphEdit::RemoveRelationship { edge }).is_err());
    assert!(
        graph
            .apply(GraphEdit::RenameCanvas {
                canvas: CanvasId::new(),
                title: "bad".into()
            })
            .is_err()
    );
    assert!(original.graph().relationships.contains_key(&edge));
    Ok(())
}

#[test]
fn inserted_events_join_the_correct_side_of_a_cut_including_equal_keys() -> TestResult {
    let (mut graph, canvas) = timeline()?;
    let a = event(canvas, "2026-01-01")?;
    let b = event(canvas, "2026-01-03")?;
    for n in [&a, &b] {
        graph = graph.apply(GraphEdit::InsertTimeline(n.clone()))?;
    }
    let right = SegmentId::new();
    graph = graph.apply(GraphEdit::SplitTimeline {
        from: a.id,
        to: b.id,
        segment: right,
    })?;
    for day in ["2026-01-03", "2026-01-04"] {
        let n = event(canvas, day)?;
        let id = n.id;
        graph = graph.apply(GraphEdit::InsertTimeline(n))?;
        assert_eq!(graph.graph().node(id)?.segment, Some(right));
    }
    let first = event(canvas, "2025-12-01")?;
    let id = first.id;
    graph = graph.apply(GraphEdit::InsertTimeline(first))?;
    assert_eq!(
        graph.graph().node(id)?.segment,
        graph.graph().node(a.id)?.segment
    );
    let original = graph.clone();
    let mut preset = event(canvas, "2026-01-05")?;
    preset.segment = Some(right);
    assert!(graph.apply(GraphEdit::InsertTimeline(preset)).is_err());
    let mut missing_date = event(canvas, "2026-01-05")?;
    missing_date.date = None;
    assert!(
        graph
            .apply(GraphEdit::InsertTimeline(missing_date))
            .is_err()
    );
    let mut parent = event(canvas, "2026-01-05")?;
    parent.parent = Some(a.id);
    assert!(graph.apply(GraphEdit::InsertTimeline(parent)).is_err());
    assert_eq!(graph, original);
    Ok(())
}

#[test]
fn joining_requires_the_selected_boundary_and_leaves_unrelated_segments_intact() -> TestResult {
    let (mut graph, canvas) = timeline()?;
    let a = event(canvas, "2026-01-01")?;
    let b = event(canvas, "2026-01-02")?;
    let c = event(canvas, "2026-01-03")?;
    let d = event(canvas, "2026-01-04")?;
    for n in [&a, &b, &c, &d] {
        graph = graph.apply(GraphEdit::InsertTimeline(n.clone()))?;
    }
    graph = graph.apply(GraphEdit::SplitTimeline {
        from: a.id,
        to: b.id,
        segment: SegmentId::new(),
    })?;
    let third = SegmentId::new();
    graph = graph.apply(GraphEdit::SplitTimeline {
        from: c.id,
        to: d.id,
        segment: third,
    })?;
    assert!(
        graph
            .apply(GraphEdit::JoinTimeline {
                from: a.id,
                to: c.id
            })
            .is_err()
    );
    graph = graph.apply(GraphEdit::JoinTimeline {
        from: a.id,
        to: b.id,
    })?;
    assert_eq!(
        graph.graph().node(b.id)?.segment,
        graph.graph().node(a.id)?.segment
    );
    assert_eq!(
        graph.graph().node(c.id)?.segment,
        graph.graph().node(a.id)?.segment
    );
    assert_eq!(graph.graph().node(d.id)?.segment, Some(third));
    assert!(!graph.graph().timechain(canvas).contains(&(c.id, d.id)));
    Ok(())
}

#[test]
fn timeline_group_reorder_renumbers_overflow_and_rejects_cross_date_or_time_groups() -> TestResult {
    let (mut graph, canvas) = timeline()?;
    let mut a = event(canvas, "2026-01-01")?;
    a.order = 0;
    let mut b = event(canvas, "2026-01-01")?;
    b.order = u64::MAX;
    let mut timed = event(canvas, "2026-01-01")?;
    timed.date = Some(EventDate::new("2026-01-01", Some("09:30"))?);
    let other_day = event(canvas, "2026-01-02")?;
    for n in [&a, &b, &timed, &other_day] {
        graph = graph.apply(GraphEdit::InsertTimeline(n.clone()))?;
    }
    let original = graph.clone();
    for bad in [
        vec![a.id],
        vec![a.id, a.id],
        vec![a.id, timed.id],
        vec![a.id, other_day.id],
        vec![a.id, b.id, timed.id],
    ] {
        assert!(
            graph
                .apply(GraphEdit::ReorderTimelineGroup {
                    canvas,
                    track: None,
                    date: EventDate::new("2026-01-01", None)?,
                    occurrences: bad,
                })
                .is_err()
        );
    }
    assert!(
        graph
            .apply(GraphEdit::ReorderTimelineGroup {
                canvas,
                track: None,
                date: EventDate::new("2099-01-01", None)?,
                occurrences: vec![],
            })
            .is_err()
    );
    assert_eq!(graph, original);
    let reordered = graph.apply(GraphEdit::ReorderTimelineGroup {
        canvas,
        track: None,
        date: EventDate::new("2026-01-01", None)?,
        occurrences: vec![b.id, a.id],
    })?;
    assert_eq!(reordered.graph().node(b.id)?.order, 0);
    assert_eq!(reordered.graph().node(a.id)?.order, 1);
    assert_eq!(
        reordered.graph().timechain(canvas),
        vec![(b.id, a.id), (a.id, timed.id), (timed.id, other_day.id)]
    );
    let moved = reordered.apply(GraphEdit::SetEventDate {
        occurrence: timed.id,
        date: EventDate::new("2026-01-01", None)?,
    })?;
    assert_eq!(moved.graph().node(timed.id)?.order, 2);
    let overflowing = moved.apply(GraphEdit::SetEvent {
        occurrence: a.id,
        date: EventDate::new("2026-01-01", None)?,
        order: u64::MAX,
    })?;
    let appended = overflowing.apply(GraphEdit::SetEventDate {
        occurrence: other_day.id,
        date: EventDate::new("2026-01-01", None)?,
    })?;
    assert_eq!(appended.graph().node(b.id)?.order, 0);
    assert_eq!(appended.graph().node(timed.id)?.order, 1);
    assert_eq!(appended.graph().node(a.id)?.order, 2);
    assert_eq!(appended.graph().node(other_day.id)?.order, 3);
    let same = appended.apply(GraphEdit::SetEventDate {
        occurrence: a.id,
        date: EventDate::new("2026-01-01", None)?,
    })?;
    assert_eq!(same, appended);
    Ok(())
}

/* Part 4 multitrack timeline, free children, occurrence schedule, schema 2 -> 3 migration,
and schema 4 recycle record / cross-version restoration domain invariants. */
use dian_core::*;
use std::collections::BTreeMap;

type TestResult = std::result::Result<(), Box<dyn std::error::Error>>;

fn circle(size: f64) -> dian_core::Result<NodeGeometry> {
    NodeGeometry::new(NodeShape::Circle, size, size)
}

fn rect(w: f64, h: f64) -> dian_core::Result<NodeGeometry> {
    NodeGeometry::new(NodeShape::RoundedRectangle, w, h)
}

fn timeline_canvas_3(id: CanvasId, owner: Option<OccurrenceId>, dir: TimelineDirection) -> Canvas {
    Canvas {
        id,
        title: "Multitrack".into(),
        narrative: Narrative::Timeline,
        owner,
        direction: Some(dir),
    }
}

fn mindmap_canvas_3(id: CanvasId, owner: Option<OccurrenceId>) -> Canvas {
    Canvas {
        id,
        title: "Mindmap".into(),
        narrative: Narrative::Mindmap,
        owner,
        direction: None,
    }
}

fn empty_schema3() -> dian_core::Result<GraphState> {
    GraphState::new(Graph {
        schema: MULTITRACK_GRAPH_SCHEMA,
        ..Graph::default()
    })
}

fn make_track(
    canvas: CanvasId,
    name: &str,
    color: &str,
    position: f64,
) -> dian_core::Result<Track> {
    Ok(Track {
        id: TrackId::new(),
        canvas,
        name: name.into(),
        color: color.parse()?,
        position,
    })
}

fn main_event(
    canvas: CanvasId,
    track: TrackId,
    module: ModuleId,
    day: &str,
    time: Option<&str>,
    order: u64,
    schedule: ScheduleStatus,
) -> dian_core::Result<Occurrence> {
    let g = circle(160.0)?;
    Ok(Occurrence {
        id: OccurrenceId::new(),
        module,
        canvas,
        parent: None,
        x: 0.0,
        y: 0.0,
        pinned: false,
        collapsed: false,
        hide_subcanvas: false,
        date: Some(EventDate::new(day, time)?),
        segment: None,
        order,
        shape: Some(g.shape()),
        width: Some(g.width()),
        height: Some(g.height()),
        track: Some(track),
        schedule: Some(schedule),
    })
}

fn free_child_node(
    canvas: CanvasId,
    parent: OccurrenceId,
    module: ModuleId,
    date: Option<EventDate>,
    schedule: ScheduleStatus,
) -> dian_core::Result<Occurrence> {
    let g = rect(140.0, 96.0)?;
    Ok(Occurrence {
        id: OccurrenceId::new(),
        module,
        canvas,
        parent: Some(parent),
        x: 42.0,
        y: 120.0,
        pinned: false,
        collapsed: false,
        hide_subcanvas: false,
        date,
        segment: None,
        order: 0,
        shape: Some(g.shape()),
        width: Some(g.width()),
        height: Some(g.height()),
        track: None,
        schedule: Some(schedule),
    })
}

#[test]
fn schema1_and_schema2_bytes_and_legacy_rejections_stay_intact() -> TestResult {
    for schema in [GRAPH_SCHEMA, GEOMETRY_GRAPH_SCHEMA] {
        let mut g = GraphState::new(Graph::default())?;
        let cid = CanvasId::new();
        g = g.apply(GraphEdit::CreateCanvas(Canvas {
            id: cid,
            title: "Legacy".into(),
            narrative: Narrative::Mindmap,
            owner: None,
            direction: None,
        }))?;
        let oid = OccurrenceId::new();
        g = g.apply(GraphEdit::AddOccurrence(Occurrence {
            id: oid,
            module: ModuleId::new(),
            canvas: cid,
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
        }))?;
        if schema == GEOMETRY_GRAPH_SCHEMA {
            g = g.with_geometry(&BTreeMap::from([(oid, circle(160.0)?)]))?;
        }
        let rendered = g.render()?;
        let val: serde_json::Value = serde_json::from_str(&rendered)?;
        assert!(val.get("tracks").is_none());
        let cobj = val["canvases"][cid.to_string()]
            .as_object()
            .ok_or("canvas")?;
        assert!(!cobj.contains_key("direction"));
        let nobj = val["occurrences"][oid.to_string()]
            .as_object()
            .ok_or("occ")?;
        assert!(!nobj.contains_key("track"));
        assert!(!nobj.contains_key("schedule"));

        // Reject forbidden schema-3 fields or explicit nulls on legacy schemas.
        let mut with_tracks = val.clone();
        with_tracks["tracks"] = serde_json::json!({});
        assert!(GraphState::parse(&with_tracks.to_string()).is_err());

        let mut with_dir = val.clone();
        with_dir["canvases"][cid.to_string()]["direction"] = serde_json::json!("vertical");
        assert!(GraphState::parse(&with_dir.to_string()).is_err());

        let mut with_null_track = val.clone();
        with_null_track["occurrences"][oid.to_string()]["track"] = serde_json::Value::Null;
        assert!(GraphState::parse(&with_null_track.to_string()).is_err());

        let mut with_sched = val.clone();
        with_sched["occurrences"][oid.to_string()]["schedule"] = serde_json::json!("normal");
        assert!(GraphState::parse(&with_sched.to_string()).is_err());
    }

    // Schema 3 rejects missing tracks, missing timeline direction, missing schedule, bad versions.
    let s3 = empty_schema3()?;
    let mut s3_val: serde_json::Value = serde_json::from_str(&s3.render()?)?;
    s3_val.as_object_mut().ok_or("obj")?.remove("tracks");
    assert!(GraphState::parse(&s3_val.to_string()).is_err());

    for bad_schema in [0u32, SEMANTIC_GRAPH_SCHEMA + 1, 99] {
        let bad = format!(
            r#"{{"schema":{bad_schema},"canvases":{{}},"occurrences":{{}},"relationships":{{}},"tags":{{}}}}"#
        );
        assert!(matches!(GraphState::parse(&bad), Err(Error::Schema(s)) if s == bad_schema));
    }
    Ok(())
}

#[test]
fn track_validation_rejects_bad_ids_names_bounds_cycles_and_cross_canvas_refs() -> TestResult {
    let mut s = empty_schema3()?;
    let tl = CanvasId::new();
    let mm = CanvasId::new();
    s = s
        .apply(GraphEdit::CreateCanvas(timeline_canvas_3(
            tl,
            None,
            TimelineDirection::Vertical,
        )))?
        .apply(GraphEdit::CreateCanvas(mindmap_canvas_3(mm, None)))?;

    // Missing direction on schema-3 timeline or direction on mindmap rejected.
    let mut raw = s.graph().clone();
    raw.canvases.get_mut(&tl).ok_or("tl")?.direction = None;
    assert!(GraphState::new(raw).is_err());
    let mut raw = s.graph().clone();
    raw.canvases.get_mut(&mm).ok_or("mm")?.direction = Some(TimelineDirection::Horizontal);
    assert!(GraphState::new(raw).is_err());

    // Invalid track names, positions, non-timeline canvas rejected on CreateTrackWithEvent.
    let bad_names = ["", "   \t", &"a".repeat(257), "ok\nline"];
    for name in bad_names {
        let tr = make_track(tl, name, "#112233", 0.0)?;
        let ev = main_event(
            tl,
            tr.id,
            ModuleId::new(),
            "2026-03-01",
            None,
            0,
            ScheduleStatus::Normal,
        )?;
        assert!(
            s.apply(GraphEdit::CreateTrackWithEvent {
                track: tr,
                event: ev
            })
            .is_err()
        );
    }
    for pos in [f64::NAN, f64::INFINITY, -1_000_001.0, 1_000_001.0] {
        let tr = make_track(tl, "T", "#112233", pos)?;
        let ev = main_event(
            tl,
            tr.id,
            ModuleId::new(),
            "2026-03-01",
            None,
            0,
            ScheduleStatus::Normal,
        )?;
        assert!(
            s.apply(GraphEdit::CreateTrackWithEvent {
                track: tr,
                event: ev
            })
            .is_err()
        );
    }
    let mm_tr = make_track(mm, "Bad", "#112233", 0.0)?;
    let mm_ev = main_event(
        mm,
        mm_tr.id,
        ModuleId::new(),
        "2026-03-01",
        None,
        0,
        ScheduleStatus::Normal,
    )?;
    assert!(
        s.apply(GraphEdit::CreateTrackWithEvent {
            track: mm_tr,
            event: mm_ev
        })
        .is_err()
    );

    // Valid track + event, then boundary rejections.
    let tr = make_track(tl, "Primary", "#226688", 120.0)?;
    let ev = main_event(
        tl,
        tr.id,
        ModuleId::new(),
        "2026-03-01",
        None,
        0,
        ScheduleStatus::TodoIncomplete,
    )?;
    s = s.apply(GraphEdit::CreateTrackWithEvent {
        track: tr.clone(),
        event: ev.clone(),
    })?;

    // Bad track ID deserialization rejected.
    let bad_id_json = s.render()?.replacen(&tr.id.to_string(), "not-a-uuid", 1);
    assert!(GraphState::parse(&bad_id_json).is_err());

    // Timeline main event missing date rejected.
    let mut no_date = main_event(
        tl,
        tr.id,
        ModuleId::new(),
        "2026-03-02",
        None,
        0,
        ScheduleStatus::Normal,
    )?;
    no_date.date = None;
    assert!(s.apply(GraphEdit::InsertTimeline(no_date)).is_err());

    // Timeline free child cannot specify track, segment, or missing parent; cycles rejected.
    let mut bad_child = free_child_node(tl, ev.id, ModuleId::new(), None, ScheduleStatus::Normal)?;
    bad_child.track = Some(tr.id);
    assert!(s.apply(GraphEdit::AddFreeChild(bad_child)).is_err());
    let mut bad_seg_child =
        free_child_node(tl, ev.id, ModuleId::new(), None, ScheduleStatus::Normal)?;
    bad_seg_child.segment = Some(SegmentId::new());
    assert!(s.apply(GraphEdit::AddFreeChild(bad_seg_child)).is_err());

    let child1 = free_child_node(tl, ev.id, ModuleId::new(), None, ScheduleStatus::Normal)?;
    let child2 = free_child_node(
        tl,
        child1.id,
        ModuleId::new(),
        Some(EventDate::new("2026-03-05", None)?),
        ScheduleStatus::AppointmentComplete,
    )?;
    s = s
        .apply(GraphEdit::AddFreeChild(child1.clone()))?
        .apply(GraphEdit::AddFreeChild(child2.clone()))?;
    assert_eq!(s.graph().derived_track(child1.id)?, Some(tr.id));
    assert_eq!(s.graph().derived_track(child2.id)?, Some(tr.id));

    // Parent cycle on free children rejected cleanly without mutation.
    let mut cyclic = s.graph().clone();
    cyclic.occurrences.get_mut(&child1.id).ok_or("c1")?.parent = Some(child2.id);
    assert!(GraphState::new(cyclic).is_err());

    // Owned subcanvas cycle rejected cleanly.
    let sub = CanvasId::new();
    let s_with_sub = s.apply(GraphEdit::CreateCanvas(timeline_canvas_3(
        sub,
        Some(child1.id),
        TimelineDirection::Horizontal,
    )))?;
    let sub_tr = make_track(sub, "SubT", "#445566", 0.0)?;
    let sub_ev = main_event(
        sub,
        sub_tr.id,
        ModuleId::new(),
        "2026-04-01",
        None,
        0,
        ScheduleStatus::Normal,
    )?;
    let s_with_sub = s_with_sub.apply(GraphEdit::CreateTrackWithEvent {
        track: sub_tr,
        event: sub_ev.clone(),
    })?;
    let mut sub_cycle = s_with_sub.graph().clone();
    sub_cycle.canvases.get_mut(&tl).ok_or("tl")?.owner = Some(sub_ev.id);
    assert!(GraphState::new(sub_cycle).is_err());

    // Cross-canvas parent rejected.
    let mm_node = Occurrence {
        id: OccurrenceId::new(),
        module: ModuleId::new(),
        canvas: mm,
        parent: None,
        x: 0.0,
        y: 0.0,
        pinned: false,
        collapsed: false,
        hide_subcanvas: false,
        date: None,
        segment: None,
        order: 0,
        shape: Some(circle(160.0)?.shape()),
        width: Some(160.0),
        height: Some(160.0),
        track: None,
        schedule: Some(ScheduleStatus::Normal),
    };
    let s2 = s.apply(GraphEdit::AddOccurrence(mm_node.clone()))?;
    let cross_child = free_child_node(
        tl,
        mm_node.id,
        ModuleId::new(),
        None,
        ScheduleStatus::Normal,
    )?;
    assert!(s2.apply(GraphEdit::AddFreeChild(cross_child)).is_err());
    Ok(())
}

#[test]
fn u64_order_tracks_segments_and_shared_module_schedules_stay_isolated() -> TestResult {
    let mut s = empty_schema3()?;
    let tl = CanvasId::new();
    s = s.apply(GraphEdit::CreateCanvas(timeline_canvas_3(
        tl,
        None,
        TimelineDirection::Vertical,
    )))?;
    let shared_module = ModuleId::new();
    let tr_a = make_track(tl, "Track A", "#111111", -240.0)?;
    let tr_b = make_track(tl, "Track B", "#222222", 240.0)?;

    // u64::MAX - 2, u64::MAX - 1, u64::MAX collapse in f64 but order exact in Rust u64.
    let a1 = main_event(
        tl,
        tr_a.id,
        shared_module,
        "2026-05-10",
        Some("09:00"),
        u64::MAX,
        ScheduleStatus::TodoIncomplete,
    )?;
    let a2 = main_event(
        tl,
        tr_a.id,
        ModuleId::new(),
        "2026-05-10",
        Some("09:00"),
        u64::MAX - 1,
        ScheduleStatus::Normal,
    )?;
    let a3 = main_event(
        tl,
        tr_a.id,
        ModuleId::new(),
        "2026-05-10",
        Some("09:00"),
        u64::MAX - 2,
        ScheduleStatus::AppointmentIncomplete,
    )?;
    let b1 = main_event(
        tl,
        tr_b.id,
        shared_module,
        "2026-05-10",
        Some("09:00"),
        0,
        ScheduleStatus::AppointmentComplete,
    )?;
    let b2 = main_event(
        tl,
        tr_b.id,
        ModuleId::new(),
        "2026-05-11",
        None,
        0,
        ScheduleStatus::Normal,
    )?;

    s = s
        .apply(GraphEdit::CreateTrackWithEvent {
            track: tr_a.clone(),
            event: a1.clone(),
        })?
        .apply(GraphEdit::InsertTimeline(a2.clone()))?
        .apply(GraphEdit::InsertTimeline(a3.clone()))?
        .apply(GraphEdit::CreateTrackWithEvent {
            track: tr_b.clone(),
            event: b1.clone(),
        })?
        .apply(GraphEdit::InsertTimeline(b2.clone()))?;

    // Free child with an earlier date MUST NOT appear in track main events or timechain!
    let early_free = free_child_node(
        tl,
        a1.id,
        shared_module,
        Some(EventDate::new("2025-01-01", None)?),
        ScheduleStatus::TodoComplete,
    )?;
    s = s.apply(GraphEdit::AddFreeChild(early_free.clone()))?;

    // Verify per-track exact u64 ordering & free child exclusion.
    let track_a_ids: Vec<_> = s
        .graph()
        .track_main_events(tl, tr_a.id)?
        .into_iter()
        .map(|n| n.id)
        .collect();
    assert_eq!(track_a_ids, vec![a3.id, a2.id, a1.id]);

    let track_b_ids: Vec<_> = s
        .graph()
        .track_main_events(tl, tr_b.id)?
        .into_iter()
        .map(|n| n.id)
        .collect();
    assert_eq!(track_b_ids, vec![b1.id, b2.id]);

    let view = s.canvas_view(tl)?;
    assert_eq!(view.tracks.len(), 2);
    assert_eq!(
        view.nodes.last().map(|n| n.occurrence.id),
        Some(early_free.id)
    );
    assert_eq!(
        view.nodes.last().and_then(|n| n.derived_track),
        Some(tr_a.id)
    );

    // Shared module references carry completely independent ScheduleStatus!
    assert_eq!(
        s.graph().node(a1.id)?.schedule,
        Some(ScheduleStatus::TodoIncomplete)
    );
    assert_eq!(
        s.graph().node(b1.id)?.schedule,
        Some(ScheduleStatus::AppointmentComplete)
    );
    assert_eq!(
        s.graph().node(early_free.id)?.schedule,
        Some(ScheduleStatus::TodoComplete)
    );
    s = s.apply(GraphEdit::SetSchedule {
        occurrence: a1.id,
        schedule: ScheduleStatus::TodoComplete,
    })?;
    assert_eq!(
        s.graph().node(b1.id)?.schedule,
        Some(ScheduleStatus::AppointmentComplete)
    );

    // Timechain links strictly stay per-track; cross-track Split/Join/Segment banned.
    assert!(
        s.apply(GraphEdit::SplitTimeline {
            from: a1.id,
            to: b1.id,
            segment: SegmentId::new(),
        })
        .is_err()
    );
    assert!(
        s.apply(GraphEdit::JoinTimeline {
            from: a1.id,
            to: b1.id
        })
        .is_err()
    );

    let mut cross_seg = s.graph().clone();
    let shared_seg = cross_seg.node(a1.id)?.segment;
    cross_seg.occurrences.get_mut(&b1.id).ok_or("b1")?.segment = shared_seg;
    assert!(GraphState::new(cross_seg).is_err());

    // Same-track Split & Join work and never alter the other track.
    let seg_cut = SegmentId::new();
    let split = s.apply(GraphEdit::SplitTimeline {
        from: a2.id,
        to: a1.id,
        segment: seg_cut,
    })?;
    assert_eq!(
        split
            .graph()
            .timechain(tl)
            .into_iter()
            .collect::<std::collections::BTreeSet<_>>(),
        [(a3.id, a2.id), (b1.id, b2.id)].into()
    );
    let rejoined = split.apply(GraphEdit::JoinTimeline {
        from: a2.id,
        to: a1.id,
    })?;
    assert_eq!(
        rejoined
            .graph()
            .timechain(tl)
            .into_iter()
            .collect::<std::collections::BTreeSet<_>>(),
        [(a3.id, a2.id), (a2.id, a1.id), (b1.id, b2.id)].into()
    );

    // Track-scoped ReorderTimelineGroup excludes free children & reorders full group cleanly.
    assert!(
        s.apply(GraphEdit::ReorderTimelineGroup {
            canvas: tl,
            track: Some(tr_a.id),
            date: EventDate::new("2026-05-10", Some("09:00"))?,
            occurrences: vec![a3.id, a2.id, a1.id, early_free.id],
        })
        .is_err()
    );
    let reordered = s.apply(GraphEdit::ReorderTimelineGroup {
        canvas: tl,
        track: Some(tr_a.id),
        date: EventDate::new("2026-05-10", Some("09:00"))?,
        occurrences: vec![a1.id, a3.id, a2.id],
    })?;
    assert_eq!(
        reordered
            .graph()
            .track_main_events(tl, tr_a.id)?
            .into_iter()
            .map(|n| n.id)
            .collect::<Vec<_>>(),
        vec![a1.id, a3.id, a2.id]
    );

    // Direction, TrackPosition, and SetFreeChildDate commands + exact GraphDelta undo/redo.
    let dir_changed = s.apply(GraphEdit::ChangeTimelineDirection {
        canvas: tl,
        direction: TimelineDirection::Horizontal,
    })?;
    assert_eq!(
        dir_changed.graph().canvases[&tl].direction,
        Some(TimelineDirection::Horizontal)
    );
    let pos_changed = dir_changed.apply(GraphEdit::SetTrackPosition {
        track: tr_b.id,
        position: 500.0,
    })?;
    let date_cleared = pos_changed.apply(GraphEdit::SetFreeChildDate {
        occurrence: early_free.id,
        date: None,
    })?;
    assert!(date_cleared.graph().node(early_free.id)?.date.is_none());

    let delta = GraphDelta::between(&pos_changed, &date_cleared)?;
    assert_eq!(delta.apply(&date_cleared, true)?, pos_changed);
    assert_eq!(delta.apply(&pos_changed, false)?, date_cleared);
    Ok(())
}

#[test]
fn point_creation_and_create_track_delta_roundtrip_on_schema3() -> TestResult {
    let mut s = empty_schema3()?;
    let tl = CanvasId::new();
    s = s.apply(GraphEdit::CreateCanvas(timeline_canvas_3(
        tl,
        None,
        TimelineDirection::Vertical,
    )))?;

    // Missing track on schema-3 timeline fails cleanly.
    let g = circle(160.0)?;
    assert!(
        s.propose_point(PointOptions {
            canvas: tl,
            parent: None,
            center: (0.0, 0.0),
            geometry: g,
            date: Some(EventDate::new("2026-06-01", None)?),
            track: None,
            new_track: None,
            schedule: None,
        })
        .is_err()
    );

    // CreateTrackWithEvent via propose_point + GraphDelta atomic undo/redo.
    let tr_spec = TrackSpec {
        id: TrackId::new(),
        name: "Work".into(),
        color: "#3377AA".parse()?,
        position: 0.0,
    };
    let p1 = s.propose_point(PointOptions {
        canvas: tl,
        parent: None,
        center: (0.0, 0.0),
        geometry: g,
        date: Some(EventDate::new("2026-06-01", Some("10:00"))?),
        track: None,
        new_track: Some(tr_spec.clone()),
        schedule: Some(ScheduleStatus::AppointmentIncomplete),
    })?;
    assert_eq!(p1.created_track.as_ref().map(|t| t.id), Some(tr_spec.id));
    let mut after_track = s.clone();
    for e in &p1.edits {
        after_track = after_track.apply(e.clone())?;
    }
    let delta_track = GraphDelta::between(&s, &after_track)?;
    assert!(delta_track.single_added_occurrence().is_none());
    assert_eq!(delta_track.apply(&after_track, true)?, s);
    assert_eq!(delta_track.apply(&s, false)?, after_track);

    // Free child collapsed-parent expansion & absent date via propose_point.
    let collapsed = after_track.apply(GraphEdit::SetCollapsed {
        occurrence: p1.node.id,
        collapsed: true,
    })?;
    let p_child = collapsed.propose_point(PointOptions {
        canvas: tl,
        parent: Some(p1.node.id),
        center: (180.0, 40.0),
        geometry: rect(160.0, 96.0)?,
        date: None,
        track: None,
        new_track: None,
        schedule: Some(ScheduleStatus::TodoIncomplete),
    })?;
    let mut after_child = collapsed.clone();
    for e in &p_child.edits {
        after_child = after_child.apply(e.clone())?;
    }
    assert!(!after_child.graph().node(p1.node.id)?.collapsed);
    assert_eq!(
        after_child.graph().derived_track(p_child.node.id)?,
        Some(tr_spec.id)
    );
    assert!(after_child.graph().node(p_child.node.id)?.date.is_none());
    Ok(())
}

#[test]
fn explicit_multitrack_migration_preserves_legacy_breaks_and_rejects_cross_track_split()
-> TestResult {
    let tl = CanvasId::new();
    let e1 = OccurrenceId::new();
    let e2 = OccurrenceId::new();
    let e3 = OccurrenceId::new();
    let seg1 = SegmentId::new();
    let seg2 = SegmentId::new();
    let mut g2 = Graph {
        schema: GEOMETRY_GRAPH_SCHEMA,
        ..Graph::default()
    };
    g2.canvases.insert(
        tl,
        Canvas {
            id: tl,
            title: "Legacy2".into(),
            narrative: Narrative::Timeline,
            owner: None,
            direction: None,
        },
    );
    let geom = circle(160.0)?;
    for (idx, (id, day, seg)) in [
        (e1, "2026-01-01", seg1),
        (e2, "2026-01-02", seg1),
        (e3, "2026-01-03", seg2),
    ]
    .into_iter()
    .enumerate()
    {
        g2.occurrences.insert(
            id,
            Occurrence {
                id,
                module: ModuleId::new(),
                canvas: tl,
                parent: None,
                x: 0.0,
                y: idx as f64 * 100.0,
                pinned: false,
                collapsed: false,
                hide_subcanvas: false,
                date: Some(EventDate::new(day, None)?),
                segment: Some(seg),
                order: 0,
                shape: Some(geom.shape()),
                width: Some(geom.width()),
                height: Some(geom.height()),
                track: None,
                schedule: None,
            },
        );
    }
    let state2 = GraphState::new(g2)?;
    let t1 = TrackSpec {
        id: TrackId::new(),
        name: "T1".into(),
        color: "#224466".parse()?,
        position: 0.0,
    };
    let t2 = TrackSpec {
        id: TrackId::new(),
        name: "T2".into(),
        color: "#664422".parse()?,
        position: 200.0,
    };
    let upgrades = BTreeMap::from([(
        tl,
        TimelineCanvasUpgrade {
            direction: TimelineDirection::Horizontal,
            tracks: vec![t1.clone(), t2.clone()],
        },
    )]);

    // Splitting one legacy segment (e1 & e2 on seg1) across t1 and t2 must be rejected.
    let bad_tracks = BTreeMap::from([(e1, t1.id), (e2, t2.id), (e3, t2.id)]);
    assert!(state2.with_multitrack(&upgrades, &bad_tracks).is_err());

    // Missing coverage rejected; schema 1 cannot skip schema 2.
    assert!(
        state2
            .with_multitrack(&BTreeMap::new(), &bad_tracks)
            .is_err()
    );
    assert!(
        GraphState::new(Graph::default())?
            .with_multitrack(&BTreeMap::new(), &BTreeMap::new())
            .is_err()
    );

    // Moving all of seg1 -> t1 and seg2 -> t2 preserves legacy break between e2 and e3!
    let good_tracks = BTreeMap::from([(e1, t1.id), (e2, t1.id), (e3, t2.id)]);
    let state3 = state2.with_multitrack(&upgrades, &good_tracks)?;
    assert_eq!(state3.graph().schema, MULTITRACK_GRAPH_SCHEMA);
    assert_eq!(
        state3.graph().canvases[&tl].direction,
        Some(TimelineDirection::Horizontal)
    );
    assert_eq!(state3.graph().timechain(tl), vec![(e1, e2)]);
    for id in [e1, e2, e3] {
        assert_eq!(
            state3.graph().node(id)?.schedule,
            Some(ScheduleStatus::Normal)
        );
        assert_eq!(state3.graph().node(id)?.geometry()?, Some(geom));
    }

    // Legal legacy schema-2 graph reusing same SegmentId seg1 across two DIFFERENT canvases must
    // migrate deterministically without refusal, remapping only the colliding canvas while
    // preserving intra-canvas chains and breaks on both canvases.
    let tl_other = CanvasId::new();
    let e_other_1 = OccurrenceId::new();
    let e_other_2 = OccurrenceId::new();
    let mut g_dup = state2.graph().clone();
    g_dup.canvases.insert(
        tl_other,
        Canvas {
            id: tl_other,
            title: "OtherTL".into(),
            narrative: Narrative::Timeline,
            owner: None,
            direction: None,
        },
    );
    for (id, day) in [(e_other_1, "2026-02-01"), (e_other_2, "2026-02-02")] {
        g_dup.occurrences.insert(
            id,
            Occurrence {
                id,
                module: ModuleId::new(),
                canvas: tl_other,
                parent: None,
                x: 0.0,
                y: 0.0,
                pinned: false,
                collapsed: false,
                hide_subcanvas: false,
                date: Some(EventDate::new(day, None)?),
                segment: Some(seg1),
                order: 0,
                shape: Some(geom.shape()),
                width: Some(geom.width()),
                height: Some(geom.height()),
                track: None,
                schedule: None,
            },
        );
    }
    let state2_dup = GraphState::new(g_dup)?;
    let t_other = TrackSpec {
        id: TrackId::new(),
        name: "OtherTrack".into(),
        color: "#445566".parse()?,
        position: 0.0,
    };
    let mut dup_upgrades = upgrades.clone();
    dup_upgrades.insert(
        tl_other,
        TimelineCanvasUpgrade {
            direction: TimelineDirection::Vertical,
            tracks: vec![t_other.clone()],
        },
    );
    let mut dup_tracks = good_tracks.clone();
    dup_tracks.insert(e_other_1, t_other.id);
    dup_tracks.insert(e_other_2, t_other.id);
    let migrated_a = state2_dup.with_multitrack(&dup_upgrades, &dup_tracks)?;
    let migrated_b = state2_dup.with_multitrack(&dup_upgrades, &dup_tracks)?;
    assert_eq!(migrated_a.render()?, migrated_b.render()?);
    assert_eq!(migrated_a.graph().timechain(tl), vec![(e1, e2)]);
    assert_eq!(
        migrated_a.graph().timechain(tl_other),
        vec![(e_other_1, e_other_2)]
    );
    Ok(())
}

#[test]
fn recycle_schema4_promotion_and_cross_version_restore_preserve_breaks_and_tracks() -> TestResult {
    // 1. Delete promotion on schema 3 timeline: Point(M) promotes surviving direct orphans
    //    (both undated inheriting root date/order and already-dated preserving date) onto M's track,
    //    preserves grandchildren under promoted parents, guards concurrent edits, and restores byte-identically!
    let mut s = empty_schema3()?;
    let tl = CanvasId::new();
    s = s.apply(GraphEdit::CreateCanvas(timeline_canvas_3(
        tl,
        None,
        TimelineDirection::Vertical,
    )))?;
    let tr = make_track(tl, "Main", "#447755", 0.0)?;
    let mod_shared = ModuleId::new();
    let m1 = main_event(
        tl,
        tr.id,
        mod_shared,
        "2026-07-01",
        None,
        0,
        ScheduleStatus::Normal,
    )?;
    let f1 = free_child_node(
        tl,
        m1.id,
        ModuleId::new(),
        None,
        ScheduleStatus::TodoIncomplete,
    )?;
    let f_dated = free_child_node(
        tl,
        m1.id,
        ModuleId::new(),
        Some(EventDate::new("2026-06-25", None)?),
        ScheduleStatus::AppointmentComplete,
    )?;
    let f_same_date = free_child_node(
        tl,
        m1.id,
        ModuleId::new(),
        Some(EventDate::new("2026-07-01", None)?),
        ScheduleStatus::TodoComplete,
    )?;
    let f2 = free_child_node(
        tl,
        f1.id,
        mod_shared,
        Some(EventDate::new("2026-07-02", None)?),
        ScheduleStatus::AppointmentIncomplete,
    )?;
    s = s
        .apply(GraphEdit::CreateTrackWithEvent {
            track: tr.clone(),
            event: m1.clone(),
        })?
        .apply(GraphEdit::AddFreeChild(f1.clone()))?
        .apply(GraphEdit::AddFreeChild(f_dated.clone()))?
        .apply(GraphEdit::AddFreeChild(f_same_date.clone()))?
        .apply(GraphEdit::AddFreeChild(f2.clone()))?;

    // Point-only removal of root M promotes f1, f_dated, f_same_date while keeping f2 under f1!
    let root_plan = GraphRecyclePlan::new(&s, RecycleTarget::Point(m1.id))?;
    assert_eq!(
        root_plan.impact().promoted,
        [f1.id, f_dated.id, f_same_date.id].into()
    );
    assert_eq!(
        root_plan.impact().reparented,
        [f1.id, f_dated.id, f_same_date.id].into()
    );
    let rem = root_plan.remaining().graph();
    assert_eq!(rem.node(f1.id)?.parent, None);
    assert_eq!(rem.node(f1.id)?.track, Some(tr.id));
    assert_eq!(rem.node(f1.id)?.date, m1.date);
    assert_eq!(rem.node(f1.id)?.schedule, f1.schedule);
    assert_eq!(rem.node(f_dated.id)?.date, f_dated.date);
    assert_eq!(rem.node(f_same_date.id)?.date, m1.date);
    assert!(rem.node(f_same_date.id)?.order < rem.node(f1.id)?.order);
    // Grandchild f2 stays under f1 and inherits track via f1!
    assert_eq!(rem.node(f2.id)?.parent, Some(f1.id));
    assert_eq!(rem.derived_track(f2.id)?, Some(tr.id));
    // Reattaching restores exact original graph including nullable date & parent/order.
    assert_eq!(
        root_plan
            .restore_into(root_plan.remaining(), &BTreeMap::new())?
            .render()?,
        s.render()?
    );
    // Guard against overwriting concurrent changes to promoted fields (date, order, track, segment).
    let mutated_date = root_plan.remaining().apply(GraphEdit::SetEventDate {
        occurrence: f1.id,
        date: EventDate::new("2026-07-09", None)?,
    })?;
    assert!(matches!(
        root_plan.restore_into(&mutated_date, &BTreeMap::new()),
        Err(RecycleError::ReparentConflict(id)) if id == f1.id
    ));
    let mut mutated_order_graph = root_plan.remaining().graph().clone();
    mutated_order_graph
        .occurrences
        .get_mut(&f1.id)
        .ok_or("f1")?
        .order = 99;
    assert!(matches!(
        root_plan.restore_into(&GraphState::new(mutated_order_graph)?, &BTreeMap::new()),
        Err(RecycleError::ReparentConflict(id)) if id == f1.id
    ));

    // Whole-branch removal of M removes [m1, f1, f_dated, f_same_date, f2] and uses record schema 4!
    let branch_plan = GraphRecyclePlan::new(&s, RecycleTarget::Occurrence(m1.id))?;
    assert_eq!(
        branch_plan.impact().occurrences,
        [m1.id, f1.id, f_dated.id, f_same_date.id, f2.id].into()
    );
    let branch_json: serde_json::Value = serde_json::from_str(&branch_plan.render()?)?;
    assert_eq!(branch_json["schema"], 4);
    assert_eq!(
        GraphRecyclePlan::parse(&branch_plan.render()?)?,
        branch_plan
    );

    // Point-only removal of middle F1 promotes F2 to M and preserves derived track; restore reattaches F2 -> F1.
    let f1_plan = GraphRecyclePlan::new(&s, RecycleTarget::Point(f1.id))?;
    assert_eq!(f1_plan.remaining().graph().node(f2.id)?.parent, Some(m1.id));
    assert_eq!(
        f1_plan.remaining().graph().derived_track(f2.id)?,
        Some(tr.id)
    );
    let f1_val: serde_json::Value = serde_json::from_str(&f1_plan.render()?)?;
    assert_eq!(f1_val["schema"], 4);
    for wrong in [1u32, 2, 3, 99] {
        let mut bad = f1_val.clone();
        bad["schema"] = wrong.into();
        assert!(matches!(
            GraphRecyclePlan::parse(&bad.to_string()),
            Err(RecycleError::Core(Error::Schema(w))) if w == wrong
        ));
    }
    assert_eq!(
        f1_plan.restore_into(f1_plan.remaining(), &BTreeMap::new())?,
        s
    );

    // Deterministic cross-track restore when original segment remains occupied on original track.
    let tr_alt = make_track(tl, "Alt", "#664422", 300.0)?;
    let s_b = main_event(
        tl,
        tr.id,
        ModuleId::new(),
        "2026-07-10",
        None,
        0,
        ScheduleStatus::Normal,
    )?;
    let s_c = main_event(
        tl,
        tr_alt.id,
        ModuleId::new(),
        "2026-07-11",
        None,
        0,
        ScheduleStatus::Normal,
    )?;
    let s_two = s.apply(GraphEdit::InsertTimeline(s_b.clone()))?.apply(
        GraphEdit::CreateTrackWithEvent {
            track: tr_alt.clone(),
            event: s_c,
        },
    )?;
    let del_b = GraphRecyclePlan::new(&s_two, RecycleTarget::Point(s_b.id))?;
    let cross_opts = RestoreOptions {
        tracks: BTreeMap::from([(s_b.id, tr_alt.id)]),
        ..Default::default()
    };
    let r_once = del_b.restore_into_with_options(del_b.remaining(), &cross_opts)?;
    let r_again = del_b.restore_into_with_options(del_b.remaining(), &cross_opts)?;
    assert_eq!(r_once.render()?, r_again.render()?);
    assert_ne!(
        r_once.graph().node(s_b.id)?.segment,
        s_two.graph().node(s_b.id)?.segment
    );

    // 2. Restore schema 1 legacy timeline archive (two segments segA, segB + break) into schema 3:
    //    must demand geometry AND explicit tracks; restores break semantics & isolates cross-track segments!
    let mut g1 = GraphState::new(Graph::default())?;
    let tl1 = CanvasId::new();
    let owned_sub = CanvasId::new();
    let e_a = OccurrenceId::new();
    let e_b = OccurrenceId::new();
    let e_c = OccurrenceId::new();
    let sub_node = OccurrenceId::new();
    let seg_a = SegmentId::new();
    let seg_b = SegmentId::new();
    let legacy_occ = |id, canvas, day, seg, order| Occurrence {
        id,
        module: ModuleId::new(),
        canvas,
        parent: None,
        x: 1.0,
        y: 2.0,
        pinned: false,
        collapsed: false,
        hide_subcanvas: false,
        date: Some(EventDate::new(day, None).unwrap_or_else(|_| unreachable!())),
        segment: Some(seg),
        order,
        shape: None,
        width: None,
        height: None,
        track: None,
        schedule: None,
    };
    g1 = g1
        .apply(GraphEdit::CreateCanvas(Canvas {
            id: tl1,
            title: "Arch".into(),
            narrative: Narrative::Timeline,
            owner: None,
            direction: None,
        }))?
        .apply(GraphEdit::AddOccurrence(legacy_occ(
            e_a,
            tl1,
            "2026-01-01",
            seg_a,
            0,
        )))?
        .apply(GraphEdit::AddOccurrence(legacy_occ(
            e_b,
            tl1,
            "2026-01-02",
            seg_a,
            0,
        )))?
        .apply(GraphEdit::AddOccurrence(legacy_occ(
            e_c,
            tl1,
            "2026-01-03",
            seg_b,
            0,
        )))?
        .apply(GraphEdit::CreateCanvas(Canvas {
            id: owned_sub,
            title: "OwnedSub".into(),
            narrative: Narrative::Timeline,
            owner: Some(e_a),
            direction: None,
        }))?
        .apply(GraphEdit::AddOccurrence(legacy_occ(
            sub_node,
            owned_sub,
            "2026-01-04",
            SegmentId::new(),
            0,
        )))?;
    let batch = RecycleTarget::points(&g1, [e_a, e_b, e_c])?;
    let plan1 = GraphRecyclePlan::new(&g1, batch)?;
    let arch_val: serde_json::Value = serde_json::from_str(&plan1.render()?)?;
    assert_eq!(arch_val["schema"], 3);
    assert!(plan1.render().is_ok());

    let tr1_dest = TrackSpec {
        id: TrackId::new(),
        name: "Dest1".into(),
        color: "#114477".parse()?,
        position: 0.0,
    };
    let tr2_dest = TrackSpec {
        id: TrackId::new(),
        name: "Dest2".into(),
        color: "#774411".parse()?,
        position: 100.0,
    };
    let sub_tr = TrackSpec {
        id: TrackId::new(),
        name: "SubTrack".into(),
        color: "#336699".parse()?,
        position: 0.0,
    };
    let dest3 = empty_schema3()?
        .apply(GraphEdit::CreateCanvas(timeline_canvas_3(
            tl1,
            None,
            TimelineDirection::Vertical,
        )))?
        .apply(GraphEdit::CreateTrackWithEvent {
            track: Track {
                id: tr1_dest.id,
                canvas: tl1,
                name: tr1_dest.name.clone(),
                color: tr1_dest.color.clone(),
                position: tr1_dest.position,
            },
            event: main_event(
                tl1,
                tr1_dest.id,
                ModuleId::new(),
                "2026-01-10",
                None,
                0,
                ScheduleStatus::Normal,
            )?,
        })?
        .apply(GraphEdit::CreateTrackWithEvent {
            track: Track {
                id: tr2_dest.id,
                canvas: tl1,
                name: tr2_dest.name.clone(),
                color: tr2_dest.color.clone(),
                position: tr2_dest.position,
            },
            event: main_event(
                tl1,
                tr2_dest.id,
                ModuleId::new(),
                "2026-01-11",
                None,
                0,
                ScheduleStatus::Normal,
            )?,
        })?;

    // Missing geometry -> GeometryRequired.
    assert!(matches!(
        plan1.restore_into(&dest3, &BTreeMap::new()),
        Err(RecycleError::GeometryRequired(_))
    ));
    let geom_map = BTreeMap::from([
        (e_a, circle(160.0)?),
        (e_b, circle(160.0)?),
        (e_c, circle(160.0)?),
        (sub_node, circle(160.0)?),
    ]);
    // Missing owned timeline subcanvas upgrade -> TimelineCanvasRequired.
    assert!(matches!(
        plan1.restore_into_with_options(
            &dest3,
            &RestoreOptions {
                geometry: geom_map.clone(),
                ..Default::default()
            }
        ),
        Err(RecycleError::TimelineCanvasRequired(cid)) if cid == owned_sub
    ));
    let sub_upgrades = BTreeMap::from([(
        owned_sub,
        TimelineCanvasUpgrade {
            direction: TimelineDirection::Horizontal,
            tracks: vec![sub_tr.clone()],
        },
    )]);
    // Missing occurrence track assignment -> TrackRequired.
    assert!(matches!(
        plan1.restore_into_with_options(
            &dest3,
            &RestoreOptions {
                geometry: geom_map.clone(),
                canvas_tracks: sub_upgrades.clone(),
                ..Default::default()
            }
        ),
        Err(RecycleError::TrackRequired(_))
    ));
    // Splitting same original segment seg_a across Dest1 and Dest2 isolates segments safely while preserving seg_a != seg_b break!
    let restored3 = plan1.restore_into_with_options(
        &dest3,
        &RestoreOptions {
            placements: BTreeMap::new(),
            geometry: geom_map,
            tracks: BTreeMap::from([
                (e_a, tr1_dest.id),
                (e_b, tr2_dest.id),
                (e_c, tr2_dest.id),
                (sub_node, sub_tr.id),
            ]),
            canvas_tracks: sub_upgrades,
        },
    )?;
    assert_ne!(
        restored3.graph().node(e_a)?.segment,
        restored3.graph().node(e_b)?.segment
    );
    assert_ne!(
        restored3.graph().node(e_b)?.segment,
        restored3.graph().node(e_c)?.segment
    );
    assert_eq!(restored3.graph().node(sub_node)?.track, Some(sub_tr.id));
    Ok(())
}

#[test]
fn part4_schema_guards_and_view_regression_boundaries() -> TestResult {
    // 1. Legacy schemas (1 & 2) must reject non-empty tracks, and schema 2 must reject schema 3 edits.
    for schema in [GRAPH_SCHEMA, GEOMETRY_GRAPH_SCHEMA] {
        let cid = CanvasId::new();
        let tr = make_track(cid, "LegacyTrack", "#3B6E8C", 0.0)?;
        let mut bad_graph = Graph {
            schema,
            ..Graph::default()
        };
        bad_graph.canvases.insert(
            cid,
            Canvas {
                id: cid,
                title: "TL".into(),
                narrative: Narrative::Timeline,
                owner: None,
                direction: None,
            },
        );
        bad_graph.tracks.insert(tr.id, tr.clone());
        assert!(matches!(
            GraphState::new(bad_graph),
            Err(Error::Graph(ref msg)) if msg.contains("tracks require graph schema 3")
        ));

        let mut legacy = GraphState::new(Graph {
            schema,
            ..Graph::default()
        })?
        .apply(GraphEdit::CreateCanvas(Canvas {
            id: cid,
            title: "TL".into(),
            narrative: Narrative::Timeline,
            owner: None,
            direction: None,
        }))?;
        let ev_id = OccurrenceId::new();
        let ev_mod = ModuleId::new();
        let geom = if schema == GEOMETRY_GRAPH_SCHEMA {
            Some(circle(160.0)?)
        } else {
            None
        };
        legacy = legacy.apply(GraphEdit::InsertTimeline(Occurrence {
            id: ev_id,
            module: ev_mod,
            canvas: cid,
            parent: None,
            x: 0.0,
            y: 0.0,
            pinned: false,
            collapsed: false,
            hide_subcanvas: false,
            date: Some(EventDate::new("2026-01-01", None)?),
            segment: None,
            order: 0,
            shape: geom.map(|g| g.shape()),
            width: geom.map(|g| g.width()),
            height: geom.map(|g| g.height()),
            track: None,
            schedule: None,
        }))?;
        let missing_canvas = CanvasId::new();
        let missing_track = Track {
            id: TrackId::new(),
            canvas: missing_canvas,
            name: "MissingCanvasTrack".into(),
            color: "#3B6E8C".parse()?,
            position: 0.0,
        };
        assert!(matches!(
            legacy.apply(GraphEdit::CreateTrackWithEvent {
                track: missing_track.clone(),
                event: main_event(
                    missing_canvas,
                    missing_track.id,
                    ModuleId::new(),
                    "2026-01-02",
                    None,
                    0,
                    ScheduleStatus::Normal,
                )?,
            }),
            Err(Error::Graph(ref msg)) if msg.contains("tracks require graph schema 3")
        ));
        assert!(matches!(
            legacy.apply(GraphEdit::AddFreeChild(free_child_node(
                missing_canvas,
                ev_id,
                ModuleId::new(),
                None,
                ScheduleStatus::Normal,
            )?)),
            Err(Error::Graph(ref msg)) if msg.contains("timeline free children require graph schema 3")
        ));
        assert!(matches!(
            legacy.apply(GraphEdit::SetFreeChildDate {
                occurrence: OccurrenceId::new(),
                date: None,
            }),
            Err(Error::Graph(ref msg)) if msg.contains("timeline free children require graph schema 3")
        ));
        assert!(matches!(
            legacy.apply(GraphEdit::ChangeTimelineDirection {
                canvas: missing_canvas,
                direction: TimelineDirection::Horizontal,
            }),
            Err(Error::Graph(ref msg)) if msg.contains("timeline direction requires graph schema 3")
        ));
        assert!(matches!(
            legacy.apply(GraphEdit::SetTrackPosition {
                track: TrackId::new(),
                position: 100.0,
            }),
            Err(Error::Graph(ref msg)) if msg.contains("tracks require graph schema 3")
        ));
        assert!(matches!(
            legacy.apply(GraphEdit::SetSchedule {
                occurrence: OccurrenceId::new(),
                schedule: ScheduleStatus::TodoIncomplete,
            }),
            Err(Error::Graph(ref msg)) if msg.contains("occurrence schedule requires graph schema 3")
        ));
        if schema == GEOMETRY_GRAPH_SCHEMA {
            let cid2 = CanvasId::new();
            let ev2_id = OccurrenceId::new();
            let mut two_tl = legacy.apply(GraphEdit::CreateCanvas(Canvas {
                id: cid2,
                title: "TL2".into(),
                narrative: Narrative::Timeline,
                owner: None,
                direction: None,
            }))?;
            two_tl = two_tl.apply(GraphEdit::InsertTimeline(Occurrence {
                id: ev2_id,
                module: ModuleId::new(),
                canvas: cid2,
                parent: None,
                x: 0.0,
                y: 0.0,
                pinned: false,
                collapsed: false,
                hide_subcanvas: false,
                date: Some(EventDate::new("2026-01-03", None)?),
                segment: None,
                order: 0,
                shape: geom.map(|g| g.shape()),
                width: geom.map(|g| g.width()),
                height: geom.map(|g| g.height()),
                track: None,
                schedule: None,
            }))?;
            let shared_seg = two_tl.graph().node(ev_id)?.segment;
            let mut g_shared = two_tl.graph().clone();
            if let Some(node) = g_shared.occurrences.get_mut(&ev2_id) {
                node.segment = shared_seg;
            }
            let two_tl = GraphState::new(g_shared)?;
            let tr1_spec = TrackSpec {
                id: TrackId::new(),
                name: "TL1".into(),
                color: "#3B6E8C".parse()?,
                position: 0.0,
            };
            let tr2_spec = TrackSpec {
                id: TrackId::new(),
                name: "TL2".into(),
                color: "#3B6E8C".parse()?,
                position: 0.0,
            };
            let upgrades = BTreeMap::from([
                (
                    cid,
                    TimelineCanvasUpgrade {
                        direction: TimelineDirection::Vertical,
                        tracks: vec![tr1_spec.clone()],
                    },
                ),
                (
                    cid2,
                    TimelineCanvasUpgrade {
                        direction: TimelineDirection::Vertical,
                        tracks: vec![tr2_spec.clone()],
                    },
                ),
            ]);
            let occ_tracks = BTreeMap::from([(ev_id, tr1_spec.id), (ev2_id, tr2_spec.id)]);
            let m1 = two_tl.with_multitrack(&upgrades, &occ_tracks)?;
            let m2 = two_tl.with_multitrack(&upgrades, &occ_tracks)?;
            assert_eq!(m1.graph(), m2.graph());
        }
    }

    // 2. Schema 3 node validation, edit guards, and mindmap canvas_view ordering.
    let tl1 = CanvasId::new();
    let tl2 = CanvasId::new();
    let mm = CanvasId::new();
    let tr1 = make_track(tl1, "Main", "#3B6E8C", 0.0)?;
    let tr2 = make_track(tl2, "Other", "#3B6E8C", 0.0)?;
    let e1 = main_event(
        tl1,
        tr1.id,
        ModuleId::new(),
        "2026-02-01",
        None,
        0,
        ScheduleStatus::Normal,
    )?;
    let e2 = main_event(
        tl2,
        tr2.id,
        ModuleId::new(),
        "2026-02-02",
        None,
        0,
        ScheduleStatus::Normal,
    )?;
    let mut ids = [OccurrenceId::new(), OccurrenceId::new()];
    ids.sort();
    let [mm_child_id, mm_parent_id] = ids;

    let mut s3 = empty_schema3()?
        .apply(GraphEdit::CreateCanvas(timeline_canvas_3(
            tl1,
            None,
            TimelineDirection::Vertical,
        )))?
        .apply(GraphEdit::CreateCanvas(timeline_canvas_3(
            tl2,
            None,
            TimelineDirection::Vertical,
        )))?
        .apply(GraphEdit::CreateCanvas(mindmap_canvas_3(mm, None)))?
        .apply(GraphEdit::CreateTrackWithEvent {
            track: tr1.clone(),
            event: e1.clone(),
        })?
        .apply(GraphEdit::CreateTrackWithEvent {
            track: tr2.clone(),
            event: e2.clone(),
        })?;
    let fc = free_child_node(
        tl1,
        e1.id,
        ModuleId::new(),
        Some(EventDate::new("2026-02-03", None)?),
        ScheduleStatus::Normal,
    )?;
    s3 = s3.apply(GraphEdit::AddFreeChild(fc.clone()))?;

    // Mindmap parent/child with child_id < parent_id: canvas_view must keep id order (not push child after parent).
    let g_mm = circle(160.0)?;
    s3 = s3
        .apply(GraphEdit::AddOccurrence(Occurrence {
            id: mm_parent_id,
            module: ModuleId::new(),
            canvas: mm,
            parent: None,
            x: 0.0,
            y: 0.0,
            pinned: false,
            collapsed: false,
            hide_subcanvas: false,
            date: None,
            segment: None,
            order: 0,
            shape: Some(g_mm.shape()),
            width: Some(g_mm.width()),
            height: Some(g_mm.height()),
            track: None,
            schedule: Some(ScheduleStatus::Normal),
        }))?
        .apply(GraphEdit::AddOccurrence(Occurrence {
            id: mm_child_id,
            module: ModuleId::new(),
            canvas: mm,
            parent: Some(mm_parent_id),
            x: 50.0,
            y: 50.0,
            pinned: false,
            collapsed: false,
            hide_subcanvas: false,
            date: None,
            segment: None,
            order: 0,
            shape: Some(g_mm.shape()),
            width: Some(g_mm.width()),
            height: Some(g_mm.height()),
            track: None,
            schedule: Some(ScheduleStatus::Normal),
        }))?;
    let mm_view = s3.canvas_view(mm)?;
    let mm_ids: Vec<_> = mm_view.nodes.iter().map(|n| n.occurrence.id).collect();
    assert_eq!(mm_ids, vec![mm_child_id, mm_parent_id]);

    // Validate_node_narrative: free child in graph with only track OR only segment must be rejected.
    let mut bad_track_child =
        free_child_node(tl1, e1.id, ModuleId::new(), None, ScheduleStatus::Normal)?;
    bad_track_child.track = Some(tr1.id);
    let mut g_bad1 = s3.graph().clone();
    g_bad1
        .occurrences
        .insert(bad_track_child.id, bad_track_child.clone());
    assert!(GraphState::new(g_bad1).is_err());

    let mut bad_seg_child =
        free_child_node(tl1, e1.id, ModuleId::new(), None, ScheduleStatus::Normal)?;
    bad_seg_child.segment = Some(SegmentId::new());
    let mut g_bad2 = s3.graph().clone();
    g_bad2
        .occurrences
        .insert(bad_seg_child.id, bad_seg_child.clone());
    assert!(GraphState::new(g_bad2).is_err());

    // AddFreeChild guards: only track or only segment must be rejected before coordinate checks.
    bad_track_child.x = f64::NAN;
    bad_seg_child.x = f64::NAN;
    assert!(matches!(
        s3.apply(GraphEdit::AddFreeChild(bad_track_child)),
        Err(Error::Graph(ref msg)) if msg.contains("derives track")
    ));
    assert!(matches!(
        s3.apply(GraphEdit::AddFreeChild(bad_seg_child)),
        Err(Error::Graph(ref msg)) if msg.contains("derives track")
    ));

    // InsertTimeline rejects parent in schema 3.
    let mut insert_with_parent = main_event(
        tl1,
        tr1.id,
        ModuleId::new(),
        "2026-02-04",
        None,
        0,
        ScheduleStatus::Normal,
    )?;
    insert_with_parent.parent = Some(e1.id);
    assert!(matches!(
        s3.apply(GraphEdit::InsertTimeline(insert_with_parent)),
        Err(Error::Graph(ref msg)) if msg.contains("AddFreeChild")
    ));

    // CreateTrackWithEvent guards: same canvas wrong track, wrong canvas same track.
    let tr_new = make_track(tl1, "Extra", "#3B6E8C", 240.0)?;
    let mut ev_wrong_track = main_event(
        tl1,
        tr1.id,
        ModuleId::new(),
        "2026-02-05",
        None,
        0,
        ScheduleStatus::Normal,
    )?;
    assert!(
        s3.apply(GraphEdit::CreateTrackWithEvent {
            track: tr_new.clone(),
            event: ev_wrong_track.clone(),
        })
        .is_err()
    );
    ev_wrong_track.canvas = tl2;
    ev_wrong_track.track = Some(tr_new.id);
    assert!(
        s3.apply(GraphEdit::CreateTrackWithEvent {
            track: tr_new,
            event: ev_wrong_track,
        })
        .is_err()
    );

    // SetEvent succeeds on schema 3 main event, fails on free child; SetEventDate fails on free child.
    let updated_main = s3.apply(GraphEdit::SetEvent {
        occurrence: e1.id,
        date: EventDate::new("2026-02-06", None)?,
        order: 3,
    })?;
    assert_eq!(updated_main.graph().node(e1.id)?.order, 3);
    assert!(matches!(
        s3.apply(GraphEdit::SetEvent {
            occurrence: fc.id,
            date: EventDate::new("2026-02-06", None)?,
            order: 0,
        }),
        Err(Error::Graph(ref msg)) if msg.contains("free child does not participate")
    ));
    assert!(matches!(
        s3.apply(GraphEdit::SetEventDate {
            occurrence: fc.id,
            date: EventDate::new("2026-02-06", None)?,
        }),
        Err(Error::Graph(ref msg)) if msg.contains("SetFreeChildDate")
    ));

    // SetFreeChildDate rejects main timeline event and mindmap child.
    assert!(
        s3.apply(GraphEdit::SetFreeChildDate {
            occurrence: e1.id,
            date: None,
        })
        .is_err()
    );
    assert!(
        s3.apply(GraphEdit::SetFreeChildDate {
            occurrence: mm_child_id,
            date: None,
        })
        .is_err()
    );

    // SplitTimeline and JoinTimeline reject either endpoint being a free child.
    assert!(matches!(
        s3.apply(GraphEdit::SplitTimeline {
            from: e1.id,
            to: fc.id,
            segment: SegmentId::new(),
        }),
        Err(Error::Graph(ref msg)) if msg.contains("free children cannot join or split")
    ));
    assert!(matches!(
        s3.apply(GraphEdit::SplitTimeline {
            from: fc.id,
            to: e1.id,
            segment: SegmentId::new(),
        }),
        Err(Error::Graph(ref msg)) if msg.contains("free children cannot join or split")
    ));
    assert!(matches!(
        s3.apply(GraphEdit::JoinTimeline {
            from: e1.id,
            to: fc.id,
        }),
        Err(Error::Graph(ref msg)) if msg.contains("free children cannot join or split")
    ));
    assert!(matches!(
        s3.apply(GraphEdit::JoinTimeline {
            from: fc.id,
            to: e1.id,
        }),
        Err(Error::Graph(ref msg)) if msg.contains("free children cannot join or split")
    ));

    Ok(())
}

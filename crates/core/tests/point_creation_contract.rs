use dian_core::*;
type TestResult = std::result::Result<(), Box<dyn std::error::Error>>;

fn canvas(narrative: Narrative, modern: bool) -> dian_core::Result<(GraphState, CanvasId)> {
    let id = CanvasId::new();
    let mut state = GraphState::new(Graph::default())?;
    if modern {
        state = state.with_geometry(&Default::default())?;
    }
    Ok((
        state.apply(GraphEdit::CreateCanvas(Canvas {
            id,
            title: "图".into(),
            narrative,
            owner: None,
            direction: None,
        }))?,
        id,
    ))
}
fn options(canvas: CanvasId) -> dian_core::Result<PointOptions> {
    Ok(PointOptions {
        canvas,
        parent: None,
        center: (100.0, 200.0),
        geometry: NodeGeometry::new(NodeShape::Capsule, 240.0, 96.0)?,
        date: None,
        track: None,
        new_track: None,
        schedule: None,
    })
}
fn apply(state: &GraphState, proposal: &PointProposal) -> dian_core::Result<GraphState> {
    proposal
        .edits
        .iter()
        .try_fold(state.clone(), |s, e| s.apply(e.clone()))
}

#[test]
fn blank_creation_allocates_distinct_identities_and_preserves_tapped_center_and_schema()
-> TestResult {
    for modern in [false, true] {
        let (state, id) = canvas(Narrative::Mindmap, modern)?;
        let before = state.render()?;
        let first = state.propose_point(options(id)?)?;
        let second = state.propose_point(options(id)?)?;
        assert_ne!(first.node.id, second.node.id);
        assert_ne!(first.node.module, second.node.module);
        assert!(!first.node.pinned);
        assert_eq!(
            (first.node.x, first.node.y),
            if modern {
                (-20.0, 152.0)
            } else {
                (30.0, 162.0)
            }
        );
        assert_eq!(first.node.geometry()?.is_some(), modern);
        assert_eq!(apply(&state, &first)?.graph().occurrences.len(), 1);
        assert_eq!(state.render()?, before);
    }
    Ok(())
}

#[test]
fn child_inherits_shape_uses_medium_size_and_expands_parent_in_one_candidate() -> TestResult {
    let (state, id) = canvas(Narrative::Mindmap, true)?;
    let parent = state.propose_point(options(id)?)?;
    let state = apply(&state, &parent)?.apply(GraphEdit::SetCollapsed {
        occurrence: parent.node.id,
        collapsed: true,
    })?;
    let mut input = options(id)?;
    input.parent = Some(parent.node.id);
    input.geometry = NodeGeometry::new(NodeShape::Circle, 480.0, 480.0)?;
    let child = state.propose_point(input)?;
    assert_eq!(
        child.node.geometry()?,
        Some(NodeGeometry::new(NodeShape::Capsule, 160.0, 160.0)?)
    );
    assert_eq!((child.node.x, child.node.y), (20.0, 120.0));
    let next = apply(&state, &child)?;
    assert!(!next.graph().node(parent.node.id)?.collapsed);
    assert!(state.graph().node(parent.node.id)?.collapsed);
    assert_eq!(
        next.graph().node(child.node.id)?.parent,
        Some(parent.node.id)
    );
    Ok(())
}

#[test]
fn invalid_centers_parents_and_narratives_never_produce_a_proposal() -> TestResult {
    let (state, id) = canvas(Narrative::Mindmap, true)?;
    let before = state.render()?;
    for x in [f64::NAN, f64::INFINITY, -1_000_001.0, 1_000_500.0] {
        let mut input = options(id)?;
        input.center.0 = x;
        assert!(state.propose_point(input).is_err());
    }
    let mut input = options(id)?;
    input.parent = Some(OccurrenceId::new());
    assert!(state.propose_point(input).is_err());
    let mut input = options(id)?;
    input.date = Some(EventDate::new("2026-11-15", None)?);
    assert!(state.propose_point(input).is_err());
    let (timeline, timeline_id) = canvas(Narrative::Timeline, true)?;
    assert!(timeline.propose_point(options(timeline_id)?).is_err());
    assert_eq!(state.render()?, before);
    Ok(())
}

#[test]
fn timeline_creation_appends_exact_date_and_refuses_overflow_without_renumbering() -> TestResult {
    let (state, id) = canvas(Narrative::Timeline, true)?;
    let input = || -> dian_core::Result<PointOptions> {
        let mut input = options(id)?;
        input.date = Some(EventDate::new("2026-11-15", None)?);
        Ok(input)
    };
    let first = state.propose_point(input()?)?;
    let state = apply(&state, &first)?;
    let next = state.propose_point(input()?)?;
    assert_eq!(next.node.order, 1);
    let state = state.apply(GraphEdit::SetEvent {
        occurrence: first.node.id,
        date: EventDate::new("2026-11-15", None)?,
        order: u64::MAX,
    })?;
    let before = state.render()?;
    assert!(state.propose_point(input()?).is_err());
    let mut other_day = input()?;
    other_day.date = Some(EventDate::new("2026-11-16", Some("12:30"))?);
    assert_eq!(state.propose_point(other_day)?.node.order, 0);
    assert_eq!(state.render()?, before);
    Ok(())
}

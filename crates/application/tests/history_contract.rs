use dian_application::SessionHistory;
#[test]
fn history_advances_only_on_acknowledgement_and_new_action_drops_redo()
-> Result<(), Box<dyn std::error::Error>> {
    let mut history = SessionHistory::default();
    history.record("move", None, 10);
    assert_eq!(history.counts(), (1, 0, false));
    assert_eq!(history.peek(false).map(|e| e.action), Some("move"));
    assert_eq!(history.counts(), (1, 0, false)); // Preparation/failure has no acknowledgement.
    history.acknowledge(false)?;
    assert_eq!(history.counts(), (0, 1, false));
    history.acknowledge(true)?;
    history.acknowledge(false)?;
    history.record("resize", None, 10);
    assert_eq!(history.counts(), (1, 0, false));
    assert!(history.acknowledge(true).is_err());
    Ok(())
}
#[test]
fn history_bounds_drop_only_undo_evidence_and_report_available_range() {
    let mut history = SessionHistory::default();
    for i in 0..101 {
        history.record(i, None, 1);
    }
    assert_eq!(history.counts(), (100, 0, true));
    history.record(102, None, 32 * 1024 * 1024 + 1);
    assert_eq!(history.counts(), (0, 0, true));
    history.clear();
    assert_eq!(history.counts(), (0, 0, false));
}

#[test]
fn graph_history_records_only_nonempty_deltas_and_accounts_for_the_exact_byte_limit()
-> Result<(), Box<dyn std::error::Error>> {
    let before = dian_core::GraphState::new(dian_core::Graph::default())?;
    let canvas = dian_core::CanvasId::new();
    let after = before.apply(dian_core::GraphEdit::CreateCanvas(dian_core::Canvas {
        id: canvas,
        title: "History".into(),
        narrative: dian_core::Narrative::Mindmap,
        owner: None,
        direction: None,
    }))?;
    let delta = dian_core::GraphDelta::between(&before, &after)?;
    let mut history = SessionHistory::default();
    history.record_graph(delta, None)?;
    assert_eq!(history.counts(), (1, 0, false));
    history.acknowledge(false)?;
    history.record_graph(dian_core::GraphDelta::between(&before, &before)?, None)?;
    assert_eq!(history.counts(), (0, 1, false));
    let mut sized = SessionHistory::default();
    sized.record("maximum", None, 32 * 1024 * 1024);
    assert_eq!(sized.counts(), (1, 0, false));
    sized.record("next", None, 1);
    assert_eq!(sized.counts(), (1, 0, true));
    assert_eq!(sized.peek(false).map(|e| e.action), Some("next"));
    Ok(())
}

#[test]
fn history_memory_is_reclaimed_when_redo_is_dropped_and_old_steps_are_evicted()
-> Result<(), Box<dyn std::error::Error>> {
    let mut history = SessionHistory::default();
    history.record("old", None, 16 * 1024 * 1024);
    history.acknowledge(false)?;
    history.record("new", None, 16 * 1024 * 1024);
    history.record("last", None, 16 * 1024 * 1024);
    assert_eq!(history.counts(), (2, 0, false));
    history.record("replacement", None, 16 * 1024 * 1024);
    assert_eq!(history.counts(), (2, 0, true));
    history.record("small", None, 1);
    assert_eq!(history.counts(), (2, 0, true));
    assert_eq!(history.peek(false).map(|e| e.action), Some("small"));
    assert_eq!(
        history.iter_undo().map(|e| e.action).collect::<Vec<_>>(),
        vec!["small", "replacement"]
    );
    history.acknowledge(false)?;
    history.acknowledge(false)?;
    assert_eq!(
        history.iter_redo().map(|e| e.action).collect::<Vec<_>>(),
        vec!["replacement", "small"]
    );
    Ok(())
}

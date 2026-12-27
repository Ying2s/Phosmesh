/* Graph files reject ambiguity, invalid structure and unknown versions. Write journals
retain exact guards and preserve a missing-file create separately from failed parsing. */
use dian_core::{
    Canvas, CanvasId, Graph, GraphEdit, GraphState, GraphWritePlan, Narrative, OperationId,
    WriteDecision,
};
type TestResult = Result<(), Box<dyn std::error::Error>>;
fn state() -> dian_core::Result<GraphState> {
    GraphState::new(Graph::default())?.apply(GraphEdit::CreateCanvas(Canvas {
        id: CanvasId::new(),
        title: "画布".into(),
        narrative: Narrative::Mindmap,
        owner: None,
        direction: None,
    }))
}
#[test]
fn checked_graph_files_round_trip_and_reject_duplicate_keys_unknown_versions_and_cycles()
-> TestResult {
    let state = state()?;
    let source = state.render()?;
    assert_eq!(GraphState::parse(&source)?, state);
    let id = *state.graph().canvases.keys().next().ok_or("canvas")?;
    let value = serde_json::to_string(&state.graph().canvases[&id])?;
    let duplicate = format!(
        r#"{{"schema":1,"canvases":{{"{id}":{value},"{id}":{value}}},"occurrences":{{}},"relationships":{{}},"tags":{{}}}}"#
    );
    assert!(GraphState::parse(&duplicate).is_err());
    assert!(GraphState::parse(&source.replacen("\"schema\":1", "\"schema\":99", 1)).is_err());
    assert!(GraphState::parse(&source.replacen('{', "{\"schema\":1,", 1)).is_err());
    assert!(GraphState::parse("truncated").is_err());
    Ok(())
}
#[test]
fn graph_journals_keep_exact_bytes_and_classify_later_changes_and_deletion() -> TestResult {
    let before = state()?.render()?;
    let after = state()?.render()?;
    let baseline = format!(" {before}\n");
    let plan = GraphWritePlan::new(OperationId::new(), Some(baseline.clone()), after.clone())?;
    assert_eq!(plan.baseline(), Some(baseline.as_str()));
    assert_eq!(plan.proposed(), after);
    assert_eq!(
        GraphWritePlan::parse_journal(&plan.render_journal()?)?,
        plan
    );
    assert!(matches!(
        plan.reconcile(Some(&baseline)),
        WriteDecision::Apply
    ));
    assert!(matches!(
        plan.reconcile(Some(&before)),
        WriteDecision::Conflict { .. }
    ));
    assert!(matches!(
        plan.reconcile(None),
        WriteDecision::Conflict { .. }
    ));
    assert!(matches!(
        plan.reconcile(Some(&after)),
        WriteDecision::AlreadyApplied
    ));
    assert!(plan.verify(Some(&before)).is_err());
    plan.verify(Some(&after))?;
    let create = GraphWritePlan::new(OperationId::new(), None, after)?;
    assert!(matches!(create.reconcile(None), WriteDecision::Apply));
    Ok(())
}
#[test]
fn malformed_graph_plans_and_ambiguous_journals_fail_closed() -> TestResult {
    let source = state()?.render()?;
    assert!(GraphWritePlan::new(OperationId::new(), Some("bad".into()), source.clone()).is_err());
    assert!(GraphWritePlan::new(OperationId::new(), None, "bad".into()).is_err());
    let plan = GraphWritePlan::new(OperationId::new(), None, source)?;
    let original: serde_json::Value = serde_json::from_str(&plan.render_journal()?)?;
    for field in ["schema", "operation", "baseline", "proposed"] {
        let mut changed = original.clone();
        changed.as_object_mut().ok_or("object")?.remove(field);
        assert!(GraphWritePlan::parse_journal(&changed.to_string()).is_err());
    }
    let mut changed = original.clone();
    changed["schema"] = serde_json::json!(99);
    assert!(GraphWritePlan::parse_journal(&changed.to_string()).is_err());
    let mut changed = original;
    changed["extra"] = serde_json::json!(true);
    assert!(GraphWritePlan::parse_journal(&changed.to_string()).is_err());
    Ok(())
}

#[test]
fn graph_and_journal_byte_limits_accept_the_exact_boundary_and_reject_the_next_byte() -> TestResult
{
    let mut graph = state()?.render()?;
    graph.extend(std::iter::repeat_n(' ', 4_194_304 - graph.len()));
    GraphState::parse(&graph)?;
    assert!(matches!(
        GraphState::parse(&(graph + " ")),
        Err(dian_core::Error::Limit(4_194_304))
    ));
    let source = state()?.render()?;
    let plan = GraphWritePlan::new(OperationId::new(), None, source)?;
    let mut journal = plan.render_journal()?;
    journal.extend(std::iter::repeat_n(' ', 50_332_672 - journal.len()));
    assert_eq!(GraphWritePlan::parse_journal(&journal)?, plan);
    assert!(matches!(
        GraphWritePlan::parse_journal(&(journal + " ")),
        Err(dian_core::Error::Limit(50_332_672))
    ));
    let mut exact = Graph::default();
    let exact_id = CanvasId::new();
    exact.canvases.insert(
        exact_id,
        Canvas {
            id: exact_id,
            title: String::new(),
            narrative: Narrative::Mindmap,
            owner: None,
            direction: None,
        },
    );
    let overhead = GraphState::new(exact.clone())?.render()?.len();
    exact.canvases.get_mut(&exact_id).ok_or("canvas")?.title = "x".repeat(4_194_304 - overhead);
    assert_eq!(GraphState::new(exact)?.render()?.len(), 4_194_304);
    let mut huge = Graph::default();
    let id = CanvasId::new();
    huge.canvases.insert(
        id,
        Canvas {
            id,
            title: "x".repeat(4_194_304),
            narrative: Narrative::Mindmap,
            owner: None,
            direction: None,
        },
    );
    assert!(GraphState::new(huge)?.render().is_err());
    Ok(())
}

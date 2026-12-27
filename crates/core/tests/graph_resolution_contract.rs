/* Given a pending graph save and an exact conflicting observation, an explicit choice
keeps that observation as its guard and validates the entire chosen graph. */
use dian_core::{Error, Graph, GraphState, GraphWritePlan, OperationId};
type TestResult = Result<(), Box<dyn std::error::Error>>;
#[test]
fn choices_require_a_conflict_and_a_new_identity_and_preserve_exact_guards() -> TestResult {
    let base = GraphState::new(Graph::default())?.render()?;
    let local = format!("{base} ");
    let external = format!(" {base}\n");
    let old = GraphWritePlan::new(OperationId::new(), Some(base.clone()), local.clone())?;
    let next = old.resolve(OperationId::new(), Some(external.clone()), local.clone())?;
    assert_eq!(next.baseline(), Some(external.as_str()));
    assert_eq!(next.proposed(), local);
    assert_eq!(
        GraphWritePlan::parse_journal(&next.render_journal()?)?,
        next
    );
    assert!(matches!(
        old.resolve(old.operation(), Some(external.clone()), local.clone()),
        Err(Error::OperationReuse(_))
    ));
    for observed in [Some(base), Some(local.clone())] {
        assert!(matches!(
            old.resolve(OperationId::new(), observed, local.clone()),
            Err(Error::NotConflict(_))
        ));
    }
    assert!(
        old.resolve(OperationId::new(), None, local)?
            .baseline()
            .is_none()
    );
    Ok(())
}
#[test]
fn damaged_unknown_or_structurally_invalid_graphs_cannot_be_chosen_or_used_as_guards() -> TestResult
{
    let base = GraphState::new(Graph::default())?.render()?;
    let old = GraphWritePlan::new(OperationId::new(), None, base.clone())?;
    let external = format!(" {base}");
    for invalid in [
        "truncated".into(),
        base.replace("\"schema\":1", "\"schema\":99"),
        base.replace("\"canvases\":{}", "\"canvases\":{\"invalid\":{}}"),
        " ".repeat(4_194_305),
    ] {
        assert!(
            old.resolve(OperationId::new(), Some(invalid.clone()), base.clone())
                .is_err()
        );
        assert!(
            old.resolve(OperationId::new(), Some(external.clone()), invalid)
                .is_err()
        );
    }
    Ok(())
}

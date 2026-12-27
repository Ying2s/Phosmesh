/* A v5 envelope must bind an exact graph predecessor, with strict fields and identity.
A graph successor can never authorize a document handoff or manufacture a conflict. */
use dian_application::{GraphTransaction, TransactionRecord};
use dian_core::{Graph, GraphState, GraphWritePlan, OperationId, WorkspaceId, fingerprint};
type TestResult = Result<(), Box<dyn std::error::Error>>;
fn fixture() -> Result<(GraphTransaction, String, String), Box<dyn std::error::Error>> {
    let base = GraphState::new(Graph::default())?.render()?;
    let old = GraphTransaction::new(
        WorkspaceId::new(),
        GraphWritePlan::new(OperationId::new(), Some(base.clone()), format!("{base} "))?,
    );
    let original = old.render_journal()?;
    let plan = old
        .plan()
        .resolve(OperationId::new(), Some(format!(" {base}")), base)?
        .render_journal()?;
    let header = serde_json::json!({"schema":5,"workspace":old.workspace_id(),"target":"graph","supersedes":{"operation":old.plan().operation(),"fingerprint":fingerprint(original.as_bytes())}});
    Ok((old, original, format!("{header}\n{plan}")))
}
#[test]
fn graph_successors_round_trip_and_bind_exact_predecessor_bytes_and_resource() -> TestResult {
    let (old, original, source) = fixture()?;
    let next = GraphTransaction::parse_journal(&source)?;
    assert_eq!(next.supersedes(), Some(old.plan().operation()));
    assert_eq!(
        GraphTransaction::parse_journal(&next.render_journal()?)?,
        next
    );
    next.verify_predecessor(&original)?;
    let record = TransactionRecord::parse_journal(&source)?;
    assert_eq!(record.supersedes(), old.plan().operation().into());
    record.verify_predecessor(&original)?;
    assert!(next.verify_predecessor(&(original.clone() + " ")).is_err());
    assert!(old.verify_predecessor(&original).is_err());
    let doc = dian_core::Document::new("note".into(), "#123456".parse()?).render()?;
    let tx = dian_application::Transaction::new(
        old.workspace_id(),
        dian_application::DocumentPath::new("note.md")?,
        dian_core::WritePlan::new(old.plan().operation(), None, doc)?,
    );
    assert!(record.verify_predecessor(&tx.render_journal()?).is_err());
    Ok(())
}
#[test]
fn missing_duplicate_unknown_and_invalid_resolution_headers_are_rejected() -> TestResult {
    let (_, _, source) = fixture()?;
    let (header, plan) = source.split_once('\n').ok_or("header")?;
    let header: serde_json::Value = serde_json::from_str(header)?;
    for field in ["schema", "workspace", "target", "supersedes"] {
        let mut bad = header.clone();
        bad.as_object_mut().ok_or("object")?.remove(field);
        assert!(TransactionRecord::parse_journal(&format!("{bad}\n{plan}")).is_err());
    }
    for field in ["operation", "fingerprint"] {
        let mut bad = header.clone();
        bad["supersedes"]
            .as_object_mut()
            .ok_or("link")?
            .remove(field);
        assert!(GraphTransaction::parse_journal(&format!("{bad}\n{plan}")).is_err());
    }
    for value in ["", "a", &"A".repeat(64), &"g".repeat(64), &"0".repeat(65)] {
        let mut bad = header.clone();
        bad["supersedes"]["fingerprint"] = value.into();
        assert!(GraphTransaction::parse_journal(&format!("{bad}\n{plan}")).is_err());
    }
    for (field, value) in [
        ("target", serde_json::json!("note.md")),
        ("schema", serde_json::json!(4)),
        ("unknown", serde_json::json!(true)),
    ] {
        let mut bad = header.clone();
        bad[field] = value;
        assert!(GraphTransaction::parse_journal(&format!("{bad}\n{plan}")).is_err());
    }
    let mut bad = header.clone();
    bad["supersedes"]["unknown"] = true.into();
    assert!(GraphTransaction::parse_journal(&format!("{bad}\n{plan}")).is_err());
    let mut bad = header.clone();
    bad["supersedes"]["operation"] =
        serde_json::json!(GraphWritePlan::parse_journal(plan)?.operation());
    assert!(GraphTransaction::parse_journal(&format!("{bad}\n{plan}")).is_err());
    assert!(
        GraphTransaction::parse_journal(&format!(
            "{}\n{plan}",
            header.to_string().replacen('{', "{\"schema\":5,", 1)
        ))
        .is_err()
    );
    Ok(())
}
#[test]
fn unrelated_predecessor_and_nonconflicting_choice_cannot_authorize_supersession() -> TestResult {
    let (old, original, source) = fixture()?;
    let (header, plan) = source.split_once('\n').ok_or("header")?;
    let header: serde_json::Value = serde_json::from_str(header)?;
    for field in ["workspace", "operation", "fingerprint"] {
        let mut bad = header.clone();
        if field == "workspace" {
            bad[field] = serde_json::json!(WorkspaceId::new());
        } else if field == "operation" {
            bad["supersedes"][field] = serde_json::json!(OperationId::new());
        } else {
            bad["supersedes"][field] = "0".repeat(64).into();
        }
        assert!(
            GraphTransaction::parse_journal(&format!("{bad}\n{plan}"))?
                .verify_predecessor(&original)
                .is_err()
        );
    }
    for guard in [
        old.plan().baseline().map(str::to_owned),
        Some(old.plan().proposed().into()),
    ] {
        let forged = GraphWritePlan::new(OperationId::new(), guard, old.plan().proposed().into())?
            .render_journal()?;
        assert!(
            GraphTransaction::parse_journal(&format!("{header}\n{forged}"))?
                .verify_predecessor(&original)
                .is_err()
        );
    }
    Ok(())
}

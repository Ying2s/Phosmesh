/* Graph envelopes route only to the reserved graph target and bind the workspace, operation,
and exact original graph sources; unsupported or ambiguous records cannot be published. */
use dian_application::{GraphTransaction, TransactionRecord};
use dian_core::{Graph, GraphState, OperationId, WorkspaceId};
type TestResult = Result<(), Box<dyn std::error::Error>>;
#[test]
fn graph_envelopes_and_shared_record_routing_are_checked() -> TestResult {
    let tx = GraphTransaction::create(
        WorkspaceId::new(),
        OperationId::new(),
        &GraphState::new(Graph::default())?,
    )?;
    let journal = tx.render_journal()?;
    assert_eq!(GraphTransaction::parse_journal(&journal)?, tx);
    let record = TransactionRecord::parse_journal(&journal)?;
    assert_eq!(record.workspace_id(), tx.workspace_id());
    assert_eq!(record.operation(), tx.plan().operation());
    let (header, plan) = journal.split_once('\n').ok_or("header")?;
    let original: serde_json::Value = serde_json::from_str(header)?;
    for (field, value) in [
        ("target", serde_json::json!("note.md")),
        ("schema", serde_json::json!(99)),
        (
            "workspace",
            serde_json::json!("00000000-0000-0000-0000-000000000000"),
        ),
        ("extra", serde_json::json!(true)),
    ] {
        let mut changed = original.clone();
        changed[field] = value;
        assert!(TransactionRecord::parse_journal(&format!("{changed}\n{plan}")).is_err());
    }
    for field in ["schema", "target", "workspace"] {
        let mut changed = original.clone();
        changed.as_object_mut().ok_or("object")?.remove(field);
        assert!(GraphTransaction::parse_journal(&format!("{changed}\n{plan}")).is_err());
    }
    assert!(GraphTransaction::parse_journal(&journal.replacen('{', "{\"schema\":4,", 1)).is_err());
    Ok(())
}
#[test]
fn graph_envelope_budgets_are_independent_and_exact() -> TestResult {
    let tx = GraphTransaction::create(
        WorkspaceId::new(),
        OperationId::new(),
        &GraphState::new(Graph::default())?,
    )?;
    let original = tx.render_journal()?;
    let (header, plan) = original.split_once('\n').ok_or("header")?;
    let header_at_limit = format!("{header}{}", " ".repeat(4096 - header.len()));
    assert_eq!(
        GraphTransaction::parse_journal(&format!("{header_at_limit}\n{plan}"))?,
        tx
    );
    assert!(GraphTransaction::parse_journal(&format!("{header_at_limit} \n{plan}")).is_err());
    let mut plan_at_limit = plan.to_owned();
    plan_at_limit.extend(std::iter::repeat_n(' ', 50_332_672 - plan.len()));
    let combined = format!("{header_at_limit}\n{plan_at_limit}");
    assert_eq!(combined.len(), 50_336_769);
    assert_eq!(GraphTransaction::parse_journal(&combined)?, tx);
    assert!(GraphTransaction::parse_journal(&(combined + " ")).is_err());
    Ok(())
}

#[test]
fn record_dispatch_enforces_header_and_total_budgets_before_parsing() -> TestResult {
    let tx = GraphTransaction::create(
        WorkspaceId::new(),
        OperationId::new(),
        &GraphState::new(Graph::default())?,
    )?;
    let source = tx.render_journal()?;
    let (header, plan) = source.split_once('\n').ok_or("header")?;
    let padded = format!("{header}{}\n{plan}", " ".repeat(4096 - header.len()));
    assert_eq!(
        TransactionRecord::parse_journal(&padded)?,
        TransactionRecord::Graph(tx)
    );
    let bad_header = format!("{}\n{plan}", "x".repeat(4097));
    assert!(matches!(
        TransactionRecord::parse_journal(&bad_header),
        Err(dian_application::ProtocolError::Core(
            dian_core::Error::Limit(4096)
        ))
    ));
    let document = dian_core::Document::new("budget".into(), "#123456".parse()?).render()?;
    let doc = dian_application::Transaction::new(
        WorkspaceId::new(),
        dian_application::DocumentPath::new("note.md")?,
        dian_core::WritePlan::new(OperationId::new(), None, document)?,
    );
    let doc_source = doc.render_journal()?;
    let (header, plan) = doc_source.split_once('\n').ok_or("header")?;
    let mut at_limit = format!("{header}{}\n{plan}", " ".repeat(4096 - header.len()));
    at_limit.extend(std::iter::repeat_n(' ', 100_668_417 - at_limit.len()));
    assert_eq!(
        TransactionRecord::parse_journal(&at_limit)?,
        TransactionRecord::Document(doc)
    );
    at_limit.push(' ');
    assert!(matches!(
        TransactionRecord::parse_journal(&at_limit),
        Err(dian_application::ProtocolError::Core(
            dian_core::Error::Limit(100_668_417)
        ))
    ));
    Ok(())
}

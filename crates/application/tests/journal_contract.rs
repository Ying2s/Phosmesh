/* Behavior Contract:
Capability: transaction envelope boundary; owner: dian-application; P0.
Preserve exact editor bytes and checked relative paths; reject malformed/future/oversized input.
Nested core journal identities and schemas are validated by core, never reconstructed defaults.
*/
use dian_application::{DocumentPath, ProtocolError, Transaction, TransactionRecord};
use dian_core::{Document, OperationId, WorkspaceId, WritePlan};

type TestResult = Result<(), Box<dyn std::error::Error>>;

fn fixture() -> Result<Transaction, Box<dyn std::error::Error>> {
    let mut doc = Document::new("原始字节".into(), "#123456".parse()?);
    doc.body = "共同基线\n".into();
    let before = format!("\u{feff}{}", doc.render()?.replace('\n', "\r\n"));
    doc.body = "本地修改\n".into();
    Ok(Transaction::new(
        WorkspaceId::new(),
        DocumentPath::new("主题/学习.md")?,
        WritePlan::new(OperationId::new(), Some(before), doc.render()?)?,
    ))
}

#[test]
fn transaction_round_trip_preserves_location_operation_and_exact_sources() -> TestResult {
    let tx = fixture()?;
    assert_eq!(Transaction::parse_journal(&tx.render_journal()?)?, tx);
    assert_eq!(tx.target().as_str(), "主题/学习.md");
    assert!(DocumentPath::new(".DIAN/metadata").is_err());
    assert!(DocumentPath::new("C:/file.md").is_err());
    assert!(DocumentPath::new("control\nfile.md").is_err());
    assert!(DocumentPath::new(&"a".repeat(1025)).is_err());
    Ok(())
}

#[test]
fn envelope_and_nested_core_versions_fail_at_their_owners() -> TestResult {
    let tx = fixture()?;
    let source = tx.render_journal()?;
    let (header, plan) = source.split_once('\n').ok_or("missing separator")?;
    let mut header: serde_json::Value = serde_json::from_str(header)?;
    header["schema"] = serde_json::json!(99);
    assert!(matches!(
        Transaction::parse_journal(&format!("{header}\n{plan}")),
        Err(ProtocolError::Schema(99))
    ));
    let mut nested: serde_json::Value = serde_json::from_str(plan)?;
    nested["schema"] = serde_json::json!(99);
    header["schema"] = serde_json::json!(2);
    assert!(matches!(
        Transaction::parse_journal(&format!("{header}\n{nested}")),
        Err(ProtocolError::Core(dian_core::Error::Schema(99)))
    ));
    Ok(())
}

#[test]
fn malformed_duplicate_unknown_or_escaping_envelopes_are_rejected() -> TestResult {
    let tx = fixture()?;
    let source = tx.render_journal()?;
    let (valid_header, plan) = source.split_once('\n').ok_or("missing separator")?;
    let mut unknown: serde_json::Value = serde_json::from_str(valid_header)?;
    unknown["unknown"] = serde_json::json!(true);
    assert!(Transaction::parse_journal(&format!("{unknown}\n{plan}")).is_err());
    for header in [
        "{}",
        "not-json",
        "{\"schema\":2,\"schema\":2,\"target\":\"x.md\"}",
        "{\"schema\":2,\"target\":\"x.md\"}",
        "{\"schema\":1,\"target\":\"x.md\"}",
    ] {
        assert!(
            Transaction::parse_journal(&format!("{header}\n{plan}")).is_err(),
            "{header}"
        );
    }
    assert!(Transaction::parse_journal("no separator").is_err());
    assert!(Transaction::parse_journal(&format!("{}\n{plan}", " ".repeat(4097))).is_err());
    let mut nested: serde_json::Value = serde_json::from_str(plan)?;
    nested["proposed"] = serde_json::json!("broken document");
    assert!(matches!(
        Transaction::parse_journal(&format!("{valid_header}\n{nested}")),
        Err(ProtocolError::Core(dian_core::Error::Document(_)))
    ));
    Ok(())
}

#[test]
fn transaction_input_budget_accepts_the_boundary_and_rejects_the_next_byte() -> TestResult {
    let source = fixture()?.render_journal()?;
    let (header, plan) = source.split_once('\n').ok_or("missing separator")?;
    let mut boundary = header.to_owned();
    boundary.push_str(&" ".repeat(4096 - header.len()));
    boundary.push('\n');
    boundary.push_str(plan);
    boundary.push_str(&" ".repeat(100_668_417 - boundary.len()));
    assert!(Transaction::parse_journal(&boundary).is_ok());
    assert!(TransactionRecord::parse_journal(&boundary).is_ok());
    boundary.push(' ');
    assert!(matches!(
        Transaction::parse_journal(&boundary),
        Err(ProtocolError::Core(dian_core::Error::Limit(100_668_417)))
    ));
    assert!(matches!(
        TransactionRecord::parse_journal(&boundary),
        Err(ProtocolError::Core(dian_core::Error::Limit(100_668_417)))
    ));
    Ok(())
}

#[test]
fn shared_router_admits_exact_header_budget_and_rejects_larger_before_parsing() -> TestResult {
    let source = fixture()?.render_journal()?;
    let (header, plan) = source.split_once('\n').ok_or("separator")?;
    let boundary = format!("{header}{}\n{plan}", " ".repeat(4096 - header.len()));
    assert_eq!(
        TransactionRecord::parse_journal(&boundary)?,
        TransactionRecord::Document(Transaction::parse_journal(&source)?)
    );
    for length in [4097, 4098] {
        let oversized = format!("{}\n{plan}", "x".repeat(length));
        assert!(matches!(
            TransactionRecord::parse_journal(&oversized),
            Err(ProtocolError::Core(dian_core::Error::Limit(4096)))
        ));
    }
    Ok(())
}

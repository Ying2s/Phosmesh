/* Behavior Contract: resolution references bind exact predecessor bytes and checked routes.
Neither a supported envelope nor a matching operation ID alone authorizes supersession.
*/
use dian_application::{DocumentPath, Transaction};
use dian_core::{Document, OperationId, WorkspaceId, WritePlan, fingerprint};
type TestResult = Result<(), Box<dyn std::error::Error>>;

fn fixture() -> Result<(Transaction, String, String), Box<dyn std::error::Error>> {
    let base = Document::new("base".into(), "#123456".parse()?).render()?;
    let local = base.replace("base", "local");
    let external = base.replace("base", "external");
    let old = Transaction::new(
        WorkspaceId::new(),
        DocumentPath::new("note.md")?,
        WritePlan::new(OperationId::new(), Some(base), local)?,
    );
    let original = old.render_journal()?;
    let plan = old
        .plan()
        .resolve(OperationId::new(), Some(external.clone()), external)?
        .render_journal()?;
    let header = serde_json::json!({"schema":3,"workspace":old.workspace_id(),"target":"note.md","supersedes":{"operation":old.plan().operation(),"fingerprint":fingerprint(original.as_bytes())}});
    Ok((old, original, format!("{header}\n{plan}")))
}

#[test]
fn successor_round_trip_and_exact_predecessor_bytes_are_required() -> TestResult {
    let (old, original, successor) = fixture()?;
    let next = Transaction::parse_journal(&successor)?;
    assert_eq!(next.supersedes(), Some(old.plan().operation()));
    next.verify_predecessor(&original)?;
    assert_eq!(Transaction::parse_journal(&next.render_journal()?)?, next);
    assert!(next.verify_predecessor(&format!("{original} ")).is_err());
    assert!(old.verify_predecessor(&original).is_err());
    Ok(())
}

#[test]
fn malformed_or_self_referencing_successors_fail_at_the_envelope_boundary() -> TestResult {
    let (_, _, successor) = fixture()?;
    let (header, plan) = successor.split_once('\n').ok_or("missing separator")?;
    let header: serde_json::Value = serde_json::from_str(header)?;
    for value in ["", "a", &"A".repeat(64), &"g".repeat(64), &"0".repeat(65)] {
        let mut bad = header.clone();
        bad["supersedes"]["fingerprint"] = serde_json::json!(value);
        assert!(Transaction::parse_journal(&format!("{bad}\n{plan}")).is_err());
    }
    let mut bad = header.clone();
    bad["supersedes"]["operation"] = serde_json::json!(WritePlan::parse_journal(plan)?.operation());
    assert!(Transaction::parse_journal(&format!("{bad}\n{plan}")).is_err());
    for field in ["schema", "workspace", "target", "supersedes"] {
        let mut bad = header.clone();
        bad.as_object_mut().ok_or("not object")?.remove(field);
        assert!(Transaction::parse_journal(&format!("{bad}\n{plan}")).is_err());
    }
    for field in ["operation", "fingerprint"] {
        let mut bad = header.clone();
        bad["supersedes"]
            .as_object_mut()
            .ok_or("not object")?
            .remove(field);
        assert!(Transaction::parse_journal(&format!("{bad}\n{plan}")).is_err());
    }
    let duplicate = format!(
        "{}\n{plan}",
        header.to_string().replacen('{', "{\"schema\":3,", 1)
    );
    assert!(Transaction::parse_journal(&duplicate).is_err());
    let mut bad = header;
    bad["supersedes"]["unknown"] = serde_json::json!(1);
    assert!(Transaction::parse_journal(&format!("{bad}\n{plan}")).is_err());
    Ok(())
}

#[test]
fn valid_but_unrelated_routes_operations_and_module_content_cannot_supersede() -> TestResult {
    let (_, original, successor) = fixture()?;
    let (header, plan) = successor.split_once('\n').ok_or("missing separator")?;
    let header: serde_json::Value = serde_json::from_str(header)?;
    for (field, value) in [
        ("target", serde_json::json!("other.md")),
        ("workspace", serde_json::json!(WorkspaceId::new())),
    ] {
        let mut bad = header.clone();
        bad[field] = value;
        assert!(
            Transaction::parse_journal(&format!("{bad}\n{plan}"))?
                .verify_predecessor(&original)
                .is_err()
        );
    }
    let mut bad = header.clone();
    bad["supersedes"]["operation"] = serde_json::json!(OperationId::new());
    assert!(
        Transaction::parse_journal(&format!("{bad}\n{plan}"))?
            .verify_predecessor(&original)
            .is_err()
    );
    let foreign = Document::new("other".into(), "#123456".parse()?).render()?;
    let plan = WritePlan::new(OperationId::new(), None, foreign)?.render_journal()?;
    assert!(
        Transaction::parse_journal(&format!("{header}\n{plan}"))?
            .verify_predecessor(&original)
            .is_err()
    );
    Ok(())
}

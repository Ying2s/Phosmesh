/* Explicit choices require an actual three-way conflict, preserve original edit evidence,
and bind a valid same-module result to exact observed bytes including confirmed deletion. */
use dian_core::{Document, EditorSession, OperationId, WritePlan};
type TestResult = Result<(), Box<dyn std::error::Error>>;
fn versions() -> dian_core::Result<(String, String, String)> {
    let mut doc = Document::new("choice".into(), "#123456".parse()?);
    doc.body = "base\n".into();
    let base = doc.render()?;
    doc.body = "local\n".into();
    let local = doc.render()?;
    doc.body = "external\n".into();
    Ok((base, local, doc.render()?))
}
#[test]
fn explicit_choice_preserves_three_sources_and_round_trips_separately_from_auto_merge() -> TestResult
{
    let (base, local, external) = versions()?;
    let session = EditorSession::new(base.clone())?;
    let chosen = local.replace("local", "chosen");
    let plan =
        session.resolve_conflict(OperationId::new(), &local, Some(&external), chosen.clone())?;
    assert_eq!(plan.proposed(), chosen);
    assert_eq!(plan.baseline(), Some(external.as_str()));
    assert_eq!(session.baseline(), base);
    let evidence = plan.edit_evidence().ok_or("evidence")?;
    assert!(evidence.is_explicit());
    assert_eq!(evidence.base(), base);
    assert_eq!(evidence.local(), local);
    assert_eq!(evidence.external(), Some(external.as_str()));
    let journal = plan.render_journal()?;
    assert_eq!(
        serde_json::from_str::<serde_json::Value>(&journal)?["schema"],
        4
    );
    assert_eq!(WritePlan::parse_journal(&journal)?, plan);
    let mut disguised: serde_json::Value = serde_json::from_str(&journal)?;
    disguised["schema"] = serde_json::json!(2);
    assert!(WritePlan::parse_journal(&disguised.to_string()).is_err());
    Ok(())
}
#[test]
fn deletion_choice_keeps_original_baseline_and_requires_same_module() -> TestResult {
    let (base, local, _) = versions()?;
    let session = EditorSession::new(base.clone())?;
    let plan = session.resolve_conflict(OperationId::new(), &local, None, local.clone())?;
    assert_eq!(plan.baseline(), None);
    assert_eq!(WritePlan::parse_journal(&plan.render_journal()?)?, plan);
    assert_eq!(plan.edit_evidence().ok_or("evidence")?.base(), base);
    let foreign = Document::new("foreign".into(), "#123456".parse()?).render()?;
    for chosen in [
        foreign,
        "broken".into(),
        local.replacen("schema: 1", "schema: 99", 1),
    ] {
        assert!(
            session
                .resolve_conflict(OperationId::new(), &local, None, chosen)
                .is_err()
        );
    }
    assert!(
        session
            .resolve_conflict(OperationId::new(), &base, None, local.clone())
            .is_err()
    );
    assert!(
        session
            .resolve_conflict(OperationId::new(), &local, Some(&base), local.clone())
            .is_err()
    );
    Ok(())
}
#[test]
fn recovery_rejects_nonconflicting_or_invalid_evidence_and_ambiguous_records() -> TestResult {
    let (base, local, external) = versions()?;
    let plan = EditorSession::new(base.clone())?.resolve_conflict(
        OperationId::new(),
        &local,
        Some(&external),
        local.clone(),
    )?;
    let journal = plan.render_journal()?;
    let original: serde_json::Value = serde_json::from_str(&journal)?;
    for field in ["base", "local", "external", "operation", "proposed"] {
        let mut changed = original.clone();
        changed.as_object_mut().ok_or("object")?.remove(field);
        assert!(WritePlan::parse_journal(&changed.to_string()).is_err());
    }
    for (field, value) in [
        ("local", base.clone()),
        ("external", base),
        ("proposed", "broken".into()),
    ] {
        let mut changed = original.clone();
        changed[field] = serde_json::json!(value);
        assert!(WritePlan::parse_journal(&changed.to_string()).is_err());
    }
    assert!(WritePlan::parse_journal(&journal.replacen('{', "{\"schema\":4,", 1)).is_err());
    let mut changed = original;
    changed["extra"] = serde_json::json!(true);
    assert!(WritePlan::parse_journal(&changed.to_string()).is_err());
    Ok(())
}

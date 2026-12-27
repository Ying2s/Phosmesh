use dian_core::{Document, Error, OperationId, WriteDecision, WritePlan};
type TestResult = Result<(), Box<dyn std::error::Error>>;

#[test]
fn explicit_content_choice_requires_a_conflict_and_a_distinct_operation() -> TestResult {
    let mut doc = Document::new("resolve".into(), "#123456".parse()?);
    doc.body = "base\n".into();
    let base = doc.render()?;
    doc.body = "local\n".into();
    let local = doc.render()?;
    let old = WritePlan::new(OperationId::new(), Some(base.clone()), local.clone())?;
    for non_conflict in [base, local.clone()] {
        assert!(
            matches!(old.resolve(OperationId::new(), Some(non_conflict), local.clone()), Err(Error::NotConflict(id)) if id == old.operation())
        );
    }
    assert!(matches!(
        old.resolve(old.operation(), None, local.clone()),
        Err(Error::OperationReuse(_))
    ));
    let restored = old.resolve(OperationId::new(), None, local)?;
    assert_eq!(restored.module(), old.module());
    assert_eq!(restored.baseline(), None);
    assert_eq!(restored.reconcile(None), WriteDecision::Apply);
    Ok(())
}

#[test]
fn explicit_resolution_rejects_invalid_versions_parse_failures_and_changed_identity() -> TestResult
{
    let doc = Document::new("resolve".into(), "#123456".parse()?);
    let source = doc.render()?;
    let old = WritePlan::new(OperationId::new(), Some(source.clone()), source.clone())?;
    let foreign = Document::new("foreign".into(), "#123456".parse()?).render()?;
    for bad in [
        "broken".to_owned(),
        source.replacen("schema: 1", "schema: 99", 1),
        foreign,
    ] {
        assert!(old.resolve(OperationId::new(), None, bad.clone()).is_err());
        assert!(
            old.resolve(OperationId::new(), Some(bad), source.clone())
                .is_err()
        );
    }
    Ok(())
}

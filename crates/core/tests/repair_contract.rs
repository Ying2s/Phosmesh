/* Behavior: explicit repair preserves exact damaged bytes, requires a supported and
unchanged document identity, and remains recoverable without accepting ordinary bad writes. */
use dian_core::{BlockId, Document, Error, OperationId, WritePlan};
type TestResult = Result<(), Box<dyn std::error::Error>>;

fn fixture() -> dian_core::Result<(WritePlan, String)> {
    let base = Document::new("repair".into(), "#123456".parse()?).render()?;
    let plan = WritePlan::new(
        OperationId::new(),
        Some(base.clone()),
        base.replace("repair", "local"),
    )?;
    let id = BlockId::new();
    let damaged =
        format!("{base}<!-- dian:block:{id} -->\nfirst\n<!-- dian:block:{id} -->\nsecond\n");
    Ok((plan, damaged))
}

#[test]
fn explicit_repair_preserves_damaged_source_in_a_distinct_recovery_format() -> TestResult {
    let (old, damaged) = fixture()?;
    let next = old.repair(OperationId::new(), damaged.clone(), old.proposed().into())?;
    assert!(next.is_repair());
    assert_eq!(next.baseline(), Some(damaged.as_str()));
    assert_eq!(next.module(), old.module());
    assert!(next.edit_evidence().is_none());
    let journal = next.render_journal()?;
    assert_eq!(
        serde_json::from_str::<serde_json::Value>(&journal)?["schema"],
        3
    );
    assert_eq!(WritePlan::parse_journal(&journal)?, next);
    assert!(matches!(
        next.repair(OperationId::new(), damaged.clone(), old.proposed().into()),
        Err(Error::NotConflict(_))
    ));
    assert!(
        WritePlan::new(
            OperationId::new(),
            Some(damaged.clone()),
            old.proposed().into()
        )
        .is_err()
    );
    assert!(
        old.resolve(OperationId::new(), Some(damaged), old.proposed().into())
            .is_err()
    );
    Ok(())
}

#[test]
fn repair_refuses_identity_changes_valid_sources_unknown_versions_and_bad_headers() -> TestResult {
    let (old, damaged) = fixture()?;
    let foreign = Document::new("foreign".into(), "#123456".parse()?).render()?;
    let foreign_damaged = damaged.replace(
        &old.module().to_string(),
        &Document::parse(&foreign)?.id().to_string(),
    );
    assert!(
        old.repair(OperationId::new(), foreign_damaged, foreign.clone())
            .is_err()
    );
    for observed in [
        old.proposed().to_owned(),
        old.baseline().ok_or("base")?.into(),
        "truncated".into(),
        damaged.replacen("schema: 1", "schema: 99", 1),
        damaged.replace(
            &old.module().to_string(),
            &Document::parse(&foreign)?.id().to_string(),
        ),
    ] {
        assert!(
            old.repair(OperationId::new(), observed, old.proposed().into())
                .is_err()
        );
    }
    assert!(matches!(
        old.repair(old.operation(), damaged.clone(), old.proposed().into()),
        Err(Error::OperationReuse(_))
    ));
    for resolved in [foreign, damaged.clone(), "broken".into()] {
        assert!(
            old.repair(OperationId::new(), damaged.clone(), resolved)
                .is_err()
        );
    }
    Ok(())
}

#[test]
fn explicit_repair_accepts_each_marker_failure_and_preserves_bom_and_line_endings() -> TestResult {
    let (old, duplicate) = fixture()?;
    let header = old.baseline().ok_or("baseline")?;
    for damaged in [
        duplicate,
        format!("{header}<!-- dian:block:invalid -->\nbody\n"),
        format!("{header}<!-- dian:block:{}-->\nbody\n", BlockId::new()),
    ] {
        let damaged = format!("\u{feff}{}", damaged.replace('\n', "\r\n"));
        let repaired = old.repair(OperationId::new(), damaged.clone(), old.proposed().into())?;
        assert_eq!(repaired.baseline(), Some(damaged.as_str()));
        assert_eq!(
            WritePlan::parse_journal(&repaired.render_journal()?)?,
            repaired
        );
    }
    Ok(())
}

#[test]
fn repair_journals_cannot_disguise_a_valid_baseline_or_unsupported_version() -> TestResult {
    let (old, damaged) = fixture()?;
    let next = old.repair(OperationId::new(), damaged.clone(), old.proposed().into())?;
    let original: serde_json::Value = serde_json::from_str(&next.render_journal()?)?;
    for baseline in [
        old.proposed().to_owned(),
        damaged.replacen("schema: 1", "schema: 99", 1),
        "truncated".into(),
    ] {
        let mut changed = original.clone();
        changed["baseline"] = serde_json::json!(baseline);
        assert!(WritePlan::parse_journal(&changed.to_string()).is_err());
    }
    for field in ["baseline", "proposed", "operation"] {
        let mut changed = original.clone();
        changed.as_object_mut().ok_or("object")?.remove(field);
        assert!(WritePlan::parse_journal(&changed.to_string()).is_err());
    }
    let mut changed = original;
    changed["extra"] = serde_json::json!(true);
    assert!(WritePlan::parse_journal(&changed.to_string()).is_err());
    Ok(())
}

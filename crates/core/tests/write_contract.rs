/* Behavior Contract:
Capability: journaled single-document write/recovery decisions; owner: dian-core; P0.
Given the original editing baseline, a journal preserves exact before/after bytes.
Only that baseline permits a write; matching proposed bytes permit completion verification.
Third-party edits, partial writes and deletion retain all versions as explicit conflicts.
Unknown journal versions and identity changes fail before an executor receives a plan.
Excludes: actual filesystem durability, SAF capability/locking and multi-file transactions.
Protocol: docs/protocols/write-protocol.md.
*/
use dian_core::*;

type TestResult = std::result::Result<(), Box<dyn std::error::Error>>;

fn versions() -> Result<(String, String)> {
    let mut document = Document::new("事务".into(), "#123456".parse()?);
    document
        .front
        .extra
        .insert("aliases".into(), serde_json::json!(["工作区"]));
    document.body = "共同基线\n".into();
    let before = document.render()?;
    document.body = "本地修改\n".into();
    Ok((before, document.render()?))
}

#[test]
fn persisted_journal_replays_the_same_operation_and_exact_bytes() -> TestResult {
    let (before, after) = versions()?;
    let operation = OperationId::new();
    let plan = WritePlan::new(operation, Some(before.clone()), after.clone())?;
    let recovered = WritePlan::parse_journal(&plan.render_journal()?)?;
    assert_eq!(recovered.operation(), operation);
    assert_eq!(recovered.baseline(), Some(before.as_str()));
    assert_eq!(recovered.proposed(), after);
    assert_eq!(recovered.module(), Document::parse(&before)?.id());
    assert_eq!(recovered.reconcile(Some(&before)), WriteDecision::Apply);
    assert_eq!(
        recovered.reconcile(Some(&after)),
        WriteDecision::AlreadyApplied
    );
    Ok(())
}

#[test]
fn successful_readback_is_bound_to_operation_identity_and_content() -> TestResult {
    let (before, after) = versions()?;
    let plan = WritePlan::new(OperationId::new(), Some(before.clone()), after.clone())?;
    assert!(matches!(
        plan.verify(Some(&before)),
        Err(Error::WriteVerification(_))
    ));
    assert!(matches!(
        plan.verify(None),
        Err(Error::WriteVerification(_))
    ));
    let verified = plan.verify(Some(&after))?;
    assert_eq!(verified.operation(), plan.operation());
    assert_eq!(verified.module(), plan.module());
    assert_eq!(verified.fingerprint(), fingerprint(after.as_bytes()));
    Ok(())
}

#[test]
fn external_edit_partial_write_and_deletion_never_authorize_overwrite() -> TestResult {
    let (before, after) = versions()?;
    let plan = WritePlan::new(OperationId::new(), Some(before.clone()), after.clone())?;
    for observed in [Some("外部版本\n"), Some("---\ndian:"), None] {
        assert_eq!(
            plan.reconcile(observed),
            WriteDecision::Conflict {
                baseline: Some(before.clone()),
                proposed: after.clone(),
                observed: observed.map(str::to_owned),
            }
        );
        assert!(plan.verify(observed).is_err());
    }
    Ok(())
}

#[test]
fn create_only_applies_to_absence_and_recovers_after_completed_write() -> TestResult {
    let (_, after) = versions()?;
    let plan = WritePlan::new(OperationId::new(), None, after.clone())?;
    assert_eq!(plan.reconcile(None), WriteDecision::Apply);
    assert_eq!(plan.reconcile(Some(&after)), WriteDecision::AlreadyApplied);
    assert!(matches!(
        plan.reconcile(Some("existing")),
        WriteDecision::Conflict { .. }
    ));
    Ok(())
}

#[test]
fn unknown_journal_version_is_a_typed_failure() -> TestResult {
    let (before, after) = versions()?;
    let plan = WritePlan::new(OperationId::new(), Some(before), after)?;
    let mut journal: serde_json::Value = serde_json::from_str(&plan.render_journal()?)?;
    journal["schema"] = serde_json::json!(99);
    assert!(matches!(
        WritePlan::parse_journal(&journal.to_string()),
        Err(Error::Schema(99))
    ));
    Ok(())
}

#[test]
fn identity_change_or_invalid_document_cannot_enter_a_journal() -> TestResult {
    let (before, _) = versions()?;
    let different = Document::new("其他模块".into(), "#123456".parse()?).render()?;
    assert!(matches!(
        WritePlan::new(OperationId::new(), Some(before.clone()), different),
        Err(Error::Identity { .. })
    ));
    assert!(WritePlan::new(OperationId::new(), Some(before), "malformed".into()).is_err());
    Ok(())
}

#[test]
fn journal_round_trip_retains_bom_crlf_and_unknown_front_matter() -> TestResult {
    let (before, after) = versions()?;
    let before = format!("\u{feff}{}", before.replace('\n', "\r\n"));
    let plan = WritePlan::new(OperationId::new(), Some(before.clone()), after.clone())?;
    let recovered = WritePlan::parse_journal(&plan.render_journal()?)?;
    assert_eq!(recovered.baseline(), Some(before.as_str()));
    assert_eq!(recovered.reconcile(Some(&before)), WriteDecision::Apply);
    assert!(matches!(
        recovered.reconcile(Some(before.trim_start_matches('\u{feff}'))),
        WriteDecision::Conflict { .. }
    ));
    Ok(())
}

#[test]
fn oversized_journal_is_rejected_before_parsing() {
    // Fixed public input budget (96 MiB + 1 KiB), independent of the implementation's
    // constant: a mutated limit must not increase test allocation or validate itself.
    let input = " ".repeat(100_664_321);
    assert!(matches!(
        WritePlan::parse_journal(&input),
        Err(Error::Limit(100_664_320))
    ));
}

#[test]
fn valid_journal_at_the_documented_input_limit_is_accepted() -> TestResult {
    let (before, after) = versions()?;
    let plan = WritePlan::new(OperationId::new(), Some(before), after)?;
    let mut journal = plan.render_journal()?;
    journal.push_str(&" ".repeat(100_664_320 - journal.len()));
    assert_eq!(WritePlan::parse_journal(&journal)?, plan);
    Ok(())
}

#[test]
fn missing_baseline_and_duplicate_fields_are_not_treated_as_create() -> TestResult {
    let (before, after) = versions()?;
    let plan = WritePlan::new(OperationId::new(), Some(before), after)?;
    let mut journal: serde_json::Value = serde_json::from_str(&plan.render_journal()?)?;
    journal
        .as_object_mut()
        .ok_or("not an object")?
        .remove("baseline");
    assert!(matches!(
        WritePlan::parse_journal(&journal.to_string()),
        Err(Error::Journal(_))
    ));
    let duplicate = plan.render_journal()?.replacen('{', "{\"schema\":1,", 1);
    assert!(matches!(
        WritePlan::parse_journal(&duplicate),
        Err(Error::Journal(_))
    ));
    Ok(())
}

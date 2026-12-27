/* Behavior Contract:
Existing-document edits retain their original baseline. Clean merges carry exact three-way
evidence into recovery; altered evidence/results fail closed. Deletion is never a blank write.
*/
use dian_core::{
    BlockId, Document, DocumentMerge, EditPreparation, EditorSession, OperationId, TagId, WritePlan,
};
use std::collections::BTreeSet;

type TestResult = Result<(), Box<dyn std::error::Error>>;

fn versions() -> dian_core::Result<(String, String, String)> {
    let mut doc = Document::new("编辑".into(), "#123456".parse()?);
    doc.body = "first\nsecond\nthird\n".into();
    let base = doc.render()?;
    doc.body = "local\nsecond\nthird\n".into();
    let local = doc.render()?;
    doc.body = "first\nsecond\nexternal\n".into();
    Ok((base, local, doc.render()?))
}

#[test]
fn merged_write_preserves_original_baseline_and_guards_the_observed_revision() -> TestResult {
    let (base, local, external) = versions()?;
    let session = EditorSession::new(base.clone())?;
    let operation = OperationId::new();
    let EditPreparation::Write(plan) = session.prepare(operation, &local, Some(&external))? else {
        return Err("expected clean merge".into());
    };
    assert_eq!(session.baseline(), base);
    assert_eq!(session.module(), Document::parse(&base)?.id());
    assert_eq!(plan.operation(), operation);
    assert_eq!(plan.baseline(), Some(external.as_str()));
    assert_eq!(
        Document::parse(plan.proposed())?.body,
        "local\nsecond\nexternal\n"
    );
    let evidence = plan.edit_evidence().ok_or("lost merge evidence")?;
    assert_eq!(evidence.base(), base);
    assert_eq!(evidence.local(), local);
    assert_eq!(evidence.external(), Some(external.as_str()));
    assert_eq!(WritePlan::parse_journal(&plan.render_journal()?)?, plan);
    // Re-preparing uses the same common baseline, never the previous external revision.
    let EditPreparation::Write(next) = session.prepare(OperationId::new(), &local, Some(&base))?
    else {
        return Err("expected direct edit".into());
    };
    assert_eq!(next.proposed(), local);
    assert_eq!(session.baseline(), base);
    Ok(())
}

#[test]
fn recovery_rejects_changed_result_missing_evidence_and_conflicting_inputs() -> TestResult {
    let (base, local, external) = versions()?;
    let EditPreparation::Write(plan) =
        EditorSession::new(base)?.prepare(OperationId::new(), &local, Some(&external))?
    else {
        return Err("expected merge".into());
    };
    let original: serde_json::Value = serde_json::from_str(&plan.render_journal()?)?;
    for field in ["base", "local", "external", "proposed"] {
        let mut damaged = original.clone();
        damaged.as_object_mut().ok_or("not object")?.remove(field);
        assert!(
            WritePlan::parse_journal(&damaged.to_string()).is_err(),
            "missing {field}"
        );
    }
    let mut changed = original.clone();
    changed["proposed"] = serde_json::json!(local);
    assert!(WritePlan::parse_journal(&changed.to_string()).is_err());
    changed = original;
    changed["external"] = serde_json::json!(local.replace("local", "overlap"));
    assert!(WritePlan::parse_journal(&changed.to_string()).is_err());
    Ok(())
}

#[test]
fn overlapping_edits_keep_all_three_sources_and_create_no_write_plan() -> TestResult {
    let (base, local, _) = versions()?;
    let external = local.replace("local", "overlap");
    let session = EditorSession::new(base.clone())?;
    let EditPreparation::Conflict(DocumentMerge::Conflict {
        base: b,
        local: l,
        external: e,
        ..
    }) = session.prepare(OperationId::new(), &local, Some(&external))?
    else {
        return Err("must retain conflicting versions".into());
    };
    assert_eq!((b, l, e), (base.clone(), Some(local), Some(external)));
    assert_eq!(session.baseline(), base);
    Ok(())
}

#[test]
fn external_deletion_is_explicit_and_modified_local_content_is_retained() -> TestResult {
    let (base, local, _) = versions()?;
    let session = EditorSession::new(base.clone())?;
    assert!(matches!(
        session.prepare(OperationId::new(), &base, None)?,
        EditPreparation::Deleted { .. }
    ));
    assert!(matches!(
        session.prepare(OperationId::new(), &local, None)?,
        EditPreparation::Conflict(DocumentMerge::Conflict { external: None, .. })
    ));
    Ok(())
}

#[test]
fn invalid_documents_versions_and_foreign_module_ids_fail_before_planning() -> TestResult {
    let (base, local, external) = versions()?;
    assert!(EditorSession::new("truncated".into()).is_err());
    let session = EditorSession::new(base)?;
    let foreign = Document::new("other".into(), "#123456".parse()?).render()?;
    for bad in [
        "truncated".to_owned(),
        local.replacen("schema: 1", "schema: 99", 1),
        foreign,
    ] {
        assert!(
            session
                .prepare(OperationId::new(), &bad, Some(&external))
                .is_err()
        );
        assert!(
            session
                .prepare(OperationId::new(), &local, Some(&bad))
                .is_err()
        );
    }
    Ok(())
}

#[test]
fn source_trivia_and_missing_tag_targets_survive_preparation_and_recovery() -> TestResult {
    let mut doc = Document::new("注释".into(), "#123456".parse()?);
    let block = BlockId::new();
    doc.front
        .dian
        .paragraph_tags
        .insert(block, BTreeSet::from([TagId::new()]));
    let base = doc.render()?;
    let local = format!(
        "\u{feff}{}",
        base.replacen("---\n", "---\n# keep me\n", 1)
            .replace('\n', "\r\n")
    );
    let EditPreparation::Write(plan) =
        EditorSession::new(base.clone())?.prepare(OperationId::new(), &local, Some(&base))?
    else {
        return Err("expected exact local bytes".into());
    };
    assert_eq!(plan.proposed(), local);
    assert_eq!(plan.missing_tag_targets(), &BTreeSet::from([block]));
    let recovered = WritePlan::parse_journal(&plan.render_journal()?)?;
    assert_eq!(recovered, plan);
    assert_eq!(
        recovered.edit_evidence().ok_or("missing evidence")?.local(),
        local
    );
    assert_eq!(recovered.missing_tag_targets(), &BTreeSet::from([block]));
    Ok(())
}

#[test]
fn merged_journals_reject_ambiguous_envelopes_and_non_writes() -> TestResult {
    let (base, local, external) = versions()?;
    let EditPreparation::Write(plan) =
        EditorSession::new(base.clone())?.prepare(OperationId::new(), &local, Some(&external))?
    else {
        return Err("expected write".into());
    };
    let source = plan.render_journal()?;
    let duplicate = source.replacen('{', "{\"schema\":2,", 1);
    assert!(WritePlan::parse_journal(&duplicate).is_err());
    let original: serde_json::Value = serde_json::from_str(&source)?;
    let mut damaged = original.clone();
    damaged["extra"] = serde_json::json!(true);
    assert!(WritePlan::parse_journal(&damaged.to_string()).is_err());
    damaged = original.clone();
    damaged["local"] = serde_json::json!(base);
    damaged["external"] = serde_json::Value::Null;
    assert!(WritePlan::parse_journal(&damaged.to_string()).is_err());
    damaged = original;
    damaged["operation"] = serde_json::json!("00000000-0000-0000-0000-000000000000");
    assert!(WritePlan::parse_journal(&damaged.to_string()).is_err());
    Ok(())
}

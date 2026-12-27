/* Behavior Contract: document-level three-way merge from the original editor baseline.
Metadata merges by stable identity. Conflicts preserve all original bytes, including deletion.
Invalid inputs and identity changes fail; merged structural errors never become writable success.
*/
use dian_core::*;
use std::collections::BTreeSet;
type TestResult = std::result::Result<(), Box<dyn std::error::Error>>;

fn fixture() -> dian_core::Result<Document> {
    let mut doc = Document::new("基线".into(), "#123456".parse()?);
    doc.body = "一\n二\n三\n".into();
    Ok(doc)
}

#[test]
fn disjoint_body_and_metadata_changes_merge_with_stable_tag_membership() -> TestResult {
    let mut base = fixture()?;
    let old_tag = TagId::new();
    base.front.dian.tags.insert(old_tag);
    base.front
        .extra
        .insert("aliases".into(), serde_json::json!(["学习"]));
    let mut local = base.clone();
    local.front.dian.title = "本地标题".into();
    local.front.dian.tags.remove(&old_tag);
    local.body = "甲\n二\n三\n".into();
    let mut external = base.clone();
    let new_tag = TagId::new();
    external.front.dian.tags.insert(new_tag);
    external.front.dian.color = "#abcdef".parse()?;
    external
        .front
        .extra
        .insert("source".into(), serde_json::json!("外部"));
    external.body = "一\n二\n乙\n".into();
    let DocumentMerge::Clean {
        source: Some(source),
        ..
    } = merge_document(
        &base.render()?,
        Some(&local.render()?),
        Some(&external.render()?),
    )?
    else {
        return Err("expected clean merge".into());
    };
    let merged = Document::parse(&source)?;
    assert_eq!(merged.id(), base.id());
    assert_eq!(merged.front.dian.title, "本地标题");
    assert_eq!(merged.front.dian.color.hex(), "#abcdef");
    assert_eq!(merged.front.dian.tags, BTreeSet::from([new_tag]));
    assert_eq!(merged.body, "甲\n二\n乙\n");
    assert_eq!(merged.front.extra.len(), 2);
    Ok(())
}

#[test]
fn metadata_and_body_conflicts_keep_the_exact_three_versions() -> TestResult {
    let base = fixture()?;
    let mut local = base.clone();
    local.front.dian.title = "本地".into();
    local.body = "本地\n".into();
    let mut external = base.clone();
    external.front.dian.title = "外部".into();
    external.body = "外部\n".into();
    let base = format!("\u{feff}{}", base.render()?.replace('\n', "\r\n"));
    let local = local.render()?;
    let external = external.render()?;
    let DocumentMerge::Conflict {
        base: kept_base,
        local: kept_local,
        external: kept_external,
        reasons,
        ..
    } = merge_document(&base, Some(&local), Some(&external))?
    else {
        return Err("expected conflict".into());
    };
    assert_eq!(kept_base, base);
    assert_eq!(kept_local.as_deref(), Some(local.as_str()));
    assert_eq!(kept_external.as_deref(), Some(external.as_str()));
    assert!(
        reasons
            .iter()
            .any(|reason| matches!(reason, MergeConflict::Body))
    );
    assert!(
        reasons
            .iter()
            .any(|reason| matches!(reason, MergeConflict::Metadata { field } if field == "title"))
    );
    Ok(())
}

#[test]
fn deletion_conflicts_with_edits_but_unchanged_content_accepts_deletion() -> TestResult {
    let base = fixture()?.render()?;
    let local = base.replace("基线", "修改");
    assert!(matches!(
        merge_document(&base, Some(&local), None)?,
        DocumentMerge::Conflict { external: None, .. }
    ));
    assert!(matches!(
        merge_document(&base, None, Some(&local))?,
        DocumentMerge::Conflict { local: None, .. }
    ));
    assert!(matches!(
        merge_document(&base, Some(&base), None)?,
        DocumentMerge::Clean { source: None, .. }
    ));
    assert!(matches!(
        merge_document(&base, None, None)?,
        DocumentMerge::Clean { source: None, .. }
    ));
    Ok(())
}

#[test]
fn invalid_sources_and_changed_module_identity_are_typed_failures() -> TestResult {
    let base = fixture()?.render()?;
    assert!(matches!(
        merge_document(&base, Some("broken"), Some(&base)),
        Err(Error::Document(_))
    ));
    assert!(matches!(
        merge_document(&base, Some(&base), Some(&fixture()?.render()?)),
        Err(Error::Identity { .. })
    ));
    Ok(())
}

#[test]
fn duplicate_paragraphs_created_by_a_merge_are_retained_as_structural_conflict() -> TestResult {
    let mut base = fixture()?;
    base.body = "start\n\nmiddle\n\nend\n".into();
    let block = BlockId::new();
    let mut local = base.clone();
    local.body = format!("<!-- dian:block:{block} -->\n{}", base.body);
    let mut external = base.clone();
    external.body = format!("start\n\nmiddle\n\n<!-- dian:block:{block} -->\nend\n");
    let result = merge_document(
        &base.render()?,
        Some(&local.render()?),
        Some(&external.render()?),
    )?;
    assert!(
        matches!(result, DocumentMerge::Conflict { reasons, .. } if reasons.iter().any(|reason| matches!(reason, MergeConflict::InvalidMerged { source: Error::Duplicate(_) })))
    );
    Ok(())
}

#[test]
fn a_single_changed_side_keeps_its_exact_front_matter_bytes() -> TestResult {
    let base = fixture()?.render()?;
    let external = format!(
        "\u{feff}{}",
        base.replacen("---\n", "---\n# 用户注释\n", 1)
            .replacen("基线", "外部标题", 1)
            .replace('\n', "\r\n")
    );
    // Add a comment to the opening front matter, not the body separator.
    let DocumentMerge::Clean { source, .. } = merge_document(&base, Some(&base), Some(&external))?
    else {
        return Err("expected external bytes".into());
    };
    assert_eq!(source.as_deref(), Some(external.as_str()));
    let DocumentMerge::Clean { source, .. } =
        merge_document(&base, Some(&external), Some(&external))?
    else {
        return Err("expected identical bytes".into());
    };
    assert_eq!(source.as_deref(), Some(external.as_str()));
    Ok(())
}

#[test]
fn paragraph_tags_merge_by_identity_and_lost_targets_are_explicit() -> TestResult {
    let mut base = fixture()?;
    let block = BlockId::new();
    base.body = format!("<!-- dian:block:{block} -->\n正文\n");
    let old = TagId::new();
    let a = TagId::new();
    let b = TagId::new();
    base.front
        .dian
        .paragraph_tags
        .insert(block, BTreeSet::from([old]));
    let mut local = base.clone();
    local
        .front
        .dian
        .paragraph_tags
        .insert(block, BTreeSet::from([old, a]));
    let mut external = base.clone();
    external
        .front
        .dian
        .paragraph_tags
        .insert(block, BTreeSet::from([old, b]));
    let DocumentMerge::Clean {
        source: Some(source),
        missing_tag_targets,
        ..
    } = merge_document(
        &base.render()?,
        Some(&local.render()?),
        Some(&external.render()?),
    )?
    else {
        return Err("expected tag merge".into());
    };
    assert_eq!(
        Document::parse(&source)?
            .front
            .dian
            .paragraph_tags
            .get(&block),
        Some(&BTreeSet::from([old, a, b]))
    );
    assert!(missing_tag_targets.is_empty());
    external = base.clone();
    external.body = "段落被删除\n".into();
    let DocumentMerge::Clean {
        source: Some(source),
        missing_tag_targets,
        ..
    } = merge_document(
        &base.render()?,
        Some(&local.render()?),
        Some(&external.render()?),
    )?
    else {
        return Err("expected orphan report".into());
    };
    assert_eq!(missing_tag_targets, BTreeSet::from([block]));
    assert_eq!(
        Document::parse(&source)?
            .front
            .dian
            .paragraph_tags
            .get(&block),
        Some(&BTreeSet::from([old, a]))
    );
    Ok(())
}

#[test]
fn deleting_tag_metadata_or_unknown_fields_conflicts_with_modification() -> TestResult {
    let mut base = fixture()?;
    let block = BlockId::new();
    base.front
        .dian
        .paragraph_tags
        .insert(block, BTreeSet::from([TagId::new()]));
    base.front
        .extra
        .insert("profile".into(), serde_json::json!({"a": 1}));
    let mut local = base.clone();
    local.front.dian.paragraph_tags.remove(&block);
    local.front.extra.remove("profile");
    let mut external = base.clone();
    external
        .front
        .dian
        .paragraph_tags
        .insert(block, BTreeSet::from([TagId::new()]));
    external
        .front
        .extra
        .insert("profile".into(), serde_json::json!({"a": 2}));
    let DocumentMerge::Conflict { reasons, .. } = merge_document(
        &base.render()?,
        Some(&local.render()?),
        Some(&external.render()?),
    )?
    else {
        return Err("expected metadata conflict".into());
    };
    assert!(reasons.iter().any(|reason| matches!(reason, MergeConflict::Metadata { field } if field == &format!("paragraph_tags/{block}"))));
    assert!(reasons.iter().any(
        |reason| matches!(reason, MergeConflict::Metadata { field } if field == "extra/profile")
    ));
    external = base.clone();
    external.front.dian.title = "另一个字段".into();
    let DocumentMerge::Clean {
        source: Some(source),
        ..
    } = merge_document(
        &base.render()?,
        Some(&local.render()?),
        Some(&external.render()?),
    )?
    else {
        return Err("expected independent deletion merge".into());
    };
    assert!(Document::parse(&source)?.front.extra.is_empty());
    assert!(
        Document::parse(&source)?
            .front
            .dian
            .paragraph_tags
            .is_empty()
    );
    Ok(())
}

#[test]
fn a_merged_document_that_exceeds_the_budget_is_a_preserved_conflict() -> TestResult {
    let mut base = fixture()?;
    base.body = "base\n".into();
    let mut local = base.clone();
    local.body = format!("{}\nbase\n", "a".repeat(2_200_000));
    let mut external = base.clone();
    external.body = format!("base\n{}\n", "z".repeat(2_200_000));
    assert!(
        matches!(merge_document(&base.render()?, Some(&local.render()?), Some(&external.render()?))?, DocumentMerge::Conflict { reasons, .. } if reasons.iter().any(|reason| matches!(reason, MergeConflict::InvalidMerged { source: Error::Limit(4_194_304) })))
    );
    Ok(())
}

#[test]
fn overlapping_front_matter_comments_are_not_erased_by_semantic_merge() -> TestResult {
    let base = fixture()?
        .render()?
        .replacen("---\n", "---\n# 基线注释\n", 1);
    let local = base.replace("基线注释", "本地注释");
    let external = base.replace("基线注释", "外部注释");
    let DocumentMerge::Conflict {
        base: kept,
        local: l,
        external: e,
        ..
    } = merge_document(&base, Some(&local), Some(&external))?
    else {
        return Err("comments must be retained as a conflict".into());
    };
    assert_eq!(kept, base);
    assert_eq!(l.as_deref(), Some(local.as_str()));
    assert_eq!(e.as_deref(), Some(external.as_str()));
    Ok(())
}

#[test]
fn an_uncontested_header_comment_survives_independent_body_changes() -> TestResult {
    let base = fixture()?.render()?;
    let local = base.replacen("---\n", "---\n# 保留我的注释\n", 1);
    let external = base.replace("一\n二\n三\n", "一\n二\n外部正文\n");
    let DocumentMerge::Clean {
        source: Some(source),
        ..
    } = merge_document(&base, Some(&local), Some(&external))?
    else {
        return Err("expected source-preserving merge".into());
    };
    assert!(source.contains("# 保留我的注释\n"));
    assert_eq!(Document::parse(&source)?.body, "一\n二\n外部正文\n");
    Ok(())
}

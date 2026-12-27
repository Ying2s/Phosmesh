use dian_core::*;
use std::collections::BTreeSet;
type TestResult = std::result::Result<(), Box<dyn std::error::Error>>;

#[test]
fn nonempty_yaml_sequence_tags_can_be_added_and_removed_without_leaving_list_items() -> TestResult {
    let old = TagId::new();
    let added = TagId::new();
    let mut doc = document()?;
    doc.front.dian.tags.insert(old);
    for crlf in [false, true] {
        let source = if crlf {
            doc.render()?.replace('\n', "\r\n")
        } else {
            doc.render()?
        };
        let baseline = Document::parse(&source)?;
        let changed = Document::tag_source(&source, TagTarget::Module, added, true)?;
        let saved = Document::parse(&changed)?;
        assert_eq!(saved.front.dian.tags, BTreeSet::from([old, added]));
        assert_eq!(saved.body, baseline.body);
        let removed = Document::tag_source(&changed, TagTarget::Module, old, false)?;
        assert_eq!(
            Document::parse(&removed)?.front.dian.tags,
            BTreeSet::from([added])
        );
        let empty = Document::tag_source(&removed, TagTarget::Module, added, false)?;
        assert!(Document::parse(&empty)?.front.dian.tags.is_empty());
        assert_eq!(Document::parse(&empty)?.body, baseline.body);
    }
    Ok(())
}
fn document() -> dian_core::Result<Document> {
    let mut doc = Document::new("标签正文".into(), "#123456".parse()?);
    doc.body="# 标题\n\n第一段 α\n\n- 第一项\n- 第二项\n\n```text\n<!-- dian:block:not-a-real-id -->\n```\n".into();
    Ok(doc)
}
#[test]
fn module_tag_edits_preserve_body_unrelated_fields_and_inline_comments() -> TestResult {
    let mut doc = document()?;
    doc.front
        .extra
        .insert("custom".into(), serde_json::json!({"keep":["a","b"]}));
    let source = doc
        .render()?
        .replace("tags: []", "tags: [] # preserve this comment");
    let tag = TagId::new();
    let changed = Document::tag_source(&source, TagTarget::Module, tag, true)?;
    let parsed = Document::parse(&changed)?;
    assert_eq!(parsed.body, doc.body);
    assert_eq!(parsed.front.extra, doc.front.extra);
    assert_eq!(parsed.front.dian.tags, BTreeSet::from([tag]));
    assert!(changed.contains("# preserve this comment"));
    let removed = Document::tag_source(&changed, TagTarget::Module, tag, false)?;
    assert_eq!(Document::parse(&removed)?, doc);
    assert!(removed.contains("# preserve this comment"));
    Ok(())
}
#[test]
fn markers_are_explicit_unique_stable_and_do_not_replace_any_markdown_text() -> TestResult {
    let source = document()?.render()?;
    let marked = Document::mark_paragraphs(&source)?;
    let parsed = Document::parse(&marked)?;
    let paragraphs = parsed.paragraphs()?;
    assert_eq!(paragraphs.len(), 4);
    assert_eq!(
        paragraphs
            .iter()
            .map(|p| p.id)
            .collect::<BTreeSet<_>>()
            .len(),
        4
    );
    let stripped = parsed
        .body
        .lines()
        .filter(|line| !line.starts_with("<!-- dian:block:") || line.contains("not-a-real-id"))
        .collect::<Vec<_>>()
        .join("\n")
        + "\n";
    assert_eq!(stripped, document()?.body);
    assert_eq!(Document::mark_paragraphs(&marked)?, marked);
    assert_eq!(parsed.front, Document::parse(&source)?.front);
    Ok(())
}
#[test]
fn paragraph_tags_keep_lost_targets_and_allow_only_explicit_removal() -> TestResult {
    let source = Document::mark_paragraphs(&document()?.render()?)?;
    let mut parsed = Document::parse(&source)?;
    let id = parsed.paragraphs()?.first().ok_or("paragraph")?.id;
    let tag = TagId::new();
    let tagged = Document::tag_source(&source, TagTarget::Paragraph(id), tag, true)?;
    assert!(Document::parse(&tagged)?.front.dian.paragraph_tags[&id].contains(&tag));
    let missing = BlockId::new();
    assert!(Document::tag_source(&source, TagTarget::Paragraph(missing), tag, true).is_err());
    parsed
        .front
        .dian
        .paragraph_tags
        .insert(missing, BTreeSet::from([tag]));
    let orphan = parsed.render()?;
    assert!(
        Document::parse(&orphan)?
            .missing_tag_targets()?
            .contains(&missing)
    );
    assert!(Document::tag_source(&orphan, TagTarget::Paragraph(missing), tag, true).is_err());
    let removed = Document::tag_source(&orphan, TagTarget::Paragraph(missing), tag, false)?;
    assert!(
        !Document::parse(&removed)?
            .front
            .dian
            .paragraph_tags
            .contains_key(&missing)
    );
    assert_eq!(Document::parse(&removed)?.body, parsed.body);
    Ok(())
}
#[test]
fn complex_tag_comments_and_invalid_definitions_are_rejected_without_source_erasure() -> TestResult
{
    let old = TagId::new();
    let source = document()?.render()?.replace(
        "tags: []",
        &format!("tags:\n    - {old} # keep item annotation"),
    );
    Document::parse(&source)?;
    assert!(Document::tag_source(&source, TagTarget::Module, TagId::new(), true).is_err());
    let state = GraphState::new(Graph::default())?;
    for title in ["".to_owned(), "\ninvalid".into(), "x".repeat(257)] {
        assert!(
            state
                .apply(GraphEdit::CreateTag(Tag {
                    id: TagId::new(),
                    title,
                    color: "#123456".parse()?
                }))
                .is_err()
        );
    }
    let id = TagId::new();
    let state = state.apply(GraphEdit::CreateTag(Tag {
        id,
        title: "旧名".into(),
        color: "#123456".parse()?,
    }))?;
    let next = state.apply(GraphEdit::UpdateTag {
        id,
        title: "新名".into(),
        color: "#abcdef".parse()?,
    })?;
    assert_eq!(next.graph().tags[&id].title, "新名");
    assert_eq!(state.graph().tags[&id].title, "旧名");
    Ok(())
}

#[test]
fn top_level_rules_and_html_mark_once_while_nested_html_retains_source() -> TestResult {
    let mut doc = document()?;
    doc.body = "---\n\n> <div>\n> nested\n> </div>\n\n<div>\nouter\n</div>\n".into();
    let marked = Document::mark_paragraphs(&doc.render()?)?;
    let parsed = Document::parse(&marked)?;
    assert_eq!(parsed.paragraphs()?.len(), 3);
    assert_eq!(
        parsed
            .body
            .lines()
            .filter(|l| !l.starts_with("<!-- dian:block:"))
            .collect::<Vec<_>>()
            .join("\n")
            + "\n",
        doc.body
    );
    Ok(())
}

#[test]
fn tag_edits_preserve_column_zero_comments_blank_lines_and_other_nested_tags() -> TestResult {
    let doc = document()?;
    for newline in ["\n", "\r\n"] {
        let source = doc
            .render()?
            .replace(
                "dian:\n",
                "custom:\n  tags: []\ndian:\n# preserve column zero\n",
            )
            .replace(
                "tags: []\n  paragraph_tags",
                "tags: []\n\n\n  paragraph_tags",
            )
            .replace('\n', newline);
        let tag = TagId::new();
        let changed = Document::tag_source(&source, TagTarget::Module, tag, true)?;
        let restored = Document::tag_source(&changed, TagTarget::Module, tag, false)?;
        assert_eq!(restored, source);
        assert!(
            Document::tag_source(&source, TagTarget::Paragraph(BlockId::new()), tag, false)
                .is_err()
        );
    }
    let title = "界".repeat(85) + "x";
    let id = TagId::new();
    let graph = GraphState::new(Graph::default())?.apply(GraphEdit::CreateTag(Tag {
        id,
        title: title.clone(),
        color: "#123456".parse()?,
    }))?;
    assert_eq!(graph.graph().tags[&id].title, title);
    Ok(())
}

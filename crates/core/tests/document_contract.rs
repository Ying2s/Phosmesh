/* Behavior Contract:
Capability: Markdown identity, orphan tag reporting and non-destructive text merge; owner: dian-core; P0.
Given Unicode documents, round trips retain identities, prose and unknown front matter values.
Given duplicate paragraph IDs, parsing rejects the file; code examples do not create identities.
Given a deleted target, its tag metadata survives and the missing target is reported.
Given concurrent edits, disjoint lines merge and conflicts retain base/local/external.
Excludes: filesystem transactions, formatting preservation of YAML comments and Android providers.
*/
#[cfg(test)]
mod tests {
    use dian_core::*;
    use std::collections::BTreeSet;
    type TestResult = std::result::Result<(), Box<dyn std::error::Error>>;

    #[test]
    fn unicode_markdown_and_user_front_matter_round_trip() -> TestResult {
        let mut doc = Document::new("微积分 📚".into(), "#AABBCC".parse()?);
        doc.front
            .extra
            .insert("aliases".into(), serde_json::json!(["数学", "Calculus"]));
        let block = BlockId::new();
        doc.body = format!("<!-- dian:block:{block} -->\n# 学习\n\n- [ ] 阅读\n");
        assert_eq!(Document::parse(&doc.render()?)?, doc);
        assert_eq!(doc.paragraphs()?.len(), 1);
        assert_eq!(
            doc.paragraphs()?.first().ok_or("missing paragraph")?.id,
            block
        );
        Ok(())
    }
    #[test]
    fn code_fence_markers_are_literal_text() -> TestResult {
        let mut doc = Document::new("例子".into(), "#123456".parse()?);
        let id = BlockId::new();
        doc.body = format!(
            "```markdown\n<!-- dian:block:{id} -->\n```\n\n<!-- dian:block:{id} -->\n真正的段落\n"
        );
        let paragraphs = doc.paragraphs()?;
        assert_eq!(paragraphs.len(), 1);
        assert_eq!(
            paragraphs.first().ok_or("missing paragraph")?.text,
            "真正的段落"
        );
        Ok(())
    }
    #[test]
    fn duplicate_real_markers_reject_instead_of_reassigning_tags() -> TestResult {
        let mut doc = Document::new("重复".into(), "#123456".parse()?);
        let id = BlockId::new();
        doc.body =
            format!("<!-- dian:block:{id} -->\n第一段\n\n<!-- dian:block:{id} -->\n第二段\n");
        assert!(matches!(doc.paragraphs(), Err(Error::Duplicate(_))));
        assert!(matches!(doc.validate(), Err(Error::Duplicate(_))));
        assert!(matches!(
            doc.missing_tag_targets(),
            Err(Error::Duplicate(_))
        ));
        Ok(())
    }
    #[test]
    fn deleted_paragraph_retains_and_reports_its_tags() -> TestResult {
        let mut doc = Document::new("标签".into(), "#123456".parse()?);
        let id = BlockId::new();
        let tag = TagId::new();
        doc.front
            .dian
            .paragraph_tags
            .insert(id, BTreeSet::from([tag]));
        doc.body = "外部编辑器删除了带 ID 的段落\n".into();
        let parsed = Document::parse(&doc.render()?)?;
        assert_eq!(parsed.missing_tag_targets()?, BTreeSet::from([id]));
        assert_eq!(
            parsed.front.dian.paragraph_tags.get(&id),
            Some(&BTreeSet::from([tag]))
        );
        Ok(())
    }
    #[test]
    fn missing_or_nil_document_identity_is_rejected() {
        let missing = "---\ndian:\n  schema: 1\n  title: test\n  color: '#123456'\n  tags: []\n  paragraph_tags: {}\n---\ntext";
        assert!(matches!(Document::parse(missing), Err(Error::Document(_))));
        assert!(
            serde_json::from_str::<ModuleId>("\"00000000-0000-0000-0000-000000000000\"").is_err()
        );
    }
    #[test]
    fn changed_byte_is_a_new_version() {
        assert_eq!(
            fingerprint(b"abc"),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
        assert_ne!(fingerprint(b"abc"), fingerprint(b"abC"));
    }
    #[test]
    fn disjoint_edits_merge_but_overlap_retains_all_three_sources() {
        assert_eq!(
            merge_text("一\n二\n三\n", "甲\n二\n三\n", "一\n二\n乙\n"),
            TextMerge::Clean {
                text: "甲\n二\n乙\n".into()
            }
        );
        assert_eq!(
            merge_text("原文\n", "本地\n", "外部\n"),
            TextMerge::Conflict {
                base: "原文\n".into(),
                local: "本地\n".into(),
                external: "外部\n".into()
            }
        );
    }
    #[test]
    fn invalid_calendar_dates_are_not_silently_normalized() -> TestResult {
        assert!(EventDate::new("2026-02-30", None).is_err());
        assert!(EventDate::new("2026-11-12", Some("24:10")).is_err());
        let event = EventDate::new("2026-11-12", Some("09:30"))?;
        assert_eq!(event.day(), "2026-11-12");
        assert_eq!(event.time(), Some("09:30"));
        Ok(())
    }
}

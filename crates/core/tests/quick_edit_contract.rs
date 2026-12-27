/* Checked quick-edit segmentation preserves untouched block markers and bytes while
rejecting unsupported block layouts, marker smuggling, and tampered block IDs. */
use dian_core::{BlockId, Document, QuickBodyEditability, QuickSegmentPatch};

type TestResult = Result<(), Box<dyn std::error::Error>>;

#[test]
fn quick_body_plan_and_segments_preserve_markers_and_trailing_bytes_verbatim() -> TestResult {
    let mut plain = Document::new("Plain".into(), "#123456".parse()?);
    plain.body = "plain line\n".into();
    assert_eq!(plain.quick_body_plan()?, QuickBodyEditability::FullBody);

    let b1 = BlockId::new();
    let b2 = BlockId::new();
    let mut doc = Document::new("Marked".into(), "#123456".parse()?);
    doc.body = format!(
        "  \r\n<!-- dian:block:{b1} -->   \r\nFirst block\r\n\r\n<!-- dian:block:{b2} -->\nSecond line 1\nSecond line 2\n\n"
    );
    let source = doc.render()?;
    let plan = doc.quick_body_plan()?;
    let QuickBodyEditability::MarkedSegments { segments, suffix } = plan else {
        return Err(format!("expected marked segments, got {plan:?}").into());
    };
    assert_eq!(segments.len(), 2);
    assert_eq!(segments[0].id, b1);
    assert_eq!(segments[0].text, "First block");
    assert_eq!(segments[1].id, b2);
    assert_eq!(segments[1].text, "Second line 1\nSecond line 2");
    assert_eq!(suffix, "\n\n");

    let rebuilt = format!(
        "{}{}{}{}{}",
        segments[0].prefix, segments[0].text, segments[1].prefix, segments[1].text, suffix
    );
    assert_eq!(rebuilt, doc.body);

    let unchanged = Document::edit_quick_segments(
        &source,
        "Marked".into(),
        "#123456".parse()?,
        &[
            QuickSegmentPatch {
                id: b1,
                text: segments[0].text.clone(),
            },
            QuickSegmentPatch {
                id: b2,
                text: segments[1].text.clone(),
            },
        ],
    )?;
    assert_eq!(unchanged, source);

    let updated = Document::edit_quick_segments(
        &source,
        "Renamed".into(),
        "#abcdef".parse()?,
        &[
            QuickSegmentPatch {
                id: b1,
                text: "Edited first".into(),
            },
            QuickSegmentPatch {
                id: b2,
                text: segments[1].text.clone(),
            },
        ],
    )?;
    let parsed = Document::parse(&updated)?;
    assert_eq!(parsed.front.dian.title, "Renamed");
    assert_eq!(parsed.front.dian.color.hex(), "#abcdef");
    assert_eq!(parsed.paragraphs()?.len(), 2);
    assert_eq!(parsed.paragraphs()?[0].id, b1);
    assert_eq!(parsed.paragraphs()?[1].id, b2);
    assert_eq!(parsed.paragraphs()?[0].text, "Edited first");
    assert!(updated.contains(&format!(
        "<!-- dian:block:{b1} -->   \r\nEdited first\r\n\r\n"
    )));
    Ok(())
}

#[test]
fn quick_body_rejects_unsupported_marker_shapes_smuggling_and_tampered_ids() -> TestResult {
    let b1 = BlockId::new();
    let b2 = BlockId::new();

    // Non-empty prefix before first marker.
    let mut prefix_doc = Document::new("Prefix".into(), "#123456".parse()?);
    prefix_doc.body = format!("intro text\n\n<!-- dian:block:{b1} -->\nmarked\n");
    assert!(matches!(
        prefix_doc.quick_body_plan()?,
        QuickBodyEditability::Unsupported { .. }
    ));
    let prefix_source = prefix_doc.render()?;
    assert!(
        Document::edit_quick_segments(
            &prefix_source,
            "Prefix".into(),
            "#123456".parse()?,
            &[QuickSegmentPatch {
                id: b1,
                text: "edited".into(),
            }]
        )
        .is_err()
    );
    // Title-only edit still works without touching body.
    let title_only = Document::edit_source(
        &prefix_source,
        "Prefix2".into(),
        "#123456".parse()?,
        prefix_doc.body.clone(),
    )?;
    assert_eq!(Document::parse(&title_only)?.body, prefix_doc.body);

    // Marker inside fenced code block triggers raw_count != paragraphs.len().
    let mut fenced = Document::new("Fence".into(), "#123456".parse()?);
    fenced.body = format!("<!-- dian:block:{b1} -->\nok\n\n```md\n<!-- dian:block:{b2} -->\n```\n");
    assert!(matches!(
        fenced.quick_body_plan()?,
        QuickBodyEditability::Unsupported { .. }
    ));

    // Inline text on marker line or missing EOF newline.
    let mut eof_marker = Document::new("Eof".into(), "#123456".parse()?);
    eof_marker.body = format!("<!-- dian:block:{b1} -->");
    assert!(matches!(
        eof_marker.quick_body_plan()?,
        QuickBodyEditability::Unsupported { .. }
    ));
    let mut inline_marker = Document::new("Inline".into(), "#123456".parse()?);
    inline_marker.body = format!("prefix <!-- dian:block:{b1} -->\ntext\n");
    assert!(matches!(
        inline_marker.quick_body_plan()?,
        QuickBodyEditability::Unsupported { .. }
    ));
    let mut trailing_on_marker = Document::new("Trailing".into(), "#123456".parse()?);
    trailing_on_marker.body = format!("<!-- dian:block:{b1} --> trailing\nNext\n");
    assert!(trailing_on_marker.quick_body_plan().is_err());

    let mut indented_marker = Document::new("Indented".into(), "#123456".parse()?);
    indented_marker.body = format!("  <!-- dian:block:{b1} -->\nNext\n");
    assert!(matches!(
        indented_marker.quick_body_plan()?,
        QuickBodyEditability::Unsupported { .. }
    ));

    // Empty marked segment preserves surrounding markers and round-trips byte-identically.
    let mut empty_seg = Document::new("EmptySeg".into(), "#123456".parse()?);
    empty_seg.body = format!("<!-- dian:block:{b1} -->\n\n<!-- dian:block:{b2} -->\ntwo\n");
    let empty_source = empty_seg.render()?;
    let QuickBodyEditability::MarkedSegments { segments, .. } = empty_seg.quick_body_plan()? else {
        return Err("expected marked segments for empty first segment".into());
    };
    assert_eq!(segments.len(), 2);
    assert_eq!(segments[0].text, "");
    assert_eq!(segments[1].text, "two");
    let roundtrip = Document::edit_quick_segments(
        &empty_source,
        "EmptySeg".into(),
        "#123456".parse()?,
        &[
            QuickSegmentPatch {
                id: b1,
                text: "".into(),
            },
            QuickSegmentPatch {
                id: b2,
                text: "two".into(),
            },
        ],
    )?;
    assert_eq!(roundtrip, empty_source);

    // FullBody document rejects edit_quick_segments.
    let mut plain = Document::new("Plain".into(), "#123456".parse()?);
    plain.body = "plain line\n".into();
    let plain_source = plain.render()?;
    assert!(
        Document::edit_quick_segments(&plain_source, "Plain".into(), "#123456".parse()?, &[])
            .is_err()
    );

    // Clean two-block doc for patch tampering checks.
    let mut clean = Document::new("Clean".into(), "#123456".parse()?);
    clean.body = format!("<!-- dian:block:{b1} -->\none\n\n<!-- dian:block:{b2} -->\ntwo\n");
    let clean_source = clean.render()?;

    // Wrong segment count.
    assert!(
        Document::edit_quick_segments(
            &clean_source,
            "Clean".into(),
            "#123456".parse()?,
            &[QuickSegmentPatch {
                id: b1,
                text: "one".into(),
            }]
        )
        .is_err()
    );

    // Swapped / mismatched block ID.
    assert!(
        Document::edit_quick_segments(
            &clean_source,
            "Clean".into(),
            "#123456".parse()?,
            &[
                QuickSegmentPatch {
                    id: b2,
                    text: "one".into(),
                },
                QuickSegmentPatch {
                    id: b1,
                    text: "two".into(),
                },
            ]
        )
        .is_err()
    );

    // Marker smuggling rejected.
    assert!(
        Document::edit_quick_segments(
            &clean_source,
            "Clean".into(),
            "#123456".parse()?,
            &[
                QuickSegmentPatch {
                    id: b1,
                    text: format!("<!-- dian:block:{b1} -->\nsmug"),
                },
                QuickSegmentPatch {
                    id: b2,
                    text: "two".into(),
                },
            ]
        )
        .is_err()
    );

    // Unclosed code fence swallowing next block rejected by structure check.
    assert!(
        Document::edit_quick_segments(
            &clean_source,
            "Clean".into(),
            "#123456".parse()?,
            &[
                QuickSegmentPatch {
                    id: b1,
                    text: "```\nopen fence".into(),
                },
                QuickSegmentPatch {
                    id: b2,
                    text: "two".into(),
                },
            ]
        )
        .is_err()
    );
    Ok(())
}

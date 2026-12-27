/* UI field edits preserve unrelated source bytes rather than canonically rewriting
front matter. Unsupported header forms reject metadata changes without losing content. */
use dian_core::{Color, Document};
type TestResult = Result<(), Box<dyn std::error::Error>>;
#[test]
fn body_edits_keep_the_exact_header_including_bom_crlf_unknown_fields_and_comments() -> TestResult {
    let doc = Document::new("shared".into(), "#123456".parse()?);
    let source = format!(
        "\u{feff}{}",
        doc.render()?
            .replace("---\n", "---\n# untouched comment\n")
            .replace('\n', "\r\n")
    );
    let parsed = Document::parse(&source)?;
    let header = &source[..source.len() - parsed.body.len()];
    let changed = Document::edit_source(
        &source,
        "shared".into(),
        "#123456".parse()?,
        "new Markdown\n".into(),
    )?;
    assert!(changed.starts_with(header));
    assert_eq!(Document::parse(&changed)?.body, "new Markdown\n");
    assert_eq!(Document::parse(&changed)?.id(), doc.id());
    Ok(())
}
#[test]
fn title_and_color_edits_preserve_inline_comments_and_unknown_front_matter() -> TestResult {
    let doc = Document::new("shared".into(), "#123456".parse()?);
    let mut source = doc.render()?.replace(
        "  title: shared",
        "  title: 'hash # in title' # keep this comment",
    );
    // Build a valid semantic title fixture independent of the emitter's quoting choice.
    if !source.contains("# keep this comment") {
        return Err("unexpected canonical title fixture".into());
    }
    source = source.replacen(
        "\n---\n",
        "\nexternal: preserved # foreign comment\n---\n",
        1,
    );
    let color: Color = "#ABCDEF".parse()?;
    let changed = Document::edit_source(
        &source,
        "new: \"name\" # literal".into(),
        color.clone(),
        "text\n".into(),
    )?;
    let parsed = Document::parse(&changed)?;
    assert_eq!(parsed.front.dian.title, "new: \"name\" # literal");
    assert_eq!(parsed.front.dian.color, color);
    assert!(changed.contains("# keep this comment"));
    assert!(changed.contains("external: preserved # foreign comment"));
    Ok(())
}
#[test]
fn flow_header_metadata_changes_fail_while_unchanged_header_body_edits_remain_safe() -> TestResult {
    let doc = Document::new("shared".into(), "#123456".parse()?);
    let header = serde_json::to_string(&doc.front)?;
    let source = format!("---\n{header}\n---\nbody\n");
    assert!(
        Document::edit_source(
            &source,
            "renamed".into(),
            "#123456".parse()?,
            "body\n".into()
        )
        .is_err()
    );
    let changed = Document::edit_source(
        &source,
        "shared".into(),
        "#123456".parse()?,
        "changed\n".into(),
    )?;
    assert!(changed.starts_with(&format!("---\n{header}\n---\n")));
    assert!(
        Document::edit_source("broken", "shared".into(), "#123456".parse()?, "".into()).is_err()
    );
    Ok(())
}

#[test]
fn metadata_comments_blank_lines_and_nested_fields_do_not_change_direct_scalar_admission()
-> TestResult {
    let doc = Document::new("shared".into(), "#123456".parse()?);
    let source = doc.render()?.replace(
        "dian:\n",
        "dian: # keep block comment\n# keep unindented metadata comment\n\n",
    );
    let changed = Document::edit_source(
        &source,
        "changed".into(),
        "#123456".parse()?,
        "new body".into(),
    )?;
    assert!(changed.contains("# keep unindented metadata comment\n\n"));
    assert!(changed.contains("dian: # keep block comment"));
    assert_eq!(Document::parse(&changed)?.front.dian.title, "changed");
    let recolored = Document::edit_source(
        &source,
        "shared".into(),
        "#abcdef".parse()?,
        "new body".into(),
    )?;
    assert_eq!(
        Document::parse(&recolored)?.front.dian.color,
        "#abcdef".parse()?
    );
    assert_eq!(Document::parse(&recolored)?.front.dian.title, "shared");
    Ok(())
}

#[test]
fn quoted_escapes_doubled_apostrophes_and_plain_scalar_quotes_preserve_real_comments() -> TestResult
{
    let doc = Document::new("shared".into(), "#123456".parse()?);
    for (scalar, title) in [
        ("'O''Reilly # literal' # retained", "O'Reilly # literal"),
        (
            "\"a \\\" # literal \\\" b\" # retained",
            "a \" # literal \" b",
        ),
        ("O'Reilly # retained", "O'Reilly"),
        ("a\"b#literal # retained", "a\"b#literal"),
    ] {
        let source = doc
            .render()?
            .replace("  title: shared", &format!("  title: {scalar}"));
        assert_eq!(Document::parse(&source)?.front.dian.title, title);
        let changed =
            Document::edit_source(&source, "updated".into(), "#123456".parse()?, "body".into())?;
        let original = Document::parse(&source)?;
        let header = &source[..source.len() - original.body.len()];
        let expected = format!(
            "{}body",
            header.replace(
                &format!("  title: {scalar}"),
                "  title: \"updated\" # retained"
            )
        );
        assert_eq!(changed, expected, "{scalar}");
        assert_eq!(Document::parse(&changed)?.front.dian.title, "updated");
    }
    Ok(())
}

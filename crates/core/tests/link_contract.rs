use dian_core::*;
type TestResult = std::result::Result<(), Box<dyn std::error::Error>>;

#[test]
fn reference_link_expansion_has_an_independent_byte_budget() -> TestResult {
    let mut doc = Document::new("reference expansion".into(), "#123456".parse()?);
    let large = format!("https://example.com/{}", "a".repeat(4076));
    let last = format!("https://example.com/{}", "b".repeat(4076));
    doc.body = format!(
        "{}[x][s]\n\n[r]: <{large}>\n[s]: <{last}>\n",
        "[x][r]\n".repeat(15)
    );
    let links = doc.links()?;
    assert_eq!(links.len(), 16);
    let bytes: usize = links
        .iter()
        .map(|link| match &link.target {
            DocumentLinkTarget::External { url } => url.len(),
            _ => 0,
        })
        .sum();
    assert_eq!(bytes, 65536);
    doc.body = doc.body.replace(&last, &format!("{last}b"));
    assert!(matches!(
        doc.links(),
        Err(Error::LinkProjectionLimit(65536))
    ));
    Ok(())
}

#[test]
fn reference_images_share_the_budget_and_cannot_silently_hide_later_links() -> TestResult {
    let mut doc = Document::new("images and links".into(), "#123456".parse()?);
    let image = format!("https://example.com/{}", "a".repeat(44));
    let link = format!("https://example.com/{}", "b".repeat(4076));
    doc.body = format!(
        "{}{}\n[image]: <{image}>\n[link]: <{link}>\n",
        "![image][image]\n".repeat(1000),
        "[link][link]\n".repeat(10)
    );
    let before = doc.render()?;
    assert!(matches!(
        doc.links(),
        Err(Error::LinkProjectionLimit(65536))
    ));
    assert_eq!(doc.render()?, before);
    Ok(())
}

#[test]
fn external_links_admit_case_insensitive_schemes_and_report_oversized_addresses() -> TestResult {
    let mut doc = Document::new("addresses".into(), "#123456".parse()?);
    let url = format!("HTTPS://example.com/{}", "a".repeat(4076));
    doc.body = format!("[exact](<{url}>)\n[long](<{url}b>)\n");
    let before = doc.render()?;
    let links = doc.links()?;
    assert_eq!(links.len(), 2);
    assert_eq!(links[0].target, DocumentLinkTarget::External { url });
    assert!(matches!(
        links[1].target,
        DocumentLinkTarget::Unavailable { .. }
    ));
    assert_eq!(doc.render()?, before);
    Ok(())
}

#[test]
fn module_references_escape_markdown_and_round_trip_checked_paragraph_identity() -> TestResult {
    let mut doc = Document::new(
        "A [link] \\ **literal** <tag> &copy; `code`".into(),
        "#123456".parse()?,
    );
    let block = BlockId::new();
    doc.body = module_reference(doc.id(), &doc.front.dian.title, Some(block));
    let source = doc.render()?;
    let links = Document::parse(&source)?.links()?;
    assert_eq!(
        links,
        vec![DocumentLink {
            label: doc.front.dian.title.clone(),
            target: DocumentLinkTarget::Module {
                module: doc.id(),
                paragraph: Some(block)
            },
        }]
    );
    assert_eq!(Document::parse(&source)?.render()?, source);
    doc.body = module_reference(doc.id(), "module", None);
    assert_eq!(
        doc.links()?[0].target,
        DocumentLinkTarget::Module {
            module: doc.id(),
            paragraph: None
        }
    );
    Ok(())
}

#[test]
fn link_projection_admits_exact_budget_and_rejects_the_next_link_without_changing_source()
-> TestResult {
    let mut doc = Document::new("budget".into(), "#123456".parse()?);
    doc.body = "[x](https://example.com)\n".repeat(10000);
    assert_eq!(doc.links()?.len(), 10000);
    doc.body.push_str("[one more](https://example.com)\n");
    let before = doc.body.clone();
    assert!(matches!(doc.links(), Err(Error::LinkLimit(10000))));
    assert_eq!(doc.body, before);
    Ok(())
}

#[test]
fn invalid_links_are_diagnostics_and_fenced_code_is_not_a_navigation_target() -> TestResult {
    let mut doc = Document::new("links".into(), "#123456".parse()?);
    doc.body = format!(
        "[web **label**](https://example.com/a?q=b#c)\n[bad](phosmesh://module/no-id)\n[bad block](phosmesh://module/{}#missing)\n[relative](note.md)\n[script](javascript:alert)\n\n```md\n[code](https://code.invalid)\n```\n",
        doc.id()
    );
    let before = doc.render()?;
    let links = doc.links()?;
    assert_eq!(links.len(), 5);
    assert_eq!(links[0].label, "web label");
    assert_eq!(
        links[0].target,
        DocumentLinkTarget::External {
            url: "https://example.com/a?q=b#c".into()
        }
    );
    assert!(
        links[1..]
            .iter()
            .all(|link| matches!(link.target, DocumentLinkTarget::Unavailable { .. }))
    );
    assert_eq!(doc.render()?, before);
    Ok(())
}

#[test]
fn link_labels_fold_breaks_and_invalid_web_addresses_remain_diagnostics() -> TestResult {
    let mut doc = Document::new("labels".into(), "#123456".parse()?);
    doc.body = "[soft\nbreak](http://example.com)\n[hard  \nbreak](https://example.com)\n[empty](https:///path)\n[space](<https://example.com/a\u{00a0}b>)\n[control](<https://example.com/a\u{0001}b>)\n".into();
    let links = doc.links()?;
    assert_eq!(links.len(), 5);
    assert_eq!(links[0].label, "soft break");
    assert_eq!(links[1].label, "hard break");
    assert!(
        links[2..]
            .iter()
            .all(|l| matches!(l.target, DocumentLinkTarget::Unavailable { .. }))
    );
    Ok(())
}

#[test]
fn paper_excerpts_and_pasted_links_project_only_the_declared_destination() -> TestResult {
    use dian_core::{
        AssetPath, DocumentLinkTarget, PaperExcerptPreview, PaperRegion, paper_card_body,
        prepare_link_card,
    };
    let mut note = Document::new("Study".into(), "#abcdef".parse()?);
    let path = "assets/papers/study.pdf";
    let region = PaperRegion::new(100, 200, 7000, 8000)?;
    note.body = paper_card_body(
        path,
        6,
        "Study [1]",
        "first\n![text](assets/images/fake.png)",
        None,
        Some(region),
    )?;
    let source = note.card_link_at("note.md").ok_or("source")?;
    assert_eq!(source.label, "Study [1]");
    assert_eq!(
        source.target,
        DocumentLinkTarget::Pdf {
            path: path.into(),
            page: 6,
            region: Some(region),
        }
    );
    assert_eq!(note.links()?, vec![source.clone()]);
    assert!(
        note.body
            .contains("study.pdf#page=6 \"phosmesh-pdf-region-v1:100,200,7000,8000\"")
    );
    let Some(PaperExcerptPreview::Text(preview)) = note.paper_excerpt_preview("note.md", &source)
    else {
        return Err("text excerpt projection missing".into());
    };
    assert_eq!(
        preview.text.trim_end(),
        "first\n![text](assets/images/fake.png)"
    );
    assert!(paper_card_body(path, 0, "Study", "", None, None).is_err());
    assert!(paper_card_body(path, 1, "Study", "", Some(path), None).is_err());
    assert!(paper_card_body(path, 1, "Study", "", None, Some(region)).is_err());
    assert!(PaperRegion::new(0, 0, 10_001, 5000).is_err());
    assert!(PaperRegion::new(1, 0, 1, 5000).is_err());
    assert_eq!(
        AssetPath::new(path)?.kind(),
        Some(dian_core::MediaKind::Pdf)
    );
    let url = "https://example.org/a(b)?q=1&amp;key=2";
    let (_, body) = prepare_link_card(url)?;
    note.body = body;
    assert_eq!(
        note.card_link_at("note.md").ok_or("card")?.target,
        DocumentLinkTarget::External { url: url.into() }
    );
    let reference = dian_core::module_reference(note.id(), "go [there]", None);
    let (title, markdown) = prepare_link_card(&reference)?;
    assert_eq!(title, "go [there]");
    note.body = markdown;
    assert!(
        matches!(note.card_link_at("note.md").map(|l|l.target),Some(DocumentLinkTarget::Module{module,..}) if module==note.id())
    );
    assert!(prepare_link_card("javascript:alert(1)").is_err());
    note.body = format!("ordinary note\n\n{reference}");
    assert!(note.card_link_at("note.md").is_none());
    Ok(())
}

#[test]
fn new_pdf_excerpts_join_wraps_and_preserve_paragraphs_lists_and_source() -> TestResult {
    use dian_core::{PaperRegion, paper_card_body};
    let source = "assets/papers/study.pdf";
    let region = PaperRegion::new(1, 2, 9000, 8000)?;
    let body = paper_card_body(
        source,
        3,
        "Study",
        "一段中文\n继续讨论。\n\nA multi-\nword paragraph with de\u{ad}\nscription.\n1. First item\nA) Second item\n• Third item",
        None,
        Some(region),
    )?;
    assert!(body.starts_with(
        "> 一段中文继续讨论。\n> \n> A multi\\-word paragraph with description\\.\n> 1\\. First item\n> A\\) Second item\n> • Third item\n"
    ));
    assert!(body.ends_with("study.pdf#page=3 \"phosmesh-pdf-region-v1:1,2,9000,8000\")"));
    assert!(paper_card_body(source, 3, "Study", " \n ", None, Some(region)).is_err());
    Ok(())
}

#[test]
fn paper_excerpt_preview_uses_the_text_budget_and_excludes_the_source_badge() -> TestResult {
    use dian_core::{MAX_PREVIEW_SCALARS, PaperExcerptPreview, PaperRegion, paper_card_body};
    let mut note = Document::new("Study".into(), "#abcdef".parse()?);
    let text = "字".repeat(MAX_PREVIEW_SCALARS + 1);
    note.body = paper_card_body(
        "assets/papers/study.pdf",
        1,
        "Study",
        &text,
        None,
        Some(PaperRegion::new(1, 1, 9000, 9000)?),
    )?;
    let link = note.card_link_at("note.md").ok_or("source marker")?;
    let Some(PaperExcerptPreview::Text(preview)) = note.paper_excerpt_preview("note.md", &link)
    else {
        return Err("text excerpt projection missing".into());
    };
    assert_eq!(preview.text, "字".repeat(MAX_PREVIEW_SCALARS));
    assert!(preview.truncated);
    Ok(())
}

#[test]
fn paper_image_and_legacy_excerpts_keep_page_links_and_reject_invalid_location_markers()
-> TestResult {
    use dian_core::{DocumentLinkTarget, PaperExcerptPreview, PaperRegion, paper_card_body};
    let mut note = Document::new("Study".into(), "#abcdef".parse()?);
    let path = "assets/papers/study.pdf";
    let image = "assets/images/study.png";
    let region = PaperRegion::new(4000, 200, 9000, 5300)?;
    note.body = paper_card_body(path, 2, "PDF", "", Some(image), Some(region))?;
    let source = note.card_link_at("note.md").ok_or("image source")?;
    assert!(
        matches!(source.target, DocumentLinkTarget::Pdf { page: 2, region: Some(got), .. } if got == region)
    );
    assert!(matches!(
        note.paper_excerpt_preview("note.md", &source),
        Some(PaperExcerptPreview::Image)
    ));

    for version in [
        "v2:4000,200,9000,5300",
        "v1:4000,200,10001,5300",
        "v1:1,1,2,2,3",
    ] {
        note.body = format!("[PDF]({path}#page=2 \"phosmesh-pdf-region-{version}\")");
        assert!(note.card_link_at("note.md").is_none());
        assert!(matches!(
            note.links()?[0].target,
            DocumentLinkTarget::Unavailable { .. }
        ));
    }
    note.body = paper_card_body(path, 2, "PDF", "", Some(image), None)?;
    let legacy = note.card_link_at("note.md").ok_or("legacy source")?;
    assert!(matches!(
        legacy.target,
        DocumentLinkTarget::Pdf {
            page: 2,
            region: None,
            ..
        }
    ));
    assert!(matches!(
        note.paper_excerpt_preview("note.md", &legacy),
        Some(PaperExcerptPreview::Image)
    ));

    note.body = format!("Ordinary note.\n\n[PDF]({path}#page=2 \"Reference\")");
    let regular = note.card_link_at("note.md").ok_or("regular source")?;
    assert!(matches!(
        regular.target,
        DocumentLinkTarget::Pdf {
            page: 2,
            region: None,
            ..
        }
    ));
    assert!(note.paper_excerpt_preview("note.md", &regular).is_none());
    Ok(())
}

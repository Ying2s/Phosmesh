use dian_core::*;

type TestResult = std::result::Result<(), Box<dyn std::error::Error>>;

fn minimal_webp() -> Vec<u8> {
    b"RIFF\x1a\x00\x00\x00WEBPVP8 \x0e\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00".to_vec()
}

fn minimal_m4a() -> Vec<u8> {
    b"\x00\x00\x00\x18ftypM4A \x00\x00\x00\x00M4A isom".to_vec()
}

#[test]
fn asset_paths_and_magic_bytes_reject_escapes_and_forged_containers() -> TestResult {
    assert!(AssetPath::new("notes/a.webp").is_err());
    assert!(AssetPath::new("assets/").is_err());
    assert!(AssetPath::new("assets/../secret.webp").is_err());
    assert!(AssetPath::new("assets/images/CON.webp").is_err());
    assert!(AssetPath::new("assets/images/a\\b.webp").is_err());
    assert!(AssetPath::new("assets/images/dot.").is_err());

    let id = OperationId::new();
    let img = allocate_asset_path(MediaKind::Image, "webp", id)?;
    assert_eq!(img.kind(), Some(MediaKind::Image));
    assert_eq!(
        relative_markdown_target("a/b/note.md", &img)?,
        format!("../../{}", img.as_str())
    );
    assert_eq!(
        relative_markdown_target("note.md", &img)?,
        img.as_str().to_owned()
    );
    assert!(relative_markdown_target("/abs.md", &img).is_err());

    let aud = allocate_asset_path(MediaKind::Audio, "m4a", id)?;
    assert_eq!(aud.kind(), Some(MediaKind::Audio));
    let vid = allocate_asset_path(MediaKind::Video, "video.json", id)?;
    assert!(vid.is_video_descriptor());
    assert_eq!(vid.kind(), Some(MediaKind::Video));

    validate_media_bytes(MediaKind::Image, "webp", &minimal_webp())?;
    validate_media_bytes(MediaKind::Image, "jpg", b"\xff\xd8\xff\xe0jpg")?;
    validate_media_bytes(MediaKind::Image, "png", b"\x89PNG\r\n\x1a\npng")?;
    validate_media_bytes(MediaKind::Audio, "m4a", &minimal_m4a())?;

    assert!(validate_media_bytes(MediaKind::Image, "webp", b"not-a-webp").is_err());
    assert!(validate_media_bytes(MediaKind::Audio, "m4a", b"not-an-m4a-header").is_err());
    assert!(validate_media_bytes(MediaKind::Image, "m4a", &minimal_m4a()).is_err());
    assert!(validate_media_bytes(MediaKind::Image, "webp", &[]).is_err());

    let oversized = vec![b'R'; MAX_IMAGE_ASSET_BYTES + 1];
    assert!(validate_media_bytes(MediaKind::Image, "webp", &oversized).is_err());
    Ok(())
}

#[test]
fn video_descriptor_validates_schema_uri_and_poster_boundaries() -> TestResult {
    let poster = format!("assets/video-posters/{}.webp", OperationId::new());
    let desc = VideoDescriptor {
        schema: VIDEO_DESCRIPTOR_SCHEMA,
        uri: "content://com.android.providers.media.documents/document/video%3A1".into(),
        display_name: "日记片段.mp4".into(),
        mime_type: "video/mp4".into(),
        duration_ms: Some(12_340),
        poster: Some(poster),
    };
    let rendered = desc.render()?;
    assert_eq!(VideoDescriptor::parse(&rendered)?, desc);

    let mut bad = desc.clone();
    bad.schema = 2;
    assert!(matches!(bad.validate(), Err(Error::Schema(2))));

    let mut bad_uri = desc.clone();
    bad_uri.uri = "file:///sdcard/movie.mp4".into();
    assert!(bad_uri.validate().is_err());

    let mut bad_poster = desc.clone();
    bad_poster.poster = Some("assets/images/wrong.webp".into());
    assert!(bad_poster.validate().is_err());
    Ok(())
}

#[test]
fn markdown_audit_normalizes_nested_reference_links_and_flags_ambiguities() -> TestResult {
    let img_a = "assets/images/11111111-1111-4111-8111-111111111111.webp";
    let img_b = "assets/images/22222222-2222-4222-8222-222222222222.jpg";
    let aud_c = "assets/audio/33333333-3333-4333-8333-333333333333.m4a";
    let vid_d = "assets/videos/44444444-4444-4444-8444-444444444444.video.json";
    let unused_e = "assets/images/55555555-5555-4555-8555-555555555555.png";

    let body = format!(
        "\
![inline](../{img_a})
![collapsed][]
[voice][v]
[vid](../{vid_d}?v=1#frag)
[external](https://example.com)
[plain](sibling.md)

[collapsed]: ../sub/../{img_b}
[v]: ../{aud_c}
[unused]: ../{unused_e}
"
    );
    let audit = extract_media_references("folder/note.md", &body)?;
    assert!(
        audit.ambiguous.is_empty(),
        "unexpected ambiguous: {:?}",
        audit.ambiguous
    );
    assert_eq!(
        audit
            .managed
            .iter()
            .map(AssetPath::as_str)
            .collect::<Vec<_>>(),
        vec![aud_c, img_a, img_b, unused_e, vid_d]
    );
    assert_eq!(audit.references.len(), 4);

    // Ambiguous forms fail closed instead of looking clean.
    for tricky in [
        "![escape](../../assets/images/x.webp)",
        "![slash](/assets/images/x.webp)",
        "![case](../Assets/images/x.webp)",
        "<img src=\"assets/images/x.webp\" />",
        "![badpct](assets/images/%ZZ.webp)",
        "![backslash](assets\\images\\x.webp)",
    ] {
        let bad = extract_media_references("folder/note.md", tricky)?;
        assert!(
            !bad.ambiguous.is_empty(),
            "expected ambiguity for `{tricky}`, got {:?}",
            bad.managed
        );
    }

    // Code fences do not trigger unused reference-definition ambiguity or protection.
    let fenced = "```md\n<img src=\"assets/images/x.webp\" />\n[u]: assets/images/x.webp\n```\n";
    let fenced_audit = extract_media_references("note.md", fenced)?;
    assert!(fenced_audit.ambiguous.is_empty());
    assert!(fenced_audit.managed.is_empty());
    Ok(())
}

#[test]
fn card_preview_at_and_links_at_resolve_relative_media_from_subdirectories() -> TestResult {
    let mut doc = Document::new("Nested".into(), "#123456".parse()?);
    let img = AssetPath::new("assets/images/11111111-1111-4111-8111-111111111111.webp")?;
    let aud = AssetPath::new("assets/audio/22222222-2222-4222-8222-222222222222.m4a")?;
    let vid = AssetPath::new("assets/videos/33333333-3333-4333-8333-333333333333.video.json")?;
    let rel_img = relative_markdown_target("sub/note.md", &img)?;
    let rel_aud = relative_markdown_target("sub/note.md", &aud)?;
    let rel_vid = relative_markdown_target("sub/note.md", &vid)?;
    doc.body = format!(
        "{}\n{}\n{}\n[plain](other.md)\n",
        format_media_markdown(MediaKind::Image, "封面 [1]", &rel_img),
        format_media_markdown(MediaKind::Audio, "🎙 00:08", &rel_aud),
        format_media_markdown(MediaKind::Video, "🎬 clip.mp4", &rel_vid),
    );
    let preview = doc.card_preview_at("sub/note.md");
    assert_eq!(preview.media.thumbnails, vec![img.as_str()]);
    assert_eq!(preview.media.audio_labels, vec!["🎙 00:08"]);
    assert_eq!(preview.media.audio_targets, vec![aud.as_str()]);
    assert_eq!(preview.media.video_labels, vec!["🎬 clip.mp4"]);
    assert_eq!(preview.media.video_targets, vec![vid.as_str()]);

    let links = doc.links_at("sub/note.md")?;
    assert_eq!(links.len(), 3);
    assert_eq!(
        links[0].target,
        DocumentLinkTarget::Media {
            media_kind: MediaKind::Audio,
            target: aud.as_str().into(),
        }
    );
    assert_eq!(
        links[1].target,
        DocumentLinkTarget::Media {
            media_kind: MediaKind::Video,
            target: vid.as_str().into(),
        }
    );
    assert!(matches!(
        links[2].target,
        DocumentLinkTarget::Unavailable { .. }
    ));
    Ok(())
}

#[test]
fn markdown_audit_protects_multiline_entity_and_shadowed_duplicate_definitions() -> TestResult {
    let m1 = "assets/images/11111111-1111-4111-8111-111111111111.webp";
    let m2 = "assets/images/22222222-2222-4222-8222-222222222222.webp";
    let q1 = "assets/images/33333333-3333-4333-8333-333333333333.webp";
    let amp = "assets/images/a&b.webp";
    let num = "assets/images/x&y.webp";
    let dup1 = "assets/images/44444444-4444-4444-8444-444444444444.webp";
    let dup2 = "assets/images/55555555-5555-4555-8555-555555555555.webp";
    let dup3 = "assets/images/dup3&z.webp";

    let body = format!(
        "\
[m1]:
  ../{m1} \"title\"

[m2
label]:
  ../{m2}

> [q]:
>   ../{q1}

[e1]: ../assets/images/a&amp;b.webp
[e2]: ../assets/images/x&#38;y.webp
[dup]: ../{dup1}
[dup]: ../{dup2}
[DUP]:
  ../assets/images/dup3&amp;z.webp
"
    );
    let audit = extract_media_references("folder/note.md", &body)?;
    assert!(
        audit.ambiguous.is_empty(),
        "unexpected ambiguous: {:?}",
        audit.ambiguous
    );
    let managed: Vec<&str> = audit.managed.iter().map(AssetPath::as_str).collect();
    for expected in [
        m1,
        m2,
        q1,
        dup1,
        dup2,
        amp,
        dup3,
        num,
        "assets/images/a&amp;b.webp",
        "assets/images/dup3&amp;z.webp",
    ] {
        assert!(
            managed.contains(&expected),
            "expected `{expected}` to be protected in {managed:?}"
        );
    }

    let shadowed_ambig = "\
[dup]: assets/images/11111111-1111-4111-8111-111111111111.webp
[dup]: /assets/images/bad.webp
";
    let bad = extract_media_references("note.md", shadowed_ambig)?;
    assert!(
        !bad.ambiguous.is_empty(),
        "shadowed ambiguous refdef must fail closed"
    );
    Ok(())
}

#[test]
fn markdown_audit_unifies_percent_decoding_with_literal_fallback_and_rejects_hazards() -> TestResult
{
    assert_eq!(
        resolve_markdown_asset_target("note.md", "assets/images/my%20photo.webp"),
        AssetResolution::Managed(AssetPath::new("assets/images/my photo.webp")?)
    );
    let audit = extract_media_references("note.md", "![photo](assets/images/my%20photo.webp)\n")?;
    assert!(audit.ambiguous.is_empty());
    let managed: Vec<&str> = audit.managed.iter().map(AssetPath::as_str).collect();
    assert_eq!(
        managed,
        vec![
            "assets/images/my photo.webp",
            "assets/images/my%20photo.webp"
        ]
    );

    for tricky in [
        "![sep](assets%2Fimages%2Fx.webp)",
        "![subsep](assets/images/a%2Fb.webp)",
        "![dotdot](assets/images/%2e%2e/x.webp)",
        "![root](%61ssets/images/x.webp)",
        "![ctrl](assets/images/a%00b.webp)",
        "![trail](assets/images/bad%20)",
    ] {
        let bad = extract_media_references("note.md", tricky)?;
        assert!(
            !bad.ambiguous.is_empty(),
            "expected percent hazard ambiguity for `{tricky}`, got {:?}",
            bad.managed
        );
    }
    Ok(())
}

#[test]
fn inline_literal_entities_and_unbracketed_spaces_are_protected_and_code_ignored() -> TestResult {
    let literal_amp_audit = extract_media_references(
        "note.md",
        "![inline](assets/images/picture&amp;name.webp)\n",
    )?;
    assert!(literal_amp_audit.ambiguous.is_empty());
    let amp_paths: Vec<&str> = literal_amp_audit
        .managed
        .iter()
        .map(AssetPath::as_str)
        .collect();
    assert_eq!(
        amp_paths,
        vec![
            "assets/images/picture&amp;name.webp",
            "assets/images/picture&name.webp",
        ]
    );

    let space_audit = extract_media_references(
        "sub/note.md",
        "before ![inline](../assets/images/photo name.webp) and ![v](<../assets/audio/v 1.m4a>)\n",
    )?;
    assert!(space_audit.ambiguous.is_empty());
    let space_paths: Vec<&str> = space_audit.managed.iter().map(AssetPath::as_str).collect();
    assert_eq!(
        space_paths,
        vec!["assets/audio/v 1.m4a", "assets/images/photo name.webp",]
    );

    let titled = extract_media_references(
        "note.md",
        "![inline](assets/images/photo name.webp \"title\")\n",
    )?;
    assert!(
        !titled.ambiguous.is_empty(),
        "ambiguous space target with title must fail closed"
    );

    let code_only = "\
```md
![f](assets/images/code space.webp)
```

~~~
![t](assets/images/tilde space.webp)
~~~

    ![ind](assets/images/indent space.webp)

Inline `![ic](assets/images/inline space.webp)` and `[a](\"assets/images/x.webp\")`.
";
    let code_audit = extract_media_references("note.md", code_only)?;
    assert!(code_audit.ambiguous.is_empty());
    assert!(code_audit.managed.is_empty());
    Ok(())
}

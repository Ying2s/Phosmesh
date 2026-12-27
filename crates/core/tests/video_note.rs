use dian_core::{
    AssetPath, VIDEO_DESCRIPTOR_SCHEMA, VideoDescriptor, extract_media_references, video_note,
};

#[test]
fn notes_preserve_references_and_reject_changed_sources_and_bad_ranges() -> dian_core::Result<()> {
    let path = AssetPath::new("assets/videos/v.video.json")?;
    let descriptor = VideoDescriptor {
        schema: VIDEO_DESCRIPTOR_SCHEMA,
        uri: "content://local/1".into(),
        display_name: "样片 [1]".into(),
        mime_type: "video/mp4".into(),
        duration_ms: Some(4000000),
        poster: None,
    };
    let make = |start, end| video_note(&path, &descriptor, &descriptor.uri, start, end, "想法");
    let (_, body) = make(3600001, Some(4000000))?;
    assert!(body.ends_with("01:00:00.001 – 01:06:40.000\n\n想法"));
    assert!(!body.contains("content://"));
    assert_eq!(
        extract_media_references("one.md", &body)?.references.len(),
        1
    );
    let mut doc = dian_core::Document::new("视频".into(), "#123456".parse()?);
    doc.body = body.clone();
    assert_eq!(doc.card_preview().media.video_start_ms, Some(3600001));
    doc.body = make(0, None)?.1;
    assert_eq!(doc.card_preview().media.video_start_ms, Some(0));
    for malformed in [
        "00:60:00.000",
        "00:00:01.123 – 00:00:00.000",
        "00:00:00.1",
        "18446744073709551615:00:00.000",
    ] {
        doc.body = format!("[视频](assets/videos/v.video.json)\n\n{malformed}");
        assert_eq!(doc.card_preview().media.video_start_ms, None);
    }
    assert!(make(3, Some(3)).is_err());
    assert!(make(3, Some(2)).is_err());
    assert!(make(4000001, None).is_err());
    assert!(video_note(&path, &descriptor, "content://local/2", 0, None, "").is_err());
    Ok(())
}

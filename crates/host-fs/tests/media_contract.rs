use dian_application::{
    AssetIo, Coordinator, DocumentPath, DraftFields, EditDraft, Error as AppError,
    GraphTransaction, Outcome, RecycleOutcome, RecycleTransaction, Transaction, WorkspaceSnapshot,
};
use dian_core::{
    AssetPath, Canvas, CanvasId, Document, Graph, GraphEdit, GraphState, MAX_IMAGE_ASSET_BYTES,
    MediaKind, Narrative, Occurrence, OccurrenceId, OperationId, RecycleTarget,
    VIDEO_DESCRIPTOR_SCHEMA, VideoDescriptor, WritePlan, allocate_asset_path, fingerprint,
    format_media_markdown, relative_markdown_target,
};
use dian_host_fs::{Error as FsError, HostFs};
use std::{fs, path::PathBuf};

type TestResult = Result<(), Box<dyn std::error::Error>>;

struct Area(PathBuf);
impl Area {
    fn new(prefix: &str) -> std::io::Result<Self> {
        let path = std::env::temp_dir().join(format!("phosmesh-{prefix}-{}", OperationId::new()));
        fs::create_dir(&path)?;
        Ok(Self(path))
    }
}
impl Drop for Area {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

fn minimal_webp(tag: u8) -> Vec<u8> {
    vec![
        b'R', b'I', b'F', b'F', 0x1a, 0x00, 0x00, 0x00, b'W', b'E', b'B', b'P', b'V', b'P', b'8',
        b' ', 0x0e, 0x00, 0x00, 0x00, tag, 0, 0, 0, 0, 0, 0, 0,
    ]
}

fn minimal_m4a(tag: u8) -> Vec<u8> {
    vec![
        0, 0, 0, 0x18, b'f', b't', b'y', b'p', b'M', b'4', b'A', b' ', 0, 0, 0, 0, b'M', b'4',
        b'A', b' ', tag, b's', b'o', b'm',
    ]
}

fn commit_doc(
    c: &mut Coordinator<HostFs>,
    path: &str,
    title: &str,
    body: String,
) -> Result<Document, Box<dyn std::error::Error>> {
    let mut doc = Document::new(title.into(), "#2b6cb0".parse()?);
    doc.body = body;
    let rendered = doc.render()?;
    let tx = Transaction::new(
        c.workspace_id(),
        DocumentPath::new(path)?,
        WritePlan::new(OperationId::new(), None, rendered)?,
    );
    assert!(matches!(c.commit(&tx)?, Outcome::Committed(_)));
    Ok(doc)
}

fn overwrite_doc(
    c: &mut Coordinator<HostFs>,
    path: &str,
    doc: &Document,
    new_body: String,
) -> Result<Document, Box<dyn std::error::Error>> {
    let target = DocumentPath::new(path)?;
    let baseline = c.read(&target)?;
    let mut updated = doc.clone();
    updated.body = new_body;
    let tx = Transaction::new(
        c.workspace_id(),
        target,
        WritePlan::new(OperationId::new(), baseline, updated.render()?)?,
    );
    assert!(matches!(c.commit(&tx)?, Outcome::Committed(_)));
    Ok(updated)
}

#[test]
fn publish_shared_nested_reference_links_and_orphan_cleanup_work_safely() -> TestResult {
    let area = Area::new("media-hostfs")?;
    let ws = area.0.join("ws");
    fs::create_dir(&ws)?;
    let mut c = Coordinator::new(HostFs::create(&ws)?);

    let shared_img = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    let ref_img = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    let unused_def_img = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    let orphan_audio = allocate_asset_path(MediaKind::Audio, "m4a", OperationId::new())?;

    let shared_bytes = minimal_webp(1);
    c.publish_asset(&shared_img, MediaKind::Image, "webp", &shared_bytes)?;
    assert!(
        c.publish_asset(&shared_img, MediaKind::Image, "webp", &shared_bytes)
            .is_err()
    );
    c.publish_asset(&ref_img, MediaKind::Image, "webp", &minimal_webp(2))?;
    c.publish_asset(&unused_def_img, MediaKind::Image, "webp", &minimal_webp(3))?;
    c.publish_asset(&orphan_audio, MediaKind::Audio, "m4a", &minimal_m4a(b'i'))?;

    let mut host = c.into_io();
    assert_eq!(
        host.read_asset(&shared_img, MAX_IMAGE_ASSET_BYTES)?,
        Some(shared_bytes.clone())
    );
    assert_eq!(fs::read(ws.join(shared_img.as_str()))?, shared_bytes);
    let mut c = Coordinator::new(host);

    let root_doc = commit_doc(
        &mut c,
        "root.md",
        "Root",
        format!(
            "{}\n![ref][r]\n\n[r]: {}\n[unused]: {}\n",
            format_media_markdown(MediaKind::Image, "shared", shared_img.as_str()),
            ref_img.as_str(),
            unused_def_img.as_str(),
        ),
    )?;
    fs::create_dir(ws.join("sub"))?;
    let nested_rel = relative_markdown_target("sub/nested.md", &shared_img)?;
    let nested_doc = commit_doc(
        &mut c,
        "sub/nested.md",
        "Nested",
        format_media_markdown(MediaKind::Image, "nested-shared", &nested_rel),
    )?;

    let review = c.review_orphan_assets(&[], false)?;
    assert!(review.blocked_reason.is_none());
    assert!(review.deletion_supported);
    assert_eq!(review.candidates.len(), 1);
    assert!(review.candidates.contains_key(&orphan_audio));

    let receipt =
        c.delete_orphan_assets(&review, std::slice::from_ref(&orphan_audio), &[], false)?;
    assert_eq!(receipt.deleted, vec![orphan_audio.clone()]);
    assert!(receipt.skipped.is_empty());
    assert!(!ws.join(orphan_audio.as_str()).exists());

    // Re-running deletion with already-deleted item rejects stale review (candidates changed).
    assert!(
        c.delete_orphan_assets(&review, std::slice::from_ref(&orphan_audio), &[], false)
            .is_err()
    );

    // Removing from root.md alone keeps shared_img protected by sub/nested.md.
    overwrite_doc(&mut c, "root.md", &root_doc, "cleared\n".into())?;
    let after_root_clear = c.review_orphan_assets(&[], false)?;
    assert!(!after_root_clear.candidates.contains_key(&shared_img));
    assert!(after_root_clear.candidates.contains_key(&ref_img));
    assert!(after_root_clear.candidates.contains_key(&unused_def_img));

    // Removing from sub/nested.md now releases shared_img as cleanable orphan.
    overwrite_doc(
        &mut c,
        "sub/nested.md",
        &nested_doc,
        "also cleared\n".into(),
    )?;
    let final_review = c.review_orphan_assets(&[], false)?;
    assert!(final_review.candidates.contains_key(&shared_img));

    // Tampered candidate sha256/bytes causes guarded removal to skip cleanly without unlinking new bytes.
    fs::write(ws.join(ref_img.as_str()), minimal_webp(99))?;
    let mut skip_host = c.into_io();
    let stale_cand = &final_review.candidates[&ref_img];
    assert!(!skip_host.remove_asset(&ref_img, &stale_cand.sha256, stale_cand.bytes)?);
    assert!(ws.join(ref_img.as_str()).exists());
    Ok(())
}

#[test]
fn trash_archive_drafts_pending_tx_and_corrupt_states_protect_or_block_cleanup() -> TestResult {
    let area = Area::new("media-protection")?;
    let ws = area.0.join("ws");
    fs::create_dir(&ws)?;
    let mut c = Coordinator::new(HostFs::create(&ws)?);

    let trashed_img = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    let drafted_audio = allocate_asset_path(MediaKind::Audio, "m4a", OperationId::new())?;
    let orphan_img = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    c.publish_asset(&trashed_img, MediaKind::Image, "webp", &minimal_webp(4))?;
    c.publish_asset(&drafted_audio, MediaKind::Audio, "m4a", &minimal_m4a(b'i'))?;
    c.publish_asset(&orphan_img, MediaKind::Image, "webp", &minimal_webp(5))?;

    let trash_doc = commit_doc(
        &mut c,
        "trashed.md",
        "Trashed",
        format_media_markdown(MediaKind::Image, "t", trashed_img.as_str()),
    )?;
    let draft_doc = commit_doc(&mut c, "drafted.md", "Drafted", "clean\n".into())?;

    let canvas = CanvasId::new();
    let occ = OccurrenceId::new();
    let graph = GraphState::new(Graph::default())?
        .apply(GraphEdit::CreateCanvas(Canvas {
            id: canvas,
            title: "Main".into(),
            narrative: Narrative::Mindmap,
            owner: None,
            direction: None,
        }))?
        .apply(GraphEdit::AddOccurrence(Occurrence {
            id: occ,
            module: trash_doc.id(),
            canvas,
            parent: None,
            x: 0.0,
            y: 0.0,
            pinned: true,
            collapsed: false,
            hide_subcanvas: false,
            date: None,
            segment: None,
            order: 0,
            shape: None,
            width: None,
            height: None,
            track: None,
            schedule: None,
        }))?;
    c.commit_graph(&GraphTransaction::create(
        c.workspace_id(),
        OperationId::new(),
        &graph,
    )?)?;

    // Move entire module (and its file trashed.md) into recoverable trash archive.
    let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
    let rm = RecycleTransaction::prepare_removal(
        &view,
        OperationId::new(),
        RecycleTarget::Module(trash_doc.id()),
        None,
    )?;
    assert!(matches!(
        c.commit_recycle(&rm)?,
        RecycleOutcome::Committed(_)
    ));
    assert!(!ws.join("trashed.md").exists());

    // Build an uncommitted local draft referencing drafted_audio.
    let session = c.begin_edit(DocumentPath::new("drafted.md")?)?;
    let draft_src = EditDraft::new(
        OperationId::new(),
        &session,
        DraftFields {
            title: draft_doc.front.dian.title.clone(),
            color: draft_doc.front.dian.color.clone().into(),
            body: format_media_markdown(MediaKind::Audio, "voice", drafted_audio.as_str()),
        },
    )?
    .render()?;

    // Both trash-referenced and draft-referenced assets are protected; only orphan_img is candidate.
    let review = c.review_orphan_assets(std::slice::from_ref(&draft_src), false)?;
    assert!(review.blocked_reason.is_none());
    assert!(!review.candidates.contains_key(&trashed_img));
    assert!(!review.candidates.contains_key(&drafted_audio));
    assert!(review.candidates.contains_key(&orphan_img));

    // Unverified drafts block cleanup fail-closed.
    let unverified = c.review_orphan_assets(&[], true)?;
    assert!(unverified.blocked_reason.is_some());
    assert!(unverified.candidates.is_empty());

    // Corrupt draft blocks cleanup fail-closed.
    let corrupt_draft = c.review_orphan_assets(&["{broken-draft".to_owned()], false)?;
    assert!(corrupt_draft.blocked_reason.is_some());

    // Incomplete/corrupt workspace note blocks cleanup fail-closed.
    fs::write(ws.join("corrupt.md"), "not valid frontmatter markdown")?;
    let bad_scan = c.review_orphan_assets(std::slice::from_ref(&draft_src), false)?;
    assert!(bad_scan.blocked_reason.is_some());
    fs::remove_file(ws.join("corrupt.md"))?;

    // Ambiguous reference in note blocks cleanup fail-closed.
    let ambig = commit_doc(
        &mut c,
        "ambig.md",
        "Ambiguous",
        "<img src=\"assets/images/x.webp\" />".into(),
    )?;
    let blocked_ambig = c.review_orphan_assets(&[], false)?;
    assert!(blocked_ambig.blocked_reason.is_some());
    overwrite_doc(&mut c, "ambig.md", &ambig, "safe\n".into())?;

    // Pending transaction blocks cleanup fail-closed.
    let baseline = c.read(&DocumentPath::new("drafted.md")?)?;
    let proposed = Document::edit_source(
        baseline.as_deref().ok_or("baseline")?,
        "Drafted".into(),
        "#2b6cb0".parse()?,
        "pending edit\n".into(),
    )?;
    let tx = Transaction::new(
        c.workspace_id(),
        DocumentPath::new("drafted.md")?,
        WritePlan::new(OperationId::new(), baseline, proposed)?,
    );
    drop(c);
    fs::write(ws.join(".dian/pending.jsonl"), tx.render_journal()?)?;
    let mut pending_c = Coordinator::new(HostFs::open(&ws)?);
    let pending_review = pending_c.review_orphan_assets(&[], false)?;
    assert!(pending_review.blocked_reason.is_some());
    Ok(())
}

#[test]
fn concurrent_reference_addition_and_video_poster_lifecycle_are_handled_safely() -> TestResult {
    let area = Area::new("media-video-race")?;
    let ws = area.0.join("ws");
    fs::create_dir(&ws)?;
    let mut c = Coordinator::new(HostFs::create(&ws)?);

    let race_img = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    c.publish_asset(&race_img, MediaKind::Image, "webp", &minimal_webp(7))?;
    let doc = commit_doc(&mut c, "note.md", "Note", "before\n".into())?;

    let review = c.review_orphan_assets(&[], false)?;
    assert!(review.candidates.contains_key(&race_img));

    // A new reference arrives after review, before commit -> aborts with ReviewChanged!
    let doc = overwrite_doc(
        &mut c,
        "note.md",
        &doc,
        format_media_markdown(MediaKind::Image, "new", race_img.as_str()),
    )?;
    assert!(matches!(
        c.delete_orphan_assets(&review, std::slice::from_ref(&race_img), &[], false),
        Err(AppError::ReviewChanged)
    ));
    assert!(ws.join(race_img.as_str()).exists());

    // Video descriptor + poster lifecycle: live descriptor protects poster; rebind never edits note.md.
    let poster = allocate_asset_path(MediaKind::VideoPoster, "webp", OperationId::new())?;
    let video = allocate_asset_path(MediaKind::Video, "video.json", OperationId::new())?;
    c.publish_asset(&poster, MediaKind::VideoPoster, "webp", &minimal_webp(8))?;
    let desc = VideoDescriptor {
        schema: VIDEO_DESCRIPTOR_SCHEMA,
        uri: "content://media/external/video/10".into(),
        display_name: "clip.mp4".into(),
        mime_type: "video/mp4".into(),
        duration_ms: Some(4000),
        poster: Some(poster.as_str().into()),
    };
    c.publish_asset(
        &video,
        MediaKind::Video,
        "video.json",
        desc.render()?.as_bytes(),
    )?;

    let doc = overwrite_doc(
        &mut c,
        "note.md",
        &doc,
        format!(
            "{}\n{}\n",
            format_media_markdown(MediaKind::Image, "new", race_img.as_str()),
            format_media_markdown(MediaKind::Video, "clip.mp4", video.as_str()),
        ),
    )?;
    let note_before_rebind = fs::read_to_string(ws.join("note.md"))?;

    let live_review = c.review_orphan_assets(&[], false)?;
    assert!(live_review.blocked_reason.is_none());
    assert!(!live_review.candidates.contains_key(&video));
    assert!(!live_review.candidates.contains_key(&poster));

    let rebound = VideoDescriptor {
        uri: "content://media/external/video/20".into(),
        display_name: "clip-rebound.mp4".into(),
        ..desc
    };
    assert_eq!(c.rebind_video_descriptor(&video, &rebound)?, rebound);
    assert_eq!(c.read_video_descriptor(&video)?, rebound);
    assert_eq!(fs::read_to_string(ws.join("note.md"))?, note_before_rebind);

    // Removing video reference releases BOTH .video.json and its poster for safe cleanup.
    overwrite_doc(&mut c, "note.md", &doc, "video removed\n".into())?;
    let cleanup_review = c.review_orphan_assets(&[], false)?;
    assert!(cleanup_review.candidates.contains_key(&race_img));
    assert!(cleanup_review.candidates.contains_key(&video));
    assert!(cleanup_review.candidates.contains_key(&poster));
    let receipt = c.delete_orphan_assets(
        &cleanup_review,
        &[video.clone(), poster.clone()],
        &[],
        false,
    )?;
    assert_eq!(receipt.deleted.len(), 2);
    assert!(!ws.join(video.as_str()).exists());
    assert!(!ws.join(poster.as_str()).exists());
    Ok(())
}

#[test]
fn backup_roundtrip_preserves_binary_media_sha256() -> TestResult {
    let area = Area::new("media-backup")?;
    let ws = area.0.join("ws");
    fs::create_dir(&ws)?;
    let mut c = Coordinator::new(HostFs::create(&ws)?);

    let img = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    let aud = allocate_asset_path(MediaKind::Audio, "m4a", OperationId::new())?;
    let vid = allocate_asset_path(MediaKind::Video, "video.json", OperationId::new())?;
    let img_bytes = minimal_webp(11);
    let aud_bytes = minimal_m4a(b'm');
    let vid_bytes = VideoDescriptor {
        schema: VIDEO_DESCRIPTOR_SCHEMA,
        uri: "content://media/external/video/77".into(),
        display_name: "demo.mp4".into(),
        mime_type: "video/mp4".into(),
        duration_ms: None,
        poster: None,
    }
    .render()?
    .into_bytes();

    c.publish_asset(&img, MediaKind::Image, "webp", &img_bytes)?;
    c.publish_asset(&aud, MediaKind::Audio, "m4a", &aud_bytes)?;
    c.publish_asset(&vid, MediaKind::Video, "video.json", &vid_bytes)?;

    let mut host = c.into_io();
    let archive = area.0.join("backup.dian");
    let receipt = host.export_backup(&archive)?;
    drop(host);

    let restored = area.0.join("restored");
    let restore_receipt = HostFs::restore_backup(&archive, &restored)?;
    assert_eq!(receipt.sha256, restore_receipt.sha256);

    for (path, expected) in [
        (img.as_str(), img_bytes.as_slice()),
        (aud.as_str(), aud_bytes.as_slice()),
        (vid.as_str(), vid_bytes.as_slice()),
    ] {
        let actual = fs::read(restored.join(path))?;
        assert_eq!(fingerprint(&actual), fingerprint(expected));
        assert_eq!(actual, expected);
    }
    Ok(())
}

#[cfg(unix)]
#[test]
fn symlink_under_assets_is_rejected() -> TestResult {
    use std::os::unix::fs::symlink;
    let area = Area::new("media-symlink")?;
    let ws = area.0.join("ws");
    fs::create_dir(&ws)?;
    let mut host = HostFs::create(&ws)?;

    let outside = area.0.join("secret.webp");
    fs::write(&outside, minimal_webp(55))?;
    fs::create_dir_all(ws.join("assets/images"))?;
    let link_rel = AssetPath::new("assets/images/11111111-1111-4111-8111-111111111111.webp")?;
    symlink(&outside, ws.join(link_rel.as_str()))?;

    assert!(matches!(host.list_assets(), Err(FsError::Entry(_))));
    assert!(matches!(
        host.read_asset(&link_rel, MAX_IMAGE_ASSET_BYTES),
        Err(FsError::Entry(_))
    ));
    assert!(matches!(
        host.remove_asset(
            &link_rel,
            &fingerprint(&minimal_webp(55)),
            minimal_webp(55).len()
        ),
        Err(FsError::Entry(_))
    ));
    assert!(outside.exists());
    Ok(())
}

#[test]
fn unused_multiline_reference_definition_protects_media_after_cleanup() -> TestResult {
    let area = Area::new("media-multiline-refdef")?;
    let ws = area.0.join("ws");
    fs::create_dir(&ws)?;
    let mut c = Coordinator::new(HostFs::create(&ws)?);

    let multiline_img = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    let real_orphan = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    c.publish_asset(&multiline_img, MediaKind::Image, "webp", &minimal_webp(11))?;
    c.publish_asset(&real_orphan, MediaKind::Image, "webp", &minimal_webp(12))?;

    commit_doc(
        &mut c,
        "note.md",
        "Multiline",
        format!("[unused]:\n  {}\n", multiline_img.as_str()),
    )?;

    let review = c.review_orphan_assets(&[], false)?;
    assert!(review.blocked_reason.is_none());
    if !review.candidates.is_empty() {
        let selected: Vec<_> = review.candidates.keys().cloned().collect();
        c.delete_orphan_assets(&review, &selected, &[], false)?;
    }
    assert!(
        ws.join(multiline_img.as_str()).exists(),
        "multiline unused refdef media should not be deleted"
    );
    assert!(
        !ws.join(real_orphan.as_str()).exists(),
        "genuine orphan should be deleted"
    );
    Ok(())
}

#[test]
fn unused_entity_encoded_reference_definition_protects_media_after_cleanup() -> TestResult {
    let area = Area::new("media-entity-refdef")?;
    let ws = area.0.join("ws");
    fs::create_dir(&ws)?;
    let mut c = Coordinator::new(HostFs::create(&ws)?);

    let amp_img = AssetPath::new("assets/images/a&b.webp")?;
    let real_orphan = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    c.publish_asset(&amp_img, MediaKind::Image, "webp", &minimal_webp(21))?;
    c.publish_asset(&real_orphan, MediaKind::Image, "webp", &minimal_webp(22))?;

    commit_doc(
        &mut c,
        "note.md",
        "Entity",
        "[unused]: assets/images/a&amp;b.webp\n".into(),
    )?;

    let review = c.review_orphan_assets(&[], false)?;
    assert!(review.blocked_reason.is_none());
    if !review.candidates.is_empty() {
        let selected: Vec<_> = review.candidates.keys().cloned().collect();
        c.delete_orphan_assets(&review, &selected, &[], false)?;
    }
    assert!(
        ws.join(amp_img.as_str()).exists(),
        "entity-encoded refdef target should not be deleted"
    );
    assert!(
        !ws.join(real_orphan.as_str()).exists(),
        "genuine orphan should be deleted"
    );
    Ok(())
}

#[test]
fn literal_percent_encoded_media_filename_is_protected_after_cleanup() -> TestResult {
    let area = Area::new("media-percent-literal")?;
    let ws = area.0.join("ws");
    fs::create_dir(&ws)?;
    let mut c = Coordinator::new(HostFs::create(&ws)?);

    let literal_img = AssetPath::new("assets/images/my%20photo.webp")?;
    let real_orphan = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    c.publish_asset(&literal_img, MediaKind::Image, "webp", &minimal_webp(31))?;
    c.publish_asset(&real_orphan, MediaKind::Image, "webp", &minimal_webp(32))?;

    commit_doc(
        &mut c,
        "note.md",
        "PercentLiteral",
        "![photo](assets/images/my%20photo.webp)\n".into(),
    )?;

    let review = c.review_orphan_assets(&[], false)?;
    assert!(review.blocked_reason.is_none());
    if !review.candidates.is_empty() {
        let selected: Vec<_> = review.candidates.keys().cloned().collect();
        c.delete_orphan_assets(&review, &selected, &[], false)?;
    }
    assert!(
        ws.join(literal_img.as_str()).exists(),
        "literal %20 filename must stay protected"
    );
    assert!(
        !ws.join(real_orphan.as_str()).exists(),
        "genuine orphan should be deleted"
    );
    Ok(())
}

#[test]
fn missing_referenced_video_descriptor_blocks_cleanup_and_preserves_poster() -> TestResult {
    let area = Area::new("media-missing-video-desc")?;
    let ws = area.0.join("ws");
    fs::create_dir(&ws)?;
    let mut c = Coordinator::new(HostFs::create(&ws)?);

    let poster = allocate_asset_path(MediaKind::VideoPoster, "webp", OperationId::new())?;
    let real_orphan = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    let missing_video = allocate_asset_path(MediaKind::Video, "video.json", OperationId::new())?;
    c.publish_asset(&poster, MediaKind::VideoPoster, "webp", &minimal_webp(41))?;
    c.publish_asset(&real_orphan, MediaKind::Image, "webp", &minimal_webp(42))?;

    commit_doc(
        &mut c,
        "note.md",
        "MissingVideo",
        format_media_markdown(MediaKind::Video, "missing-clip", missing_video.as_str()),
    )?;

    let review = c.review_orphan_assets(&[], false)?;
    if review.blocked_reason.is_none() && !review.candidates.is_empty() {
        let selected: Vec<_> = review.candidates.keys().cloned().collect();
        let _ = c.delete_orphan_assets(&review, &selected, &[], false);
    }
    assert!(
        ws.join(poster.as_str()).exists(),
        "poster must remain intact when referenced video descriptor is missing"
    );
    assert!(
        ws.join(real_orphan.as_str()).exists(),
        "missing referenced video descriptor must block cleanup before deleting orphans"
    );
    assert!(review.blocked_reason.is_some());
    assert!(review.candidates.is_empty());
    assert!(
        c.delete_orphan_assets(&review, std::slice::from_ref(&poster), &[], false)
            .is_err()
    );
    Ok(())
}

#[test]
fn shadowed_duplicate_refdefs_and_ambiguous_shadow_fail_closed() -> TestResult {
    let area = Area::new("media-shadowed-dup-refdef")?;
    let ws = area.0.join("ws");
    fs::create_dir(&ws)?;
    let mut c = Coordinator::new(HostFs::create(&ws)?);

    let dup1 = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    let dup2 = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    let real_orphan = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    c.publish_asset(&dup1, MediaKind::Image, "webp", &minimal_webp(51))?;
    c.publish_asset(&dup2, MediaKind::Image, "webp", &minimal_webp(52))?;
    c.publish_asset(&real_orphan, MediaKind::Image, "webp", &minimal_webp(53))?;

    let doc = commit_doc(
        &mut c,
        "note.md",
        "DupRefdef",
        format!("[dup]: {}\n[dup]: {}\n", dup1.as_str(), dup2.as_str()),
    )?;

    let review = c.review_orphan_assets(&[], false)?;
    assert!(review.blocked_reason.is_none());
    let selected: Vec<_> = review.candidates.keys().cloned().collect();
    assert_eq!(selected, vec![real_orphan.clone()]);
    c.delete_orphan_assets(&review, &selected, &[], false)?;
    assert!(ws.join(dup1.as_str()).exists());
    assert!(ws.join(dup2.as_str()).exists());
    assert!(!ws.join(real_orphan.as_str()).exists());

    overwrite_doc(
        &mut c,
        "note.md",
        &doc,
        format!("[dup]: {}\n[dup]: /assets/images/bad.webp\n", dup1.as_str()),
    )?;
    let blocked = c.review_orphan_assets(&[], false)?;
    assert!(blocked.blocked_reason.is_some());
    assert!(blocked.candidates.is_empty());
    assert!(ws.join(dup1.as_str()).exists());
    assert!(ws.join(dup2.as_str()).exists());
    Ok(())
}

#[test]
fn coexisting_decoded_and_literal_percent_targets_survive_cleanup() -> TestResult {
    let area = Area::new("media-coexist-percent")?;
    let ws = area.0.join("ws");
    fs::create_dir(&ws)?;
    let mut c = Coordinator::new(HostFs::create(&ws)?);

    let decoded_img = AssetPath::new("assets/images/my photo.webp")?;
    let literal_img = AssetPath::new("assets/images/my%20photo.webp")?;
    let real_orphan = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    c.publish_asset(&decoded_img, MediaKind::Image, "webp", &minimal_webp(61))?;
    c.publish_asset(&literal_img, MediaKind::Image, "webp", &minimal_webp(62))?;
    c.publish_asset(&real_orphan, MediaKind::Image, "webp", &minimal_webp(63))?;

    commit_doc(
        &mut c,
        "note.md",
        "Coexist",
        "![photo](assets/images/my%20photo.webp)\n".into(),
    )?;

    let review = c.review_orphan_assets(&[], false)?;
    assert!(review.blocked_reason.is_none());
    let selected: Vec<_> = review.candidates.keys().cloned().collect();
    assert_eq!(selected, vec![real_orphan.clone()]);
    c.delete_orphan_assets(&review, &selected, &[], false)?;
    assert!(ws.join(decoded_img.as_str()).exists());
    assert!(ws.join(literal_img.as_str()).exists());
    assert!(!ws.join(real_orphan.as_str()).exists());
    Ok(())
}

#[test]
fn draft_referencing_missing_video_descriptor_blocks_cleanup() -> TestResult {
    let area = Area::new("media-draft-missing-video")?;
    let ws = area.0.join("ws");
    fs::create_dir(&ws)?;
    let mut c = Coordinator::new(HostFs::create(&ws)?);

    let poster = allocate_asset_path(MediaKind::VideoPoster, "webp", OperationId::new())?;
    let real_orphan = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    let missing_video = allocate_asset_path(MediaKind::Video, "video.json", OperationId::new())?;
    c.publish_asset(&poster, MediaKind::VideoPoster, "webp", &minimal_webp(71))?;
    c.publish_asset(&real_orphan, MediaKind::Image, "webp", &minimal_webp(72))?;

    let doc = commit_doc(&mut c, "drafted.md", "Drafted", "clean\n".into())?;
    let session = c.begin_edit(DocumentPath::new("drafted.md")?)?;
    let draft_src = EditDraft::new(
        OperationId::new(),
        &session,
        DraftFields {
            title: doc.front.dian.title.clone(),
            color: doc.front.dian.color.clone().into(),
            body: format_media_markdown(MediaKind::Video, "draft-missing", missing_video.as_str()),
        },
    )?
    .render()?;

    let review = c.review_orphan_assets(std::slice::from_ref(&draft_src), false)?;
    assert!(review.blocked_reason.is_some());
    assert!(review.candidates.is_empty());
    assert!(ws.join(poster.as_str()).exists());
    assert!(ws.join(real_orphan.as_str()).exists());
    Ok(())
}

#[test]
fn inline_literal_entity_encoded_media_is_protected_after_cleanup() -> TestResult {
    let area = Area::new("media-inline-literal-amp")?;
    let ws = area.0.join("ws");
    fs::create_dir(&ws)?;
    let mut c = Coordinator::new(HostFs::create(&ws)?);

    let literal_amp = AssetPath::new("assets/images/picture&amp;name.webp")?;
    let decoded_amp = AssetPath::new("assets/images/picture&name.webp")?;
    let real_orphan = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    c.publish_asset(&literal_amp, MediaKind::Image, "webp", &minimal_webp(81))?;
    c.publish_asset(&decoded_amp, MediaKind::Image, "webp", &minimal_webp(82))?;
    c.publish_asset(&real_orphan, MediaKind::Image, "webp", &minimal_webp(83))?;

    commit_doc(
        &mut c,
        "note.md",
        "InlineEntity",
        "![inline](assets/images/picture&amp;name.webp)\n".into(),
    )?;

    let review = c.review_orphan_assets(&[], false)?;
    assert!(review.blocked_reason.is_none());
    if !review.candidates.is_empty() {
        let selected: Vec<_> = review.candidates.keys().cloned().collect();
        c.delete_orphan_assets(&review, &selected, &[], false)?;
    }
    assert!(
        ws.join(literal_amp.as_str()).exists(),
        "literal entity-encoded inline media filename must stay protected"
    );
    assert!(
        ws.join(decoded_amp.as_str()).exists(),
        "decoded entity-encoded inline media filename must stay protected"
    );
    assert!(
        !ws.join(real_orphan.as_str()).exists(),
        "genuine orphan should be deleted"
    );
    Ok(())
}

#[test]
fn inline_unbracketed_space_media_is_protected_after_cleanup() -> TestResult {
    let area = Area::new("media-inline-space")?;
    let ws = area.0.join("ws");
    fs::create_dir(&ws)?;
    let mut c = Coordinator::new(HostFs::create(&ws)?);

    let space_img = AssetPath::new("assets/images/photo name.webp")?;
    let real_orphan = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    c.publish_asset(&space_img, MediaKind::Image, "webp", &minimal_webp(91))?;
    c.publish_asset(&real_orphan, MediaKind::Image, "webp", &minimal_webp(92))?;

    commit_doc(
        &mut c,
        "note.md",
        "InlineSpace",
        "![inline](assets/images/photo name.webp)\n".into(),
    )?;

    let review = c.review_orphan_assets(&[], false)?;
    assert!(review.blocked_reason.is_none());
    if !review.candidates.is_empty() {
        let selected: Vec<_> = review.candidates.keys().cloned().collect();
        c.delete_orphan_assets(&review, &selected, &[], false)?;
    }
    assert!(
        ws.join(space_img.as_str()).exists(),
        "legacy unbracketed-space inline media filename must stay protected"
    );
    assert!(
        !ws.join(real_orphan.as_str()).exists(),
        "genuine orphan should be deleted"
    );
    Ok(())
}

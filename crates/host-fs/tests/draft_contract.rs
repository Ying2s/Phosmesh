use dian_application::{
    Coordinator, DocumentPath, DraftFields, EditDraft, EditSession, MAX_DRAFT_BYTES, Outcome,
    ProtocolError, ScanResult, Submission, WorkspaceSnapshot,
};
use dian_core::{Document, MAX_DOCUMENT_BYTES, OperationId};
use dian_host_fs::HostFs;
use std::{
    fs,
    path::{Path, PathBuf},
};

type TestResult = Result<(), Box<dyn std::error::Error>>;
struct Area(PathBuf);
impl Area {
    fn new() -> std::io::Result<Self> {
        let root = std::env::temp_dir().join(format!("phosmesh-draft-{}", OperationId::new()));
        fs::create_dir(&root)?;
        Ok(Self(root))
    }
}
impl Drop for Area {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

fn fixture(root: &Path) -> Result<(Coordinator<HostFs>, EditSession), Box<dyn std::error::Error>> {
    let mut c = Coordinator::new(HostFs::create(root)?);
    let mut document = Document::new("原标题".into(), "#123456".parse()?);
    document.body = "first\nsecond\nthird\n".into();
    fs::write(root.join("note.md"), document.render()?)?;
    let session = c.begin_edit(DocumentPath::new("note.md")?)?;
    Ok((c, session))
}
fn fields(body: &str) -> DraftFields {
    DraftFields {
        title: "原标题".into(),
        color: "#123456".into(),
        body: body.into(),
    }
}
fn snapshot(c: &mut Coordinator<HostFs>) -> Result<WorkspaceSnapshot, Box<dyn std::error::Error>> {
    match c.scan(&WorkspaceSnapshot::empty(c.workspace_id()))? {
        ScanResult::Published { snapshot, .. } => Ok(snapshot),
        ScanResult::Rejected { .. } => Err("rejected scan".into()),
    }
}

#[test]
fn draft_roundtrip_preserves_original_source_and_temporarily_invalid_input() -> TestResult {
    let area = Area::new()?;
    let (mut c, session) = fixture(&area.0)?;
    let raw = format!("\u{feff}{}", session.baseline().replace('\n', "\r\n"));
    fs::write(area.0.join("note.md"), &raw)?;
    let session = c.begin_edit(DocumentPath::new("note.md")?)?;
    let checkpoint = OperationId::new();
    let local = DraftFields {
        title: "".into(),
        color: "#正在输入".into(),
        body: "\0未完成标记<!--dian:p:bad-->\r\n".into(),
    };
    let draft = EditDraft::parse(&EditDraft::new(checkpoint, &session, local.clone())?.render()?)?;
    assert_eq!(draft.workspace_id(), c.workspace_id());
    assert_eq!(draft.module(), session.module());
    assert_eq!(draft.checkpoint(), checkpoint);
    assert_eq!(draft.target(), session.target());
    assert_eq!(draft.baseline(), raw);
    assert_eq!(draft.fields(), &local);
    let state = snapshot(&mut c)?;
    let restored = c.restore_draft(&state, &draft)?;
    assert_eq!(restored.baseline(), raw);
    assert_eq!(fs::read_to_string(area.0.join("note.md"))?, raw);
    assert!(!area.0.join(".dian/pending.jsonl").exists());
    Ok(())
}

#[test]
fn changed_unknown_and_malformed_draft_records_are_typed_failures() -> TestResult {
    let area = Area::new()?;
    let (_, session) = fixture(&area.0)?;
    let source = EditDraft::new(OperationId::new(), &session, fields("local\n"))?.render()?;
    let mut wire: serde_json::Value = serde_json::from_str(&source)?;
    wire["schema"] = 99.into();
    assert!(matches!(
        EditDraft::parse(&wire.to_string()),
        Err(ProtocolError::DraftSchema(99))
    ));
    wire["schema"] = 1.into();
    wire["payload"]["fields"]["body"] = "tampered".into();
    assert!(
        matches!(EditDraft::parse(&wire.to_string()), Err(ProtocolError::Draft(s)) if s=="checksum mismatch")
    );
    wire["payload"]["baseline"] = "broken".into();
    assert!(matches!(
        EditDraft::parse(&wire.to_string()),
        Err(ProtocolError::Core(_))
    ));
    for bad in [
        "{broken".to_owned(),
        format!("{source} trailing"),
        source.replacen("\"schema\":1", "\"schema\":1,\"schema\":1", 1),
        source.replacen("\"schema\":1", "\"schema\":1,\"extra\":true", 1),
    ] {
        assert!(matches!(
            EditDraft::parse(&bad),
            Err(ProtocolError::Draft(_))
        ));
    }
    Ok(())
}

#[test]
fn exact_raw_and_encoded_budgets_are_admitted_and_the_next_byte_is_rejected() -> TestResult {
    let area = Area::new()?;
    let (_, session) = fixture(&area.0)?;
    let local = DraftFields {
        title: String::new(),
        color: String::new(),
        body: "x".repeat(MAX_DOCUMENT_BYTES),
    };
    let draft = EditDraft::new(OperationId::new(), &session, local.clone())?;
    assert_eq!(EditDraft::parse(&draft.render()?)?.fields(), &local);
    let mut too_large = local;
    too_large.body.push('x');
    assert!(matches!(
        EditDraft::new(OperationId::new(), &session, too_large),
        Err(ProtocolError::Core(dian_core::Error::Limit(
            MAX_DOCUMENT_BYTES
        )))
    ));
    let mut source = EditDraft::new(OperationId::new(), &session, fields("short"))?.render()?;
    source.extend(std::iter::repeat_n(' ', MAX_DRAFT_BYTES - source.len()));
    EditDraft::parse(&source)?;
    source.push(' ');
    assert!(matches!(
        EditDraft::parse(&source),
        Err(ProtocolError::Core(dian_core::Error::Limit(
            MAX_DRAFT_BYTES
        )))
    ));
    Ok(())
}

#[test]
fn rendered_record_budget_counts_json_escaping_at_the_exact_boundary() -> TestResult {
    let area = Area::new()?;
    let (_, session) = fixture(&area.0)?;
    let checkpoint = OperationId::new();
    let empty = EditDraft::new(checkpoint, &session, fields(""))?.render()?;
    let available = 16 * 1024 * 1024 - empty.len();
    // JSON represents NUL with six bytes, despite it being one byte of raw input.
    let body = format!(
        "{}{}",
        "\0".repeat(available / 6),
        "x".repeat(available % 6)
    );
    assert!(body.len() < 4 * 1024 * 1024);
    let draft = EditDraft::new(checkpoint, &session, fields(&body))?;
    let encoded = draft.render()?;
    assert_eq!(encoded.len(), 16 * 1024 * 1024);
    assert_eq!(EditDraft::parse(&encoded)?.fields().body, body);
    let oversized = format!("{body}x");
    assert!(matches!(
        EditDraft::new(checkpoint, &session, fields(&oversized)),
        Err(ProtocolError::Core(dian_core::Error::Limit(
            MAX_DRAFT_BYTES
        )))
    ));
    Ok(())
}

#[test]
fn reopened_draft_merges_nonoverlapping_changes_without_advancing_its_baseline() -> TestResult {
    let area = Area::new()?;
    let (c, session) = fixture(&area.0)?;
    let base = session.baseline().to_owned();
    let local = fields("local\nsecond\nthird\n");
    let source = EditDraft::new(OperationId::new(), &session, local.clone())?.render()?;
    drop(c);
    let external = base.replace("third", "external");
    fs::write(area.0.join("note.md"), &external)?;
    let mut reopened = Coordinator::new(HostFs::open(&area.0)?);
    let state = snapshot(&mut reopened)?;
    let draft = EditDraft::parse(&source)?;
    let restored = reopened.restore_draft(&state, &draft)?;
    assert_eq!(restored.baseline(), base);
    assert_eq!(fs::read_to_string(area.0.join("note.md"))?, external);
    let proposed = Document::edit_source(
        restored.baseline(),
        local.title,
        local.color.parse()?,
        local.body,
    )?;
    let Submission::Ready(tx) = reopened.prepare_edit(&restored, OperationId::new(), &proposed)?
    else {
        return Err("expected merge".into());
    };
    assert_eq!(tx.plan().edit_evidence().ok_or("evidence")?.base(), base);
    assert!(matches!(reopened.commit(&tx)?, Outcome::Committed(_)));
    assert_eq!(
        Document::parse(&fs::read_to_string(area.0.join("note.md"))?)?.body,
        "local\nsecond\nexternal\n"
    );
    Ok(())
}

#[test]
fn reopened_overlap_or_deletion_remains_a_conflict_and_keeps_all_inputs() -> TestResult {
    for deleted in [false, true] {
        let area = Area::new()?;
        let (c, session) = fixture(&area.0)?;
        let base = session.baseline().to_owned();
        let draft = EditDraft::new(
            OperationId::new(),
            &session,
            fields("local\nsecond\nthird\n"),
        )?;
        drop(c);
        if deleted {
            fs::remove_file(area.0.join("note.md"))?;
        } else {
            fs::write(area.0.join("note.md"), base.replace("first", "external"))?;
        }
        let mut c = Coordinator::new(HostFs::open(&area.0)?);
        let state = snapshot(&mut c)?;
        let restored = c.restore_draft(&state, &EditDraft::parse(&draft.render()?)?)?;
        let local = Document::edit_source(
            restored.baseline(),
            "原标题".into(),
            "#123456".parse()?,
            draft.fields().body.clone(),
        )?;
        assert!(matches!(
            c.prepare_edit(&restored, OperationId::new(), &local)?,
            Submission::Conflict(_)
        ));
        assert_eq!(restored.baseline(), base);
        assert!(!area.0.join(".dian/pending.jsonl").exists());
        assert_eq!(area.0.join("note.md").exists(), !deleted);
    }
    Ok(())
}

#[test]
fn foreign_workspaces_renames_and_reused_paths_cannot_rebind_draft_authority() -> TestResult {
    let area = Area::new()?;
    let (mut c, session) = fixture(&area.0)?;
    let draft = EditDraft::new(OperationId::new(), &session, fields("local"))?;
    let foreign = WorkspaceSnapshot::empty(dian_core::WorkspaceId::new());
    assert!(matches!(
        c.restore_draft(&foreign, &draft),
        Err(dian_application::Error::WorkspaceMismatch { .. })
    ));
    fs::rename(area.0.join("note.md"), area.0.join("renamed.md"))?;
    let state = snapshot(&mut c)?;
    assert!(matches!(
        c.restore_draft(&state, &draft),
        Err(dian_application::Error::Protocol(ProtocolError::Draft(_)))
    ));
    fs::remove_file(area.0.join("renamed.md"))?;
    let other = Document::new("其他模块".into(), "#654321".parse()?);
    fs::write(area.0.join("note.md"), other.render()?)?;
    let state = snapshot(&mut c)?;
    assert!(matches!(
        c.restore_draft(&state, &draft),
        Err(dian_application::Error::ModuleIdentityChanged { .. })
    ));
    assert_eq!(
        Document::parse(&fs::read_to_string(area.0.join("note.md"))?)?.id(),
        other.id()
    );
    Ok(())
}

use super::*;

struct Editing {
    platform: Arc<MemoryPlatform>,
    runtime: WorkspaceRuntime,
    module: ModuleId,
    editor: Value,
    baseline: String,
}
impl Editing {
    fn new() -> Result<Self, Box<dyn std::error::Error>> {
        let platform = Arc::new(MemoryPlatform::default());
        let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
        let scene = request(&runtime, None, "load", json!({"canvas":null}))?;
        let module = ModuleId::new();
        request(
            &runtime,
            scene["view"].as_str(),
            "create_module",
            json!({"module":module,"title":"original","color":"#123456","body":"first\nsecond\nthird\n"}),
        )?;
        let scene = request(&runtime, None, "load", json!({"canvas":null}))?;
        let editor = request(
            &runtime,
            scene["view"].as_str(),
            "begin_edit",
            json!({"module":module}),
        )?;
        let baseline = platform
            .files
            .lock()
            .map_err(|_| "files")?
            .get(&format!("{module}.md"))
            .ok_or("document")?
            .clone();
        Ok(Self {
            platform,
            runtime,
            module,
            editor,
            baseline,
        })
    }
    fn checkpoint(&self, color: &str, body: &str) -> Result<String, Box<dyn std::error::Error>> {
        let response = self.runtime.checkpoint_draft(
            OperationId::new().to_string(),
            self.editor["edit"].as_str().ok_or("edit")?.into(),
            "original".into(),
            color.into(),
            body.into(),
        )?;
        Ok(serde_json::from_str::<Value>(&response)?["source"]
            .as_str()
            .ok_or("source")?
            .into())
    }
}

#[test]
fn native_private_checkpoint_and_inspection_need_no_workspace_resource_callbacks() -> TestResult {
    let fixture = Editing::new()?;
    let before = fixture.platform.files.lock().map_err(|_| "files")?.clone();
    fixture.platform.calls.lock().map_err(|_| "calls")?.clear();
    *fixture
        .platform
        .override_reply
        .lock()
        .map_err(|_| "reply")? = Some("{resource grant unavailable}".into());
    let source = fixture.checkpoint("#unfinished", "<!--broken:marker-->\0local\n")?;
    let preview: Value = serde_json::from_str(&dian_native::inspect_edit_draft(source.clone())?)?;
    assert_eq!(preview["fields"]["color"], "#unfinished");
    assert_eq!(preview["fields"]["body"], "<!--broken:marker-->\0local\n");
    assert_eq!(preview["module"], fixture.module.to_string());
    assert_eq!(preview["target"], format!("{}.md", fixture.module));
    assert!(
        !preview["checkpoint"]
            .as_str()
            .ok_or("checkpoint")?
            .is_empty()
    );
    assert!(
        fixture
            .platform
            .calls
            .lock()
            .map_err(|_| "calls")?
            .is_empty()
    );
    assert_eq!(*fixture.platform.files.lock().map_err(|_| "files")?, before);
    assert!(matches!(
        fixture.runtime.checkpoint_draft(
            OperationId::new().to_string(),
            OperationId::new().to_string(),
            String::new(),
            String::new(),
            String::new()
        ),
        Err(NativeFailure::StaleSession)
    ));
    let mut bad: Value = serde_json::from_str(&source)?;
    bad["schema"] = 99.into();
    assert!(
        matches!(dian_native::inspect_edit_draft(bad.to_string()),Err(NativeFailure::Protocol(s)) if s.contains("draft schema: 99"))
    );
    Ok(())
}

#[test]
fn native_reopen_restores_original_editor_and_merges_the_saved_local_input() -> TestResult {
    let fixture = Editing::new()?;
    let source = fixture.checkpoint("#123456", "local\nsecond\nthird\n")?;
    let old_token = fixture.editor["edit"].as_str().ok_or("token")?.to_owned();
    drop(fixture.runtime);
    fixture.platform.files.lock().map_err(|_| "files")?.insert(
        format!("{}.md", fixture.module),
        fixture.baseline.replace("third", "external"),
    );
    let runtime = WorkspaceRuntime::new(fixture.platform.clone(), false)?;
    request(&runtime, None, "load", json!({"canvas":null}))?;
    let before = fixture.platform.files.lock().map_err(|_| "files")?.clone();
    let response: Value = serde_json::from_str(
        &runtime.prepare_draft_restore(OperationId::new().to_string(), source)?,
    )?;
    let prepared = response["prepared"].as_str().ok_or("prepared")?;
    let accepted: Value = serde_json::from_str(
        &runtime.accept_draft_restore(OperationId::new().to_string(), prepared.into())?,
    )?;
    let replay: Value = serde_json::from_str(
        &runtime.accept_draft_restore(OperationId::new().to_string(), prepared.into())?,
    )?;
    assert_eq!(accepted["result"], replay["result"]);
    let editor = &accepted["result"];
    assert_eq!(editor["body"], "first\nsecond\nthird\n");
    assert_eq!(editor["draft_fields"]["body"], "local\nsecond\nthird\n");
    assert_ne!(editor["edit"], old_token);
    assert_eq!(*fixture.platform.files.lock().map_err(|_| "files")?, before);
    let result = request(
        &runtime,
        None,
        "save_edit",
        json!({"edit":editor["edit"],"title":"original","color":"#123456","body":editor["draft_fields"]["body"]}),
    )?;
    assert_eq!(result["kind"], "committed");
    let files = fixture.platform.files.lock().map_err(|_| "files")?;
    assert!(files[&format!("{}.md", fixture.module)].ends_with("local\nsecond\nexternal\n"));
    Ok(())
}

#[test]
fn native_reopened_overlap_and_deletion_keep_the_original_conflict_inputs() -> TestResult {
    for deleted in [false, true] {
        let fixture = Editing::new()?;
        let source = fixture.checkpoint("#123456", "local\nsecond\nthird\n")?;
        drop(fixture.runtime);
        if deleted {
            fixture
                .platform
                .files
                .lock()
                .map_err(|_| "files")?
                .remove(&format!("{}.md", fixture.module));
        } else {
            fixture.platform.files.lock().map_err(|_| "files")?.insert(
                format!("{}.md", fixture.module),
                fixture.baseline.replace("first", "external"),
            );
        }
        let runtime = WorkspaceRuntime::new(fixture.platform.clone(), false)?;
        request(&runtime, None, "load", json!({"canvas":null}))?;
        let before = fixture.platform.files.lock().map_err(|_| "files")?.clone();
        let response: Value = serde_json::from_str(
            &runtime.prepare_draft_restore(OperationId::new().to_string(), source)?,
        )?;
        let accepted: Value = serde_json::from_str(&runtime.accept_draft_restore(
            OperationId::new().to_string(),
            response["prepared"].as_str().ok_or("prepared")?.into(),
        )?)?;
        let edit = &accepted["result"]["edit"];
        let result = request(
            &runtime,
            None,
            "save_edit",
            json!({"edit":edit,"title":"original","color":"#123456","body":"local\nsecond\nthird\n"}),
        )?;
        assert_eq!(result["kind"], "conflict_review");
        assert_eq!(result["target"], "edit");
        assert!(
            result["local"]
                .as_str()
                .ok_or("local")?
                .ends_with("local\nsecond\nthird\n")
        );
        assert_eq!(result["external"].is_null(), deleted);
        assert_eq!(*fixture.platform.files.lock().map_err(|_| "files")?, before);
    }
    Ok(())
}

#[test]
fn native_foreign_or_corrupt_drafts_never_replace_the_current_editor() -> TestResult {
    let original = Editing::new()?;
    let foreign = Editing::new()?;
    let source = original.checkpoint("#123456", "local")?;
    let before = foreign.platform.files.lock().map_err(|_| "files")?.clone();
    assert!(
        matches!(foreign.runtime.prepare_draft_restore(OperationId::new().to_string(),source),Err(NativeFailure::Protocol(s)) if s.contains("workspace"))
    );
    assert!(
        foreign
            .runtime
            .prepare_draft_restore(OperationId::new().to_string(), "{bad}".into())
            .is_err()
    );
    assert_eq!(*foreign.platform.files.lock().map_err(|_| "files")?, before);
    let own = foreign.checkpoint("#123456", "own local")?;
    assert_eq!(
        serde_json::from_str::<Value>(&dian_native::inspect_edit_draft(own)?)?["module"],
        foreign.module.to_string()
    );
    Ok(())
}

#[test]
fn prepared_restore_never_replaces_an_editor_until_accepted_and_stale_choices_fail() -> TestResult {
    let fixture = Editing::new()?;
    let source = fixture.checkpoint("#123456", "local")?;
    let prepared: Value = serde_json::from_str(
        &fixture
            .runtime
            .prepare_draft_restore(OperationId::new().to_string(), source.clone())?,
    )?;
    // Preparing a restore cannot invalidate the still-visible original edit token.
    fixture.checkpoint("#still-typing", "more local")?;
    let newer: Value = serde_json::from_str(
        &fixture
            .runtime
            .prepare_draft_restore(OperationId::new().to_string(), source)?,
    )?;
    assert!(matches!(
        fixture.runtime.accept_draft_restore(
            OperationId::new().to_string(),
            prepared["prepared"].as_str().ok_or("prepared")?.into()
        ),
        Err(NativeFailure::StaleSession)
    ));
    let scene = request(&fixture.runtime, None, "load", json!({"canvas":null}))?;
    let editor = request(
        &fixture.runtime,
        scene["view"].as_str(),
        "begin_edit",
        json!({"module":fixture.module}),
    )?;
    assert!(matches!(
        fixture.runtime.accept_draft_restore(
            OperationId::new().to_string(),
            newer["prepared"].as_str().ok_or("prepared")?.into()
        ),
        Err(NativeFailure::StaleSession)
    ));
    fixture.runtime.checkpoint_draft(
        OperationId::new().to_string(),
        editor["edit"].as_str().ok_or("edit")?.into(),
        "kept".into(),
        "#unfinished".into(),
        "kept editor".into(),
    )?;
    Ok(())
}

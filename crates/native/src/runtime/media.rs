use super::*;
use dian_core::{
    AssetPath, MediaKind, VIDEO_DESCRIPTOR_SCHEMA, VideoDescriptor, allocate_asset_path,
    format_media_markdown, relative_markdown_target,
};

#[derive(Deserialize)]
#[serde(
    tag = "kind",
    content = "value",
    rename_all = "snake_case",
    deny_unknown_fields
)]
pub(super) enum MediaCommand {
    ReviewOrphans {
        drafts: Vec<String>,
        unverified_drafts: bool,
    },
    CommitOrphanCleanup {
        review: OperationId,
        selected: Vec<String>,
        drafts: Vec<String>,
        unverified_drafts: bool,
    },
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct PublishMediaRequest {
    schema: u32,
    operation: OperationId,
    edit: OperationId,
    #[serde(default)]
    canvas: Option<CanvasId>,
    kind: MediaKind,
    extension: String,
    label: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct PublishVideoRequest {
    schema: u32,
    operation: OperationId,
    edit: OperationId,
    uri: String,
    display_name: String,
    mime_type: String,
    duration_ms: Option<u64>,
    poster_extension: Option<String>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct RebindVideoRequest {
    schema: u32,
    operation: OperationId,
    asset_path: String,
    uri: String,
    display_name: String,
    mime_type: String,
    duration_ms: Option<u64>,
    poster_extension: Option<String>,
}

fn check_schema(schema: u32) -> Result<(), NativeFailure> {
    if schema != 1 {
        return Err(NativeFailure::Input(format!(
            "unsupported native media schema {schema}"
        )));
    }
    Ok(())
}

fn video_label(display_name: &str) -> String {
    let trimmed = display_name.trim();
    if trimmed.is_empty() {
        "视频片段".to_owned()
    } else {
        format!("🎬 {trimmed}")
    }
}

fn publish_optional_poster(
    coordinator: &mut Coordinator<ResourceWorkspace<CallbackResources>>,
    operation: OperationId,
    poster_extension: Option<&str>,
    poster_bytes: &[u8],
) -> Result<Option<PublishedAsset>, NativeFailure> {
    if poster_bytes.is_empty() {
        return Ok(None);
    }
    let ext = poster_extension
        .ok_or_else(|| NativeFailure::Input("poster_extension required for poster bytes".into()))?;
    let poster_path = allocate_asset_path(MediaKind::VideoPoster, ext, operation)?;
    let published =
        coordinator.publish_asset(&poster_path, MediaKind::VideoPoster, ext, poster_bytes)?;
    Ok(Some(published))
}

impl State {
    pub(super) fn execute_media(&mut self, command: MediaCommand) -> Result<Value, NativeFailure> {
        match command {
            MediaCommand::ReviewOrphans {
                drafts,
                unverified_drafts,
            } => {
                let review = self
                    .coordinator
                    .review_orphan_assets(&drafts, unverified_drafts)?;
                let token = OperationId::new();
                let candidates: Vec<_> = review
                    .candidates
                    .values()
                    .map(|c| {
                        json!({
                            "path": c.path.as_str(),
                            "kind": c.kind,
                            "bytes": c.bytes,
                            "sha256": c.sha256,
                        })
                    })
                    .collect();
                let payload = json!({
                    "kind": "orphan_review",
                    "review": token,
                    "candidates": candidates,
                    "total_bytes": review.total_bytes,
                    "deletion_supported": review.deletion_supported,
                    "blocked_reason": review.blocked_reason,
                    "truncated": review.truncated,
                });
                payload_budget(&payload)?;
                self.orphan_review = Some((token, review));
                Ok(payload)
            }
            MediaCommand::CommitOrphanCleanup {
                review: token,
                selected,
                drafts,
                unverified_drafts,
            } => {
                let review = match &self.orphan_review {
                    Some((id, review)) if *id == token => review.clone(),
                    _ => return Err(NativeFailure::StaleSession),
                };
                let parsed: Vec<AssetPath> = selected
                    .iter()
                    .map(|raw| AssetPath::new(raw))
                    .collect::<Result<_, _>>()?;
                let receipt = self.coordinator.delete_orphan_assets(
                    &review,
                    &parsed,
                    &drafts,
                    unverified_drafts,
                )?;
                self.orphan_review = None;
                let payload = json!({
                    "kind": "orphan_cleanup",
                    "deleted": receipt.deleted,
                    "skipped": receipt.skipped,
                    "freed_bytes": receipt.freed_bytes,
                });
                payload_budget(&payload)?;
                Ok(payload)
            }
        }
    }

    pub(super) fn publish_media(
        &mut self,
        request: String,
        bytes: Vec<u8>,
    ) -> Result<String, NativeFailure> {
        if request.len() > MAX_NATIVE_SOURCE_BYTES {
            return Err(NativeFailure::Input(
                "native media request byte limit exceeded".into(),
            ));
        }
        let req: PublishMediaRequest = serde_json::from_str(&request)?;
        check_schema(req.schema)?;
        if !matches!(
            req.kind,
            MediaKind::Image | MediaKind::Audio | MediaKind::Pdf
        ) {
            return Err(NativeFailure::Input(
                "publish_media accepts image, audio and PDF assets".into(),
            ));
        }
        let target_doc = if let Some(canvas) = req.canvas {
            if self.canvas != Some(canvas) || self.view.as_ref().map(|v| v.0) != Some(req.edit) {
                return Err(NativeFailure::StaleSession);
            }
            "new-module.md".to_owned()
        } else {
            match &self.edit {
                Some((token, session)) if *token == req.edit => {
                    session.target().as_str().to_owned()
                }
                _ => return Err(NativeFailure::StaleSession),
            }
        };
        let asset_path = allocate_asset_path(req.kind, &req.extension, req.operation)?;
        let published =
            self.coordinator
                .publish_asset(&asset_path, req.kind, &req.extension, &bytes)?;
        let relative_target = relative_markdown_target(&target_doc, &published.path)?;
        let markdown = format_media_markdown(req.kind, &req.label, &relative_target);
        encode(json!({
            "schema": 1,
            "operation": req.operation,
            "result": {
                "asset_path": published.path,
                "kind": published.kind,
                "relative_target": relative_target,
                "markdown": markdown,
                "bytes": published.bytes,
                "sha256": published.sha256,
            }
        }))
    }

    pub(super) fn publish_video_link(
        &mut self,
        request: String,
        poster_bytes: Vec<u8>,
    ) -> Result<String, NativeFailure> {
        if request.len() > MAX_NATIVE_SOURCE_BYTES {
            return Err(NativeFailure::Input(
                "native video request byte limit exceeded".into(),
            ));
        }
        let req: PublishVideoRequest = serde_json::from_str(&request)?;
        check_schema(req.schema)?;
        VideoDescriptor {
            schema: VIDEO_DESCRIPTOR_SCHEMA,
            uri: req.uri.clone(),
            display_name: req.display_name.clone(),
            mime_type: req.mime_type.clone(),
            duration_ms: req.duration_ms,
            poster: None,
        }
        .validate()?;
        let target_doc = match &self.edit {
            Some((token, session)) if *token == req.edit => session.target().as_str().to_owned(),
            _ => return Err(NativeFailure::StaleSession),
        };
        let poster_published = publish_optional_poster(
            &mut self.coordinator,
            req.operation,
            req.poster_extension.as_deref(),
            &poster_bytes,
        )?;
        let descriptor = VideoDescriptor {
            schema: VIDEO_DESCRIPTOR_SCHEMA,
            uri: req.uri,
            display_name: req.display_name,
            mime_type: req.mime_type,
            duration_ms: req.duration_ms,
            poster: poster_published
                .as_ref()
                .map(|item| item.path.as_str().to_owned()),
        };
        let encoded = descriptor.render()?;
        let video_path = allocate_asset_path(MediaKind::Video, "video.json", req.operation)?;
        let published = match self.coordinator.publish_asset(
            &video_path,
            MediaKind::Video,
            "video.json",
            encoded.as_bytes(),
        ) {
            Ok(published) => published,
            Err(error) => {
                if let Some(poster) = &poster_published {
                    let _ = self.coordinator.rollback_published_asset(poster);
                }
                return Err(error.into());
            }
        };
        let relative_target = relative_markdown_target(&target_doc, &published.path)?;
        let markdown = format_media_markdown(
            MediaKind::Video,
            &video_label(&descriptor.display_name),
            &relative_target,
        );
        encode(json!({
            "schema": 1,
            "operation": req.operation,
            "result": {
                "asset_path": published.path,
                "poster_path": poster_published.map(|p| p.path),
                "relative_target": relative_target,
                "markdown": markdown,
                "descriptor": descriptor,
            }
        }))
    }

    pub(super) fn rebind_video_link(
        &mut self,
        request: String,
        poster_bytes: Vec<u8>,
    ) -> Result<String, NativeFailure> {
        if request.len() > MAX_NATIVE_SOURCE_BYTES {
            return Err(NativeFailure::Input(
                "native video rebind request byte limit exceeded".into(),
            ));
        }
        let req: RebindVideoRequest = serde_json::from_str(&request)?;
        check_schema(req.schema)?;
        let asset_path = AssetPath::new(&req.asset_path)?;
        VideoDescriptor {
            schema: VIDEO_DESCRIPTOR_SCHEMA,
            uri: req.uri.clone(),
            display_name: req.display_name.clone(),
            mime_type: req.mime_type.clone(),
            duration_ms: req.duration_ms,
            poster: None,
        }
        .validate()?;
        let existing = self.coordinator.read_video_descriptor(&asset_path)?;
        let new_poster = publish_optional_poster(
            &mut self.coordinator,
            req.operation,
            req.poster_extension.as_deref(),
            &poster_bytes,
        )?;
        let updated = VideoDescriptor {
            schema: VIDEO_DESCRIPTOR_SCHEMA,
            uri: req.uri,
            display_name: req.display_name,
            mime_type: req.mime_type,
            duration_ms: req.duration_ms,
            poster: new_poster
                .as_ref()
                .map(|item| item.path.as_str().to_owned())
                .or(existing.poster),
        };
        let rebound = match self
            .coordinator
            .rebind_video_descriptor(&asset_path, &updated)
        {
            Ok(rebound) => rebound,
            Err(error) => {
                if let Some(poster) = &new_poster {
                    let _ = self.coordinator.rollback_published_asset(poster);
                }
                return Err(error.into());
            }
        };
        encode(json!({
            "schema": 1,
            "operation": req.operation,
            "result": {
                "asset_path": asset_path,
                "descriptor": rebound,
            }
        }))
    }

    pub(super) fn read_media_descriptor(
        &mut self,
        asset_path: String,
    ) -> Result<String, NativeFailure> {
        let path = AssetPath::new(&asset_path)?;
        let descriptor = self.coordinator.read_video_descriptor(&path)?;
        encode(json!({
            "schema": 1,
            "asset_path": path,
            "descriptor": descriptor,
        }))
    }
}

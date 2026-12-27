//! Controlled workspace media paths, Markdown reference auditing, and container checks.
use crate::{
    BlockId, Document, Error, MAX_BACKUP_DEPTH, MAX_DOCUMENT_LINKS, MAX_LINK_URL_BYTES,
    OperationId, Result, backup, document_links,
};
use pulldown_cmark::{Event, LinkType, Options, Parser, RefDefs, Tag, TagEnd};
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;

pub const ASSETS_DIR: &str = "assets";
pub const MAX_IMAGE_ASSET_BYTES: usize = 8 * 1024 * 1024;
pub const MAX_AUDIO_ASSET_BYTES: usize = 16 * 1024 * 1024;
pub const MAX_POSTER_ASSET_BYTES: usize = 1024 * 1024;
pub const MAX_VIDEO_DESCRIPTOR_BYTES: usize = 8 * 1024;
pub const MAX_MEDIA_PATH_BYTES: usize = 1024;
pub const MAX_MANAGED_ASSETS: usize = 20_000;
pub const MAX_CLEANUP_CANDIDATES: usize = 1_024;
pub const VIDEO_DESCRIPTOR_SCHEMA: u32 = 1;
const MAX_SHADOWED_REFDEF_PASSES: usize = 64;

#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum MediaKind {
    Image,
    Audio,
    Video,
    VideoPoster,
    Pdf,
}

#[derive(Clone, Debug, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(try_from = "String", into = "String")]
pub struct AssetPath(String);

impl AssetPath {
    pub fn new(value: &str) -> Result<Self> {
        if !value.starts_with("assets/") || value.len() > MAX_MEDIA_PATH_BYTES {
            return Err(Error::Document(format!(
                "managed media path must stay within assets/: {value}"
            )));
        }
        if backup::validate_workspace_relative_path(value, MAX_MEDIA_PATH_BYTES, MAX_BACKUP_DEPTH)
            .is_err()
        {
            return Err(Error::Document(format!(
                "unsafe managed media path: {value}"
            )));
        }
        let remainder = &value["assets/".len()..];
        if remainder.is_empty() {
            return Err(Error::Document(format!(
                "empty managed media path: {value}"
            )));
        }
        Ok(Self(value.to_owned()))
    }

    pub fn as_str(&self) -> &str {
        &self.0
    }

    pub fn kind(&self) -> Option<MediaKind> {
        let lower = self.0.to_ascii_lowercase();
        if lower.starts_with("assets/papers/") && lower.ends_with(".pdf") {
            Some(MediaKind::Pdf)
        } else if lower.starts_with("assets/video-posters/") && is_image_ext(&lower) {
            Some(MediaKind::VideoPoster)
        } else if lower.starts_with("assets/images/") && is_image_ext(&lower) {
            Some(MediaKind::Image)
        } else if lower.starts_with("assets/audio/") && is_audio_ext(&lower) {
            Some(MediaKind::Audio)
        } else if lower.starts_with("assets/videos/") && lower.ends_with(".video.json") {
            Some(MediaKind::Video)
        } else if is_image_ext(&lower) {
            Some(MediaKind::Image)
        } else if is_audio_ext(&lower) {
            Some(MediaKind::Audio)
        } else if lower.ends_with(".video.json") {
            Some(MediaKind::Video)
        } else {
            None
        }
    }

    pub fn is_video_descriptor(&self) -> bool {
        self.0.starts_with("assets/videos/") && self.0.to_ascii_lowercase().ends_with(".video.json")
    }
}

impl TryFrom<String> for AssetPath {
    type Error = Error;
    fn try_from(value: String) -> Result<Self> {
        Self::new(&value)
    }
}

impl From<AssetPath> for String {
    fn from(value: AssetPath) -> Self {
        value.0
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct VideoDescriptor {
    pub schema: u32,
    pub uri: String,
    pub display_name: String,
    pub mime_type: String,
    pub duration_ms: Option<u64>,
    pub poster: Option<String>,
}

impl VideoDescriptor {
    pub fn parse(source: &str) -> Result<Self> {
        if source.len() > MAX_VIDEO_DESCRIPTOR_BYTES {
            return Err(Error::Limit(MAX_VIDEO_DESCRIPTOR_BYTES));
        }
        let value: Self = serde_json::from_str(source)
            .map_err(|e| Error::Document(format!("invalid video descriptor: {e}")))?;
        value.validate()?;
        Ok(value)
    }

    pub fn validate(&self) -> Result<()> {
        if self.schema != VIDEO_DESCRIPTOR_SCHEMA {
            return Err(Error::Schema(self.schema));
        }
        let rest = self
            .uri
            .strip_prefix("content://")
            .ok_or_else(|| Error::Document("video descriptor uri must use content://".into()))?;
        if rest.is_empty()
            || self.uri.len() > MAX_LINK_URL_BYTES
            || self
                .uri
                .chars()
                .any(|c| c.is_control() || c.is_whitespace())
        {
            return Err(Error::Document("invalid video descriptor uri".into()));
        }
        if self.display_name.chars().count() > 256
            || self.display_name.chars().any(char::is_control)
        {
            return Err(Error::Document("invalid video display name".into()));
        }
        if self.mime_type.is_empty()
            || self.mime_type.len() > 128
            || self
                .mime_type
                .chars()
                .any(|c| c.is_control() || c.is_whitespace())
            || !(self.mime_type.starts_with("video/")
                || self.mime_type == "application/octet-stream")
        {
            return Err(Error::Document("invalid video mime type".into()));
        }
        if let Some(poster) = &self.poster {
            let asset = AssetPath::new(poster)?;
            if !poster.starts_with("assets/video-posters/")
                || asset.kind() != Some(MediaKind::VideoPoster)
            {
                return Err(Error::Document(
                    "video poster must stay in assets/video-posters/".into(),
                ));
            }
        }
        Ok(())
    }

    pub fn render(&self) -> Result<String> {
        self.validate()?;
        let encoded = serde_json::to_string(self)
            .map_err(|e| Error::Document(format!("encode video descriptor: {e}")))?;
        if encoded.len() > MAX_VIDEO_DESCRIPTOR_BYTES {
            return Err(Error::Limit(MAX_VIDEO_DESCRIPTOR_BYTES));
        }
        Ok(encoded)
    }
}

pub fn validate_media_bytes(kind: MediaKind, extension: &str, bytes: &[u8]) -> Result<()> {
    if bytes.is_empty() {
        return Err(Error::Document("empty media asset is rejected".into()));
    }
    let ext = extension.to_ascii_lowercase();
    let limit = match kind {
        MediaKind::Pdf => 16 * 1024 * 1024,
        MediaKind::Image => MAX_IMAGE_ASSET_BYTES,
        MediaKind::Audio => MAX_AUDIO_ASSET_BYTES,
        MediaKind::VideoPoster => MAX_POSTER_ASSET_BYTES,
        MediaKind::Video => MAX_VIDEO_DESCRIPTOR_BYTES,
    };
    if bytes.len() > limit {
        return Err(Error::Limit(limit));
    }
    match (kind, ext.as_str()) {
        (MediaKind::Image | MediaKind::VideoPoster, "webp") => {
            if bytes.len() < 12 || &bytes[0..4] != b"RIFF" || &bytes[8..12] != b"WEBP" {
                return Err(Error::Document("invalid WebP container header".into()));
            }
        }
        (MediaKind::Image | MediaKind::VideoPoster, "jpg" | "jpeg") => {
            if bytes.len() < 4 || bytes[0..3] != [0xFF, 0xD8, 0xFF] {
                return Err(Error::Document("invalid JPEG container header".into()));
            }
        }
        (MediaKind::Image | MediaKind::VideoPoster, "png") => {
            if bytes.len() < 8 || &bytes[0..8] != b"\x89PNG\r\n\x1A\n" {
                return Err(Error::Document("invalid PNG container header".into()));
            }
        }
        (MediaKind::Pdf, "pdf") => {
            if !bytes.starts_with(b"%PDF-")
                || !bytes[bytes.len().saturating_sub(1024)..]
                    .windows(5)
                    .any(|w| w == b"%%EOF")
            {
                return Err(Error::Document("invalid PDF container".into()));
            }
        }
        (MediaKind::Audio, "m4a") => {
            if bytes.len() < 12 || &bytes[4..8] != b"ftyp" {
                return Err(Error::Document("invalid M4A/AAC container header".into()));
            }
        }
        (MediaKind::Video, "video.json") => {
            let source = std::str::from_utf8(bytes)
                .map_err(|_| Error::Document("video descriptor must be UTF-8".into()))?;
            VideoDescriptor::parse(source)?;
        }
        _ => {
            return Err(Error::Document(format!(
                "unsupported media extension '{extension}' for {kind:?}"
            )));
        }
    }
    Ok(())
}

pub fn allocate_asset_path(kind: MediaKind, extension: &str, id: OperationId) -> Result<AssetPath> {
    let ext = extension.to_ascii_lowercase();
    let raw = match (kind, ext.as_str()) {
        (MediaKind::Image, "webp" | "jpg" | "jpeg" | "png") => format!("assets/images/{id}.{ext}"),
        (MediaKind::VideoPoster, "webp" | "jpg" | "jpeg" | "png") => {
            format!("assets/video-posters/{id}.{ext}")
        }
        (MediaKind::Pdf, "pdf") => format!("assets/papers/{id}.pdf"),
        (MediaKind::Audio, "m4a") => format!("assets/audio/{id}.m4a"),
        (MediaKind::Video, "video.json") => format!("assets/videos/{id}.video.json"),
        _ => {
            return Err(Error::Document(format!(
                "cannot allocate asset path for {kind:?} with extension {extension}"
            )));
        }
    };
    AssetPath::new(&raw)
}

pub fn relative_markdown_target(doc_path: &str, asset: &AssetPath) -> Result<String> {
    validate_doc_path(doc_path)?;
    let depth = doc_path.split('/').count().saturating_sub(1);
    Ok(format!("{}{}", "../".repeat(depth), asset.as_str()))
}

pub fn format_media_markdown(kind: MediaKind, label: &str, relative_target: &str) -> String {
    let mut safe = String::new();
    for ch in label.chars().take(128) {
        if matches!(ch, '\\' | '[' | ']') {
            safe.push('\\');
        }
        safe.push(if ch.is_control() { ' ' } else { ch });
    }
    let target = if relative_target.contains([' ', '(', ')', '<', '>']) {
        format!("<{relative_target}>")
    } else {
        relative_target.to_owned()
    };
    match kind {
        MediaKind::Image | MediaKind::VideoPoster => format!("![{safe}]({target})"),
        MediaKind::Audio | MediaKind::Video | MediaKind::Pdf => format!("[{safe}]({target})"),
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum AssetResolution {
    ExternalOrOther,
    Managed(AssetPath),
    Ambiguous { raw: String, reason: String },
}

#[derive(Clone, Debug, PartialEq, Eq)]
enum AuditTargetResolution {
    ExternalOrOther,
    Managed {
        primary: AssetPath,
        literal_fallback: Option<AssetPath>,
    },
    Ambiguous {
        raw: String,
        reason: String,
    },
}

impl From<AssetResolution> for AuditTargetResolution {
    fn from(res: AssetResolution) -> Self {
        match res {
            AssetResolution::ExternalOrOther => Self::ExternalOrOther,
            AssetResolution::Managed(primary) => Self::Managed {
                primary,
                literal_fallback: None,
            },
            AssetResolution::Ambiguous { raw, reason } => Self::Ambiguous { raw, reason },
        }
    }
}

pub fn resolve_markdown_asset_target(doc_path: &str, raw_url: &str) -> AssetResolution {
    match resolve_audit_targets(doc_path, raw_url) {
        AuditTargetResolution::ExternalOrOther => AssetResolution::ExternalOrOther,
        AuditTargetResolution::Managed { primary, .. } => AssetResolution::Managed(primary),
        AuditTargetResolution::Ambiguous { raw, reason } => {
            AssetResolution::Ambiguous { raw, reason }
        }
    }
}

fn resolve_audit_targets(doc_path: &str, raw_url: &str) -> AuditTargetResolution {
    let trimmed = raw_url.trim();
    if trimmed.is_empty() {
        return AuditTargetResolution::ExternalOrOther;
    }
    if has_uri_scheme(trimmed) {
        let lower = trimmed.to_ascii_lowercase();
        if (lower.starts_with("phosmesh://audio/") || lower.starts_with("phosmesh://video/"))
            && lower.contains("assets/")
        {
            return AuditTargetResolution::Ambiguous {
                raw: trimmed.to_owned(),
                reason: "scheme wraps assets/ path".into(),
            };
        }
        return AuditTargetResolution::ExternalOrOther;
    }
    if trimmed.contains('\\') {
        return AuditTargetResolution::Ambiguous {
            raw: trimmed.to_owned(),
            reason: "relative link contains backslash".into(),
        };
    }
    let path_part = trimmed.split(['?', '#']).next().unwrap_or(trimmed);
    if !path_part.contains('%') {
        return normalize_single_target(doc_path, trimmed, path_part).into();
    }
    let Ok(decoded) = percent_decode(path_part) else {
        return AuditTargetResolution::Ambiguous {
            raw: trimmed.to_owned(),
            reason: "invalid percent encoding in link target".into(),
        };
    };
    if decoded.contains('\\') || decoded.chars().any(char::is_control) {
        return AuditTargetResolution::Ambiguous {
            raw: trimmed.to_owned(),
            reason: "decoded link target contains unsafe characters".into(),
        };
    }
    let decoded_res = normalize_single_target(doc_path, trimmed, &decoded);
    let literal_res = normalize_single_target(doc_path, trimmed, path_part);
    let mentions_assets = decoded.to_ascii_lowercase().contains("assets")
        || path_part.to_ascii_lowercase().contains("assets");
    if has_percent_navigation_injection(path_part, &decoded)
        && (mentions_assets
            || !matches!(decoded_res, AssetResolution::ExternalOrOther)
            || !matches!(literal_res, AssetResolution::ExternalOrOther))
    {
        return AuditTargetResolution::Ambiguous {
            raw: trimmed.to_owned(),
            reason: "percent-encoded separator or relative traversal near assets/".into(),
        };
    }
    match (decoded_res, literal_res) {
        (AssetResolution::ExternalOrOther, AssetResolution::ExternalOrOther) => {
            AuditTargetResolution::ExternalOrOther
        }
        (AssetResolution::Ambiguous { raw, reason }, _)
        | (_, AssetResolution::Ambiguous { raw, reason }) => {
            AuditTargetResolution::Ambiguous { raw, reason }
        }
        (AssetResolution::Managed(primary), AssetResolution::Managed(literal)) => {
            AuditTargetResolution::Managed {
                literal_fallback: (literal != primary).then_some(literal),
                primary,
            }
        }
        (AssetResolution::Managed(_), AssetResolution::ExternalOrOther)
        | (AssetResolution::ExternalOrOther, AssetResolution::Managed(_)) => {
            AuditTargetResolution::Ambiguous {
                raw: trimmed.to_owned(),
                reason: "percent encoding changes assets/ root resolution".into(),
            }
        }
    }
}

fn has_percent_navigation_injection(raw: &str, decoded: &str) -> bool {
    decoded.split('/').count() != raw.split('/').count()
        || raw
            .split('/')
            .zip(decoded.split('/'))
            .any(|(raw_seg, dec_seg)| matches!(dec_seg, "." | "..") && raw_seg != dec_seg)
}

fn normalize_single_target(doc_path: &str, trimmed: &str, candidate: &str) -> AssetResolution {
    if candidate.contains('\\') || candidate.chars().any(char::is_control) {
        return ambiguous(trimmed, "link target contains unsafe characters");
    }
    if candidate.starts_with('/') {
        return if candidate.to_ascii_lowercase().contains(ASSETS_DIR) {
            ambiguous(trimmed, "leading slash before assets path")
        } else {
            AssetResolution::ExternalOrOther
        };
    }
    let Ok(()) = validate_doc_path(doc_path) else {
        return ambiguous(trimmed, "invalid containing document path");
    };
    let mut stack: Vec<&str> = doc_path.rsplit_once('/').map_or(Vec::new(), |(dir, _)| {
        dir.split('/').filter(|s| !s.is_empty()).collect()
    });
    for segment in candidate.split('/') {
        match segment {
            "" | "." => {}
            ".." => {
                if stack.pop().is_none() {
                    return ambiguous(trimmed, "relative path escapes workspace root");
                }
            }
            other => stack.push(other),
        }
    }
    if stack.is_empty() {
        return AssetResolution::ExternalOrOther;
    }
    if stack[0].eq_ignore_ascii_case(ASSETS_DIR) {
        if stack[0] != ASSETS_DIR {
            return ambiguous(trimmed, "assets directory case mismatch");
        }
        let joined = stack.join("/");
        return match AssetPath::new(&joined) {
            Ok(asset) => AssetResolution::Managed(asset),
            Err(error) => ambiguous(trimmed, &error.to_string()),
        };
    }
    if stack.iter().any(|s| s.eq_ignore_ascii_case(ASSETS_DIR))
        || candidate.to_ascii_lowercase().contains("assets/")
    {
        ambiguous(trimmed, "nested or ambiguous assets path")
    } else {
        AssetResolution::ExternalOrOther
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct MediaReference {
    pub kind: MediaKind,
    pub label: String,
    pub raw_target: String,
    pub asset: Option<AssetPath>,
}

#[derive(Clone, Debug, PartialEq, Eq, Default)]
pub struct DocumentMediaAudit {
    pub managed: BTreeSet<AssetPath>,
    pub references: Vec<MediaReference>,
    pub ambiguous: Vec<(String, String)>,
}

struct PendingTarget {
    is_image: bool,
    raw_target: String,
    resolution: AuditTargetResolution,
    label: String,
}

pub fn extract_media_references(doc_path: &str, body: &str) -> Result<DocumentMediaAudit> {
    validate_doc_path(doc_path)?;
    let mut audit = DocumentMediaAudit::default();
    let mut reference_bytes = 0usize;
    let mut link_count = 0usize;
    let mut pending: Vec<PendingTarget> = Vec::new();
    let mut excluded_ranges: Vec<std::ops::Range<usize>> = Vec::new();
    let mut options = Options::empty();
    options.insert(Options::ENABLE_TABLES);
    options.insert(Options::ENABLE_TASKLISTS);

    let iter = Parser::new_ext(body, options).into_offset_iter();
    collect_reference_definitions(
        doc_path,
        body,
        options,
        iter.reference_definitions(),
        &mut audit,
    );

    for (event, range) in iter {
        match event {
            Event::Start(Tag::CodeBlock(_)) => {
                excluded_ranges.push(range);
            }
            Event::Start(Tag::Image {
                link_type,
                dest_url,
                title,
                ..
            }) => {
                document_links::check_reference_budget(
                    link_type,
                    &dest_url,
                    &title,
                    &mut reference_bytes,
                )?;
                record_raw_inline_target(
                    doc_path,
                    body,
                    link_type,
                    &range,
                    dest_url.as_ref(),
                    &mut audit,
                );
                excluded_ranges.push(range);
                let resolution = resolve_audit_targets(doc_path, &dest_url);
                pending.push(PendingTarget {
                    is_image: true,
                    raw_target: dest_url.to_string(),
                    resolution,
                    label: String::new(),
                });
            }
            Event::Start(Tag::Link {
                link_type,
                dest_url,
                title,
                ..
            }) => {
                document_links::check_reference_budget(
                    link_type,
                    &dest_url,
                    &title,
                    &mut reference_bytes,
                )?;
                record_raw_inline_target(
                    doc_path,
                    body,
                    link_type,
                    &range,
                    dest_url.as_ref(),
                    &mut audit,
                );
                excluded_ranges.push(range);
                let resolution = resolve_audit_targets(doc_path, &dest_url);
                pending.push(PendingTarget {
                    is_image: false,
                    raw_target: dest_url.to_string(),
                    resolution,
                    label: String::new(),
                });
            }
            Event::Text(text) => {
                if let Some(current) = pending.last_mut() {
                    current.label.push_str(&text);
                }
            }
            Event::Code(text) => {
                excluded_ranges.push(range);
                if let Some(current) = pending.last_mut() {
                    current.label.push_str(&text);
                }
            }
            Event::SoftBreak | Event::HardBreak => {
                if let Some(current) = pending.last_mut() {
                    current.label.push(' ');
                }
            }
            Event::End(TagEnd::Image | TagEnd::Link) => {
                if let Some(item) = pending.pop() {
                    record_parsed_target(item, &mut link_count, &mut audit)?;
                }
            }
            Event::Html(html) | Event::InlineHtml(html) => {
                let trimmed = html.trim();
                let is_block_marker = trimmed.starts_with("<!-- dian:block:")
                    && trimmed.ends_with("-->")
                    && trimmed
                        .strip_prefix("<!-- dian:block:")
                        .and_then(|s| s.strip_suffix(" -->"))
                        .is_some_and(|id| id.parse::<BlockId>().is_ok());
                if !is_block_marker && trimmed.to_ascii_lowercase().contains("assets/") {
                    audit.ambiguous.push((
                        trimmed.chars().take(128).collect(),
                        "raw HTML references assets/".into(),
                    ));
                }
            }
            _ => {}
        }
    }
    merge_ranges(&mut excluded_ranges);
    scan_unparsed_inline_media_targets(doc_path, body, &excluded_ranges, &mut audit);
    Ok(audit)
}

impl Document {
    pub fn media_audit(&self, doc_path: &str) -> Result<DocumentMediaAudit> {
        extract_media_references(doc_path, &self.body)
    }

    pub fn media_links(&self, doc_path: &str) -> Result<Vec<MediaReference>> {
        Ok(self.media_audit(doc_path)?.references)
    }
}

fn record_parsed_target(
    item: PendingTarget,
    link_count: &mut usize,
    audit: &mut DocumentMediaAudit,
) -> Result<()> {
    if *link_count >= MAX_DOCUMENT_LINKS {
        return Err(Error::LinkLimit(MAX_DOCUMENT_LINKS));
    }
    *link_count += 1;
    let label: String = item.label.trim().chars().take(256).collect();
    match item.resolution {
        AuditTargetResolution::Managed {
            primary,
            literal_fallback,
        } => {
            let kind = primary.kind().unwrap_or(if item.is_image {
                MediaKind::Image
            } else {
                classify_unstructured_media(&item.raw_target).unwrap_or(MediaKind::Audio)
            });
            if item.is_image || matches!(kind, MediaKind::Audio | MediaKind::Video) {
                audit.references.push(MediaReference {
                    kind,
                    label,
                    raw_target: item.raw_target,
                    asset: Some(primary.clone()),
                });
            }
            audit.managed.insert(primary);
            if let Some(fallback) = literal_fallback {
                audit.managed.insert(fallback);
            }
        }
        AuditTargetResolution::Ambiguous { raw, reason } => {
            audit.ambiguous.push((raw, reason));
        }
        AuditTargetResolution::ExternalOrOther => {
            if !item.is_image
                && let Some(kind) = classify_unstructured_media(&item.raw_target)
                && matches!(kind, MediaKind::Audio | MediaKind::Video)
            {
                audit.references.push(MediaReference {
                    kind,
                    label,
                    raw_target: item.raw_target,
                    asset: None,
                });
            }
        }
    }
    Ok(())
}

fn collect_reference_definitions(
    doc_path: &str,
    body: &str,
    options: Options,
    first_refdefs: &RefDefs<'_>,
    audit: &mut DocumentMediaAudit,
) {
    let mut spans = record_refdef_destinations(doc_path, body, first_refdefs, audit);
    if spans.is_empty() {
        return;
    }
    let mut remaining = body.to_owned();
    for _ in 0..MAX_SHADOWED_REFDEF_PASSES {
        if !strip_refdef_spans(&mut remaining, &mut spans) {
            return;
        }
        let next_parser = Parser::new_ext(&remaining, options);
        spans = record_refdef_destinations(
            doc_path,
            &remaining,
            next_parser.reference_definitions(),
            audit,
        );
        if spans.is_empty() {
            return;
        }
    }
    audit.ambiguous.push((
        "reference definitions".into(),
        "too many shadowed duplicate reference definitions".into(),
    ));
}

fn record_refdef_destinations(
    doc_path: &str,
    source: &str,
    refdefs: &RefDefs<'_>,
    audit: &mut DocumentMediaAudit,
) -> Vec<std::ops::Range<usize>> {
    let mut spans = Vec::new();
    for (_, link_def) in refdefs.iter() {
        spans.push(link_def.span.clone());
        record_audit_resolution(resolve_audit_targets(doc_path, &link_def.dest), audit);
        if let Some(raw_span) = source.get(link_def.span.clone())
            && let Some(raw_dest) = extract_raw_refdef_destination(raw_span)
            && raw_dest != link_def.dest.as_ref()
        {
            record_audit_resolution(resolve_audit_targets(doc_path, raw_dest), audit);
        }
    }
    spans
}

fn record_audit_resolution(resolution: AuditTargetResolution, audit: &mut DocumentMediaAudit) {
    match resolution {
        AuditTargetResolution::Managed {
            primary,
            literal_fallback,
        } => {
            audit.managed.insert(primary);
            if let Some(fallback) = literal_fallback {
                audit.managed.insert(fallback);
            }
        }
        AuditTargetResolution::Ambiguous { raw, reason } => {
            audit.ambiguous.push((raw, reason));
        }
        AuditTargetResolution::ExternalOrOther => {}
    }
}

fn extract_raw_inline_destination(inline_slice: &str) -> Option<&str> {
    let open_bracket = inline_slice.strip_prefix('!').map_or(0, |_| 1);
    let label_end = find_label_close(inline_slice, open_bracket)?;
    let rest = inline_slice.get(label_end + 1..)?.strip_prefix('(')?;
    let trimmed = rest.trim_start();
    if let Some(inner) = trimmed.strip_prefix('<') {
        let close_gt = find_unescaped_char(inner, b'>')?;
        return Some(&inner[..close_gt]);
    }
    let bytes = trimmed.as_bytes();
    let mut paren_depth = 0usize;
    let mut i = 0usize;
    while i < bytes.len() {
        match bytes[i] {
            b'\\' if i + 1 < bytes.len() => i += 2,
            b'(' => {
                paren_depth += 1;
                i += 1;
            }
            b')' => {
                if paren_depth == 0 {
                    return Some(&trimmed[..i]);
                }
                paren_depth -= 1;
                i += 1;
            }
            b if b.is_ascii_whitespace() => return Some(&trimmed[..i]),
            _ => i += 1,
        }
    }
    Some(trimmed)
}

fn extract_raw_refdef_destination(refdef_slice: &str) -> Option<&str> {
    let label_end = find_label_close(refdef_slice, 0)?;
    let after_colon = refdef_slice.get(label_end + 1..)?.strip_prefix(':')?;
    let trimmed = after_colon.trim_start();
    if let Some(inner) = trimmed.strip_prefix('<') {
        let close_gt = find_unescaped_char(inner, b'>')?;
        return Some(&inner[..close_gt]);
    }
    trimmed.split_whitespace().next()
}

fn find_label_close(slice: &str, open_bracket: usize) -> Option<usize> {
    let bytes = slice.as_bytes();
    if bytes.get(open_bracket) != Some(&b'[') {
        return None;
    }
    let mut depth = 1usize;
    let mut i = open_bracket + 1;
    while i < bytes.len() {
        match bytes[i] {
            b'\\' if i + 1 < bytes.len() => i += 2,
            b'[' => {
                depth += 1;
                i += 1;
            }
            b']' => {
                depth -= 1;
                if depth == 0 {
                    return Some(i);
                }
                i += 1;
            }
            _ => i += 1,
        }
    }
    None
}

fn find_unescaped_char(slice: &str, target: u8) -> Option<usize> {
    let bytes = slice.as_bytes();
    let mut i = 0usize;
    while i < bytes.len() {
        if bytes[i] == b'\\' && i + 1 < bytes.len() {
            i += 2;
            continue;
        }
        if bytes[i] == target {
            return Some(i);
        }
        i += 1;
    }
    None
}

fn merge_ranges(ranges: &mut Vec<std::ops::Range<usize>>) {
    if ranges.is_empty() {
        return;
    }
    ranges.sort_unstable_by(|a, b| a.start.cmp(&b.start).then_with(|| a.end.cmp(&b.end)));
    let mut write = 0usize;
    for i in 1..ranges.len() {
        if ranges[i].start <= ranges[write].end {
            ranges[write].end = ranges[write].end.max(ranges[i].end);
        } else {
            write += 1;
            ranges[write] = ranges[i].clone();
        }
    }
    ranges.truncate(write + 1);
}

fn overlaps_excluded(
    candidate: &std::ops::Range<usize>,
    excluded: &[std::ops::Range<usize>],
) -> bool {
    let idx = excluded.partition_point(|r| r.end <= candidate.start);
    excluded
        .get(idx)
        .is_some_and(|r| r.start < candidate.end && r.end > candidate.start)
}

fn record_raw_inline_target(
    doc_path: &str,
    body: &str,
    link_type: LinkType,
    range: &std::ops::Range<usize>,
    decoded_dest: &str,
    audit: &mut DocumentMediaAudit,
) {
    if matches!(link_type, LinkType::Inline)
        && let Some(raw_slice) = body.get(range.clone())
        && let Some(raw_dest) = extract_raw_inline_destination(raw_slice)
        && raw_dest != decoded_dest
    {
        record_audit_resolution(resolve_audit_targets(doc_path, raw_dest), audit);
    }
}

fn scan_unparsed_inline_media_targets(
    doc_path: &str,
    body: &str,
    excluded_ranges: &[std::ops::Range<usize>],
    audit: &mut DocumentMediaAudit,
) {
    let mut line_start = 0usize;
    for segment in body.split_inclusive('\n') {
        let line_len = segment.len();
        let line = segment.strip_suffix('\n').unwrap_or(segment);
        let line = line.strip_suffix('\r').unwrap_or(line);
        scan_line_unparsed_inline_targets(doc_path, line, line_start, excluded_ranges, audit);
        line_start += line_len;
    }
}

fn scan_line_unparsed_inline_targets(
    doc_path: &str,
    line: &str,
    line_start: usize,
    excluded_ranges: &[std::ops::Range<usize>],
    audit: &mut DocumentMediaAudit,
) {
    let bytes = line.as_bytes();
    let mut i = 0usize;
    while i < bytes.len() {
        if bytes[i] == b'\\' && i + 1 < bytes.len() {
            i += 2;
            continue;
        }
        if bytes[i] == b'['
            && let Some(label_end) = find_line_label_close(bytes, i)
            && bytes.get(label_end + 1) == Some(&b'(')
            && let Some(close_paren) = find_inline_paren_end(bytes, label_end + 1)
        {
            let abs_start = line_start + i;
            let abs_end = line_start + close_paren + 1;
            if !overlaps_excluded(&(abs_start..abs_end), excluded_ranges) {
                let raw_target = line[label_end + 2..close_paren].trim();
                if !raw_target.is_empty()
                    && !raw_target.starts_with('<')
                    && raw_target.chars().any(char::is_whitespace)
                {
                    record_audit_resolution(resolve_audit_targets(doc_path, raw_target), audit);
                }
                i = close_paren + 1;
                continue;
            }
        }
        i += 1;
    }
}

fn find_line_label_close(bytes: &[u8], open_bracket: usize) -> Option<usize> {
    let mut depth = 1usize;
    let mut i = open_bracket + 1;
    while i < bytes.len() {
        match bytes[i] {
            b'\\' if i + 1 < bytes.len() => i += 2,
            b'[' => {
                depth += 1;
                i += 1;
            }
            b']' => {
                depth -= 1;
                if depth == 0 {
                    return Some(i);
                }
                i += 1;
            }
            _ => i += 1,
        }
    }
    None
}

fn find_inline_paren_end(bytes: &[u8], open_paren: usize) -> Option<usize> {
    let mut depth = 1usize;
    let mut i = open_paren + 1;
    while i < bytes.len() {
        match bytes[i] {
            b'\\' if i + 1 < bytes.len() => i += 2,
            b'(' => {
                depth += 1;
                i += 1;
            }
            b')' => {
                depth -= 1;
                if depth == 0 {
                    return Some(i);
                }
                i += 1;
            }
            _ => i += 1,
        }
    }
    None
}

fn strip_refdef_spans(remaining: &mut String, spans: &mut Vec<std::ops::Range<usize>>) -> bool {
    spans.sort_unstable_by(|a, b| b.start.cmp(&a.start).then_with(|| b.end.cmp(&a.end)));
    let mut removed_any = false;
    let mut prev_start = usize::MAX;
    for span in spans.drain(..) {
        if span.start < span.end
            && span.end <= prev_start
            && span.end <= remaining.len()
            && remaining.is_char_boundary(span.start)
            && remaining.is_char_boundary(span.end)
        {
            prev_start = span.start;
            remaining.replace_range(span, "");
            removed_any = true;
        }
    }
    removed_any
}

fn validate_doc_path(doc_path: &str) -> Result<()> {
    if backup::validate_workspace_relative_path(doc_path, MAX_MEDIA_PATH_BYTES, MAX_BACKUP_DEPTH)
        .is_err()
    {
        return Err(Error::Document(format!(
            "invalid document path: {doc_path}"
        )));
    }
    Ok(())
}

fn ambiguous(raw: &str, reason: &str) -> AssetResolution {
    AssetResolution::Ambiguous {
        raw: raw.to_owned(),
        reason: reason.to_owned(),
    }
}

fn has_uri_scheme(url: &str) -> bool {
    let Some((scheme, _)) = url.split_once(':') else {
        return false;
    };
    let lower = scheme.to_ascii_lowercase();
    matches!(
        lower.as_str(),
        "http"
            | "https"
            | "mailto"
            | "tel"
            | "phosmesh"
            | "content"
            | "file"
            | "data"
            | "javascript"
    )
}

fn percent_decode(input: &str) -> std::result::Result<String, ()> {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' {
            if i + 2 >= bytes.len() {
                return Err(());
            }
            let hi = hex_nibble(bytes[i + 1]).ok_or(())?;
            let lo = hex_nibble(bytes[i + 2]).ok_or(())?;
            out.push((hi << 4) | lo);
            i += 3;
        } else {
            out.push(bytes[i]);
            i += 1;
        }
    }
    String::from_utf8(out).map_err(|_| ())
}

fn hex_nibble(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

fn is_image_ext(lower: &str) -> bool {
    [".webp", ".jpg", ".jpeg", ".png"]
        .iter()
        .any(|ext| lower.ends_with(ext))
}

fn is_audio_ext(lower: &str) -> bool {
    [".m4a", ".mp3", ".wav", ".ogg", ".aac", ".opus"]
        .iter()
        .any(|ext| lower.ends_with(ext))
}

fn classify_unstructured_media(url: &str) -> Option<MediaKind> {
    let bare = url
        .split(['?', '#'])
        .next()
        .unwrap_or(url)
        .to_ascii_lowercase();
    if bare.starts_with("phosmesh://audio/") || is_audio_ext(&bare) {
        Some(MediaKind::Audio)
    } else if bare.starts_with("phosmesh://video/")
        || bare.ends_with(".video.json")
        || [".mp4", ".mov", ".mkv", ".webm", ".m4v"]
            .iter()
            .any(|ext| bare.ends_with(ext))
    {
        Some(MediaKind::Video)
    } else {
        None
    }
}

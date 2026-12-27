//! Link projections never rewrite Markdown or guess a replacement for a missing identity.
use crate::{
    AssetResolution, BlockId, Document, Error, MediaKind, ModuleId, PaperExcerptPreview, Result,
    resolve_markdown_asset_target,
};
use pulldown_cmark::{Event, LinkType, Parser, Tag, TagEnd};
use serde::{Deserialize, Serialize};

mod paper_text;

pub const MAX_DOCUMENT_LINKS: usize = 10_000;
pub const MAX_REFERENCE_LINK_BYTES: usize = 65536;
pub const MAX_LINK_URL_BYTES: usize = 4096;
const INTERNAL_PREFIX: &str = "phosmesh://module/";
const PAPER_REGION_PREFIX: &str = "phosmesh-pdf-region-";
const PAPER_REGION_V1: &str = "phosmesh-pdf-region-v1:";
const PAPER_REGION_UNITS: u16 = 10_000;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(try_from = "PaperRegionFields")]
pub struct PaperRegion {
    left: u16,
    top: u16,
    right: u16,
    bottom: u16,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct PaperRegionFields {
    left: u16,
    top: u16,
    right: u16,
    bottom: u16,
}

impl TryFrom<PaperRegionFields> for PaperRegion {
    type Error = Error;

    fn try_from(fields: PaperRegionFields) -> Result<Self> {
        Self::new(fields.left, fields.top, fields.right, fields.bottom)
    }
}

impl PaperRegion {
    pub fn new(left: u16, top: u16, right: u16, bottom: u16) -> Result<Self> {
        if left >= right
            || top >= bottom
            || right > PAPER_REGION_UNITS
            || bottom > PAPER_REGION_UNITS
        {
            return Err(Error::Document("PDF 摘录位置超出页面或为空".into()));
        }
        Ok(Self {
            left,
            top,
            right,
            bottom,
        })
    }

    fn read_title(title: &str) -> Result<Option<Self>> {
        if !title.starts_with(PAPER_REGION_PREFIX) {
            return Ok(None);
        }
        let invalid = || Error::Document("PDF 摘录位置格式无效".into());
        let mut values = title
            .strip_prefix(PAPER_REGION_V1)
            .ok_or_else(invalid)?
            .split(',');
        let mut next = || {
            values
                .next()
                .and_then(|value| value.parse().ok())
                .ok_or_else(invalid)
        };
        let region = Self::new(next()?, next()?, next()?, next()?)?;
        if values.next().is_some() {
            return Err(invalid());
        }
        Ok(Some(region))
    }

    fn title(self) -> String {
        let Self {
            left,
            top,
            right,
            bottom,
        } = self;
        format!("{PAPER_REGION_V1}{left},{top},{right},{bottom}")
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum DocumentLinkTarget {
    Module {
        module: ModuleId,
        paragraph: Option<BlockId>,
    },
    Media {
        media_kind: MediaKind,
        target: String,
    },
    Pdf {
        path: String,
        page: u32,
        #[serde(skip_serializing_if = "Option::is_none")]
        region: Option<PaperRegion>,
    },
    External {
        url: String,
    },
    Unavailable {
        reason: String,
    },
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct DocumentLink {
    pub label: String,
    pub target: DocumentLinkTarget,
}

/// Checked identifiers plus escaped display text; existence is rechecked when navigating.
pub fn module_reference(module: ModuleId, title: &str, paragraph: Option<BlockId>) -> String {
    let mut label = String::new();
    for ch in title.chars().take(256) {
        if ch.is_ascii_punctuation() {
            label.push('\\');
        }
        label.push(if ch.is_control() { ' ' } else { ch });
    }
    let fragment = paragraph.map_or_else(String::new, |id| format!("#{id}"));
    format!("[{label}]({INTERNAL_PREFIX}{module}{fragment})")
}

impl Document {
    pub fn links(&self) -> Result<Vec<DocumentLink>> {
        self.links_with_path(None)
    }

    pub fn links_at(&self, doc_path: &str) -> Result<Vec<DocumentLink>> {
        self.links_with_path(Some(doc_path))
    }

    fn links_with_path(&self, doc_path: Option<&str>) -> Result<Vec<DocumentLink>> {
        let mut links = Vec::new();
        let mut current: Option<(DocumentLinkTarget, String)> = None;
        let mut reference_bytes = 0;
        for event in Parser::new(&self.body) {
            match event {
                Event::Start(Tag::Link {
                    link_type,
                    dest_url,
                    title,
                    ..
                }) => {
                    if current.is_some() {
                        return Err(Error::Document("nested link projection".into()));
                    }
                    reference_budget(link_type, &dest_url, &title, &mut reference_bytes)?;
                    current = Some((
                        link_target_for_doc(&dest_url, &title, doc_path),
                        String::new(),
                    ));
                }
                Event::Start(Tag::Image {
                    link_type,
                    dest_url,
                    title,
                    ..
                }) => reference_budget(link_type, &dest_url, &title, &mut reference_bytes)?,
                Event::Text(text) | Event::Code(text) => {
                    if let Some((_, label)) = &mut current {
                        label.push_str(&text);
                    }
                }
                Event::SoftBreak | Event::HardBreak => {
                    if let Some((_, label)) = &mut current {
                        label.push(' ');
                    }
                }
                Event::End(TagEnd::Link) => {
                    let (target, label) = current
                        .take()
                        .ok_or_else(|| Error::Document("unbalanced link projection".into()))?;
                    if links.len() >= MAX_DOCUMENT_LINKS {
                        return Err(Error::LinkLimit(MAX_DOCUMENT_LINKS));
                    }
                    links.push(DocumentLink {
                        label: label.chars().take(256).collect(),
                        target,
                    });
                }
                _ => {}
            }
        }
        Ok(links)
    }
}

fn unavailable(reason: &str) -> DocumentLinkTarget {
    DocumentLinkTarget::Unavailable {
        reason: reason.into(),
    }
}
pub(crate) fn check_reference_budget(
    kind: LinkType,
    url: &str,
    title: &str,
    used: &mut usize,
) -> Result<()> {
    reference_budget(kind, url, title, used)
}
fn reference_budget(kind: LinkType, url: &str, title: &str, used: &mut usize) -> Result<()> {
    // Stay below the pinned parser's minimum reference fuel so it cannot silently
    // turn remaining links/images into literal text after exhausting that fuel.
    if matches!(
        kind,
        LinkType::Reference
            | LinkType::ReferenceUnknown
            | LinkType::Collapsed
            | LinkType::CollapsedUnknown
            | LinkType::Shortcut
            | LinkType::ShortcutUnknown
    ) {
        *used = used
            .checked_add(url.len())
            .and_then(|n| n.checked_add(title.len()))
            .filter(|n| *n <= MAX_REFERENCE_LINK_BYTES)
            .ok_or(Error::LinkProjectionLimit(MAX_REFERENCE_LINK_BYTES))?;
    }
    Ok(())
}
fn link_target_for_doc(url: &str, title: &str, doc_path: Option<&str>) -> DocumentLinkTarget {
    if url.len() <= MAX_LINK_URL_BYTES
        && let Some(media) = managed_media_target(url, title, doc_path)
    {
        return media;
    }
    link_target(url)
}

fn managed_media_target(
    url: &str,
    title: &str,
    doc_path: Option<&str>,
) -> Option<DocumentLinkTarget> {
    let probe = doc_path.unwrap_or("root.md");
    let AssetResolution::Managed(asset) = resolve_markdown_asset_target(probe, url) else {
        return None;
    };
    if doc_path.is_none() && !url.trim().starts_with("assets/") {
        return None;
    }
    let kind = asset.kind()?;
    if kind == MediaKind::Pdf {
        let page = match url.split_once('#') {
            None => 1,
            Some((_, fragment)) => match fragment
                .strip_prefix("page=")
                .and_then(|p| p.parse::<u32>().ok())
                .filter(|p| *p > 0 && *p <= i32::MAX as u32)
            {
                Some(page) => page,
                None => return Some(unavailable("PDF 页码无效")),
            },
        };
        let region = match PaperRegion::read_title(title) {
            Ok(region) => region,
            Err(error) => return Some(unavailable(&error.to_string())),
        };
        return Some(DocumentLinkTarget::Pdf {
            path: asset.as_str().into(),
            page,
            region,
        });
    }
    if matches!(kind, MediaKind::Audio | MediaKind::Video) {
        Some(DocumentLinkTarget::Media {
            media_kind: kind,
            target: asset.as_str().to_owned(),
        })
    } else {
        None
    }
}

fn link_target(url: &str) -> DocumentLinkTarget {
    if url.len() > MAX_LINK_URL_BYTES {
        return unavailable("链接地址超过4096字节；原始Markdown已保留");
    }
    if let Some(identity) = url.strip_prefix(INTERNAL_PREFIX) {
        let (module, paragraph) = identity
            .split_once('#')
            .map_or((identity, None), |(m, p)| (m, Some(p)));
        let Ok(module) = module.parse() else {
            return unavailable("内部链接的模块身份无效");
        };
        let paragraph = match paragraph.map(str::parse).transpose() {
            Ok(id) => id,
            Err(_) => return unavailable("内部链接的段落身份无效"),
        };
        return DocumentLinkTarget::Module { module, paragraph };
    }
    if let Some((scheme, rest)) = url.split_once("://")
        && (scheme.eq_ignore_ascii_case("https") || scheme.eq_ignore_ascii_case("http"))
    {
        let authority = rest.split(['/', '?', '#']).next().unwrap_or("");
        if !authority.is_empty() && !url.chars().any(|c| c.is_control() || c.is_whitespace()) {
            return DocumentLinkTarget::External { url: url.into() };
        }
        return unavailable("外部链接缺少地址或包含无效空白");
    }
    unavailable("此链接需要http、https或Phosmesh模块地址；原始Markdown已保留")
}

/// Recognizes exactly one Markdown link on the line, preserving escaped title text.
fn standalone_link(line: &str, path: Option<&str>) -> Option<DocumentLink> {
    if line.len() > MAX_LINK_URL_BYTES * 2 {
        return None;
    }
    let mut events = Parser::new(line);
    if !matches!(events.next(), Some(Event::Start(Tag::Paragraph))) {
        return None;
    }
    let Event::Start(Tag::Link {
        dest_url, title, ..
    }) = events.next()?
    else {
        return None;
    };
    let mut label = String::new();
    loop {
        match events.next()? {
            Event::Text(text) => label.push_str(&text),
            Event::End(TagEnd::Link) => break,
            _ => return None,
        }
    }
    if !matches!(events.next(), Some(Event::End(TagEnd::Paragraph))) || events.next().is_some() {
        return None;
    }
    Some(DocumentLink {
        label: label.chars().take(256).collect(),
        target: link_target_for_doc(&dest_url, &title, path),
    })
}

impl Document {
    pub fn card_link_at(&self, path: &str) -> Option<DocumentLink> {
        let body = self.body.trim();
        let line = body.lines().last()?;
        let link = standalone_link(line, Some(path))?;
        match link.target {
            DocumentLinkTarget::Pdf { .. } => Some(link),
            DocumentLinkTarget::Module { .. } | DocumentLinkTarget::External { .. }
                if line == body =>
            {
                Some(link)
            }
            _ => None,
        }
    }

    pub fn paper_excerpt_preview(
        &self,
        path: &str,
        link: &DocumentLink,
    ) -> Option<PaperExcerptPreview> {
        let DocumentLinkTarget::Pdf { region, .. } = &link.target else {
            return None;
        };
        let (excerpt, _) = self.body.trim().rsplit_once('\n')?;
        let excerpt = excerpt.trim_end();
        if is_paper_excerpt_image(excerpt, path) {
            Some(PaperExcerptPreview::Image)
        } else if region.is_some() || excerpt.lines().all(|line| line.starts_with("> ")) {
            Some(PaperExcerptPreview::Text(crate::preview::text_preview(
                excerpt,
            )))
        } else {
            None
        }
    }
}

fn is_paper_excerpt_image(body: &str, path: &str) -> bool {
    if !body.starts_with("![摘图](") {
        return false;
    }
    let mut events = Parser::new(body);
    let (Some(Event::Start(Tag::Paragraph)), Some(Event::Start(Tag::Image { dest_url, .. }))) =
        (events.next(), events.next())
    else {
        return false;
    };
    matches!(
        resolve_markdown_asset_target(path, &dest_url),
        AssetResolution::Managed(asset) if asset.kind() == Some(MediaKind::Image)
    ) && matches!(events.next(), Some(Event::Text(label)) if label.as_ref() == "摘图")
        && matches!(events.next(), Some(Event::End(TagEnd::Image)))
        && matches!(events.next(), Some(Event::End(TagEnd::Paragraph)))
        && events.next().is_none()
}

/// Accept a copied module reference or a single external/module URI.
pub fn prepare_link_card(input: &str) -> Result<(String, String)> {
    let input = input.trim();
    if input.len() > MAX_LINK_URL_BYTES * 2 || input.chars().any(char::is_control) {
        return Err(Error::Document("链接格式或长度无效".into()));
    }
    let link = standalone_link(input, None).unwrap_or_else(|| DocumentLink {
        label: input.chars().take(128).collect(),
        target: link_target(input),
    });
    let title = link.label;
    let markdown = match link.target {
        DocumentLinkTarget::Module { module, paragraph } => {
            module_reference(module, &title, paragraph)
        }
        DocumentLinkTarget::External { url } if !url.contains(['<', '>', '\\']) => {
            let escaped = title
                .chars()
                .flat_map(|c| {
                    (c.is_ascii_punctuation())
                        .then_some('\\')
                        .into_iter()
                        .chain([c])
                })
                .collect::<String>();
            // Keep the destination literal even when it contains a CommonMark entity.
            format!("[{escaped}](<{}>)", url.replace('&', "&amp;"))
        }
        _ => return Err(Error::Document("请粘贴模块链接或 http(s) 网址".into())),
    };
    Ok((title, markdown))
}

pub fn paper_card_body(
    paper: &str,
    page: u32,
    name: &str,
    text: &str,
    image: Option<&str>,
    region: Option<PaperRegion>,
) -> Result<String> {
    let paper = crate::AssetPath::new(paper)?;
    if paper.kind() != Some(MediaKind::Pdf)
        || page == 0
        || page > i32::MAX as u32
        || name.trim().is_empty()
        || (image.is_some() && !text.is_empty())
    {
        return Err(Error::Document("invalid PDF excerpt source".into()));
    }
    let url = format!("{}#page={page}", paper.as_str());
    let mut source = crate::format_media_markdown(MediaKind::Pdf, name, &url);
    if let Some(region) = region {
        if text.trim().is_empty() && image.is_none() {
            return Err(Error::Document("PDF 摘录位置缺少摘录内容".into()));
        }
        source.insert_str(source.len() - 1, &format!(" \"{}\"", region.title()));
    }
    if let Some(image) = image {
        let path = crate::AssetPath::new(image)?;
        if path.kind() != Some(MediaKind::Image) {
            return Err(Error::Document("invalid excerpt image".into()));
        }
        return Ok(format!(
            "{}\n\n{source}",
            crate::format_media_markdown(MediaKind::Image, "摘图", path.as_str())
        ));
    }
    if text.is_empty() {
        return Ok(source);
    }
    if text.len() > 65536 {
        return Err(Error::Limit(65536));
    }
    let text = paper_text::join_wrapped_lines(text);
    if text.trim().is_empty() {
        return Err(Error::Document("PDF 摘录没有可保存的文字".into()));
    }
    let mut body = String::new();
    for line in text.lines() {
        body.push_str("> ");
        for ch in line.chars() {
            if ch.is_ascii_punctuation() {
                body.push('\\');
            }
            body.push(ch);
        }
        body.push('\n');
    }
    Ok(format!("{body}\n{source}"))
}

/// Keep the descriptor link intact for media auditing and rebinding.
pub fn video_note(
    path: &crate::AssetPath,
    descriptor: &crate::VideoDescriptor,
    expected_uri: &str,
    start_ms: u64,
    end_ms: Option<u64>,
    thought: &str,
) -> Result<(String, String)> {
    descriptor.validate()?;
    if !path.is_video_descriptor() || descriptor.uri != expected_uri {
        return Err(Error::Document("视频来源已变化，请重新打开".into()));
    }
    if end_ms.is_some_and(|end| end <= start_ms)
        || descriptor
            .duration_ms
            .is_some_and(|duration| end_ms.unwrap_or(start_ms) > duration)
    {
        return Err(Error::Document("视频标记超出范围".into()));
    }
    if thought.len() > MAX_REFERENCE_LINK_BYTES {
        return Err(Error::Limit(MAX_REFERENCE_LINK_BYTES));
    }
    let stamp = |ms: u64| {
        format!(
            "{:02}:{:02}:{:02}.{:03}",
            ms / 3600000,
            ms / 60000 % 60,
            ms / 1000 % 60,
            ms % 1000
        )
    };
    let mut range = stamp(start_ms);
    if let Some(end) = end_ms {
        range.push_str(&format!(" – {}", stamp(end)));
    }
    let name = descriptor.display_name.trim();
    let label = if name.is_empty() { "视频" } else { name };
    let source = crate::format_media_markdown(MediaKind::Video, label, path.as_str());
    let mut body = format!("{source}\n\n{range}");
    if !thought.trim().is_empty() {
        body.push_str("\n\n");
        body.push_str(thought);
    }
    Ok((
        format!("{} · {range}", label.chars().take(48).collect::<String>()),
        body,
    ))
}

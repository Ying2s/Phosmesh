use crate::Document;
use pulldown_cmark::{Event, Options, Parser, Tag, TagEnd};
use serde::Serialize;
use std::collections::BTreeSet;
pub const MAX_PREVIEW_SCALARS: usize = 1024;
pub const MAX_PREVIEW_BATCH_BYTES: usize = 512 * 1024;
pub const MAX_CARD_PREVIEW_BLOCKS: usize = 8;
pub const MAX_CARD_BLOCK_SCALARS: usize = 240;
pub const MAX_CARD_SPANS_PER_BLOCK: usize = 16;
pub const MAX_CARD_MEDIA_ITEMS: usize = 4;
pub const MAX_CARD_MEDIA_LABEL_SCALARS: usize = 256;

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct TextPreview {
    pub text: String,
    pub truncated: bool,
}

pub enum PaperExcerptPreview {
    Text(TextPreview),
    Image,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize)]
pub struct CardInlineSpan {
    pub text: String,
    pub bold: bool,
    pub code: bool,
    #[serde(skip_serializing_if = "is_false")]
    pub italic: bool,
    #[serde(skip_serializing_if = "is_false")]
    pub underline: bool,
    #[serde(skip_serializing_if = "is_false")]
    pub strikethrough: bool,
}

fn is_false(value: &bool) -> bool {
    !value
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum CardPreviewBlock {
    Heading {
        level: u8,
        spans: Vec<CardInlineSpan>,
    },
    Paragraph {
        spans: Vec<CardInlineSpan>,
    },
    Quote {
        spans: Vec<CardInlineSpan>,
    },
    Todo {
        checked: bool,
        spans: Vec<CardInlineSpan>,
    },
    ListItem {
        spans: Vec<CardInlineSpan>,
    },
}

#[derive(Clone, Debug, PartialEq, Eq, Default, Serialize)]
pub struct CardMediaSummary {
    pub image_count: usize,
    pub audio_count: usize,
    pub video_count: usize,
    pub thumbnails: Vec<String>,
    pub audio_labels: Vec<String>,
    pub audio_targets: Vec<String>,
    pub video_labels: Vec<String>,
    pub video_targets: Vec<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub video_start_ms: Option<u64>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct CardPreview {
    pub blocks: Vec<CardPreviewBlock>,
    pub media: CardMediaSummary,
    pub truncated: bool,
}

impl Document {
    /// Read-only plain text projection, with no editor or Markdown rewrite.
    pub fn text_preview(&self) -> TextPreview {
        text_preview(&self.body)
    }

    /// Read-only structured card projection for canvas cards with explicit budgets.
    pub fn card_preview(&self) -> CardPreview {
        self.card_preview_with_path(None)
    }

    /// Read-only structured card projection that also resolves relative managed media paths.
    pub fn card_preview_at(&self, doc_path: &str) -> CardPreview {
        self.card_preview_with_path(Some(doc_path))
    }

    fn card_preview_with_path(&self, doc_path: Option<&str>) -> CardPreview {
        let options =
            Options::ENABLE_TABLES | Options::ENABLE_TASKLISTS | Options::ENABLE_STRIKETHROUGH;
        let underlines = paired_underlines(&self.body, options);
        let mut builder = CardPreviewBuilder {
            doc_path,
            ..Default::default()
        };
        for (event, range) in Parser::new_ext(&self.body, options).into_offset_iter() {
            if underlines.contains(&range.start)
                && let Event::InlineHtml(ref value) = event
            {
                if value.as_ref() == "<u>" {
                    builder.underline_depth += 1;
                } else {
                    builder.underline_depth = builder.underline_depth.saturating_sub(1);
                }
            } else {
                builder.consume(event);
            }
        }
        let mut card = builder.finish();
        if let Some(target) = card.media.video_targets.first() {
            card.media.video_start_ms = video_note_start(&self.body, target);
        }
        card
    }
}

// Read the standalone source + timestamp emitted by video_note, including older notes.
fn video_note_start(body: &str, target: &str) -> Option<u64> {
    let mut lines = body.lines();
    let source = lines.next()?;
    if !source.starts_with('[')
        || !source.ends_with(&format!("]({target})"))
        || !lines.next()?.is_empty()
    {
        return None;
    }
    let range = lines.next()?;
    let (start, end) = range
        .split_once(" – ")
        .map_or((range, None), |(s, e)| (s, Some(e)));
    let start = parse_video_stamp(start)?;
    if let Some(end) = end
        && parse_video_stamp(end)? <= start
    {
        return None;
    }
    Some(start)
}

fn parse_video_stamp(value: &str) -> Option<u64> {
    let (hours, rest) = value.split_once(':')?;
    let (minutes, rest) = rest.split_once(':')?;
    let (seconds, millis) = rest.split_once('.')?;
    if hours.len() < 2
        || minutes.len() != 2
        || seconds.len() != 2
        || millis.len() != 3
        || ![hours, minutes, seconds, millis]
            .iter()
            .all(|part| part.bytes().all(|b| b.is_ascii_digit()))
    {
        return None;
    }
    let m = minutes.parse::<u64>().ok()?;
    let s = seconds.parse::<u64>().ok()?;
    if m >= 60 || s >= 60 {
        return None;
    }
    hours
        .parse::<u64>()
        .ok()?
        .checked_mul(3_600_000)?
        .checked_add(m * 60_000 + s * 1000 + millis.parse::<u64>().ok()?)
        .filter(|ms| *ms <= i64::MAX as u64)
}

pub(crate) fn text_preview(body: &str) -> TextPreview {
    let mut text = String::new();
    let mut count = 0;
    let mut hidden = 0usize;
    for event in Parser::new_ext(body, Options::ENABLE_TABLES) {
        match event {
            Event::Start(Tag::Image { .. } | Tag::Table(_)) => {
                hidden += 1;
                continue;
            }
            Event::End(TagEnd::Image | TagEnd::Table) => {
                hidden = hidden.saturating_sub(1);
                continue;
            }
            _ if hidden > 0 => continue,
            _ => {}
        }
        let value = match event {
            Event::Text(value) | Event::Code(value) => value.to_string(),
            Event::SoftBreak
            | Event::HardBreak
            | Event::End(TagEnd::Paragraph | TagEnd::Heading(_) | TagEnd::Item) => "\n".into(),
            _ => continue,
        };
        for ch in value.chars() {
            if count == MAX_PREVIEW_SCALARS {
                if ch.is_whitespace() {
                    continue;
                }
                return TextPreview {
                    text,
                    truncated: true,
                };
            }
            text.push(ch);
            count += 1;
        }
    }
    TextPreview {
        text,
        truncated: false,
    }
}

// Match the editor's underline markup within an inline block. Escapes and code are
// already distinguished by the Markdown parser, and unmatched tags apply no style.
fn paired_underlines(body: &str, options: Options) -> BTreeSet<usize> {
    let mut paired = BTreeSet::new();
    if !body.contains("<u>") || !body.contains("</u>") {
        return paired;
    }
    let mut pending = Vec::new();
    let mut images = 0usize;
    for (event, range) in Parser::new_ext(body, options).into_offset_iter() {
        match event {
            Event::Start(Tag::Image { .. }) => images += 1,
            Event::End(TagEnd::Image) => images = images.saturating_sub(1),
            _ if images > 0 => {}
            Event::InlineHtml(value) if value.as_ref() == "<u>" => pending.push(range.start),
            Event::InlineHtml(value) if value.as_ref() == "</u>" => {
                if let Some(open) = pending.pop() {
                    paired.extend([open, range.start]);
                }
            }
            Event::End(
                TagEnd::Paragraph | TagEnd::Heading(_) | TagEnd::Item | TagEnd::TableCell,
            )
            | Event::Start(Tag::CodeBlock(_) | Tag::Item | Tag::Paragraph | Tag::Heading { .. }) => {
                pending.clear();
            }
            _ => {}
        }
    }
    paired
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum ActiveBlockKind {
    Heading(u8),
    Paragraph,
    Quote,
    Todo(bool),
    ListItem,
}

struct ActiveBlock {
    kind: ActiveBlockKind,
    spans: Vec<CardInlineSpan>,
    scalars: usize,
    clipped: bool,
}

#[derive(Default)]
struct CardPreviewBuilder<'a> {
    doc_path: Option<&'a str>,
    blocks: Vec<CardPreviewBlock>,
    media: CardMediaSummary,
    current: Option<ActiveBlock>,
    hidden: usize,
    quote_depth: usize,
    item_depth: usize,
    bold_depth: usize,
    italic_depth: usize,
    underline_depth: usize,
    strikethrough_depth: usize,
    code_block: bool,
    audio_link: Option<(String, String, String)>,
    video_link: Option<(String, String, String)>,
    total_scalars: usize,
    truncated: bool,
}

impl CardPreviewBuilder<'_> {
    fn consume(&mut self, event: Event<'_>) {
        match event {
            Event::Start(tag) => self.on_start(tag),
            Event::End(tag) => self.on_end(tag),
            _ if self.hidden > 0 => {}
            Event::TaskListMarker(checked) => {
                if let Some(block) = self.current.as_mut()
                    && block.kind == ActiveBlockKind::ListItem
                {
                    block.kind = ActiveBlockKind::Todo(checked);
                }
            }
            Event::Text(value) => {
                if let Some((_, _, label)) = self.audio_link.as_mut() {
                    label.push_str(&value);
                } else if let Some((_, _, label)) = self.video_link.as_mut() {
                    label.push_str(&value);
                } else {
                    self.push_text(&value, self.code_block);
                }
            }
            Event::Code(value) => {
                if let Some((_, _, label)) = self.audio_link.as_mut() {
                    label.push_str(&value);
                } else if let Some((_, _, label)) = self.video_link.as_mut() {
                    label.push_str(&value);
                } else {
                    self.push_text(&value, true);
                }
            }
            Event::SoftBreak | Event::HardBreak
                if self.audio_link.is_none() && self.video_link.is_none() =>
            {
                self.push_text("\n", self.code_block);
            }
            _ => {}
        }
    }

    fn on_start(&mut self, tag: Tag<'_>) {
        if self.hidden > 0 {
            if matches!(tag, Tag::Image { .. } | Tag::Table(_)) {
                self.hidden += 1;
            }
            return;
        }
        match tag {
            Tag::Table(_) => {
                self.flush_current();
                self.hidden += 1;
            }
            Tag::Image { dest_url, .. } => {
                self.media.image_count += 1;
                if self.media.thumbnails.len() < MAX_CARD_MEDIA_ITEMS {
                    let target = resolve_card_target(self.doc_path, &dest_url);
                    self.media
                        .thumbnails
                        .push(bound_scalars(&target, MAX_CARD_MEDIA_LABEL_SCALARS));
                }
                self.hidden += 1;
            }
            Tag::Heading { level, .. } => {
                self.start_block(ActiveBlockKind::Heading(level as u8));
            }
            Tag::BlockQuote(_) => {
                self.quote_depth += 1;
                if self.current.is_none() {
                    self.start_block(ActiveBlockKind::Quote);
                }
            }
            Tag::Item => {
                self.item_depth += 1;
                if self.quote_depth == 0 {
                    self.start_block(ActiveBlockKind::ListItem);
                }
            }
            Tag::Paragraph => {
                if self.quote_depth == 0 && self.item_depth == 0 {
                    self.start_block(ActiveBlockKind::Paragraph);
                }
            }
            Tag::CodeBlock(_) => {
                self.code_block = true;
                if self.current.is_none() {
                    self.start_block(ActiveBlockKind::Paragraph);
                }
            }
            Tag::Strong => self.bold_depth += 1,
            Tag::Emphasis => self.italic_depth += 1,
            Tag::Strikethrough => self.strikethrough_depth += 1,
            Tag::Link { dest_url, .. } => {
                let kind = classify_media_link(&dest_url);
                match kind {
                    MediaLinkKind::Audio => {
                        self.media.audio_count += 1;
                        let target = resolve_card_target(self.doc_path, &dest_url);
                        let fallback = fallback_media_label(&dest_url, "语音片段");
                        self.audio_link = Some((
                            fallback,
                            bound_scalars(&target, MAX_CARD_MEDIA_LABEL_SCALARS),
                            String::new(),
                        ));
                    }
                    MediaLinkKind::Video => {
                        self.media.video_count += 1;
                        let target = resolve_card_target(self.doc_path, &dest_url);
                        let fallback = fallback_media_label(&dest_url, "视频片段");
                        self.video_link = Some((
                            fallback,
                            bound_scalars(&target, MAX_CARD_MEDIA_LABEL_SCALARS),
                            String::new(),
                        ));
                    }
                    MediaLinkKind::None => {}
                }
            }
            _ => {}
        }
    }

    fn on_end(&mut self, tag: TagEnd) {
        if self.hidden > 0 {
            if matches!(tag, TagEnd::Image | TagEnd::Table) {
                self.hidden = self.hidden.saturating_sub(1);
            }
            return;
        }
        match tag {
            TagEnd::Heading(_) => self.flush_current(),
            TagEnd::BlockQuote(_) => {
                self.quote_depth = self.quote_depth.saturating_sub(1);
                if self.quote_depth == 0 {
                    self.flush_current();
                }
            }
            TagEnd::Item => {
                self.item_depth = self.item_depth.saturating_sub(1);
                if self.quote_depth == 0 {
                    self.flush_current();
                }
            }
            TagEnd::Paragraph => {
                if self.quote_depth == 0 && self.item_depth == 0 {
                    self.flush_current();
                } else {
                    self.push_text("\n", false);
                }
            }
            TagEnd::CodeBlock => {
                self.code_block = false;
                if self.quote_depth == 0 && self.item_depth == 0 {
                    self.flush_current();
                }
            }
            TagEnd::Strong => self.bold_depth = self.bold_depth.saturating_sub(1),
            TagEnd::Emphasis => self.italic_depth = self.italic_depth.saturating_sub(1),
            TagEnd::Strikethrough => {
                self.strikethrough_depth = self.strikethrough_depth.saturating_sub(1);
            }
            TagEnd::Link => {
                if let Some((fallback, target, collected)) = self.audio_link.take()
                    && self.media.audio_labels.len() < MAX_CARD_MEDIA_ITEMS
                {
                    let trimmed = collected.trim();
                    let label = if trimmed.is_empty() {
                        &fallback
                    } else {
                        trimmed
                    };
                    self.media
                        .audio_labels
                        .push(bound_scalars(label, MAX_CARD_MEDIA_LABEL_SCALARS));
                    self.media.audio_targets.push(target);
                }
                if let Some((fallback, target, collected)) = self.video_link.take()
                    && self.media.video_labels.len() < MAX_CARD_MEDIA_ITEMS
                {
                    let trimmed = collected.trim();
                    let label = if trimmed.is_empty() {
                        &fallback
                    } else {
                        trimmed
                    };
                    self.media
                        .video_labels
                        .push(bound_scalars(label, MAX_CARD_MEDIA_LABEL_SCALARS));
                    self.media.video_targets.push(target);
                }
            }
            _ => {}
        }
    }

    fn start_block(&mut self, kind: ActiveBlockKind) {
        self.flush_current();
        if self.blocks.len() < MAX_CARD_PREVIEW_BLOCKS && self.total_scalars < MAX_PREVIEW_SCALARS {
            self.current = Some(ActiveBlock {
                kind,
                spans: Vec::new(),
                scalars: 0,
                clipped: false,
            });
        }
    }

    fn push_text(&mut self, value: &str, code: bool) {
        let Some(block) = self.current.as_mut() else {
            if (self.blocks.len() >= MAX_CARD_PREVIEW_BLOCKS
                || self.total_scalars >= MAX_PREVIEW_SCALARS)
                && value.chars().any(|ch| !ch.is_whitespace())
            {
                self.truncated = true;
            }
            return;
        };
        let mut buf = String::new();
        for ch in value.chars() {
            if self.total_scalars >= MAX_PREVIEW_SCALARS || block.scalars >= MAX_CARD_BLOCK_SCALARS
            {
                if !ch.is_whitespace() {
                    block.clipped = true;
                    self.truncated = true;
                }
                continue;
            }
            if block.spans.is_empty() && ch == '\n' {
                continue;
            }
            buf.push(ch);
            block.scalars += 1;
            self.total_scalars += 1;
        }
        if !buf.is_empty() {
            let span = CardInlineSpan {
                text: buf,
                bold: self.bold_depth > 0,
                code,
                italic: self.italic_depth > 0,
                underline: self.underline_depth > 0,
                strikethrough: self.strikethrough_depth > 0,
            };
            append_span(&mut block.spans, span, &mut self.truncated);
        }
    }

    fn flush_current(&mut self) {
        let Some(mut block) = self.current.take() else {
            return;
        };
        while block.spans.last().is_some_and(|s| s.text.trim().is_empty()) {
            block.spans.pop();
        }
        if let Some(last) = block.spans.last_mut() {
            let trimmed = last.text.trim_end_matches('\n').to_owned();
            last.text = trimmed;
        }
        let has_content = block.spans.iter().any(|s| !s.text.is_empty());
        if !has_content && !matches!(block.kind, ActiveBlockKind::Todo(_)) {
            return;
        }
        if block.clipped {
            block.spans.push(CardInlineSpan {
                text: "…".into(),
                ..CardInlineSpan::default()
            });
        }
        self.blocks.push(match block.kind {
            ActiveBlockKind::Heading(level) => CardPreviewBlock::Heading {
                level,
                spans: block.spans,
            },
            ActiveBlockKind::Paragraph => CardPreviewBlock::Paragraph { spans: block.spans },
            ActiveBlockKind::Quote => CardPreviewBlock::Quote { spans: block.spans },
            ActiveBlockKind::Todo(checked) => CardPreviewBlock::Todo {
                checked,
                spans: block.spans,
            },
            ActiveBlockKind::ListItem => CardPreviewBlock::ListItem { spans: block.spans },
        });
    }

    fn finish(mut self) -> CardPreview {
        self.flush_current();
        CardPreview {
            blocks: self.blocks,
            media: self.media,
            truncated: self.truncated,
        }
    }
}

fn append_span(spans: &mut Vec<CardInlineSpan>, span: CardInlineSpan, truncated: &mut bool) {
    if let Some(last) = spans.last_mut()
        && last.bold == span.bold
        && last.code == span.code
        && last.italic == span.italic
        && last.underline == span.underline
        && last.strikethrough == span.strikethrough
    {
        last.text.push_str(&span.text);
        return;
    }
    if spans.len() < MAX_CARD_SPANS_PER_BLOCK {
        spans.push(span);
    } else if span.text.chars().any(|ch| !ch.is_whitespace()) {
        *truncated = true;
    }
}

#[derive(Clone, Copy)]
enum MediaLinkKind {
    None,
    Audio,
    Video,
}

fn classify_media_link(url: &str) -> MediaLinkKind {
    let bare = url
        .split(['?', '#'])
        .next()
        .unwrap_or(url)
        .to_ascii_lowercase();
    if bare.starts_with("phosmesh://audio/")
        || [".m4a", ".mp3", ".wav", ".ogg", ".aac", ".opus"]
            .iter()
            .any(|ext| bare.ends_with(ext))
    {
        MediaLinkKind::Audio
    } else if bare.starts_with("phosmesh://video/")
        || bare.ends_with(".video.json")
        || [".mp4", ".mov", ".mkv", ".webm", ".m4v"]
            .iter()
            .any(|ext| bare.ends_with(ext))
    {
        MediaLinkKind::Video
    } else {
        MediaLinkKind::None
    }
}

fn resolve_card_target(doc_path: Option<&str>, url: &str) -> String {
    if let Some(path) = doc_path
        && let crate::AssetResolution::Managed(asset) =
            crate::resolve_markdown_asset_target(path, url)
    {
        return asset.as_str().to_owned();
    }
    url.to_owned()
}

fn fallback_media_label(url: &str, default_label: &str) -> String {
    let bare = url.split(['?', '#']).next().unwrap_or(url);
    let tail = bare.rsplit('/').next().unwrap_or(bare);
    if tail.is_empty() {
        default_label.into()
    } else {
        tail.to_owned()
    }
}

fn bound_scalars(input: &str, max_scalars: usize) -> String {
    input.chars().take(max_scalars).collect()
}

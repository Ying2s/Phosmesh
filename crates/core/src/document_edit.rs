use crate::{BlockId, Color, Document, Error, Result};
use serde::{Deserialize, Serialize};

const MARKER_PREFIX: &str = "<!-- dian:block:";

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct QuickBodySegment {
    pub id: BlockId,
    pub prefix: String,
    pub text: String,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum QuickBodyEditability {
    FullBody,
    MarkedSegments {
        segments: Vec<QuickBodySegment>,
        suffix: String,
    },
    Unsupported {
        reason: String,
    },
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct QuickSegmentPatch {
    pub id: BlockId,
    pub text: String,
}

impl Document {
    /// Classifies whether the document body can be edited as a single plain field,
    /// verbatim-spliced top-level block segments, or must stay read-only outside the full editor.
    pub fn quick_body_plan(&self) -> Result<QuickBodyEditability> {
        let paragraphs = self.paragraphs()?;
        let raw_count = self.body.matches(MARKER_PREFIX).count();
        if raw_count != paragraphs.len() {
            return Ok(QuickBodyEditability::Unsupported {
                reason: "正文包含非顶层或嵌套区块标记，请在完整编辑器中处理正文".into(),
            });
        }
        if paragraphs.is_empty() {
            return Ok(QuickBodyEditability::FullBody);
        }
        let mut segments = Vec::with_capacity(paragraphs.len());
        let mut cursor = 0usize;
        for (index, paragraph) in paragraphs.iter().enumerate() {
            let header = &self.body[cursor..paragraph.source.start];
            let rel_start = header
                .rfind(MARKER_PREFIX)
                .ok_or_else(|| Error::Document("missing block marker before paragraph".into()))?;
            let marker_abs = cursor + rel_start;
            if index == 0 && !self.body[..marker_abs].trim().is_empty() {
                return Ok(QuickBodyEditability::Unsupported {
                    reason: "首条区块标记前存在未标记正文，请在完整编辑器中处理正文".into(),
                });
            }
            let Some(seg_start) =
                marker_segment_start(&self.body, marker_abs, paragraph.source.end)
            else {
                return Ok(QuickBodyEditability::Unsupported {
                    reason: "区块标记与正文位于同一行或缺少换行，请在完整编辑器中处理正文".into(),
                });
            };
            let seg_end = trim_trailing_newlines(&self.body, seg_start, paragraph.source.end);
            segments.push(QuickBodySegment {
                id: paragraph.id,
                prefix: self.body[cursor..seg_start].to_owned(),
                text: self.body[seg_start..seg_end].to_owned(),
            });
            cursor = seg_end;
        }
        Ok(QuickBodyEditability::MarkedSegments {
            segments,
            suffix: self.body[cursor..].to_owned(),
        })
    }

    /// Applies per-segment quick-edit updates while preserving untouched markers, newlines,
    /// and front-matter formatting verbatim, rejecting smuggled markers or re-parse drift.
    pub fn edit_quick_segments(
        source: &str,
        title: String,
        color: Color,
        patches: &[QuickSegmentPatch],
    ) -> Result<String> {
        let doc = Self::parse(source)?;
        let expected_ids: Vec<BlockId> = doc.paragraphs()?.into_iter().map(|p| p.id).collect();
        let QuickBodyEditability::MarkedSegments { segments, suffix } = doc.quick_body_plan()?
        else {
            return Err(Error::Document(
                "document body does not admit segmented quick editing".into(),
            ));
        };
        if patches.len() != segments.len() {
            return Err(Error::Document(
                "quick edit segment count does not match document blocks".into(),
            ));
        }
        let mut new_body = String::with_capacity(doc.body.len());
        for (segment, patch) in segments.iter().zip(patches.iter()) {
            if patch.id != segment.id {
                return Err(Error::Identity {
                    kind: "quick edit block identity mismatch",
                });
            }
            if patch.text.contains(MARKER_PREFIX) {
                return Err(Error::Document(
                    "quick edit segment text cannot introduce block markers".into(),
                ));
            }
            new_body.push_str(&segment.prefix);
            new_body.push_str(&patch.text);
        }
        new_body.push_str(&suffix);
        let candidate = Self::edit_source(source, title, color, new_body)?;
        let updated_ids: Vec<BlockId> = Self::parse(&candidate)?
            .paragraphs()?
            .into_iter()
            .map(|p| p.id)
            .collect();
        if updated_ids != expected_ids {
            return Err(Error::Document(
                "quick edit changed block structure; use full editor".into(),
            ));
        }
        Ok(candidate)
    }

    /// Field editor for UI clients. Body-only changes retain the exact front matter;
    /// scalar metadata changes patch only supported source lines and reparse everything.
    /// Complex source forms are rejected rather than rewritten without their comments.
    pub fn edit_source(source: &str, title: String, color: Color, body: String) -> Result<String> {
        let mut expected = Self::parse(source)?;
        let header = &source[..source.len() - expected.body.len()];
        let mut lines: Vec<String> = header.split_inclusive('\n').map(str::to_owned).collect();
        let title_changed = title != expected.front.dian.title;
        let color_changed = color != expected.front.dian.color;
        if title_changed || color_changed {
            let start = lines
                .iter()
                .position(|line| {
                    line.strip_prefix("dian:").is_some_and(|tail| {
                        tail.trim().is_empty() || tail.trim_start().starts_with('#')
                    })
                })
                .ok_or_else(unsupported)?;
            let (_, tail) = lines.split_at_mut(start);
            let (_, children) = tail.split_first_mut().ok_or_else(unsupported)?;
            let end = children
                .iter()
                .position(|line| {
                    !line.trim().is_empty()
                        && !line.trim_start().starts_with('#')
                        && !line.starts_with(char::is_whitespace)
                })
                .unwrap_or(children.len());
            let fields = &mut children[..end];
            let indent = fields
                .iter()
                .filter(|line| !line.trim().is_empty() && !line.trim_start().starts_with('#'))
                .map(|line| line.len() - line.trim_start().len())
                .min()
                .ok_or_else(unsupported)?;
            if title_changed {
                patch(fields, indent, "title", &title)?;
            }
            if color_changed {
                patch(fields, indent, "color", color.hex())?;
            }
        }
        expected.front.dian.title = title;
        expected.front.dian.color = color;
        expected.body = body;
        let candidate = format!("{}{}", lines.concat(), expected.body);
        if Self::parse(&candidate)? != expected {
            return Err(unsupported());
        }
        Ok(candidate)
    }
}

fn unsupported() -> Error {
    Error::Document(
        "metadata source form requires explicit Markdown editing; original content retained".into(),
    )
}
fn patch(lines: &mut [String], indent: usize, key: &str, value: &str) -> Result<()> {
    let prefix = format!("{key}:");
    let index = lines
        .iter()
        .position(|line| {
            line.len() - line.trim_start().len() == indent && line.trim_start().starts_with(&prefix)
        })
        .ok_or_else(unsupported)?;
    let old = &lines[index];
    let bare = old.trim_end_matches(['\r', '\n']);
    let ending = &old[bare.len()..];
    let value_source = bare
        .trim_start()
        .strip_prefix(&prefix)
        .ok_or_else(unsupported)?;
    let comment = scalar_comment(value_source)
        .map(|s| format!(" {s}"))
        .unwrap_or_default();
    let encoded = serde_json::to_string(value).map_err(|e| Error::Document(e.to_string()))?;
    lines[index] = format!("{}{key}: {encoded}{comment}{ending}", " ".repeat(indent));
    Ok(())
}
fn scalar_comment(value: &str) -> Option<&str> {
    let mut quote = None;
    let mut escaped = false;
    let mut previous = None;
    let mut chars = value.char_indices().peekable();
    while let Some((index, ch)) = chars.next() {
        match quote {
            Some('"') => {
                if escaped {
                    escaped = false;
                } else if ch == '\\' {
                    escaped = true;
                } else if ch == '"' {
                    quote = None;
                }
            }
            Some('\'') => {
                if ch == '\'' {
                    if chars.peek().is_some_and(|(_, next)| *next == '\'') {
                        chars.next();
                    } else {
                        quote = None;
                    }
                }
            }
            _ => {
                if ch == '#' && previous.is_none_or(char::is_whitespace) {
                    return Some(&value[index..]);
                }
                if (ch == '"' || ch == '\'') && value[..index].trim().is_empty() {
                    quote = Some(ch);
                }
            }
        }
        previous = Some(ch);
    }
    None
}

fn marker_segment_start(body: &str, marker_start: usize, block_end: usize) -> Option<usize> {
    if marker_start != 0 && body.as_bytes()[marker_start - 1] != b'\n' {
        return None;
    }
    let close_rel = body[marker_start..block_end].find("-->")?;
    let close_start = marker_start + close_rel;
    let nl_rel = body[close_start..block_end].find('\n')?;
    Some(close_start + nl_rel + 1)
}

fn trim_trailing_newlines(body: &str, min_start: usize, end: usize) -> usize {
    min_start + body[min_start..end].trim_end_matches(['\r', '\n']).len()
}

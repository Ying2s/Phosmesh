//! Explicit metadata edits retain unrelated source and never guess paragraph identities.
use crate::{BlockId, Document, Error, Result, TagId};
use pulldown_cmark::{Event, Parser};
use std::collections::BTreeSet;

#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
#[serde(
    tag = "kind",
    content = "id",
    rename_all = "snake_case",
    deny_unknown_fields
)]
pub enum TagTarget {
    Module,
    Paragraph(BlockId),
}
impl Document {
    pub fn tag_source(
        source: &str,
        target: TagTarget,
        tag: TagId,
        attached: bool,
    ) -> Result<String> {
        let mut expected = Self::parse(source)?;
        let (key, value) = match target {
            TagTarget::Module => {
                change(&mut expected.front.dian.tags, tag, attached);
                ("tags", serde_json::to_string(&expected.front.dian.tags))
            }
            TagTarget::Paragraph(id) => {
                // Only detaching an existing orphan tag may target an absent paragraph.
                let needs_live = attached || !expected.front.dian.paragraph_tags.contains_key(&id);
                if needs_live
                    && !expected
                        .paragraph_markers()?
                        .iter()
                        .any(|(key, _)| *key == id)
                {
                    return Err(Error::Missing(format!("paragraph target {id}")));
                }
                let mut tags = expected
                    .front
                    .dian
                    .paragraph_tags
                    .get(&id)
                    .cloned()
                    .unwrap_or_default();
                change(&mut tags, tag, attached);
                if tags.is_empty() {
                    expected.front.dian.paragraph_tags.remove(&id);
                } else {
                    expected.front.dian.paragraph_tags.insert(id, tags);
                }
                (
                    "paragraph_tags",
                    serde_json::to_string(&expected.front.dian.paragraph_tags),
                )
            }
        };
        let value = value.map_err(|e| Error::Document(e.to_string()))?;
        let candidate = patch_field(source, key, &value)?;
        if Self::parse(&candidate)? != expected {
            return Err(unsupported());
        }
        Ok(candidate)
    }
    /// Opt-in conversion of unmarked top-level Markdown blocks. Existing regions retain IDs.
    pub fn mark_paragraphs(source: &str) -> Result<String> {
        let document = Self::parse(source)?;
        if !document.paragraph_markers()?.is_empty() {
            return Ok(source.into());
        }
        let mut starts = BTreeSet::new();
        let mut depth = 0usize;
        for (event, range) in Parser::new(&document.body).into_offset_iter() {
            match event {
                Event::Start(_) => {
                    if depth == 0 {
                        starts.insert(range.start);
                    }
                    depth += 1;
                }
                Event::End(_) => {
                    depth -= 1;
                }
                Event::Html(_) | Event::Rule if depth == 0 => {
                    starts.insert(range.start);
                }
                _ => {}
            }
        }
        if starts.is_empty() {
            return Err(Error::Document("body has no paragraphs to mark".into()));
        }
        let mut body = document.body.clone();
        for start in starts.into_iter().rev() {
            body.insert_str(start, &format!("<!-- dian:block:{} -->\n", BlockId::new()));
        }
        Self::edit_source(
            source,
            document.front.dian.title,
            document.front.dian.color,
            body,
        )
    }
}
fn change(tags: &mut BTreeSet<TagId>, tag: TagId, attached: bool) {
    if attached {
        tags.insert(tag);
    } else {
        tags.remove(&tag);
    }
}
fn unsupported() -> Error {
    Error::Document("tag metadata contains source forms or comments requiring explicit Markdown editing; original content retained".into())
}
fn patch_field(source: &str, key: &str, value: &str) -> Result<String> {
    let doc = Document::parse(source)?;
    let header = &source[..source.len() - doc.body.len()];
    let mut lines: Vec<String> = header.split_inclusive('\n').map(str::to_owned).collect();
    let dian = lines
        .iter()
        .position(|l| l.starts_with("dian:") && l[5..].trim().is_empty())
        .ok_or_else(unsupported)?;
    let end = lines
        .iter()
        .enumerate()
        .skip(dian + 1)
        .find(|(_, l)| {
            !l.trim().is_empty()
                && !l.starts_with(char::is_whitespace)
                && !l.trim_start().starts_with('#')
        })
        .map_or(lines.len(), |(i, _)| i);
    let indent = lines[dian + 1..end]
        .iter()
        .filter(|l| !l.trim().is_empty() && !l.trim_start().starts_with('#'))
        .map(|l| l.len() - l.trim_start().len())
        .min()
        .ok_or_else(unsupported)?;
    let prefix = format!("{key}:");
    // The `dian:` line cannot match a child field; include it without offset arithmetic.
    let start = (dian..end)
        .find(|i| {
            lines[*i].len() - lines[*i].trim_start().len() == indent
                && lines[*i].trim_start().starts_with(&prefix)
        })
        .ok_or_else(unsupported)?;
    let mut finish = (start + 1..end)
        .find(|i| {
            !lines[*i].trim().is_empty()
                && !lines[*i].trim_start().starts_with('#')
                && lines[*i].len() - lines[*i].trim_start().len() <= indent
                && !(lines[*i].len() - lines[*i].trim_start().len() == indent
                    && lines[*i].trim_start().starts_with("- "))
        })
        .unwrap_or(end);
    // The matched field line is nonempty; a bounded reverse scan cannot cross it.
    finish = lines[..finish]
        .iter()
        .rposition(|line| !line.trim().is_empty())
        .ok_or_else(unsupported)?
        + 1;
    if lines[start + 1..finish]
        .iter()
        .any(|l| l.contains(['#', '&', '*']))
    {
        return Err(unsupported());
    }
    let bare = lines[start].trim_end_matches(['\r', '\n']);
    let ending = &lines[start][bare.len()..];
    let old_value = bare
        .trim_start()
        .strip_prefix(&prefix)
        .ok_or_else(unsupported)?;
    let (old, comment) = old_value
        .split_once('#')
        .map_or((old_value, None), |(v, c)| (v, Some(c)));
    if old.contains(['&', '*']) {
        return Err(unsupported());
    }
    let comment = comment.map_or(String::new(), |c| format!(" #{c}"));
    let replacement = format!("{}{key}: {value}{comment}{ending}", " ".repeat(indent));
    lines.splice(start..finish, [replacement]);
    Ok(format!("{}{}", lines.concat(), doc.body))
}

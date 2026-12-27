//! Disposable tag projection over admitted graph/documents. Hidden structure stays searchable.
use crate::{EditSession, GraphWorkspace, ProtocolError};
use dian_core::{BlockId, CanvasId, Color, Document, ModuleId, OccurrenceId, TagId, TagTarget};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

pub const MAX_SEARCH_HITS: usize = 100_000;
pub const MAX_CLOUD_TAGS: usize = 20_000;
const MAX_SPANS_PER_FIELD: usize = 16;
const MAX_EXCERPT_CHARS: usize = 256;
const EXCERPT_WINDOW_CHARS: usize = 180;
const EXCERPT_LEAD_CHARS: usize = 60;

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct TextSpan {
    pub start: usize,
    pub end: usize,
}
#[derive(Clone, Copy, Debug, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum TagMatch {
    All,
    Any,
}
#[derive(Clone, Debug)]
pub struct TagQuery {
    pub canvas: Option<CanvasId>,
    pub tags: BTreeSet<TagId>,
    pub mode: TagMatch,
    pub text: String,
}
#[derive(Clone, Debug, Serialize)]
pub struct CloudTag {
    pub id: TagId,
    pub title: Option<String>,
    pub color: Option<Color>,
    pub modules: usize,
    pub paragraphs: usize,
    pub missing_targets: usize,
}
#[derive(Clone, Debug, Serialize)]
pub struct TagHit {
    pub module: ModuleId,
    pub paragraph: Option<BlockId>,
    pub occurrence: Option<OccurrenceId>,
    pub canvas: Option<CanvasId>,
    pub path: Vec<CanvasId>,
    pub excerpt: Option<String>,
    pub missing: bool,
    pub title_spans: Vec<TextSpan>,
    pub excerpt_spans: Vec<TextSpan>,
    pub matched_tags: Vec<TagId>,
}
#[derive(Clone, Debug, Default)]
pub struct TagSearch {
    pub cloud: Vec<CloudTag>,
    pub hits: Vec<TagHit>,
    pub highlights: BTreeMap<OccurrenceId, BTreeSet<TagId>>,
    pub missing_modules: BTreeSet<ModuleId>,
}
#[derive(Default)]
struct Count {
    modules: usize,
    paragraphs: usize,
    missing: usize,
}
#[derive(Clone)]
struct Location {
    id: OccurrenceId,
    canvas: CanvasId,
    path: Vec<CanvasId>,
}
struct Draft {
    module: ModuleId,
    paragraph: Option<BlockId>,
    excerpt: Option<String>,
    missing: bool,
    title_spans: Vec<TextSpan>,
    excerpt_spans: Vec<TextSpan>,
}
impl TagSearch {
    fn push(
        &mut self,
        draft: Draft,
        tags: &BTreeSet<TagId>,
        selected: &BTreeSet<TagId>,
        locations: &[Location],
    ) -> Result<(), ProtocolError> {
        let matched_tags: Vec<TagId> = if selected.is_empty() {
            tags.iter().copied().take(MAX_SPANS_PER_FIELD).collect()
        } else {
            tags.intersection(selected)
                .copied()
                .take(MAX_SPANS_PER_FIELD)
                .collect()
        };
        let targets = locations
            .iter()
            .map(Some)
            .chain(locations.is_empty().then_some(None));
        for location in targets {
            if self.hits.len() >= MAX_SEARCH_HITS {
                return Err(invalid("query exceeds 100000 hits; narrow the scope"));
            }
            if let Some(location) = location {
                self.highlights
                    .entry(location.id)
                    .or_default()
                    .extend(tags.intersection(selected).copied());
            }
            self.hits.push(TagHit {
                module: draft.module,
                paragraph: draft.paragraph,
                occurrence: location.map(|l| l.id),
                canvas: location.map(|l| l.canvas),
                path: location.map_or_else(Vec::new, |l| l.path.clone()),
                excerpt: draft.excerpt.clone(),
                missing: draft.missing,
                title_spans: draft.title_spans.clone(),
                excerpt_spans: draft.excerpt_spans.clone(),
                matched_tags: matched_tags.clone(),
            });
        }
        Ok(())
    }
}
fn invalid(message: &str) -> ProtocolError {
    ProtocolError::Search(message.into())
}
fn matches(tags: &BTreeSet<TagId>, query: &TagQuery) -> bool {
    query.tags.is_empty()
        || match query.mode {
            TagMatch::All => query.tags.is_subset(tags),
            TagMatch::Any => !query.tags.is_disjoint(tags),
        }
}
fn byte_offset_of_char(source: &str, target_char: usize) -> usize {
    source
        .char_indices()
        .nth(target_char)
        .map_or(source.len(), |(idx, _)| idx)
}
fn find_match_char_ranges(source: &str, lower_needle: &str, max_spans: usize) -> Vec<TextSpan> {
    if lower_needle.is_empty() || source.is_empty() {
        return Vec::new();
    }
    let ascii = source.is_ascii();
    let lower_source = if ascii {
        source.to_ascii_lowercase()
    } else {
        source.chars().flat_map(char::to_lowercase).collect()
    };
    let mut matches = lower_source.match_indices(lower_needle).peekable();
    if matches.peek().is_none() {
        return Vec::new();
    }
    let mut byte_starts = Vec::new();
    if !ascii {
        let mut offset = 0;
        for (original, character) in source.chars().enumerate() {
            for lowered in character.to_lowercase() {
                byte_starts.push((offset, original));
                offset += lowered.len_utf8();
            }
        }
    }
    let mut spans: Vec<TextSpan> = Vec::new();
    for (m_start, matched) in matches {
        let m_end = m_start + matched.len();
        let (orig_start, orig_end) = if ascii {
            (m_start, m_end)
        } else {
            let first = byte_starts.partition_point(|&(b, _)| b <= m_start) - 1;
            let last = byte_starts.partition_point(|&(b, _)| b < m_end) - 1;
            (byte_starts[first].1, byte_starts[last].1 + 1)
        };
        if orig_start < orig_end {
            if let Some(last) = spans.last_mut()
                && orig_start <= last.end
            {
                last.end = last.end.max(orig_end);
                continue;
            }
            if spans.len() >= max_spans {
                break;
            }
            spans.push(TextSpan {
                start: orig_start,
                end: orig_end,
            });
        }
    }
    spans
}
fn keyword_excerpt(
    source: &str,
    lower_needle: &str,
    include_without_match: bool,
) -> Option<(String, Vec<TextSpan>)> {
    let trimmed = source.trim();
    let first = find_match_char_ranges(trimmed, lower_needle, 1);
    let Some(first_match) = first.first() else {
        return include_without_match.then(|| {
            (
                trimmed.chars().take(MAX_EXCERPT_CHARS).collect(),
                Vec::new(),
            )
        });
    };
    let total = trimmed.chars().count();
    let mut win_start = first_match.start.saturating_sub(EXCERPT_LEAD_CHARS);
    let win_end = (win_start + EXCERPT_WINDOW_CHARS)
        .max(first_match.end)
        .min(total);
    if win_end - win_start < EXCERPT_WINDOW_CHARS && win_start > 0 {
        win_start = win_end.saturating_sub(EXCERPT_WINDOW_CHARS);
    }
    let mut cropped = String::new();
    if win_start > 0 {
        cropped.push('…');
    }
    let start_byte = byte_offset_of_char(trimmed, win_start);
    let end_byte = byte_offset_of_char(trimmed, win_end);
    cropped.push_str(&trimmed[start_byte..end_byte]);
    if win_end < total {
        cropped.push('…');
    }
    let spans = find_match_char_ranges(&cropped, lower_needle, MAX_SPANS_PER_FIELD);
    Some((cropped, spans))
}
impl GraphWorkspace {
    pub fn tag_source(
        &self,
        session: &EditSession,
        target: TagTarget,
        tag: TagId,
        attached: bool,
    ) -> Result<String, ProtocolError> {
        if session.workspace_id() != self.documents().workspace_id() {
            return Err(invalid("editor belongs to another workspace"));
        }
        if attached
            && self
                .session()
                .is_none_or(|s| !s.state().graph().tags.contains_key(&tag))
        {
            return Err(invalid("new tag reference has no admitted definition"));
        }
        Ok(Document::tag_source(
            session.baseline(),
            target,
            tag,
            attached,
        )?)
    }
    pub fn query_tags(&self, query: &TagQuery) -> Result<TagSearch, ProtocolError> {
        if query.tags.len() > 64 || query.text.len() > 1024 {
            return Err(invalid("query tag/text budget exceeded"));
        }
        let graph = self.session().map(|s| s.state().graph());
        let scope = if let Some(id) = query.canvas {
            Some(
                graph
                    .ok_or(ProtocolError::MissingGraph)?
                    .descendant_canvases(id)?,
            )
        } else {
            None
        };
        let mut locations = BTreeMap::<ModuleId, Vec<Location>>::new();
        if let Some(graph) = graph {
            let mut paths = BTreeMap::new();
            for canvas in graph.canvases.values() {
                let mut path = vec![canvas.id];
                let mut at = canvas;
                while let Some(owner) = at.owner {
                    let parent = graph.node(owner)?.canvas;
                    path.push(parent);
                    at = graph
                        .canvases
                        .get(&parent)
                        .ok_or_else(|| dian_core::Error::Missing(parent.to_string()))?;
                }
                path.reverse();
                paths.insert(canvas.id, path);
            }
            for node in graph
                .occurrences
                .values()
                .filter(|n| scope.as_ref().is_none_or(|s| s.contains(&n.canvas)))
            {
                locations.entry(node.module).or_default().push(Location {
                    id: node.id,
                    canvas: node.canvas,
                    path: paths[&node.canvas].clone(),
                });
            }
        }
        let mut result = TagSearch::default();
        for (module, _) in self.missing_modules() {
            if scope.is_none() || locations.contains_key(&module) {
                result.missing_modules.insert(module);
            }
        }
        let needle = query.text.trim().to_lowercase();
        let mut counts = BTreeMap::<TagId, Count>::new();
        for (module, entry) in self.documents().documents() {
            let at = locations.get(module).map_or(&[][..], Vec::as_slice);
            if scope.is_some() && at.is_empty() {
                continue;
            }
            let doc = entry.document();
            let paragraphs = doc.paragraphs()?;
            let live: BTreeSet<_> = paragraphs.iter().map(|p| p.id).collect();
            let all: BTreeSet<_> = doc
                .front
                .dian
                .tags
                .iter()
                .copied()
                .chain(
                    doc.front
                        .dian
                        .paragraph_tags
                        .values()
                        .flat_map(|t| t.iter().copied()),
                )
                .collect();
            for tag in all {
                counts.entry(tag).or_default().modules += 1;
            }
            if counts.len() > MAX_CLOUD_TAGS {
                return Err(invalid("cloud exceeds 20000 distinct tags"));
            }
            for (id, tags) in &doc.front.dian.paragraph_tags {
                for tag in tags {
                    let count = counts.entry(*tag).or_default();
                    if live.contains(id) {
                        count.paragraphs += 1;
                    } else {
                        count.missing += 1;
                    }
                }
            }
            let title_spans =
                find_match_char_ranges(&doc.front.dian.title, &needle, MAX_SPANS_PER_FIELD);
            let include_without_match = needle.is_empty() || !title_spans.is_empty();
            if matches(&doc.front.dian.tags, query)
                && let Some((excerpt, excerpt_spans)) =
                    keyword_excerpt(&doc.body, &needle, include_without_match)
            {
                result.push(
                    Draft {
                        module: *module,
                        paragraph: None,
                        excerpt: Some(excerpt),
                        missing: false,
                        title_spans: title_spans.clone(),
                        excerpt_spans,
                    },
                    &doc.front.dian.tags,
                    &query.tags,
                    at,
                )?;
            }
            for paragraph in paragraphs {
                let own = doc
                    .front
                    .dian
                    .paragraph_tags
                    .get(&paragraph.id)
                    .cloned()
                    .unwrap_or_default();
                let combined = doc.front.dian.tags.union(&own).copied().collect();
                let local_match = !own.is_disjoint(&query.tags);
                if matches(&combined, query)
                    && (local_match || !needle.is_empty())
                    && let Some((excerpt, excerpt_spans)) =
                        keyword_excerpt(&paragraph.text, &needle, include_without_match)
                {
                    result.push(
                        Draft {
                            module: *module,
                            paragraph: Some(paragraph.id),
                            excerpt: Some(excerpt),
                            missing: false,
                            title_spans: title_spans.clone(),
                            excerpt_spans,
                        },
                        &combined,
                        &query.tags,
                        at,
                    )?;
                }
            }
            if needle.is_empty() {
                for (id, tags) in doc
                    .front
                    .dian
                    .paragraph_tags
                    .iter()
                    .filter(|(id, _)| !live.contains(id))
                {
                    let combined = doc.front.dian.tags.union(tags).copied().collect();
                    if matches(&combined, query)
                        && (query.tags.is_empty() || !tags.is_disjoint(&query.tags))
                    {
                        result.push(
                            Draft {
                                module: *module,
                                paragraph: Some(*id),
                                excerpt: None,
                                missing: true,
                                title_spans: Vec::new(),
                                excerpt_spans: Vec::new(),
                            },
                            &combined,
                            &query.tags,
                            at,
                        )?;
                    }
                }
            }
        }
        result.cloud = counts
            .into_iter()
            .map(|(id, count)| {
                let definition = graph.and_then(|g| g.tags.get(&id));
                CloudTag {
                    id,
                    title: definition.map(|t| t.title.clone()),
                    color: definition.map(|t| t.color.clone()),
                    modules: count.modules,
                    paragraphs: count.paragraphs,
                    missing_targets: count.missing,
                }
            })
            .collect();
        Ok(result)
    }
}

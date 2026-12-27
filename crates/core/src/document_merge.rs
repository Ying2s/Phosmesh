use crate::{BlockId, Document, Error, ModuleId, Result, TextMerge, merge_text};
use std::{
    collections::{BTreeMap, BTreeSet},
    fmt::Display,
};

#[derive(Debug)]
pub enum MergeConflict {
    Metadata { field: String },
    Body,
    DeletedAndModified,
    InvalidMerged { source: Error },
}

#[derive(Debug)]
pub enum DocumentMerge {
    Clean {
        module: ModuleId,
        source: Option<String>,
        missing_tag_targets: BTreeSet<BlockId>,
    },
    Conflict {
        module: ModuleId,
        base: String,
        local: Option<String>,
        external: Option<String>,
        reasons: Vec<MergeConflict>,
    },
}

fn choose<T: Clone + PartialEq>(base: &T, local: &T, external: &T) -> Option<T> {
    if local == external || external == base {
        Some(local.clone())
    } else if local == base {
        Some(external.clone())
    } else {
        None
    }
}

fn field<T: Clone + PartialEq>(
    base: &T,
    local: &T,
    external: &T,
    name: &str,
    reasons: &mut Vec<MergeConflict>,
) -> Option<T> {
    let value = choose(base, local, external);
    if value.is_none() {
        reasons.push(MergeConflict::Metadata { field: name.into() });
    }
    value
}

fn merge_set<T: Ord + Copy>(
    base: Option<&BTreeSet<T>>,
    local: &BTreeSet<T>,
    external: &BTreeSet<T>,
) -> BTreeSet<T> {
    local
        .union(external)
        .copied()
        .filter(|id| {
            if base.is_some_and(|base| base.contains(id)) {
                local.contains(id) && external.contains(id)
            } else {
                local.contains(id) || external.contains(id)
            }
        })
        .collect()
}

fn merge_map<K: Ord + Clone + Display, V: Clone + PartialEq>(
    base: &BTreeMap<K, V>,
    local: &BTreeMap<K, V>,
    external: &BTreeMap<K, V>,
    name: &str,
    combine: impl Fn(Option<&V>, &V, &V) -> Option<V>,
    reasons: &mut Vec<MergeConflict>,
) -> Option<BTreeMap<K, V>> {
    let keys: BTreeSet<_> = base
        .keys()
        .chain(local.keys())
        .chain(external.keys())
        .collect();
    let mut merged = BTreeMap::new();
    let before = reasons.len();
    for key in keys {
        let (b, l, e) = (base.get(key), local.get(key), external.get(key));
        match choose(&b, &l, &e) {
            Some(Some(value)) => {
                merged.insert(key.clone(), value.clone());
            }
            Some(None) => {}
            None => {
                if let (Some(l), Some(e)) = (l, e)
                    && let Some(value) = combine(b, l, e)
                {
                    merged.insert(key.clone(), value);
                } else {
                    reasons.push(MergeConflict::Metadata {
                        field: format!("{name}/{key}"),
                    });
                }
            }
        }
    }
    if reasons.len() == before {
        Some(merged)
    } else {
        None
    }
}

fn clean(module: ModuleId, source: Option<&str>) -> Result<DocumentMerge> {
    let missing_tag_targets = match source {
        Some(source) => Document::parse(source)?.missing_tag_targets()?,
        None => BTreeSet::new(),
    };
    Ok(DocumentMerge::Clean {
        module,
        source: source.map(str::to_owned),
        missing_tag_targets,
    })
}

fn conflict(
    module: ModuleId,
    base: &str,
    local: Option<&str>,
    external: Option<&str>,
    reasons: Vec<MergeConflict>,
) -> DocumentMerge {
    DocumentMerge::Conflict {
        module,
        base: base.into(),
        local: local.map(str::to_owned),
        external: external.map(str::to_owned),
        reasons,
    }
}

fn header<'a>(source: &'a str, document: &Document) -> &'a str {
    &source[..source.len() - document.body.len()]
}

/// Preserve source trivia through a raw-header merge and verify its semantic meaning.
/// Canonical rendering is allowed only when every original header was already canonical.
fn merged_source(
    base: (&str, &Document),
    local: (&str, &Document),
    external: (&str, &Document),
    merged: &Document,
) -> Result<Option<String>> {
    merged.validate()?;
    let headers = [
        header(base.0, base.1),
        header(local.0, local.1),
        header(external.0, external.1),
    ];
    if let TextMerge::Clean { text } = merge_text(headers[0], headers[1], headers[2]) {
        let candidate = format!("{text}{}", merged.body);
        if let Ok(document) = Document::parse(&candidate)
            && document == *merged
        {
            return Ok(Some(candidate));
        }
    }
    for ((_, document), original_header) in [base, local, external].into_iter().zip(headers) {
        let canonical = document.render()?;
        if header(&canonical, document) != original_header {
            return Ok(None);
        }
    }
    merged.render().map(Some)
}

/// Preview a document merge from the unchanged editor-session baseline. Absence is deletion,
/// never a substitute for a failed read. This function neither writes nor refreshes a WritePlan.
pub fn merge_document(
    base: &str,
    local: Option<&str>,
    external: Option<&str>,
) -> Result<DocumentMerge> {
    let base_doc = Document::parse(base)?;
    let local_doc = local.map(Document::parse).transpose()?;
    let external_doc = external.map(Document::parse).transpose()?;
    let module = base_doc.id();
    for doc in local_doc.iter().chain(external_doc.iter()) {
        if doc.id() != module {
            return Err(Error::Identity {
                kind: "document merge module changed",
            });
        }
    }
    if let Some(source) = choose(&Some(base), &local, &external) {
        return clean(module, source);
    }
    let (Some(local_source), Some(external_source), Some(local_doc), Some(external_doc)) =
        (local, external, local_doc, external_doc)
    else {
        return Ok(conflict(
            module,
            base,
            local,
            external,
            vec![MergeConflict::DeletedAndModified],
        ));
    };
    let mut reasons = Vec::new();
    let (b, l, e) = (
        &base_doc.front.dian,
        &local_doc.front.dian,
        &external_doc.front.dian,
    );
    let title = field(&b.title, &l.title, &e.title, "title", &mut reasons);
    let color = field(&b.color, &l.color, &e.color, "color", &mut reasons);
    let tags = merge_set(Some(&b.tags), &l.tags, &e.tags);
    let paragraph_tags = merge_map(
        &b.paragraph_tags,
        &l.paragraph_tags,
        &e.paragraph_tags,
        "paragraph_tags",
        |base, local, external| Some(merge_set(base, local, external)),
        &mut reasons,
    );
    let extra = merge_map(
        &base_doc.front.extra,
        &local_doc.front.extra,
        &external_doc.front.extra,
        "extra",
        |_, _, _| None,
        &mut reasons,
    );
    let body = match merge_text(&base_doc.body, &local_doc.body, &external_doc.body) {
        TextMerge::Clean { text } => Some(text),
        TextMerge::Conflict { .. } => {
            reasons.push(MergeConflict::Body);
            None
        }
    };
    let (Some(title), Some(color), Some(paragraph_tags), Some(extra), Some(body)) =
        (title, color, paragraph_tags, extra, body)
    else {
        return Ok(conflict(module, base, local, external, reasons));
    };
    let mut merged = base_doc.clone();
    merged.front.dian.title = title;
    merged.front.dian.color = color;
    merged.front.dian.tags = tags;
    merged.front.dian.paragraph_tags = paragraph_tags;
    merged.front.extra = extra;
    merged.body = body;
    match merged_source(
        (base, &base_doc),
        (local_source, &local_doc),
        (external_source, &external_doc),
        &merged,
    ) {
        Ok(Some(source)) => clean(module, Some(&source)),
        Ok(None) => Ok(conflict(
            module,
            base,
            local,
            external,
            vec![MergeConflict::Metadata {
                field: "front_matter_source".into(),
            }],
        )),
        Err(source) => Ok(conflict(
            module,
            base,
            local,
            external,
            vec![MergeConflict::InvalidMerged { source }],
        )),
    }
}

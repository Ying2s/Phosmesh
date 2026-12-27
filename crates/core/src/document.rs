use crate::{BlockId, Color, Error, ModuleId, Result, TagId};
use pulldown_cmark::{Event, Parser};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::{
    collections::{BTreeMap, BTreeSet},
    ops::Range,
};

pub const MAX_DOCUMENT_BYTES: usize = 4 * 1024 * 1024;
pub const DOCUMENT_SCHEMA: u32 = 1;

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct DocumentMeta {
    pub schema: u32,
    pub id: ModuleId,
    pub title: String,
    pub color: Color,
    pub tags: BTreeSet<TagId>,
    pub paragraph_tags: BTreeMap<BlockId, BTreeSet<TagId>>,
}
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct FrontMatter {
    pub dian: DocumentMeta,
    #[serde(flatten)]
    pub extra: BTreeMap<String, serde_json::Value>,
}
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Document {
    pub front: FrontMatter,
    pub body: String,
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Paragraph {
    pub id: BlockId,
    pub source: Range<usize>,
    pub text: String,
}

impl Document {
    pub fn new(title: String, color: Color) -> Self {
        Self {
            front: FrontMatter {
                dian: DocumentMeta {
                    schema: DOCUMENT_SCHEMA,
                    id: ModuleId::new(),
                    title,
                    color,
                    tags: BTreeSet::new(),
                    paragraph_tags: BTreeMap::new(),
                },
                extra: BTreeMap::new(),
            },
            body: String::new(),
        }
    }
    pub fn id(&self) -> ModuleId {
        self.front.dian.id
    }
    pub fn validate(&self) -> Result<()> {
        if self.front.dian.schema != DOCUMENT_SCHEMA {
            return Err(Error::Schema(self.front.dian.schema));
        }
        if self.body.len() > MAX_DOCUMENT_BYTES {
            return Err(Error::Limit(MAX_DOCUMENT_BYTES));
        }
        self.paragraph_markers()?;
        Ok(())
    }
    pub fn parse(source: &str) -> Result<Self> {
        let document = Self::parse_structure(source)?;
        document.validate()?;
        Ok(document)
    }

    // Repair may inspect a supported header while body marker validation is failing.
    // Header parse/version/identity failures still reject before any replacement authority.
    pub(crate) fn parse_structure(source: &str) -> Result<Self> {
        if source.len() > MAX_DOCUMENT_BYTES {
            return Err(Error::Limit(MAX_DOCUMENT_BYTES));
        }
        let source = source.strip_prefix('\u{feff}').unwrap_or(source);
        let (opening, remainder) = source
            .split_once('\n')
            .ok_or_else(|| Error::Document("missing front matter".into()))?;
        if opening.trim_end_matches('\r') != "---" {
            return Err(Error::Document("missing front matter".into()));
        }
        let mut end = 0;
        for line in remainder.split_inclusive('\n') {
            if line.trim_end_matches(['\r', '\n']) == "---" {
                let front: FrontMatter = serde_saphyr::from_str(&remainder[..end])
                    .map_err(|e| Error::Document(e.to_string()))?;
                let value = Self {
                    front,
                    body: remainder[end + line.len()..].to_owned(),
                };
                if value.front.dian.schema != DOCUMENT_SCHEMA {
                    return Err(Error::Schema(value.front.dian.schema));
                }
                return Ok(value);
            }
            end += line.len();
        }
        Err(Error::Document("unterminated front matter".into()))
    }
    pub fn render(&self) -> Result<String> {
        self.validate()?;
        let header =
            serde_saphyr::to_string(&self.front).map_err(|e| Error::Document(e.to_string()))?;
        let output = format!("---\n{}---\n{}", header, self.body);
        if output.len() > MAX_DOCUMENT_BYTES {
            return Err(Error::Limit(MAX_DOCUMENT_BYTES));
        }
        Ok(output)
    }
    pub(crate) fn paragraph_markers(&self) -> Result<Vec<(BlockId, Range<usize>)>> {
        let mut markers = Vec::new();
        let mut seen = BTreeSet::new();
        for (event, range) in Parser::new(&self.body).into_offset_iter() {
            if let Event::Html(html) = event {
                let html = html.trim();
                if let Some(value) = html.strip_prefix("<!-- dian:block:") {
                    let value = value
                        .strip_suffix(" -->")
                        .ok_or_else(|| Error::Document("malformed paragraph marker".into()))?;
                    let id: BlockId = value.parse()?;
                    if !seen.insert(id) {
                        return Err(Error::Duplicate(id.to_string()));
                    }
                    markers.push((id, range));
                }
            }
        }
        Ok(markers)
    }
    pub fn paragraphs(&self) -> Result<Vec<Paragraph>> {
        let markers = self.paragraph_markers()?;
        Ok(markers
            .iter()
            .enumerate()
            .map(|(i, (id, marker))| {
                let end = markers
                    .get(i + 1)
                    .map_or(self.body.len(), |(_, range)| range.start);
                let source = marker.end..end;
                Paragraph {
                    id: *id,
                    text: self.body[source.clone()].trim().to_owned(),
                    source,
                }
            })
            .collect())
    }
    pub fn missing_tag_targets(&self) -> Result<BTreeSet<BlockId>> {
        let live: BTreeSet<_> = self
            .paragraph_markers()?
            .into_iter()
            .map(|(id, _)| id)
            .collect();
        Ok(self
            .front
            .dian
            .paragraph_tags
            .keys()
            .filter(|id| !live.contains(id))
            .copied()
            .collect())
    }
}

pub fn fingerprint(bytes: &[u8]) -> String {
    crate::hex::encode(&Sha256::digest(bytes))
}

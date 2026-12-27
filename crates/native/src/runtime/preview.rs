use super::*;
use std::collections::BTreeSet;
/// The byte cap includes keys/status wrappers, not just projected text.
pub(super) fn previews(
    view: &GraphWorkspace,
    modules: impl IntoIterator<Item = ModuleId>,
) -> Result<Value, NativeFailure> {
    let mut items = serde_json::Map::new();
    let mut bytes = 64usize;
    let mut complete = true;
    for module in modules.into_iter().collect::<BTreeSet<_>>() {
        let value = match view.documents().get(module) {
            Some(doc) => {
                let document = doc.document();
                let path = doc.path().as_str();
                let link = document.card_link_at(path);
                let (excerpt, preview) = match link
                    .as_ref()
                    .and_then(|link| document.paper_excerpt_preview(path, link))
                {
                    Some(dian_core::PaperExcerptPreview::Text(text)) => (Some("text"), text),
                    Some(dian_core::PaperExcerptPreview::Image) => (
                        Some("image"),
                        dian_core::TextPreview {
                            text: String::new(),
                            truncated: false,
                        },
                    ),
                    None => (None, document.text_preview()),
                };
                let card = document.card_preview_at(path);
                let mut projection = json!({
                    "status":"ready",
                    "text":preview.text,
                    "card_link":link,
                    "truncated":preview.truncated,
                    "blocks":card.blocks,
                    "media":card.media,
                    "card_truncated":card.truncated
                });
                if let Some(kind) = excerpt {
                    projection["paper_excerpt"] = Value::String(kind.into());
                }
                projection
            }
            None => json!({"status":"missing"}),
        };
        let cost = serde_json::to_vec(&value)?.len() + module.to_string().len() + 4;
        if bytes + cost > dian_core::MAX_PREVIEW_BATCH_BYTES {
            complete = false;
            break;
        }
        bytes += cost;
        items.insert(module.to_string(), value);
    }
    Ok(json!({"items":items,"complete":complete}))
}

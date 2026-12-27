use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "status", rename_all = "snake_case")]
pub enum TextMerge {
    Clean {
        text: String,
    },
    Conflict {
        base: String,
        local: String,
        external: String,
    },
}

/// Conservatively merges lines; overlapping edits retain all three source versions.
pub fn merge_text(base: &str, local: &str, external: &str) -> TextMerge {
    match diffy::merge(base, local, external) {
        Ok(text) => TextMerge::Clean { text },
        Err(_) => TextMerge::Conflict {
            base: base.into(),
            local: local.into(),
            external: external.into(),
        },
    }
}

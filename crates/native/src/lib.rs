//! Checked FFI conversion only. Domain and transaction decisions stay in core/application.
mod backup;
mod platform;
mod publication;
pub use backup::BackupRuntime;
pub use publication::publish_new_file;
mod runtime;
pub use platform::PlatformStorage;
pub use runtime::{WorkspaceRuntime, verify_expected_workspace};

#[boltffi::error]
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum NativeFailure {
    Input(String),
    Protocol(String),
    Storage(String),
    Pending(String),
    WorkspaceMismatch(String),
    ManifestChanged(String),
    MissingWorkspace(String),
    StaleSession,
    Poisoned,
}
impl std::fmt::Display for NativeFailure {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Input(s)
            | Self::Protocol(s)
            | Self::Storage(s)
            | Self::Pending(s)
            | Self::WorkspaceMismatch(s)
            | Self::ManifestChanged(s)
            | Self::MissingWorkspace(s) => f.write_str(s),
            Self::StaleSession => {
                f.write_str("the displayed session has changed; reload before editing")
            }
            Self::Poisoned => f.write_str("workspace runtime lock was poisoned"),
        }
    }
}
impl std::error::Error for NativeFailure {}
impl From<dian_core::Error> for NativeFailure {
    fn from(e: dian_core::Error) -> Self {
        Self::Protocol(e.to_string())
    }
}
impl From<dian_core::RecycleError> for NativeFailure {
    fn from(e: dian_core::RecycleError) -> Self {
        Self::Protocol(e.to_string())
    }
}
impl From<dian_application::ProtocolError> for NativeFailure {
    fn from(e: dian_application::ProtocolError) -> Self {
        Self::Protocol(e.to_string())
    }
}
impl From<serde_json::Error> for NativeFailure {
    fn from(e: serde_json::Error) -> Self {
        Self::Input(e.to_string())
    }
}
impl From<dian_application::ResourceError<platform::CallbackFailure>> for NativeFailure {
    fn from(e: dian_application::ResourceError<platform::CallbackFailure>) -> Self {
        match &e {
            dian_application::ResourceError::WorkspaceChanged { .. } => {
                Self::WorkspaceMismatch(e.to_string())
            }
            dian_application::ResourceError::RecordChanged(_) => {
                Self::ManifestChanged(e.to_string())
            }
            dian_application::ResourceError::MissingManifest
            | dian_application::ResourceError::RestoreIncomplete => {
                Self::MissingWorkspace(e.to_string())
            }
            _ => Self::Storage(e.to_string()),
        }
    }
}
impl From<dian_application::Error<dian_application::ResourceError<platform::CallbackFailure>>>
    for NativeFailure
{
    fn from(
        e: dian_application::Error<dian_application::ResourceError<platform::CallbackFailure>>,
    ) -> Self {
        match e {
            dian_application::Error::Pending(id) => Self::Pending(id.to_string()),
            dian_application::Error::Storage { step, source } => {
                Self::Storage(format!("{step}: {source}"))
            }
            other => Self::Protocol(other.to_string()),
        }
    }
}
pub(crate) fn required_option<'de, D, T>(d: D) -> Result<Option<T>, D::Error>
where
    D: serde::Deserializer<'de>,
    T: serde::Deserialize<'de>,
{
    serde::Deserialize::deserialize(d)
}
pub(crate) fn present_option<'de, D, T>(d: D) -> Result<Option<T>, D::Error>
where
    D: serde::Deserializer<'de>,
    T: serde::Deserialize<'de>,
{
    T::deserialize(d).map(Some)
}
pub const MAX_NATIVE_SOURCE_BYTES: usize = 16 * 1024 * 1024;
pub const MAX_NATIVE_WIRE_BYTES: usize = 64 * 1024 * 1024;

pub(crate) enum HexDecodeError {
    Length,
    Digit,
}

pub(crate) fn encode_hex(bytes: &[u8]) -> String {
    const DIGITS: &[u8] = b"0123456789abcdef";
    let mut value = String::with_capacity(bytes.len() * 2);
    for byte in bytes {
        value.push(char::from(DIGITS[usize::from(byte >> 4)]));
        value.push(char::from(DIGITS[usize::from(byte & 15)]));
    }
    value
}

pub(crate) fn decode_hex(hex: &str, limit: usize) -> Result<Vec<u8>, HexDecodeError> {
    if hex.len() > 2 * limit || !hex.len().is_multiple_of(2) {
        return Err(HexDecodeError::Length);
    }
    hex.as_bytes()
        .as_chunks::<2>()
        .0
        .iter()
        .map(|pair| {
            let digit = |b| match b {
                b'0'..=b'9' => Ok(b - b'0'),
                b'a'..=b'f' => Ok(b - b'a' + 10),
                _ => Err(HexDecodeError::Digit),
            };
            Ok(digit(pair[0])? * 16 + digit(pair[1])?)
        })
        .collect()
}

/// Read-only inspection works even when the original directory grant is unavailable.
#[boltffi::export]
pub fn inspect_edit_draft(source: String) -> Result<String, NativeFailure> {
    let draft = dian_application::EditDraft::parse(&source)?;
    runtime::encode(serde_json::json!({
        "schema":1,"workspace":draft.workspace_id(),"module":draft.module(),
        "checkpoint":draft.checkpoint(),"target":draft.target().as_str(),"fields":draft.fields()
    }))
}

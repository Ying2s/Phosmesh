use crate::{
    HexDecodeError, MAX_NATIVE_SOURCE_BYTES, MAX_NATIVE_WIRE_BYTES, decode_hex, encode_hex,
    required_option,
};
use dian_application::{
    ASSET_CHUNK_BYTES, AssetEntry, DocumentPath, GuardedDocumentRead, Replacement, ResourceIo,
};
use serde::{Deserialize, Serialize};
use std::sync::Arc;

#[boltffi::export]
pub trait PlatformStorage: Send + Sync {
    /// Executes one Rust-issued resource primitive; exceptions are failures, never absence.
    fn perform(&self, request: String) -> Result<String, String>;
}
#[derive(Debug)]
pub struct CallbackFailure(pub String);
impl std::fmt::Display for CallbackFailure {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "platform callback: {}", self.0)
    }
}
impl std::error::Error for CallbackFailure {}

#[derive(Serialize)]
struct Request<'a> {
    schema: u32,
    action: Action<'a>,
}
#[derive(Serialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
enum Action<'a> {
    Read {
        path: &'a str,
        limit: usize,
    },
    ReadGuardedDocument {
        path: &'a str,
        limit: usize,
        manifest: &'a str,
    },
    Create {
        path: &'a str,
        source: &'a str,
    },
    Replace {
        path: &'a str,
        expected: Option<&'a str>,
        proposed: &'a str,
    },
    Sync {
        path: &'a str,
    },
    SyncAbsent {
        path: &'a str,
    },
    Remove {
        path: &'a str,
        expected: &'a str,
    },
    ListDocuments,
    ListMetadata,
    ListAssets,
    ReadAssetChunk {
        path: &'a str,
        offset: usize,
        limit: usize,
    },
    WriteAssetStage {
        token: &'a str,
        path: &'a str,
        offset: usize,
        hex: String,
    },
    PublishAssetStage {
        token: &'a str,
        path: &'a str,
        expected_len: usize,
        expected_sha256: &'a str,
    },
    ReplaceAssetStage {
        token: &'a str,
        path: &'a str,
        expected_sha256: &'a str,
        expected_len: usize,
        proposed_len: usize,
        proposed_sha256: &'a str,
    },
    DiscardAssetStage {
        token: &'a str,
        path: &'a str,
    },
    RemoveAsset {
        path: &'a str,
        expected_sha256: &'a str,
        expected_len: usize,
    },
    SupportsGuardedAssetDelete,
    VerifyCapabilitiesGuarded {
        manifest: Option<&'a str>,
        staged_manifest: Option<&'a str>,
    },
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Response {
    schema: u32,
    reply: Reply,
}
#[derive(Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case", deny_unknown_fields)]
enum Reply {
    Source {
        #[serde(deserialize_with = "required_option")]
        source: Option<String>,
    },
    RestoreIncomplete,
    Names {
        names: Vec<String>,
    },
    Written,
    Changed {
        #[serde(deserialize_with = "required_option")]
        observed: Option<String>,
    },
    Assets {
        entries: Vec<AssetEntry>,
    },
    AssetChunk {
        #[serde(deserialize_with = "required_option")]
        hex: Option<String>,
    },
    Flag {
        value: bool,
    },
}
pub struct CallbackResources {
    storage: Arc<dyn PlatformStorage>,
}
impl CallbackResources {
    pub fn new(storage: Arc<dyn PlatformStorage>) -> Self {
        Self { storage }
    }
    fn call(&self, action: Action<'_>) -> Result<Reply, CallbackFailure> {
        let request = serde_json::to_string(&Request { schema: 1, action })
            .map_err(|e| CallbackFailure(e.to_string()))?;
        if request.len() > MAX_NATIVE_WIRE_BYTES {
            return Err(CallbackFailure("native request wire limit exceeded".into()));
        }
        let result = self.storage.perform(request).map_err(CallbackFailure)?;
        if result.len() > MAX_NATIVE_WIRE_BYTES {
            return Err(CallbackFailure(
                "native response wire limit exceeded".into(),
            ));
        }
        let response: Response =
            serde_json::from_str(&result).map_err(|e| CallbackFailure(e.to_string()))?;
        if response.schema != 1 {
            return Err(CallbackFailure(
                "unsupported resource response version".into(),
            ));
        }
        Ok(response.reply)
    }
    fn written(&self, action: Action<'_>) -> Result<(), CallbackFailure> {
        match self.call(action)? {
            Reply::Written => Ok(()),
            _ => Err(CallbackFailure(
                "expected written resource acknowledgement".into(),
            )),
        }
    }
    fn source_limit(source: &str) -> Result<(), CallbackFailure> {
        if source.len() > MAX_NATIVE_SOURCE_BYTES {
            return Err(CallbackFailure(
                "native resource source limit exceeded".into(),
            ));
        }
        Ok(())
    }
}
impl ResourceIo for CallbackResources {
    type Error = CallbackFailure;
    fn read_guarded_document(
        &mut self,
        path: &DocumentPath,
        manifest: &str,
    ) -> Result<Option<GuardedDocumentRead>, Self::Error> {
        let observed = match self.call(Action::ReadGuardedDocument {
            path: path.as_str(),
            limit: dian_core::MAX_DOCUMENT_BYTES,
            manifest,
        })? {
            Reply::Source { source } => GuardedDocumentRead::Source(source),
            Reply::RestoreIncomplete => GuardedDocumentRead::RestoreIncomplete,
            Reply::Changed { observed } => GuardedDocumentRead::ManifestChanged(observed),
            _ => {
                return Err(CallbackFailure(
                    "expected guarded document read result".into(),
                ));
            }
        };
        Ok(Some(observed))
    }

    fn read_resource(&mut self, path: &str, limit: usize) -> Result<Option<String>, Self::Error> {
        let limit = limit.min(MAX_NATIVE_SOURCE_BYTES);
        match self.call(Action::Read { path, limit })? {
            Reply::Source { source } => {
                if source.as_ref().is_some_and(|s| s.len() > limit) {
                    return Err(CallbackFailure(
                        "resource response exceeds requested byte limit".into(),
                    ));
                }
                Ok(source)
            }
            _ => Err(CallbackFailure("expected source resource response".into())),
        }
    }
    fn create_resource(&mut self, path: &str, source: &str) -> Result<(), Self::Error> {
        Self::source_limit(source)?;
        self.written(Action::Create { path, source })
    }
    fn replace_resource(
        &mut self,
        path: &str,
        expected: Option<&str>,
        proposed: &str,
    ) -> Result<Replacement, Self::Error> {
        Self::source_limit(proposed)?;
        match self.call(Action::Replace {
            path,
            expected,
            proposed,
        })? {
            Reply::Written => Ok(Replacement::Written),
            Reply::Changed { observed } => Ok(Replacement::Changed { observed }),
            _ => Err(CallbackFailure(
                "expected replacement resource response".into(),
            )),
        }
    }
    fn sync_resource(&mut self, path: &str) -> Result<(), Self::Error> {
        self.written(Action::Sync { path })
    }
    fn sync_absent_resource(&mut self, path: &str) -> Result<(), Self::Error> {
        self.written(Action::SyncAbsent { path })
    }
    fn remove_resource(&mut self, path: &str, expected: &str) -> Result<(), Self::Error> {
        self.written(Action::Remove { path, expected })
    }
    fn list_documents(&mut self) -> Result<Vec<DocumentPath>, Self::Error> {
        match self.call(Action::ListDocuments)? {
            Reply::Names { names } => names
                .into_iter()
                .map(|p| DocumentPath::new(&p).map_err(|e| CallbackFailure(e.to_string())))
                .collect(),
            _ => Err(CallbackFailure("expected document names".into())),
        }
    }
    fn list_metadata(&mut self) -> Result<Vec<String>, Self::Error> {
        match self.call(Action::ListMetadata)? {
            Reply::Names { names } => Ok(names),
            _ => Err(CallbackFailure("expected metadata names".into())),
        }
    }
    fn list_assets(&mut self) -> Result<Vec<AssetEntry>, Self::Error> {
        match self.call(Action::ListAssets)? {
            Reply::Assets { entries } => Ok(entries),
            _ => Err(CallbackFailure("expected managed asset entries".into())),
        }
    }
    fn read_asset_chunk(
        &mut self,
        path: &str,
        offset: usize,
        limit: usize,
    ) -> Result<Option<Vec<u8>>, Self::Error> {
        let limit = limit.min(ASSET_CHUNK_BYTES);
        match self.call(Action::ReadAssetChunk {
            path,
            offset,
            limit,
        })? {
            Reply::AssetChunk { hex: None } => Ok(None),
            Reply::AssetChunk { hex: Some(hex) } => {
                decode_hex(&hex, limit).map(Some).map_err(|err| match err {
                    HexDecodeError::Length => CallbackFailure("invalid asset chunk length".into()),
                    HexDecodeError::Digit => CallbackFailure("invalid asset hex".into()),
                })
            }
            _ => Err(CallbackFailure("expected asset chunk bytes".into())),
        }
    }
    fn write_asset_stage(
        &mut self,
        token: &str,
        path: &str,
        offset: usize,
        bytes: &[u8],
    ) -> Result<(), Self::Error> {
        if bytes.len() > ASSET_CHUNK_BYTES {
            return Err(CallbackFailure("asset write chunk limit exceeded".into()));
        }
        self.written(Action::WriteAssetStage {
            token,
            path,
            offset,
            hex: encode_hex(bytes),
        })
    }
    fn publish_asset_stage(
        &mut self,
        token: &str,
        path: &str,
        expected_len: usize,
        expected_sha256: &str,
    ) -> Result<(), Self::Error> {
        self.written(Action::PublishAssetStage {
            token,
            path,
            expected_len,
            expected_sha256,
        })
    }
    fn replace_asset_stage(
        &mut self,
        token: &str,
        path: &str,
        expected_sha256: &str,
        expected_len: usize,
        proposed_len: usize,
        proposed_sha256: &str,
    ) -> Result<bool, Self::Error> {
        match self.call(Action::ReplaceAssetStage {
            token,
            path,
            expected_sha256,
            expected_len,
            proposed_len,
            proposed_sha256,
        })? {
            Reply::Flag { value } => Ok(value),
            _ => Err(CallbackFailure("expected boolean replacement reply".into())),
        }
    }
    fn discard_asset_stage(&mut self, token: &str, path: &str) -> Result<(), Self::Error> {
        self.written(Action::DiscardAssetStage { token, path })
    }
    fn remove_asset(
        &mut self,
        path: &str,
        expected_sha256: &str,
        expected_len: usize,
    ) -> Result<bool, Self::Error> {
        match self.call(Action::RemoveAsset {
            path,
            expected_sha256,
            expected_len,
        })? {
            Reply::Flag { value } => Ok(value),
            _ => Err(CallbackFailure("expected boolean removal reply".into())),
        }
    }
    fn supports_guarded_asset_delete(&self) -> bool {
        matches!(
            self.call(Action::SupportsGuardedAssetDelete),
            Ok(Reply::Flag { value: true })
        )
    }
    fn verify_capabilities_guarded(
        &mut self,
        manifest: Option<&str>,
        staged_manifest: Option<&str>,
    ) -> Result<bool, Self::Error> {
        if let Some(value) = manifest {
            Self::source_limit(value)?;
        }
        if let Some(value) = staged_manifest {
            Self::source_limit(value)?;
        }
        match self.call(Action::VerifyCapabilitiesGuarded {
            manifest,
            staged_manifest,
        })? {
            Reply::Written => Ok(true),
            Reply::Changed { .. } => Ok(false),
            _ => Err(CallbackFailure(
                "expected guarded capability probe reply".into(),
            )),
        }
    }
}

use crate::{HexDecodeError, NativeFailure, PlatformStorage, decode_hex, encode_hex};
use dian_application::{BACKUP_CHUNK_BYTES, BackupCoordinator, BackupIo, BackupNode, BackupTree};
use dian_core::{MAX_BACKUP_DEPTH, MAX_BACKUP_ENTRIES, RESTORE_MARKER, WorkspaceId};
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::sync::{Arc, Mutex};

#[cfg(test)]
#[path = "backup_tests.rs"]
mod tests;

pub struct BackupRuntime {
    state: Mutex<BackupCoordinator<CallbackBackup>>,
}
#[boltffi::export]
impl BackupRuntime {
    pub fn new(storage: Arc<dyn PlatformStorage>) -> Self {
        Self {
            state: Mutex::new(BackupCoordinator::new(CallbackBackup { storage })),
        }
    }
    pub fn inspect_backup(&self, workspace: String) -> Result<String, NativeFailure> {
        let workspace: WorkspaceId = workspace.parse()?;
        let preflight = self
            .state
            .lock()
            .map_err(|_| NativeFailure::Poisoned)?
            .inspect(workspace)
            .map_err(|e| NativeFailure::Storage(e.to_string()))?;
        Ok(json!({"schema":1,"preflight":preflight}).to_string())
    }
    pub fn export_backup(&self, workspace: String) -> Result<String, NativeFailure> {
        let workspace: WorkspaceId = workspace.parse()?;
        let receipt = self
            .state
            .lock()
            .map_err(|_| NativeFailure::Poisoned)?
            .export(workspace)
            .map_err(|e| NativeFailure::Storage(e.to_string()))?;
        Ok(json!({"schema":1,"receipt":receipt}).to_string())
    }
    pub fn restore_backup(&self) -> Result<String, NativeFailure> {
        let receipt = self
            .state
            .lock()
            .map_err(|_| NativeFailure::Poisoned)?
            .restore()
            .map_err(|e| NativeFailure::Storage(e.to_string()))?;
        Ok(json!({"schema":1,"receipt":receipt}).to_string())
    }
}
#[derive(Debug)]
struct CallbackError(String);
impl std::fmt::Display for CallbackError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(&self.0)
    }
}
impl std::error::Error for CallbackError {}
#[derive(Serialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
enum Action<'a> {
    List {
        tree: BackupTree,
        limit: usize,
        depth: usize,
    },
    Read {
        tree: BackupTree,
        path: &'a str,
        offset: usize,
        limit: usize,
    },
    CreateArchive,
    BeginRestore {
        forbidden_ancestor: &'a str,
    },
    CreateDirectory {
        path: &'a str,
    },
    CreateFile {
        path: &'a str,
    },
    Append {
        tree: BackupTree,
        path: &'a str,
        offset: usize,
        hex: String,
    },
    Sync {
        tree: BackupTree,
        path: &'a str,
    },
    ClearMarker {
        path: &'a str,
        expected: String,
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
    Done,
    Nodes { entries: Vec<BackupNode> },
    Bytes { hex: String },
}
struct CallbackBackup {
    storage: Arc<dyn PlatformStorage>,
}
impl CallbackBackup {
    fn call(&self, action: Action<'_>) -> Result<Reply, CallbackError> {
        let request = serde_json::to_string(&json!({"schema":1,"action":action}))
            .map_err(|e| CallbackError(e.to_string()))?;
        let result = self.storage.perform(request).map_err(CallbackError)?;
        if result.len() > crate::MAX_NATIVE_WIRE_BYTES {
            return Err(CallbackError("backup callback response limit".into()));
        }
        let response: Response =
            serde_json::from_str(&result).map_err(|e| CallbackError(e.to_string()))?;
        if response.schema != 1 {
            return Err(CallbackError("backup callback schema".into()));
        }
        Ok(response.reply)
    }
    fn done(&self, action: Action<'_>) -> Result<(), CallbackError> {
        match self.call(action)? {
            Reply::Done => Ok(()),
            _ => Err(CallbackError("missing backup acknowledgement".into())),
        }
    }
}
impl BackupIo for CallbackBackup {
    type Error = CallbackError;
    fn list(&mut self, tree: BackupTree) -> Result<Vec<BackupNode>, Self::Error> {
        match self.call(Action::List {
            tree,
            limit: MAX_BACKUP_ENTRIES + 1,
            depth: MAX_BACKUP_DEPTH,
        })? {
            Reply::Nodes { entries } => Ok(entries),
            _ => Err(CallbackError("missing backup listing".into())),
        }
    }
    fn read_chunk(
        &mut self,
        tree: BackupTree,
        path: &str,
        offset: usize,
        limit: usize,
    ) -> Result<Vec<u8>, Self::Error> {
        match self.call(Action::Read {
            tree,
            path,
            offset,
            limit,
        })? {
            Reply::Bytes { hex } => decode_hex(&hex, limit).map_err(|err| match err {
                HexDecodeError::Length => CallbackError("invalid backup chunk length".into()),
                HexDecodeError::Digit => CallbackError("invalid backup hex".into()),
            }),
            _ => Err(CallbackError("missing backup bytes".into())),
        }
    }
    fn create_archive(&mut self) -> Result<(), Self::Error> {
        self.done(Action::CreateArchive)
    }
    fn begin_restore(&mut self, forbidden_ancestor: &str) -> Result<(), Self::Error> {
        self.done(Action::BeginRestore { forbidden_ancestor })
    }
    fn create_directory(&mut self, path: &str) -> Result<(), Self::Error> {
        self.done(Action::CreateDirectory { path })
    }
    fn create_file(&mut self, path: &str) -> Result<(), Self::Error> {
        self.done(Action::CreateFile { path })
    }
    fn append(
        &mut self,
        tree: BackupTree,
        path: &str,
        offset: usize,
        bytes: &[u8],
    ) -> Result<(), Self::Error> {
        if bytes.len() > BACKUP_CHUNK_BYTES {
            return Err(CallbackError("backup write chunk limit".into()));
        }
        self.done(Action::Append {
            tree,
            path,
            offset,
            hex: encode_hex(bytes),
        })
    }
    fn sync(&mut self, tree: BackupTree, path: &str) -> Result<(), Self::Error> {
        self.done(Action::Sync { tree, path })
    }
    fn clear_marker(&mut self, expected: &[u8]) -> Result<(), Self::Error> {
        self.done(Action::ClearMarker {
            path: RESTORE_MARKER,
            expected: encode_hex(expected),
        })
    }
}

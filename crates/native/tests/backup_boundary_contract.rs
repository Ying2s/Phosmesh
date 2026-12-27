use dian_core::WorkspaceId;
use dian_native::{BackupRuntime, PlatformStorage};
use serde_json::{Value, json};
use std::sync::{Arc, Mutex};
type TestResult = Result<(), Box<dyn std::error::Error>>;
struct Replies {
    response: String,
    calls: Mutex<Vec<Value>>,
}
impl PlatformStorage for Replies {
    fn perform(&self, request: String) -> Result<String, String> {
        self.calls
            .lock()
            .map_err(|_| "calls")?
            .push(serde_json::from_str(&request).map_err(|e| e.to_string())?);
        Ok(self.response.clone())
    }
}
#[test]
fn backup_invalid_identity_and_malformed_resource_replies_cannot_authorize_output() -> TestResult {
    for response in ["{}".to_owned(), json!({"schema":99,"reply":{"kind":"nodes","entries":[]}}).to_string(),
        json!({"schema":1,"reply":{"kind":"done"}}).to_string(),
        json!({"schema":1,"reply":{"kind":"nodes","entries":[{"path":"../escape","directory":false}]}}).to_string()] {
        let platform=Arc::new(Replies { response, calls:Mutex::new(Vec::new()) });
        let runtime=BackupRuntime::new(platform.clone());
        assert!(runtime.export_backup("00000000-0000-0000-0000-000000000000".into()).is_err());
        assert!(platform.calls.lock().map_err(|_|"calls")?.is_empty());
        assert!(runtime.export_backup(WorkspaceId::new().to_string()).is_err());
        assert!(platform.calls.lock().map_err(|_|"calls")?.iter().all(|v| v["action"]["kind"]=="list"));
    }
    Ok(())
}

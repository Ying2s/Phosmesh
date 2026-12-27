//! The resource adapter must preserve bytes and require real platform acknowledgments.
use super::*;
use serde_json::Value;

type TestResult = Result<(), Box<dyn std::error::Error>>;

struct Platform {
    response: String,
    calls: Mutex<Vec<Value>>,
}
impl PlatformStorage for Platform {
    fn perform(&self, request: String) -> Result<String, String> {
        self.calls
            .lock()
            .map_err(|_| "platform lock")?
            .push(serde_json::from_str(&request).map_err(|e| e.to_string())?);
        Ok(self.response.clone())
    }
}
fn adapter(response: String) -> (CallbackBackup, Arc<Platform>) {
    let storage = Arc::new(Platform {
        response,
        calls: Mutex::new(Vec::new()),
    });
    (
        CallbackBackup {
            storage: storage.clone(),
        },
        storage,
    )
}
fn reply(value: Value) -> String {
    json!({"schema":1,"reply":value}).to_string()
}

#[test]
fn invalid_archive_never_returns_a_native_restore_receipt_or_authorizes_output() -> TestResult {
    let (_, platform) = adapter(reply(json!({"kind":"bytes","hex":"7b6261647d"})));
    let runtime = BackupRuntime::new(platform.clone());
    assert!(runtime.restore_backup().is_err());
    let calls = platform.calls.lock().map_err(|_| "calls")?;
    assert!(!calls.is_empty());
    assert!(calls.iter().all(|v| v["action"]["kind"] == "read"));
    Ok(())
}

#[test]
fn resource_listing_retains_entries_and_requests_the_restore_marker_allowance() -> TestResult {
    let (mut io, platform) = adapter(reply(json!({"kind":"nodes","entries":[
        {"path":"empty","directory":true},
        {"path":"binary.bin","directory":false}
    ]})));
    let nodes = io.list(BackupTree::Destination)?;
    assert_eq!(nodes.len(), 2);
    assert_eq!(nodes[0].path, "empty");
    assert!(nodes[0].directory);
    assert_eq!(nodes[1].path, "binary.bin");
    assert!(!nodes[1].directory);
    assert_eq!(
        platform.calls.lock().map_err(|_| "calls")?.as_slice(),
        &[
            json!({"schema":1,"action":{"kind":"list","tree":"destination","limit":50001,"depth":32}})
        ]
    );
    Ok(())
}

#[test]
fn resource_chunks_preserve_every_byte_and_reject_bad_hex_before_returning_content() -> TestResult {
    let expected: Vec<u8> = (0..=255).cycle().take(BACKUP_CHUNK_BYTES).collect();
    let encoded: String = expected.iter().map(|byte| format!("{byte:02x}")).collect();
    let (mut io, platform) = adapter(reply(json!({"kind":"bytes","hex":encoded})));
    assert_eq!(
        io.read_chunk(BackupTree::Source, "binary.bin", 17, 65536)?,
        expected
    );
    assert_eq!(
        platform.calls.lock().map_err(|_| "calls")?.as_slice(),
        &[
            json!({"schema":1,"action":{"kind":"read","tree":"source","path":"binary.bin","offset":17,"limit":65536}})
        ]
    );
    for (hex, message) in [
        ("123", "invalid backup chunk length"),
        ("000000", "invalid backup chunk length"),
        ("gg", "invalid backup hex"),
        ("AF", "invalid backup hex"),
        ("0/", "invalid backup hex"),
    ] {
        let (mut io, _) = adapter(reply(json!({"kind":"bytes","hex":hex})));
        assert_eq!(
            io.read_chunk(BackupTree::Source, "binary.bin", 0, 2)
                .err()
                .ok_or("accepted invalid chunk")?
                .to_string(),
            message
        );
    }
    let (mut io, _) = adapter(reply(json!({"kind":"bytes","hex":""})));
    assert!(io.read_chunk(BackupTree::Archive, "", 0, 2)?.is_empty());
    Ok(())
}

fn durable_commands(io: &mut CallbackBackup) -> Result<(), CallbackError> {
    io.create_archive()?;
    io.begin_restore(".dian/workspace.json")?;
    io.create_directory("empty")?;
    io.create_file("binary.bin")?;
    io.append(
        BackupTree::Destination,
        "binary.bin",
        7,
        &[0, 15, 16, 127, 255],
    )?;
    io.sync(BackupTree::Destination, "binary.bin")?;
    io.clear_marker(&[0x2a, 0xff])?;
    Ok(())
}

#[test]
fn durable_actions_reach_the_platform_with_exact_bytes_and_require_acknowledgment() -> TestResult {
    let (mut io, platform) = adapter(reply(json!({"kind":"done"})));
    durable_commands(&mut io)?;
    let actions: Vec<Value> = platform
        .calls
        .lock()
        .map_err(|_| "calls")?
        .iter()
        .map(|v| v["action"].clone())
        .collect();
    assert_eq!(
        actions,
        vec![
            json!({"kind":"create_archive"}),
            json!({"kind":"begin_restore","forbidden_ancestor":".dian/workspace.json"}),
            json!({"kind":"create_directory","path":"empty"}),
            json!({"kind":"create_file","path":"binary.bin"}),
            json!({"kind":"append","tree":"destination","path":"binary.bin","offset":7,"hex":"000f107fff"}),
            json!({"kind":"sync","tree":"destination","path":"binary.bin"}),
            json!({"kind":"clear_marker","path":RESTORE_MARKER,"expected":"2aff"}),
        ]
    );
    let (mut io, _) = adapter(reply(json!({"kind":"bytes","hex":""})));
    assert!(io.create_archive().is_err());
    assert!(io.begin_restore(".dian/workspace.json").is_err());
    assert!(io.create_directory("empty").is_err());
    assert!(io.create_file("binary.bin").is_err());
    assert!(io.append(BackupTree::Archive, "", 0, &[42]).is_err());
    assert!(io.sync(BackupTree::Destination, "").is_err());
    assert!(io.clear_marker(&[42]).is_err());
    Ok(())
}

#[test]
fn maximum_write_chunk_is_forwarded_and_the_next_byte_never_reaches_the_platform() -> TestResult {
    let (mut io, platform) = adapter(reply(json!({"kind":"done"})));
    let mut bytes = vec![0xff; BACKUP_CHUNK_BYTES];
    io.append(BackupTree::Archive, "", 0, &bytes)?;
    bytes.push(42);
    assert!(
        io.append(BackupTree::Archive, "", BACKUP_CHUNK_BYTES, &bytes)
            .is_err()
    );
    let calls = platform.calls.lock().map_err(|_| "calls")?;
    assert_eq!(calls.len(), 1);
    assert_eq!(calls[0]["action"]["hex"], "ff".repeat(BACKUP_CHUNK_BYTES));
    Ok(())
}

#[test]
fn response_budget_accepts_exact_wire_bytes_and_rejects_the_next_byte_before_decoding() -> TestResult
{
    for (size, message) in [
        (crate::MAX_NATIVE_WIRE_BYTES, "missing backup listing"),
        (
            crate::MAX_NATIVE_WIRE_BYTES + 1,
            "backup callback response limit",
        ),
    ] {
        let mut response = reply(json!({"kind":"done"}));
        response.extend(std::iter::repeat_n(' ', size - response.len()));
        let (mut io, _) = adapter(response);
        assert_eq!(
            io.list(BackupTree::Source)
                .err()
                .ok_or("accepted wrong response")?
                .to_string(),
            message
        );
    }
    Ok(())
}

#[test]
fn inspect_backup_reports_managed_media_and_budget_status_without_creating_archive() -> TestResult {
    struct MapPlatform(BTreeMap<String, (bool, Vec<u8>)>);
    impl PlatformStorage for MapPlatform {
        fn perform(&self, request: String) -> Result<String, String> {
            let value: Value = serde_json::from_str(&request).map_err(|e| e.to_string())?;
            let action = &value["action"];
            let reply = match action["kind"].as_str().ok_or("kind")? {
                "list" => json!({
                    "kind": "nodes",
                    "entries": self.0.iter().map(|(p, (directory, _))| json!({
                        "path": p,
                        "directory": directory,
                    })).collect::<Vec<_>>()
                }),
                "read" => {
                    let path = action["path"].as_str().ok_or("path")?;
                    let offset = action["offset"].as_u64().ok_or("offset")? as usize;
                    let limit = action["limit"].as_u64().ok_or("limit")? as usize;
                    let (_, bytes) = self.0.get(path).ok_or("missing")?;
                    let end = offset.saturating_add(limit).min(bytes.len());
                    json!({
                        "kind": "bytes",
                        "hex": encode_hex(bytes.get(offset..end).unwrap_or(&[]))
                    })
                }
                other => return Err(format!("unexpected mutating action in inspect: {other}")),
            };
            Ok(json!({"schema": 1, "reply": reply}).to_string())
        }
    }
    use std::collections::BTreeMap;
    let manifest = dian_core::WorkspaceManifest::new();
    let mut tree = BTreeMap::new();
    tree.insert(".dian".into(), (true, Vec::new()));
    tree.insert(
        ".dian/workspace.json".into(),
        (false, manifest.render()?.into_bytes()),
    );
    tree.insert("assets".into(), (true, Vec::new()));
    tree.insert("assets/videos".into(), (true, Vec::new()));
    tree.insert(
        "assets/videos/11111111-1111-4111-8111-111111111111.video.json".into(),
        (false, br#"{"schema":1}"#.to_vec()),
    );
    let runtime = BackupRuntime::new(Arc::new(MapPlatform(tree)));
    let parsed: Value = serde_json::from_str(&runtime.inspect_backup(manifest.id().to_string())?)?;
    assert_eq!(parsed["schema"], 1);
    assert_eq!(parsed["preflight"]["managed_asset_files"], 1);
    assert_eq!(parsed["preflight"]["external_video_links"], 1);
    assert!(parsed["preflight"]["over_limit_reason"].is_null());
    Ok(())
}

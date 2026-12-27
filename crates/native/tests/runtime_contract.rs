/* Native requests retain displayed baselines and route to existing Rust coordinators.
Invalid DTOs, broken callbacks and stale tokens never manufacture successful empty data. */
use dian_core::{
    CanvasId, ModuleId, OccurrenceId, OperationId, SegmentId, TrackId, WorkspaceManifest,
};
use dian_native::{NativeFailure, PlatformStorage, WorkspaceRuntime};
use serde_json::{Value, json};
use std::{
    collections::BTreeMap,
    sync::{Arc, Mutex},
};
type TestResult = Result<(), Box<dyn std::error::Error>>;
#[path = "support/draft_runtime.rs"]
mod draft_tests;
#[path = "support/line_runtime.rs"]
mod line_tests;
#[path = "support/points_runtime.rs"]
mod points_tests;
#[derive(Default)]
struct MemoryPlatform {
    files: Mutex<BTreeMap<String, String>>,
    assets: Mutex<BTreeMap<String, Vec<u8>>>,
    stages: Mutex<BTreeMap<String, Vec<u8>>>,
    disallow_guarded_delete: Mutex<bool>,
    calls: Mutex<Vec<String>>,
    override_reply: Mutex<Option<String>>,
    after_read: Mutex<Option<(String, String, String)>>,
    fail_once: Mutex<Option<(String, String)>>,
    probe_requests: Mutex<usize>,
    probe_executions: Mutex<usize>,
    post_probe_mutate: Mutex<Option<(String, Option<String>)>>,
}
impl PlatformStorage for MemoryPlatform {
    fn perform(&self, request: String) -> Result<String, String> {
        let r: Value = serde_json::from_str(&request).map_err(|e| e.to_string())?;
        self.calls
            .lock()
            .map_err(|_| "calls poisoned")?
            .push(request);
        if let Some(value) = self
            .override_reply
            .lock()
            .map_err(|_| "override poisoned")?
            .as_ref()
        {
            return Ok(value.clone());
        }
        let a = &r["action"];
        let kind = a["kind"].as_str().ok_or("kind")?;
        let path = a["path"].as_str().unwrap_or("");
        {
            let mut fail = self.fail_once.lock().map_err(|_| "fail_once poisoned")?;
            if fail.as_ref().is_some_and(|(k, p)| k == kind && p == path) {
                *fail = None;
                return Err("injected fault".into());
            }
        }
        let mut files = self.files.lock().map_err(|_| "files poisoned")?;
        let read = |path: &str, limit: usize| {
            let source = files.get(path);
            if source.is_some_and(|value| value.len() > limit) {
                return Err("provider byte limit exceeded");
            }
            Ok(source)
        };
        let reply = match kind {
            "read" => {
                let source = read(path, a["limit"].as_u64().ok_or("limit")? as usize)?;
                json!({"kind":"source","source":source})
            }
            "read_guarded_document" => {
                let limit = dian_core::MAX_WORKSPACE_BYTES;
                if read(dian_core::RESTORE_MARKER, limit)?.is_some() {
                    json!({"kind":"restore_incomplete"})
                } else {
                    let observed = read(".dian/workspace.json", limit)?;
                    let expected = a["manifest"].as_str().ok_or("manifest")?;
                    if observed.map(String::as_str) == Some(expected) {
                        let source = read(path, a["limit"].as_u64().ok_or("limit")? as usize)?;
                        json!({"kind":"source","source":source})
                    } else {
                        json!({"kind":"changed","observed":observed})
                    }
                }
            }
            "create" => {
                if files.contains_key(path) {
                    return Err("exclusive create: already exists".into());
                }
                files.insert(path.into(), a["source"].as_str().ok_or("source")?.into());
                json!({"kind":"written"})
            }
            "replace" => {
                if files.get(path).map(String::as_str) != a["expected"].as_str() {
                    json!({"kind":"changed","observed":files.get(path)})
                } else {
                    files.insert(
                        path.into(),
                        a["proposed"].as_str().ok_or("proposed")?.into(),
                    );
                    json!({"kind":"written"})
                }
            }
            "sync" => {
                if !files.contains_key(path) {
                    return Err("sync missing".into());
                }
                json!({"kind":"written"})
            }
            "sync_absent" => {
                if files.contains_key(path) {
                    return Err("sync absence target exists".into());
                }
                json!({"kind":"written"})
            }
            "remove" => {
                if files.get(path).map(String::as_str) != a["expected"].as_str() {
                    return Err("changed removal guard".into());
                }
                files.remove(path);
                json!({"kind":"written"})
            }
            "list_documents" => {
                json!({"kind":"names","names":files.keys().filter(|p|!p.starts_with(".dian/")).collect::<Vec<_>>()})
            }
            "list_metadata" => {
                json!({"kind":"names","names":files.keys().filter(|p|p.starts_with(".dian/")).collect::<Vec<_>>()})
            }
            "list_assets" => {
                let assets = self.assets.lock().map_err(|_| "assets poisoned")?;
                let entries: Vec<_> = assets
                    .iter()
                    .map(|(p, b)| json!({"path":p,"bytes":b.len()}))
                    .collect();
                json!({"kind":"assets","entries":entries})
            }
            "read_asset_chunk" => {
                let assets = self.assets.lock().map_err(|_| "assets poisoned")?;
                let offset = a["offset"].as_u64().ok_or("offset")? as usize;
                let limit = a["limit"].as_u64().ok_or("limit")? as usize;
                let hex = assets.get(path).map(|bytes| {
                    let end = offset.saturating_add(limit).min(bytes.len());
                    bytes
                        .get(offset..end)
                        .unwrap_or(&[])
                        .iter()
                        .map(|b| format!("{b:02x}"))
                        .collect::<String>()
                });
                json!({"kind":"asset_chunk","hex":hex})
            }
            "write_asset_stage" => {
                let mut stages = self.stages.lock().map_err(|_| "stages poisoned")?;
                let token = a["token"].as_str().ok_or("token")?;
                let offset = a["offset"].as_u64().ok_or("offset")? as usize;
                let hex = a["hex"].as_str().ok_or("hex")?;
                let (pairs, remainder) = hex.as_bytes().as_chunks::<2>();
                if !remainder.is_empty() {
                    return Err("odd hex length".into());
                }
                let decoded = pairs
                    .iter()
                    .map(|pair| {
                        u8::from_str_radix(
                            std::str::from_utf8(pair).map_err(|e| e.to_string())?,
                            16,
                        )
                        .map_err(|e| e.to_string())
                    })
                    .collect::<Result<Vec<u8>, String>>()?;
                let entry = stages.entry(format!("{token}:{path}")).or_default();
                if entry.len() != offset {
                    return Err("stage offset mismatch".into());
                }
                entry.extend_from_slice(&decoded);
                json!({"kind":"written"})
            }
            "publish_asset_stage" => {
                let mut stages = self.stages.lock().map_err(|_| "stages poisoned")?;
                let mut assets = self.assets.lock().map_err(|_| "assets poisoned")?;
                let token = a["token"].as_str().ok_or("token")?;
                let bytes = stages
                    .remove(&format!("{token}:{path}"))
                    .ok_or("missing stage")?;
                if assets.contains_key(path) {
                    return Err("exclusive asset create: already exists".into());
                }
                assets.insert(path.into(), bytes);
                json!({"kind":"written"})
            }
            "replace_asset_stage" => {
                let mut stages = self.stages.lock().map_err(|_| "stages poisoned")?;
                let mut assets = self.assets.lock().map_err(|_| "assets poisoned")?;
                let token = a["token"].as_str().ok_or("token")?;
                let expected_sha = a["expected_sha256"].as_str().ok_or("expected_sha256")?;
                let expected_len = a["expected_len"].as_u64().ok_or("expected_len")? as usize;
                let proposed = stages
                    .remove(&format!("{token}:{path}"))
                    .ok_or("missing stage")?;
                let ok = assets.get(path).is_some_and(|cur| {
                    cur.len() == expected_len && dian_core::fingerprint(cur) == expected_sha
                });
                if ok {
                    assets.insert(path.into(), proposed);
                }
                json!({"kind":"flag","value":ok})
            }
            "discard_asset_stage" => {
                let mut stages = self.stages.lock().map_err(|_| "stages poisoned")?;
                let token = a["token"].as_str().ok_or("token")?;
                stages.remove(&format!("{token}:{path}"));
                json!({"kind":"written"})
            }
            "remove_asset" => {
                if *self
                    .disallow_guarded_delete
                    .lock()
                    .map_err(|_| "disallow poisoned")?
                {
                    return Err("guarded delete disabled".into());
                }
                let mut assets = self.assets.lock().map_err(|_| "assets poisoned")?;
                let expected_sha = a["expected_sha256"].as_str().ok_or("expected_sha256")?;
                let expected_len = a["expected_len"].as_u64().ok_or("expected_len")? as usize;
                let ok = assets.get(path).is_some_and(|cur| {
                    cur.len() == expected_len && dian_core::fingerprint(cur) == expected_sha
                });
                if ok {
                    assets.remove(path);
                }
                json!({"kind":"flag","value":ok})
            }
            "supports_guarded_asset_delete" => {
                let disabled = *self
                    .disallow_guarded_delete
                    .lock()
                    .map_err(|_| "disallow poisoned")?;
                json!({"kind":"flag","value":!disabled})
            }
            "verify_capabilities_guarded" => {
                *self
                    .probe_requests
                    .lock()
                    .map_err(|_| "probe_requests poisoned")? += 1;
                let expected_manifest = a
                    .get("manifest")
                    .ok_or("missing manifest field")?
                    .as_str()
                    .map(str::to_owned);
                let expected_staged = a
                    .get("staged_manifest")
                    .ok_or("missing staged_manifest field")?
                    .as_str()
                    .map(str::to_owned);
                let restore_present = files.contains_key(dian_core::RESTORE_MARKER);
                let actual_manifest = files.get(".dian/workspace.json").cloned();
                let actual_staged = files.get(".dian/workspace.json.part").cloned();
                if restore_present
                    || actual_manifest != expected_manifest
                    || actual_staged != expected_staged
                {
                    json!({"kind":"changed","observed":actual_manifest})
                } else {
                    *self
                        .probe_executions
                        .lock()
                        .map_err(|_| "probe_executions poisoned")? += 1;
                    if let Some((target, replacement)) = self
                        .post_probe_mutate
                        .lock()
                        .map_err(|_| "post_probe_mutate poisoned")?
                        .take()
                    {
                        match replacement {
                            Some(value) => {
                                files.insert(target, value);
                            }
                            None => {
                                files.remove(&target);
                            }
                        }
                    }
                    json!({"kind":"written"})
                }
            }
            _ => return Err("unknown platform primitive".into()),
        };
        let mut delayed = self.after_read.lock().map_err(|_| "after read")?;
        if matches!(kind, "read" | "read_guarded_document")
            && reply["kind"] == "source"
            && delayed
                .as_ref()
                .is_some_and(|(trigger, _, _)| trigger == path)
        {
            let (_, target, source) = delayed.take().ok_or("missing delayed change")?;
            files.insert(target, source);
        }
        Ok(json!({"schema":1,"reply":reply}).to_string())
    }
}
fn request(
    runtime: &WorkspaceRuntime,
    view: Option<&str>,
    kind: &str,
    value: Value,
) -> Result<Value, Box<dyn std::error::Error>> {
    let command = if value.is_null() {
        json!({"kind":kind})
    } else {
        json!({"kind":kind,"value":value})
    };
    let r = runtime.execute(
        json!({"schema":1,"operation":OperationId::new(),"view":view,"command":command})
            .to_string(),
    )?;
    Ok(serde_json::from_str::<Value>(&r)?["result"].clone())
}

#[test]
fn editor_link_budget_rejects_new_content_before_any_durable_write() -> TestResult {
    let platform = Arc::new(MemoryPlatform::default());
    let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
    let scene = request(&runtime, None, "load", json!({"canvas":null}))?;
    let module = ModuleId::new();
    request(
        &runtime,
        scene["view"].as_str(),
        "create_module",
        json!({"module":module,"title":"small","color":"#123456","body":"small\n"}),
    )?;
    let scene = request(&runtime, None, "load", json!({"canvas":null}))?;
    let editor = request(
        &runtime,
        scene["view"].as_str(),
        "begin_edit",
        json!({"module":module}),
    )?;
    let before = platform.files.lock().map_err(|_| "files")?.clone();
    let body = "[x](https://example.com)\n".repeat(10001);
    assert!(
        request(
            &runtime,
            scene["view"].as_str(),
            "save_edit",
            json!({"edit":editor["edit"],"title":"small","color":"#123456","body":body})
        )
        .is_err()
    );
    assert_eq!(*platform.files.lock().map_err(|_| "files")?, before);
    assert!(
        request(
            &runtime,
            scene["view"].as_str(),
            "create_module",
            json!({"module":ModuleId::new(),"title":"too many links","color":"#123456","body":body})
        )
        .is_err()
    );
    assert_eq!(*platform.files.lock().map_err(|_| "files")?, before);
    let path = format!("{module}.md");
    let mut external = dian_core::Document::parse(before.get(&path).ok_or("module source")?)?;
    external.body = body;
    platform
        .files
        .lock()
        .map_err(|_| "files")?
        .insert(path, external.render()?);
    let external_before = platform.files.lock().map_err(|_| "files")?.clone();
    assert!(
        request(
            &runtime,
            scene["view"].as_str(),
            "save_edit",
            json!({"edit":editor["edit"],"title":"local title","color":"#123456","body":"small\n"})
        )
        .is_err()
    );
    assert_eq!(
        *platform.files.lock().map_err(|_| "files")?,
        external_before
    );
    Ok(())
}

#[test]
fn foreground_observation_preserves_edit_baselines_and_never_acknowledges_graph_changes()
-> TestResult {
    use dian_core::{Document, Graph, GraphState};
    let platform = Arc::new(MemoryPlatform::default());
    let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
    let doc = Document::new("Original title".into(), "#123456".parse()?);
    let path = format!("{}.md", doc.id());
    platform
        .files
        .lock()
        .map_err(|_| "files")?
        .insert(path.clone(), doc.render()?);
    let scene = request(&runtime, None, "load", json!({"canvas":null}))?;
    let editor = request(
        &runtime,
        scene["view"].as_str(),
        "begin_edit",
        json!({"module":doc.id()}),
    )?;
    assert_eq!(
        request(
            &runtime,
            scene["view"].as_str(),
            "observe",
            json!({"canvas":null})
        )?["kind"],
        "unchanged"
    );
    let mut external = doc.clone();
    external.front.dian.title = "External title".into();
    platform
        .files
        .lock()
        .map_err(|_| "files")?
        .insert(path.clone(), external.render()?);
    let observed = request(
        &runtime,
        scene["view"].as_str(),
        "observe",
        json!({"canvas":null}),
    )?;
    assert_eq!(observed["modules"][0]["title"], "External title");
    assert_ne!(observed["view"], scene["view"]);
    platform
        .files
        .lock()
        .map_err(|_| "files")?
        .insert("duplicate.md".into(), external.render()?);
    assert!(
        request(
            &runtime,
            observed["view"].as_str(),
            "observe",
            json!({"canvas":null})
        )
        .is_err()
    );
    platform
        .files
        .lock()
        .map_err(|_| "files")?
        .remove("duplicate.md");
    assert_eq!(
        request(
            &runtime,
            observed["view"].as_str(),
            "observe",
            json!({"canvas":null})
        )?["kind"],
        "unchanged"
    );
    let graph = GraphState::new(Graph::default())?.render()?;
    platform
        .files
        .lock()
        .map_err(|_| "files")?
        .insert(".dian/graph.json".into(), graph.clone());
    assert_eq!(
        request(
            &runtime,
            observed["view"].as_str(),
            "observe",
            json!({"canvas":null})
        )?["kind"],
        "external_graph_changed"
    );
    assert!(
        !platform
            .files
            .lock()
            .map_err(|_| "files")?
            .contains_key(".dian/pending.jsonl")
    );
    let saved = request(
        &runtime,
        observed["view"].as_str(),
        "save_edit",
        json!({"edit":editor["edit"],"title":"Original title","color":"#123456","body":"Local body\n"}),
    )?;
    assert_eq!(saved["kind"], "committed");
    let files = platform.files.lock().map_err(|_| "files")?;
    let merged = Document::parse(&files[&path])?;
    assert_eq!(merged.front.dian.title, "External title");
    assert_eq!(merged.body, "Local body\n");
    assert_eq!(files[".dian/graph.json"], graph);
    Ok(())
}

#[test]
fn native_tag_navigation_keeps_graph_bytes_and_rejects_stale_pages_and_lost_targets() -> TestResult
{
    use dian_core::{
        BlockId, Canvas, Document, Graph, GraphEdit, GraphState, Narrative, Occurrence, Tag, TagId,
    };
    let platform = Arc::new(MemoryPlatform::default());
    let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
    let mut doc = Document::new("Search shared".into(), "#123456".parse()?);
    let paragraph = BlockId::new();
    let lost = BlockId::new();
    let tag = TagId::new();
    doc.body = format!(
        "<!-- dian:block:{paragraph} -->\nSearch target α\n{}\n",
        dian_core::module_reference(doc.id(), "Self link", Some(paragraph))
    );
    doc.front
        .dian
        .paragraph_tags
        .insert(paragraph, [tag].into());
    doc.front.dian.paragraph_tags.insert(lost, [tag].into());
    let canvas = CanvasId::new();
    let parent = OccurrenceId::new();
    let mut graph = GraphState::new(Graph::default())?
        .apply(GraphEdit::CreateTag(Tag {
            id: tag,
            title: "Search tag".into(),
            color: "#abcdef".parse()?,
        }))?
        .apply(GraphEdit::CreateCanvas(Canvas {
            id: canvas,
            title: "Search canvas".into(),
            narrative: Narrative::Mindmap,
            owner: None,
            direction: None,
        }))?;
    let mut target = parent;
    for index in 0..101 {
        target = if index == 0 {
            parent
        } else {
            OccurrenceId::new()
        };
        graph = graph.apply(GraphEdit::AddOccurrence(Occurrence {
            id: target,
            module: doc.id(),
            canvas,
            parent: if index == 0 { None } else { Some(parent) },
            x: 0.0,
            y: 0.0,
            pinned: true,
            collapsed: index == 0,
            hide_subcanvas: false,
            date: None,
            segment: None,
            order: 0,
            shape: None,
            width: None,
            height: None,
            track: None,
            schedule: None,
        }))?;
    }
    let baseline = graph.render()?;
    let path = format!("{}.md", doc.id());
    {
        let mut files = platform.files.lock().map_err(|_| "files")?;
        files.insert(path.clone(), doc.render()?);
        files.insert(".dian/graph.json".into(), baseline.clone());
    }
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(
        scene["canvas_view"]["nodes"]
            .as_array()
            .ok_or("nodes")?
            .len(),
        1
    );
    let query =
        json!({"kind":"query","value":{"canvas":canvas,"tags":[tag],"mode":"all","text":""}});
    let mut query_tags: Vec<_> = (0..64).map(|_| TagId::new()).collect();
    request(
        &runtime,
        scene["view"].as_str(),
        "tags",
        json!({"kind":"query","value":{"canvas":canvas,"tags":query_tags,"mode":"all","text":""}}),
    )?;
    query_tags.push(TagId::new());
    assert!(request(&runtime, scene["view"].as_str(), "tags", json!({"kind":"query","value":{"canvas":canvas,"tags":query_tags,"mode":"all","text":""}})).is_err());
    let first = request(&runtime, scene["view"].as_str(), "tags", query.clone())?;
    assert_eq!(first["total"], 202);
    let first_hits = first["hits"].as_array().ok_or("hits")?;
    assert_eq!(first_hits.len(), 100);
    assert!(first_hits[0]["title_spans"].is_array());
    assert!(first_hits[0]["excerpt_spans"].is_array());
    assert_eq!(
        first_hits[0]["matched_tags"]
            .as_array()
            .ok_or("matched_tags")?,
        &vec![json!(tag.to_string())]
    );
    let second = request(
        &runtime,
        scene["view"].as_str(),
        "tags",
        json!({"kind":"page","value":{"search":first["search"],"offset":100}}),
    )?;
    assert_eq!(second["next"], 200);
    let last = request(
        &runtime,
        scene["view"].as_str(),
        "tags",
        json!({"kind":"page","value":{"search":first["search"],"offset":200}}),
    )?;
    assert_eq!(last["hits"].as_array().ok_or("hits")?.len(), 2);
    assert!(last["next"].is_null());
    let empty = request(
        &runtime,
        scene["view"].as_str(),
        "tags",
        json!({"kind":"page","value":{"search":first["search"],"offset":202}}),
    )?;
    assert!(empty["hits"].as_array().ok_or("hits")?.is_empty());

    assert!(
        request(
            &runtime,
            scene["view"].as_str(),
            "tags",
            json!({"kind":"page","value":{"search":first["search"],"offset":203}})
        )
        .is_err()
    );
    request(&runtime, scene["view"].as_str(), "tags", query)?;
    assert!(
        request(
            &runtime,
            scene["view"].as_str(),
            "tags",
            json!({"kind":"page","value":{"search":first["search"],"offset":0}})
        )
        .is_err()
    );
    assert!(request(&runtime,scene["view"].as_str(),"tags",json!({"kind":"locate","value":{"module":doc.id(),"occurrence":target,"paragraph":lost}})).is_err());
    let focused = request(
        &runtime,
        scene["view"].as_str(),
        "tags",
        json!({"kind":"locate","value":{"module":doc.id(),"occurrence":target,"paragraph":paragraph}}),
    )?;
    assert_eq!(focused["temporary_focus"], target.to_string());
    assert!(
        focused["canvas_view"]["nodes"]
            .as_array()
            .ok_or("nodes")?
            .iter()
            .any(|n| n["occurrence"]["id"] == target.to_string())
    );
    let editor = request(
        &runtime,
        focused["view"].as_str(),
        "tags",
        json!({"kind":"edit_target","value":{"module":doc.id(),"paragraph":paragraph}}),
    )?;
    assert_eq!(
        editor["paragraphs"].as_array().ok_or("paragraphs")?.len(),
        2
    );
    assert_eq!(editor["links"][0]["target"]["module"], doc.id().to_string());
    assert_eq!(
        editor["links"][0]["target"]["paragraph"],
        paragraph.to_string()
    );
    assert_eq!(
        editor["reference"],
        dian_core::module_reference(doc.id(), &doc.front.dian.title, None)
    );
    assert!(
        editor["paragraphs"]
            .as_array()
            .ok_or("paragraphs")?
            .iter()
            .any(|p| p["id"] == lost.to_string() && p["reference"].is_null())
    );
    assert!(
        editor["paragraphs"]
            .as_array()
            .ok_or("paragraphs")?
            .iter()
            .any(|p| p["id"] == paragraph.to_string()
                && p["reference"]
                    .as_str()
                    .is_some_and(|r| r.contains(&format!("#{paragraph}"))))
    );
    assert!(request(&runtime,focused["view"].as_str(),"tags",json!({"kind":"attach","value":{"edit":editor["edit"],"target":{"kind":"module"},"tag":TagId::new(),"attached":true}})).is_err());
    let files = platform.files.lock().map_err(|_| "files")?;
    assert_eq!(files[".dian/graph.json"], baseline);
    assert_eq!(files[&path], doc.render()?);
    assert!(!files.contains_key(".dian/pending.jsonl"));
    drop(files);
    let unchanged = platform.files.lock().map_err(|_| "files")?.clone();
    assert!(request(&runtime,focused["view"].as_str(),"tags",json!({"kind":"attach","value":{"edit":OperationId::new(),"target":{"kind":"module"},"tag":tag,"attached":true}})).is_err());
    assert_eq!(*platform.files.lock().map_err(|_| "files")?, unchanged);
    request(
        &runtime,
        focused["view"].as_str(),
        "tags",
        json!({"kind":"attach","value":{"edit":editor["edit"],"target":{"kind":"module"},"tag":tag,"attached":true}}),
    )?;
    let saved = platform
        .files
        .lock()
        .map_err(|_| "files")?
        .get(&path)
        .ok_or("saved")?
        .clone();
    assert!(Document::parse(&saved)?.front.dian.tags.contains(&tag));

    Ok(())
}

#[test]
fn native_recovery_routes_recycle_and_syncs_absence_before_acknowledging_removal() -> TestResult {
    use dian_application::{RecycleArchive, RecycleTransaction, TrashCatalog, TrashStatus};
    use dian_core::{RecycleTarget, WorkspaceManifest};
    let platform = Arc::new(MemoryPlatform::default());
    let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
    let scene = request(&runtime, None, "load", json!({"canvas":null}))?;
    request(
        &runtime,
        scene["view"].as_str(),
        "graph",
        json!({"create":true,"edits":[]}),
    )?;
    let scene = request(&runtime, None, "load", json!({"canvas":null}))?;
    let module = ModuleId::new();
    request(
        &runtime,
        scene["view"].as_str(),
        "create_module",
        json!({"module":module,"title":"recycle","color":"#123456","body":"original bytes\n"}),
    )?;
    drop(runtime);
    let operation = OperationId::new();
    let path = format!("{module}.md");
    let (workspace, graph, original) = {
        let files = platform.files.lock().map_err(|_| "files")?;
        (
            WorkspaceManifest::parse(&files[".dian/workspace.json"])?.id(),
            files[".dian/graph.json"].clone(),
            files[&path].clone(),
        )
    };
    let archive = RecycleArchive::parse(
        &json!({"schema":1,"workspace":workspace,"operation":operation,
        "graph_baseline":graph,"target":RecycleTarget::Module(module),
        "documents":[{"module":module,"path":path,"source":original}],"missing":[]})
        .to_string(),
    )?
    .render()?;
    let journal = format!(
        "{}\n{}",
        json!({"schema":6,"workspace":workspace,"operation":operation,"target":"recycle"}),
        json!({"kind":"remove","archive":archive,"catalog_before":null})
    );
    RecycleTransaction::parse_journal(&journal)?;
    platform
        .files
        .lock()
        .map_err(|_| "files")?
        .insert(".dian/pending.jsonl".into(), journal);
    let runtime = WorkspaceRuntime::new(platform.clone(), false)?;
    let receipt = request(&runtime, None, "recover", Value::Null)?;
    assert_eq!(receipt["kind"], "committed");
    assert_eq!(receipt["target"], "recycle");
    assert_eq!(receipt["operation"], operation.to_string());
    assert!(
        platform
            .calls
            .lock()
            .map_err(|_| "calls")?
            .iter()
            .any(|call| {
                serde_json::from_str::<Value>(call).is_ok_and(|v| {
                    v["action"]["kind"] == "sync_absent" && v["action"]["path"] == path
                })
            })
    );
    drop(runtime);
    let restoration = OperationId::new();
    let catalog = {
        let files = platform.files.lock().map_err(|_| "files")?;
        assert!(!files.contains_key(&path));
        assert!(!files.contains_key(".dian/pending.jsonl"));
        assert_eq!(files[&format!(".dian/trash/{operation}.json")], archive);
        files[".dian/trash-index.json"].clone()
    };
    let restore = format!(
        "{}\n{}",
        json!({"schema":6,"workspace":workspace,"operation":restoration,"target":"recycle"}),
        json!({"kind":"restore","archive":archive,"catalog_before":catalog,"graph_before":graph,
            "placements":[],"guards":[],"content_path":path})
    );
    RecycleTransaction::parse_journal(&restore)?;
    platform
        .files
        .lock()
        .map_err(|_| "files")?
        .insert(".dian/pending.jsonl".into(), restore);
    let runtime = WorkspaceRuntime::new(platform.clone(), false)?;
    assert_eq!(
        request(&runtime, None, "recover", Value::Null)?["target"],
        "recycle"
    );
    let files = platform.files.lock().map_err(|_| "files")?;
    assert_eq!(files[&path], original);
    assert_eq!(
        TrashCatalog::parse(&files[".dian/trash-index.json"])?.items()[&operation].status,
        TrashStatus::Restored {
            operation: restoration
        }
    );
    Ok(())
}

#[test]
fn native_recycle_review_is_immutable_and_choices_preserve_lineage_and_versions() -> TestResult {
    use dian_application::{RecycleArchive, RecycleTransaction};
    use dian_core::{Document, RecycleTarget, WorkspaceManifest};
    for complete in [false, true] {
        let platform = Arc::new(MemoryPlatform::default());
        let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
        let scene = request(&runtime, None, "load", json!({"canvas":null}))?;
        request(
            &runtime,
            scene["view"].as_str(),
            "graph",
            json!({"create":true,"edits":[]}),
        )?;
        let scene = request(&runtime, None, "load", json!({"canvas":null}))?;
        let module = ModuleId::new();
        let path = format!("{module}.md");
        request(
            &runtime,
            scene["view"].as_str(),
            "create_module",
            json!({"module":module,"title":"recycle choice","color":"#123456","body":"before\n"}),
        )?;
        let operation = OperationId::new();
        let (journal, original, graph) = {
            let mut files = platform.files.lock().map_err(|_| "files")?;
            let workspace = WorkspaceManifest::parse(&files[".dian/workspace.json"])?.id();
            let original = files[&path].clone();
            let graph = files[".dian/graph.json"].clone();
            let archive = RecycleArchive::parse(&json!({"schema":1,"workspace":workspace,"operation":operation,"graph_baseline":graph,
                "target":RecycleTarget::Module(module),"documents":[{"module":module,"path":path,"source":original}],"missing":[]}).to_string())?.render()?;
            let journal = format!(
                "{}\n{}",
                json!({"schema":6,"workspace":workspace,"operation":operation,"target":"recycle"}),
                json!({"kind":"remove","archive":archive,"catalog_before":null})
            );
            RecycleTransaction::parse_journal(&journal)?;
            files.insert(".dian/pending.jsonl".into(), journal.clone());
            let mut changed = Document::parse(&original)?;
            changed.body = "first external".into();
            files.insert(path.clone(), changed.render()?);
            (journal, original, graph)
        };
        assert_eq!(
            request(&runtime, None, "recover", Value::Null)?["kind"],
            "pending_conflict"
        );
        let review = request(&runtime, None, "review_recycle", Value::Null)?;
        assert_eq!(review["kind"], "recycle_review");
        assert!(review["complete_error"].is_null() && review["restore_error"].is_null());
        let mut changed = Document::parse(&original)?;
        changed.body = "second external".into();
        platform
            .files
            .lock()
            .map_err(|_| "files")?
            .insert(path.clone(), changed.render()?);
        let stale = request(
            &runtime,
            None,
            "resolve_recycle",
            json!({"review":review["review"],"choice":"complete_original"}),
        )?;
        assert_eq!(stale["kind"], "pending_conflict");
        assert!(
            review["resources"]
                .as_array()
                .ok_or("resources")?
                .iter()
                .any(|r| r["observed"]
                    .as_str()
                    .is_some_and(|s| s.ends_with("first external")))
        );
        assert_eq!(
            platform.files.lock().map_err(|_| "files")?[".dian/pending.jsonl"],
            journal
        );
        let current = request(&runtime, None, "review_recycle", Value::Null)?;
        assert_ne!(review["review"], current["review"]);
        assert!(
            request(
                &runtime,
                None,
                "resolve_recycle",
                json!({"review":review["review"],"choice":"complete_original"})
            )
            .is_err()
        );
        let result = request(
            &runtime,
            None,
            "resolve_recycle",
            json!({"review":current["review"],"choice":if complete {"complete_original"} else {"restore_before"}}),
        )?;
        assert_eq!(result["kind"], "committed");
        let files = platform.files.lock().map_err(|_| "files")?;
        assert_eq!(
            files[&format!(".dian/superseded/{operation}.jsonl")],
            journal
        );
        let completed = &files[&format!(
            ".dian/completed/{}.jsonl",
            result["operation"].as_str().ok_or("operation")?
        )];
        assert!(completed.contains("second external"));
        RecycleTransaction::parse_journal(completed)?.verify_predecessor(&journal)?;
        assert!(!files.contains_key(".dian/pending.jsonl"));
        if complete {
            assert!(!files.contains_key(&path));
        } else {
            assert_eq!(files[&path], original);
            assert!(!files.contains_key(".dian/trash-index.json"));
        }
        assert_eq!(files[".dian/graph.json"], graph);
    }
    Ok(())
}
#[test]
fn native_graph_and_shared_content_flow_retains_original_guards_and_rejects_stale_views()
-> TestResult {
    let platform = Arc::new(MemoryPlatform::default());
    let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
    let scene = request(&runtime, None, "load", json!({"canvas":null}))?;
    let view = scene["view"].as_str().ok_or("view")?;
    assert!(scene["graph"].is_null());
    let canvas = CanvasId::new();
    let edits = json!([{"kind":"create_canvas","value":{"id":canvas,"title":"学习","narrative":"mindmap","owner":null}}]);
    assert_eq!(
        request(
            &runtime,
            Some(view),
            "graph",
            json!({"create":true,"edits":edits})
        )?["kind"],
        "committed"
    );
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let new_view = scene["view"].as_str().ok_or("new view")?;
    assert!(matches!(
        request(
            &runtime,
            Some(view),
            "graph",
            json!({"create":false,"edits":[]})
        )
        .err()
        .and_then(|e| e.downcast::<NativeFailure>().ok())
        .map(|e| *e),
        Some(NativeFailure::StaleSession)
    ));
    let module = ModuleId::new();
    request(
        &runtime,
        Some(new_view),
        "create_module",
        json!({"module":module,"title":"共享","color":"#123456","body":"正文\n"}),
    )?;
    let rebound = request(
        &runtime,
        Some(new_view),
        "rebind_documents",
        json!({"canvas":canvas}),
    )?;
    let token = rebound["view"].as_str().ok_or("rebound view")?;
    let mut edits = Vec::new();
    for _ in 0..2 {
        edits.push(json!({"kind":"add_occurrence","value":{"id":OccurrenceId::new(),"module":module,"canvas":canvas,"parent":null,"x":0.0,"y":0.0,"pinned":false,"collapsed":false,"hide_subcanvas":false,"date":null,"segment":null,"order":0}}));
    }
    request(
        &runtime,
        Some(token),
        "graph",
        json!({"create":false,"edits":edits}),
    )?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(
        scene["canvas_view"]["nodes"]
            .as_array()
            .ok_or("nodes")?
            .len(),
        2
    );
    assert_eq!(scene["modules"].as_array().ok_or("modules")?.len(), 1);
    let edit = request(
        &runtime,
        scene["view"].as_str(),
        "begin_edit",
        json!({"module":module}),
    )?;
    request(
        &runtime,
        None,
        "save_edit",
        json!({"edit":edit["edit"],"title":"共同新名","color":"#abcdef","body":"新正文\n"}),
    )?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(scene["modules"][0]["title"], "共同新名");
    assert_eq!(
        scene["canvas_view"]["nodes"]
            .as_array()
            .ok_or("nodes")?
            .len(),
        2
    );
    Ok(())
}
#[test]
fn malformed_versions_ids_and_callback_absence_fail_without_new_writes() -> TestResult {
    let platform = Arc::new(MemoryPlatform::default());
    let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
    let before = platform.files.lock().map_err(|_| "lock")?.clone();
    let calls = platform.calls.lock().map_err(|_| "lock")?.len();
    for bad in ["{}".to_owned(),json!({"schema":99,"operation":OperationId::new(),"view":null,"command":{"kind":"recover"}}).to_string(),json!({"schema":1,"operation":"00000000-0000-0000-0000-000000000000","view":null,"command":{"kind":"recover"}}).to_string()] {
        assert!(runtime.execute(bad).is_err());
    }
    assert_eq!(platform.calls.lock().map_err(|_| "lock")?.len(), calls);
    *platform.override_reply.lock().map_err(|_| "lock")? =
        Some(r#"{"schema":1,"reply":{"kind":"source"}}"#.into());
    assert!(request(&runtime, None, "load", json!({"canvas":null})).is_err());
    assert_eq!(*platform.files.lock().map_err(|_| "lock")?, before);
    Ok(())
}

struct ActiveRecycle {
    platform: Arc<MemoryPlatform>,
    runtime: WorkspaceRuntime,
    canvas: CanvasId,
    module: ModuleId,
    root: OccurrenceId,
    branch: OccurrenceId,
    peer: OccurrenceId,
}

#[test]
fn navigation_projects_the_admitted_snapshot_without_reading_graph_or_documents() -> TestResult {
    let fixture = ActiveRecycle::new()?;
    let initial = fixture.scene()?;
    let path = format!("{}.md", fixture.module);
    let graph_path = ".dian/graph.json";
    let old_graph = {
        let mut files = fixture.platform.files.lock().map_err(|_| "files")?;
        let mut changed = dian_core::Document::parse(&files[&path])?;
        changed.front.dian.title = "External title".into();
        files.insert(path, changed.render()?);
        let old = files[graph_path].clone();
        files.insert(graph_path.into(), format!("{old} "));
        old
    };
    fixture.platform.calls.lock().map_err(|_| "calls")?.clear();
    let home = request(
        &fixture.runtime,
        initial["view"].as_str(),
        "navigate",
        json!({"canvas":null}),
    )?;
    assert!(home["canvas_view"].is_null());
    let canvas = json!({"canvas":fixture.canvas});
    let reopened = request(
        &fixture.runtime,
        home["view"].as_str(),
        "navigate",
        canvas.clone(),
    )?;
    assert_eq!(reopened["canvas_view"], initial["canvas_view"]);
    assert_eq!(reopened["modules"], initial["modules"]);
    assert_eq!(reopened["graph"], initial["graph"]);
    {
        let calls = fixture.platform.calls.lock().map_err(|_| "calls")?;
        assert!(!calls.is_empty());
        for call in calls.iter() {
            let action = &serde_json::from_str::<Value>(call)?["action"];
            assert_eq!(action["kind"], "read");
            assert!(matches!(
                action["path"].as_str(),
                Some(
                    ".dian/restore-incomplete"
                        | ".dian/workspace.json"
                        | ".dian/pending.jsonl"
                        | ".dian/pending.jsonl.part"
                )
            ));
        }
    }
    let stale = request(
        &fixture.runtime,
        home["view"].as_str(),
        "navigate",
        canvas.clone(),
    );
    assert!(
        matches!(stale, Err(error) if error.downcast_ref::<NativeFailure>().is_some_and(|e| matches!(e, NativeFailure::StaleSession)))
    );
    let view = reopened["view"].as_str();
    assert!(
        request(
            &fixture.runtime,
            view,
            "navigate",
            json!({"canvas":CanvasId::new()})
        )
        .is_err()
    );
    assert_eq!(
        request(&fixture.runtime, view, "observe", canvas.clone())?["kind"],
        "external_graph_changed"
    );
    fixture
        .platform
        .files
        .lock()
        .map_err(|_| "files")?
        .insert(graph_path.into(), old_graph);
    assert_eq!(
        request(&fixture.runtime, view, "observe", canvas)?["modules"][0]["title"],
        "External title"
    );
    Ok(())
}

#[test]
fn committed_layout_shows_checked_graph_without_scanning_markdown() -> TestResult {
    let fixture = ActiveRecycle::new()?;
    let initial = fixture.scene()?;
    let graph_path = ".dian/graph.json";
    let commit = |scene: &Value, x: f64| {
        request(
            &fixture.runtime,
            scene["view"].as_str(),
            "graph",
            json!({
                "create": false,
                "edits": [{"kind":"update_layout","value":[{"occurrence":fixture.root,"x":x,"y":20.0,"pinned":false}]}]
            }),
        )
    };
    let show = |scene: &Value, receipt: &Value| {
        request(
            &fixture.runtime,
            scene["view"].as_str(),
            "show_committed_layout",
            json!({"commit":receipt["operation"]}),
        )
    };
    let receipt = commit(&initial, 451.0)?;
    assert_eq!(receipt["kind"], "committed");
    {
        let path = format!("{}.md", fixture.module);
        let mut files = fixture.platform.files.lock().map_err(|_| "files")?;
        let mut updated = dian_core::Document::parse(&files[&path])?;
        updated.front.dian.title = "Changed during layout".into();
        files.insert(path, updated.render()?);
    }
    fixture.platform.calls.lock().map_err(|_| "calls")?.clear();
    let updated = show(&initial, &receipt)?;
    assert_eq!(updated["kind"], "scene");
    assert_eq!(updated["modules"], initial["modules"]);
    assert_eq!(
        updated["graph"]["occurrences"][fixture.root.to_string()]["x"],
        451.0
    );
    {
        let calls = fixture.platform.calls.lock().map_err(|_| "calls")?;
        assert!(!calls.is_empty());
        for call in calls.iter() {
            let action = &serde_json::from_str::<Value>(call)?["action"];
            assert_eq!(action["kind"], "read");
            assert!(matches!(
                action["path"].as_str(),
                Some(
                    ".dian/restore-incomplete"
                        | ".dian/workspace.json"
                        | ".dian/pending.jsonl"
                        | ".dian/pending.jsonl.part"
                        | ".dian/graph.json"
                )
            ));
        }
    }
    assert!(matches!(show(&updated, &receipt),
        Err(error) if matches!(error.downcast_ref::<NativeFailure>(), Some(NativeFailure::StaleSession))));
    let observed = request(
        &fixture.runtime,
        updated["view"].as_str(),
        "observe",
        json!({"canvas":fixture.canvas}),
    )?;
    assert_eq!(observed["modules"][0]["title"], "Changed during layout");

    let receipt = commit(&observed, 705.0)?;
    let external = {
        let mut files = fixture.platform.files.lock().map_err(|_| "files")?;
        let source = format!("{} ", files[graph_path]);
        files.insert(graph_path.into(), source.clone());
        source
    };
    assert!(matches!(show(&observed, &receipt),
        Err(error) if matches!(error.downcast_ref::<NativeFailure>(), Some(NativeFailure::Protocol(message)) if message.contains("graph changed"))));
    assert_eq!(
        fixture.platform.files.lock().map_err(|_| "files")?[graph_path],
        external
    );
    assert_eq!(
        request(
            &fixture.runtime,
            observed["view"].as_str(),
            "observe",
            json!({"canvas":fixture.canvas})
        )?["kind"],
        "external_graph_changed"
    );
    Ok(())
}

#[test]
fn scan_reads_each_document_in_one_callback_and_accepts_valid_manifest_reformatting() -> TestResult
{
    let fixture = ActiveRecycle::new()?;
    let initial = fixture.scene()?;
    let path = format!("{}.md", fixture.module);
    let manifest = ".dian/workspace.json";
    let canvas = json!({"canvas":fixture.canvas});
    let observe = |scene: &Value| {
        request(
            &fixture.runtime,
            scene["view"].as_str(),
            "observe",
            canvas.clone(),
        )
    };
    let take_document_reads = || -> Result<Vec<Value>, Box<dyn std::error::Error>> {
        let mut calls = fixture.platform.calls.lock().map_err(|_| "calls")?;
        let mut actions = Vec::new();
        for call in calls.drain(..) {
            let request: Value = serde_json::from_str(&call)?;
            if request["action"]["path"] == path {
                actions.push(request["action"].clone());
            }
        }
        Ok(actions)
    };
    take_document_reads()?;
    assert_eq!(observe(&initial)?["kind"], "unchanged");
    let reads = take_document_reads()?;
    assert_eq!(reads.len(), 1);
    assert_eq!(reads[0]["kind"], "read_guarded_document");
    let reformatted = {
        let mut files = fixture.platform.files.lock().map_err(|_| "files")?;
        let reformatted = format!("{}\n", files[manifest]);
        files.insert(manifest.into(), reformatted.clone());
        let mut updated = dian_core::Document::parse(&files[&path])?;
        updated.front.dian.title = "Updated title".into();
        files.insert(path.clone(), updated.render()?);
        reformatted
    };
    let updated = observe(&initial)?;
    assert_eq!(updated["modules"][0]["title"], "Updated title");
    let reads = take_document_reads()?;
    assert_eq!(reads.len(), 2);
    assert_eq!(reads[0]["kind"], "read_guarded_document");
    assert_eq!(reads[1]["kind"], "read");

    assert_eq!(observe(&updated)?["kind"], "unchanged");
    let reads = take_document_reads()?;
    assert_eq!(reads.len(), 1);
    assert_eq!(reads[0]["kind"], "read_guarded_document");
    assert_eq!(reads[0]["manifest"], reformatted);
    Ok(())
}

#[test]
fn scan_rejects_new_workspace_identity_and_restore_marker_without_replacing_the_display()
-> TestResult {
    let fixture = ActiveRecycle::new()?;
    let initial = fixture.scene()?;
    let view = initial["view"].as_str();
    let canvas = json!({"canvas":fixture.canvas});
    let first = format!("{}.md", fixture.module);
    let extra = dian_core::Document::new("Extra".into(), "#123456".parse()?);
    let manifest = ".dian/workspace.json";
    let before = {
        let mut files = fixture.platform.files.lock().map_err(|_| "files")?;
        files.insert("zzz.md".into(), extra.render()?);
        files.clone()
    };
    for (target, replacement) in [
        (manifest, WorkspaceManifest::new().render()?),
        (dian_core::RESTORE_MARKER, "incomplete".into()),
    ] {
        *fixture.platform.after_read.lock().map_err(|_| "fault")? =
            Some((first.clone(), target.into(), replacement.clone()));
        assert!(request(&fixture.runtime, view, "observe", canvas.clone()).is_err());
        let mut expected = before.clone();
        expected.insert(target.into(), replacement);
        let mut files = fixture.platform.files.lock().map_err(|_| "files")?;
        assert_eq!(*files, expected);
        *files = before.clone();
    }
    let loaded = request(&fixture.runtime, view, "observe", canvas)?;
    assert!(loaded["modules"].as_array().ok_or("modules")?.len() > 1);
    Ok(())
}

#[test]
fn scene_reads_reject_pending_evidence_without_promoting_it() -> TestResult {
    use dian_application::GraphTransaction;
    use dian_core::{Graph, GraphState};
    let platform = Arc::new(MemoryPlatform::default());
    let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
    let canvas = json!({"canvas":null});
    let scene = request(&runtime, None, "load", canvas.clone())?;
    let view = scene["view"].as_str();
    let operation = OperationId::new();
    let workspace = runtime.workspace_identity()?.parse()?;
    let journal =
        GraphTransaction::create(workspace, operation, &GraphState::new(Graph::default())?)?
            .render_journal()?;
    let published = ".dian/pending.jsonl";
    let staged = ".dian/pending.jsonl.part";
    for records in [
        vec![(published, journal.as_str())],
        vec![(staged, journal.as_str())],
        vec![(published, journal.as_str()), (staged, journal.as_str())],
    ] {
        let before = {
            let mut files = platform.files.lock().map_err(|_| "files")?;
            for (path, source) in &records {
                files.insert((*path).into(), (*source).into());
            }
            files.clone()
        };
        for command in ["navigate", "load", "observe"] {
            let failure = request(&runtime, view, command, canvas.clone());
            assert!(
                matches!(
                    failure,
                    Err(error) if matches!(error.downcast_ref::<NativeFailure>(), Some(NativeFailure::Pending(id)) if id == &operation.to_string())
                ),
                "{command} with {records:?}"
            );
            assert_eq!(*platform.files.lock().map_err(|_| "files")?, before);
        }
        let mut files = platform.files.lock().map_err(|_| "files")?;
        for (path, _) in records {
            files.remove(path);
        }
    }
    let invalid = {
        let mut files = platform.files.lock().map_err(|_| "files")?;
        files.insert(published.into(), journal.clone());
        files.insert(staged.into(), "corrupt".into());
        files.clone()
    };
    for command in ["navigate", "load", "observe"] {
        let failure = request(&runtime, view, command, canvas.clone());
        assert!(
            matches!(failure, Err(error) if matches!(error.downcast_ref::<NativeFailure>(), Some(NativeFailure::Storage(_))))
        );
        assert_eq!(*platform.files.lock().map_err(|_| "files")?, invalid);
    }
    {
        let mut files = platform.files.lock().map_err(|_| "files")?;
        files.remove(published);
        files.remove(staged);
    }
    let marker = dian_core::RESTORE_MARKER;
    platform
        .files
        .lock()
        .map_err(|_| "files")?
        .insert(marker.into(), String::new());
    assert!(request(&runtime, view, "navigate", canvas.clone()).is_err());
    platform.files.lock().map_err(|_| "files")?.remove(marker);
    assert_eq!(
        request(&runtime, view, "navigate", canvas.clone())?["kind"],
        "scene"
    );
    platform
        .files
        .lock()
        .map_err(|_| "files")?
        .insert(staged.into(), journal);
    assert_eq!(
        request(&runtime, None, "recover", json!(null))?["kind"],
        "committed"
    );
    assert_eq!(request(&runtime, None, "load", canvas)?["kind"], "scene");
    assert!(
        !platform
            .files
            .lock()
            .map_err(|_| "files")?
            .contains_key(staged)
    );
    Ok(())
}

impl ActiveRecycle {
    fn new() -> Result<Self, Box<dyn std::error::Error>> {
        let platform = Arc::new(MemoryPlatform::default());
        let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
        let scene = request(&runtime, None, "load", json!({"canvas":null}))?;
        let module = ModuleId::new();
        request(
            &runtime,
            scene["view"].as_str(),
            "create_module",
            json!({"module":module,"title":"shared","color":"#123456","body":"original bytes\n"}),
        )?;
        let scene = request(&runtime, None, "load", json!({"canvas":null}))?;
        let canvas = CanvasId::new();
        let (root, branch, peer) = (
            OccurrenceId::new(),
            OccurrenceId::new(),
            OccurrenceId::new(),
        );
        let mut edits = vec![
            json!({"kind":"create_canvas","value":{"id":canvas,"title":"active","narrative":"mindmap","owner":null}}),
        ];
        for (id, parent) in [(root, None), (branch, Some(root)), (peer, None)] {
            edits.push(json!({"kind":"add_occurrence","value":{"id":id,"module":module,"canvas":canvas,"parent":parent,"x":0.0,"y":0.0,"pinned":true,"collapsed":false,"hide_subcanvas":false,"date":null,"segment":null,"order":0}}));
        }
        request(
            &runtime,
            scene["view"].as_str(),
            "graph",
            json!({"create":true,"edits":edits}),
        )?;
        Ok(Self {
            platform,
            runtime,
            canvas,
            module,
            root,
            branch,
            peer,
        })
    }
    fn scene(&self) -> Result<Value, Box<dyn std::error::Error>> {
        request(&self.runtime, None, "load", json!({"canvas":self.canvas}))
    }
    fn action(
        &self,
        scene: &Value,
        kind: &str,
        value: Value,
    ) -> Result<Value, Box<dyn std::error::Error>> {
        let action = if value.is_null() {
            json!({"kind":kind})
        } else {
            json!({"kind":kind,"value":value})
        };
        request(&self.runtime, scene["view"].as_str(), "recycle", action)
    }
    fn files(&self) -> Result<BTreeMap<String, String>, Box<dyn std::error::Error>> {
        Ok(self.platform.files.lock().map_err(|_| "files")?.clone())
    }
}

#[test]
fn permanent_canvas_deletion_receipt_uses_commit_request_identity() -> TestResult {
    let f = ActiveRecycle::new()?;
    let scene = f.scene()?;
    let before = f.files()?;
    let preview = f.action(
        &scene,
        "preview_canvas_deletion",
        json!({"canvas": f.canvas}),
    )?;
    assert_eq!(preview["exclusive"], 1);
    assert_eq!(f.files()?, before);

    let operation = OperationId::new();
    let response: Value = serde_json::from_str(
        &f.runtime.execute(
            json!({
                "schema": 1,
                "operation": operation,
                "view": scene["view"],
                "command": {"kind": "recycle", "value": {
                    "kind": "delete_canvas",
                    "value": {"review": preview["review"]},
                }},
            })
            .to_string(),
        )?,
    )?;
    assert_ne!(response["operation"], preview["review"]);
    assert_eq!(response["result"]["operation"], response["operation"]);
    assert_eq!(response["result"]["kind"], "committed");

    let after = f.files()?;
    let receipt = dian_application::TransactionRecord::parse_journal(
        &after[&format!(".dian/completed/{operation}.jsonl")],
    )?;
    assert_eq!(receipt.operation(), operation);
    assert!(!after.contains_key(&format!("{}.md", f.module)));
    assert!(!after.contains_key(".dian/pending.jsonl"));
    assert!(!after.contains_key(".dian/trash-index.json"));
    Ok(())
}

#[test]
fn active_recycle_preview_is_read_only_and_local_global_scopes_restore_exact_content() -> TestResult
{
    for global in [false, true] {
        let f = ActiveRecycle::new()?;
        let scene = f.scene()?;
        let before = f.files()?;
        let target = if global {
            json!({"kind":"module","id":f.module})
        } else {
            json!({"kind":"occurrence","id":f.root})
        };
        let preview = f.action(&scene, "preview_removal", json!({"target":target}))?;
        assert_eq!(
            f.files()?,
            before,
            "preview must not create pending/archive"
        );
        assert_eq!(
            preview["summary"]["occurrences"]
                .as_array()
                .ok_or("occurrences")?
                .len(),
            if global { 3 } else { 2 }
        );
        assert_eq!(preview["summary"]["content_target"].is_null(), !global);
        assert_eq!(
            preview["summary"]["shared_modules"]
                .as_array()
                .ok_or("sharing")?
                .len(),
            usize::from(!global)
        );
        let result = f.action(&scene, "commit", json!({"review":preview["review"]}))?;
        assert_eq!(result["kind"], "committed");
        assert!(
            f.action(&scene, "commit", json!({"review":preview["review"]}))
                .is_err()
        );
        let path = format!("{}.md", f.module);
        let removed = f.files()?;
        assert_eq!(removed.contains_key(&path), !global);
        let graph = dian_core::GraphState::parse(&removed[".dian/graph.json"])?;
        assert_eq!(graph.graph().occurrences.len(), usize::from(!global));
        if !global {
            assert!(graph.graph().occurrences.contains_key(&f.peer));
        }
        let scene = f.scene()?;
        let listing = f.action(&scene, "list", Value::Null)?;
        assert_eq!(listing["entries"].as_array().ok_or("entries")?.len(), 1);
        let entry = &listing["entries"][0];
        let restored_path = "restored/note.md";
        let preview = f.action(&scene, "preview_restoration", json!({"trash":listing["trash"],"entry":entry["entry"],"placements":[],"content_path":if global { Some(restored_path) } else { None }}))?;
        assert_eq!(f.files()?, removed);
        assert_eq!(preview["restoration"], true);
        assert_eq!(
            f.action(&scene, "commit", json!({"review":preview["review"]}))?["kind"],
            "committed"
        );
        let after = f.files()?;
        assert_eq!(
            dian_core::GraphState::parse(&after[".dian/graph.json"])?
                .graph()
                .occurrences
                .len(),
            3
        );
        assert_eq!(
            after[if global { restored_path } else { &path }],
            before[&path]
        );
        assert_eq!(
            after[&format!(
                ".dian/trash/{}.json",
                result["operation"].as_str().ok_or("operation")?
            )],
            removed[&format!(
                ".dian/trash/{}.json",
                result["operation"].as_str().ok_or("operation")?
            )]
        );
        let scene = f.scene()?;
        let history = f.action(&scene, "list", Value::Null)?;
        assert_eq!(history["entries"][0]["restored"], true);
        assert!(f.action(&scene, "preview_restoration", json!({"trash":history["trash"],"entry":entry["entry"],"placements":[],"content_path":null})).is_err());
    }
    Ok(())
}

#[test]
fn active_recycle_never_refreshes_reviewed_graph_document_or_catalog_guards() -> TestResult {
    for changed in ["graph", "document", "catalog"] {
        let f = ActiveRecycle::new()?;
        let scene = f.scene()?;
        let preview = f.action(
            &scene,
            "preview_removal",
            json!({"target":{"kind":"module","id":f.module}}),
        )?;
        let path = match changed {
            "graph" => ".dian/graph.json".to_owned(),
            "document" => format!("{}.md", f.module),
            _ => ".dian/trash-index.json".to_owned(),
        };
        {
            let mut files = f.platform.files.lock().map_err(|_| "files")?;
            let source = if changed == "catalog" {
                dian_application::TrashCatalog::empty(
                    dian_core::WorkspaceManifest::parse(&files[".dian/workspace.json"])?.id(),
                )
                .render()?
            } else {
                format!("{}\n", files[&path])
            };
            files.insert(path.clone(), source);
        }
        let external = f.files()?;
        assert_eq!(
            f.action(&scene, "commit", json!({"review":preview["review"]}))?["kind"],
            "pending_conflict"
        );
        let after = f.files()?;
        for (name, bytes) in external {
            assert_eq!(after.get(&name), Some(&bytes), "{changed}: {name}");
        }
        assert!(!after.keys().any(|name| name.starts_with(".dian/trash/")));
        assert!(f.action(&scene, "list", Value::Null).is_err());
    }
    Ok(())
}

#[test]
fn trash_observation_rejects_missing_corrupt_foreign_and_misrouted_archives_without_writes()
-> TestResult {
    use dian_core::fingerprint;
    let f = ActiveRecycle::new()?;
    let scene = f.scene()?;
    let preview = f.action(
        &scene,
        "preview_removal",
        json!({"target":{"kind":"module","id":f.module}}),
    )?;
    let receipt = f.action(&scene, "commit", json!({"review":preview["review"]}))?;
    let scene = f.scene()?;
    let original = f.files()?;
    let archive_path = format!(
        ".dian/trash/{}.json",
        receipt["operation"].as_str().ok_or("op")?
    );
    for bad in ["missing", "hash", "foreign", "route", "document", "version"] {
        let mut files = original.clone();
        if bad == "missing" {
            files.remove(&archive_path);
        } else if bad == "hash" {
            files.insert(archive_path.clone(), format!("{} ", files[&archive_path]));
        } else {
            let mut archive: Value = serde_json::from_str(&files[&archive_path])?;
            match bad {
                "foreign" => archive["workspace"] = json!(dian_core::WorkspaceId::new()),
                "route" => archive["operation"] = json!(OperationId::new()),
                "document" => {
                    archive["documents"][0]["source"] = json!("invalid Markdown identity")
                }
                "version" => archive["schema"] = json!(99),
                _ => return Err("unexpected case".into()),
            }
            let source = archive.to_string();
            let mut catalog: Value = serde_json::from_str(&files[".dian/trash-index.json"])?;
            catalog["items"][0]["archive_sha256"] = json!(fingerprint(source.as_bytes()));
            files.insert(archive_path.clone(), source);
            files.insert(".dian/trash-index.json".into(), catalog.to_string());
        }
        *f.platform.files.lock().map_err(|_| "files")? = files.clone();
        assert!(f.action(&scene, "list", Value::Null).is_err(), "{bad}");
        assert_eq!(f.files()?, files, "{bad}");
    }
    Ok(())
}

#[test]
fn restore_choices_are_pinned_and_reject_duplicate_or_unrelated_destinations() -> TestResult {
    let f = ActiveRecycle::new()?;
    let scene = f.scene()?;
    let preview = f.action(
        &scene,
        "preview_removal",
        json!({"target":{"kind":"occurrence","id":f.branch}}),
    )?;
    f.action(&scene, "commit", json!({"review":preview["review"]}))?;
    let scene = f.scene()?;
    let listing = f.action(&scene, "list", Value::Null)?;
    let entry = &listing["entries"][0]["entry"];
    let placement = json!({"occurrence":f.branch,"canvas":f.canvas,"parent":f.peer});
    let before = f.files()?;
    for placements in [
        json!([placement, placement]),
        json!([{"occurrence":f.root,"canvas":f.canvas,"parent":null}]),
        json!([{"occurrence":f.branch,"canvas":CanvasId::new(),"parent":null}]),
    ] {
        assert!(f.action(&scene, "preview_restoration", json!({"trash":listing["trash"],"entry":entry,"placements":placements,"content_path":null})).is_err());
        assert_eq!(f.files()?, before);
    }
    let preview = f.action(&scene, "preview_restoration", json!({"trash":listing["trash"],"entry":entry,"placements":[placement],"content_path":null}))?;
    f.action(&scene, "commit", json!({"review":preview["review"]}))?;
    let graph = dian_core::GraphState::parse(&f.files()?[".dian/graph.json"])?;
    assert_eq!(graph.graph().occurrences[&f.branch].parent, Some(f.peer));
    assert_eq!(graph.graph().occurrences[&f.root].parent, None);
    Ok(())
}

#[test]
fn trash_listing_rejects_changed_catalog_and_pending_during_read_and_catalog_limits() -> TestResult
{
    let f = ActiveRecycle::new()?;
    let scene = f.scene()?;
    let preview = f.action(
        &scene,
        "preview_removal",
        json!({"target":{"kind":"module","id":f.module}}),
    )?;
    let receipt = f.action(&scene, "commit", json!({"review":preview["review"]}))?;
    let scene = f.scene()?;
    let original = f.files()?;
    let archive_path = format!(
        ".dian/trash/{}.json",
        receipt["operation"].as_str().ok_or("op")?
    );
    let completed = format!(
        ".dian/completed/{}.jsonl",
        receipt["operation"].as_str().ok_or("op")?
    );
    for (path, value) in [
        (
            ".dian/trash-index.json",
            format!("{} ", original[".dian/trash-index.json"]),
        ),
        (".dian/pending.jsonl", original[&completed].clone()),
    ] {
        *f.platform.files.lock().map_err(|_| "files")? = original.clone();
        *f.platform.after_read.lock().map_err(|_| "delayed")? =
            Some((archive_path.clone(), path.into(), value));
        assert!(f.action(&scene, "list", Value::Null).is_err(), "{path}");
    }
    let mut catalog: Value = serde_json::from_str(&original[".dian/trash-index.json"])?;
    let items: Vec<_> = (0..1025).map(|_| json!({"operation":OperationId::new(),"archive_sha256":"0".repeat(64),"status":{"kind":"removed"}})).collect();
    catalog["items"] = json!(items);
    let mut files = original;
    files.insert(".dian/trash-index.json".into(), catalog.to_string());
    *f.platform.files.lock().map_err(|_| "files")? = files.clone();
    let error = f
        .action(&scene, "list", Value::Null)
        .err()
        .ok_or("expected budget failure")?;
    assert!(error.to_string().contains("1024"));
    assert_eq!(f.files()?, files);
    Ok(())
}

#[test]
fn trash_listing_admits_exact_item_and_total_byte_limits_and_rejects_the_next_byte() -> TestResult {
    use dian_core::fingerprint;
    let f = ActiveRecycle::new()?;
    let scene = f.scene()?;
    let preview = f.action(
        &scene,
        "preview_removal",
        json!({"target":{"kind":"module","id":f.module}}),
    )?;
    let receipt = f.action(&scene, "commit", json!({"review":preview["review"]}))?;
    let scene = f.scene()?;
    let original = f.files()?;
    let source: Value = serde_json::from_str(
        &original[&format!(
            ".dian/trash/{}.json",
            receipt["operation"].as_str().ok_or("operation")?
        )],
    )?;
    let mut files = original.clone();
    let mut catalog: Value = serde_json::from_str(&original[".dian/trash-index.json"])?;
    let mut items = Vec::new();
    for _ in 0..1024 {
        let operation = OperationId::new();
        let mut archive = source.clone();
        archive["operation"] = json!(operation);
        let archive = archive.to_string();
        items.push(json!({"operation":operation,"archive_sha256":fingerprint(archive.as_bytes()),"status":{"kind":"removed"}}));
        files.insert(format!(".dian/trash/{operation}.json"), archive);
    }
    catalog["items"] = json!(items);
    files.insert(".dian/trash-index.json".into(), catalog.to_string());
    *f.platform.files.lock().map_err(|_| "files")? = files;
    assert_eq!(
        f.action(&scene, "list", Value::Null)?["entries"]
            .as_array()
            .ok_or("entries")?
            .len(),
        1024
    );
    // Preserved JSON whitespace is valid archive content; real stored bytes count.
    let operations = [OperationId::new(), OperationId::new()];
    catalog["items"] = json!(operations.map(|operation| json!({"operation":operation,"archive_sha256":"0".repeat(64),"status":{"kind":"removed"}})));
    let catalog_bytes = catalog.to_string().len();
    let mut exact = original;
    for (index, operation) in operations.iter().enumerate() {
        let mut archive = source.clone();
        archive["operation"] = json!(operation);
        let mut archive = archive.to_string();
        let length = if index == 0 {
            16 * 1024 * 1024
        } else {
            16 * 1024 * 1024 - catalog_bytes
        };
        archive.push_str(&" ".repeat(length - archive.len()));
        catalog["items"][index]["archive_sha256"] = json!(fingerprint(archive.as_bytes()));
        exact.insert(format!(".dian/trash/{operation}.json"), archive);
    }
    assert_eq!(catalog.to_string().len(), catalog_bytes);
    exact.insert(".dian/trash-index.json".into(), catalog.to_string());
    *f.platform.files.lock().map_err(|_| "files")? = exact.clone();
    assert_eq!(
        f.action(&scene, "list", Value::Null)?["entries"]
            .as_array()
            .ok_or("entries")?
            .len(),
        2
    );
    let path = format!(".dian/trash/{}.json", operations[1]);
    let archive = format!("{} ", exact[&path]);
    catalog["items"][1]["archive_sha256"] = json!(fingerprint(archive.as_bytes()));
    exact.insert(path, archive);
    exact.insert(".dian/trash-index.json".into(), catalog.to_string());
    *f.platform.files.lock().map_err(|_| "files")? = exact.clone();
    let failure = f
        .action(&scene, "list", Value::Null)
        .err()
        .ok_or("expected byte limit")?;
    assert!(failure.to_string().contains("33554432"));
    assert_eq!(f.files()?, exact);
    Ok(())
}

#[test]
fn native_conflict_choices_retain_versions_and_recover_after_reopening() -> TestResult {
    let platform = Arc::new(MemoryPlatform::default());
    let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
    let scene = request(&runtime, None, "load", json!({"canvas":null}))?;
    let canvas = CanvasId::new();
    request(
        &runtime,
        scene["view"].as_str(),
        "graph",
        json!({"create":true,"edits":[{"kind":"create_canvas","value":{"id":canvas,"title":"old","narrative":"mindmap","owner":null}}]}),
    )?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let initial = platform
        .files
        .lock()
        .map_err(|_| "lock")?
        .get(".dian/graph.json")
        .ok_or("graph")?
        .clone();
    platform
        .files
        .lock()
        .map_err(|_| "lock")?
        .insert(".dian/graph.json".into(), format!(" {initial}"));
    let conflict = request(
        &runtime,
        scene["view"].as_str(),
        "graph",
        json!({"create":false,"edits":[{"kind":"rename_canvas","value":{"canvas":canvas,"title":"local"}}]}),
    )?;
    assert_eq!(conflict["kind"], "pending_conflict");
    let review = request(&runtime, None, "review_graph", Value::Null)?;
    assert_eq!(review["external_summary"]["kind"], "valid");
    platform
        .files
        .lock()
        .map_err(|_| "lock")?
        .insert(".dian/graph.json".into(), format!(" {initial} "));
    let conflict = request(
        &runtime,
        None,
        "resolve",
        json!({"review":review["review"],"choice":"local"}),
    )?;
    assert_eq!(conflict["kind"], "pending_conflict");
    let review = request(&runtime, None, "review_graph", Value::Null)?;
    assert_eq!(
        request(
            &runtime,
            None,
            "resolve",
            json!({"review":review["review"],"choice":"local"})
        )?["kind"],
        "committed"
    );
    drop(runtime);
    let reopened = WorkspaceRuntime::new(platform.clone(), false)?;
    assert_eq!(
        request(&reopened, None, "recover", Value::Null)?["kind"],
        "no_pending"
    );
    let scene = request(&reopened, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(scene["canvas_view"]["canvas"]["title"], "local");
    assert!(
        platform
            .files
            .lock()
            .map_err(|_| "lock")?
            .keys()
            .filter(|key| key.starts_with(".dian/superseded/"))
            .count()
            >= 2
    );
    Ok(())
}

struct GeometryRuntime {
    platform: Arc<MemoryPlatform>,
    runtime: WorkspaceRuntime,
    canvas: CanvasId,
    occurrence: OccurrenceId,
}
fn geometry_runtime() -> Result<GeometryRuntime, Box<dyn std::error::Error>> {
    let platform = Arc::new(MemoryPlatform::default());
    let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
    let document = dian_core::Document::new("Geometry".into(), "#123456".parse()?);
    let canvas = CanvasId::new();
    let occurrence = OccurrenceId::new();
    let other = OccurrenceId::new();
    let mut nodes = serde_json::Map::new();
    for id in [occurrence, other] {
        nodes.insert(id.to_string(), json!({"id":id,"module":document.id(),"canvas":canvas,"parent":null,
            "x":12.0,"y":-20.0,"pinned":true,"collapsed":false,"hide_subcanvas":false,"date":null,"segment":null,"order":0}));
    }
    let graph = json!({"schema":1,"canvases":{canvas.to_string():{"id":canvas,"title":"图","narrative":"mindmap","owner":null}},
        "occurrences":nodes,"relationships":{},"tags":{}});
    let state = dian_core::GraphState::parse(&graph.to_string())?;
    {
        let mut files = platform.files.lock().map_err(|_| "files")?;
        files.insert(format!("{}.md", document.id()), document.render()?);
        files.insert(".dian/graph.json".into(), state.render()?);
    }
    Ok(GeometryRuntime {
        platform,
        runtime,
        canvas,
        occurrence,
    })
}

#[test]
fn geometry_upgrade_and_resize_cross_native_boundary_with_exact_guards_and_strict_choices()
-> TestResult {
    let GeometryRuntime {
        platform,
        runtime,
        canvas,
        occurrence,
    } = geometry_runtime()?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let before = platform.files.lock().map_err(|_| "files")?.clone();
    let nodes = scene["canvas_view"]["nodes"].as_array().ok_or("nodes")?;
    let choices: Vec<_> = nodes.iter().map(|n| json!({"occurrence":n["occurrence"]["id"],"geometry":{"shape":"circle","width":160,"height":160}})).collect();
    let mut duplicate = choices.clone();
    duplicate.push(choices[0].clone());
    assert!(
        request(
            &runtime,
            scene["view"].as_str(),
            "upgrade_geometry",
            json!({"choices":duplicate})
        )
        .is_err()
    );
    assert!(
        request(
            &runtime,
            scene["view"].as_str(),
            "upgrade_geometry",
            json!({"choices":[]})
        )
        .is_err()
    );
    assert_eq!(*platform.files.lock().map_err(|_| "files")?, before);
    assert_eq!(
        request(
            &runtime,
            scene["view"].as_str(),
            "upgrade_geometry",
            json!({"choices":choices})
        )?["kind"],
        "committed"
    );
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(scene["graph"]["schema"], 2);
    assert!(
        scene["canvas_view"]["nodes"]
            .as_array()
            .ok_or("nodes")?
            .iter()
            .all(|n| n["occurrence"]["shape"] == "circle" && n["occurrence"]["width"] == 160.0)
    );
    request(
        &runtime,
        scene["view"].as_str(),
        "graph",
        json!({"create":false,"edits":[{"kind":"set_geometry","value":{"occurrence":occurrence,"geometry":{"shape":"capsule","width":240,"height":96}}}]}),
    )?;
    let resized = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let node = &resized["graph"]["occurrences"][occurrence.to_string()];
    assert_eq!(node["shape"], "capsule");
    assert_eq!(node["x"], -28.0);
    assert_eq!(node["y"], 12.0);
    assert_eq!(node["pinned"], true);
    Ok(())
}

#[test]
fn reviewed_geometry_restoration_passes_native_tokens_without_rewriting_legacy_archive()
-> TestResult {
    let GeometryRuntime {
        platform,
        runtime,
        canvas,
        occurrence,
    } = geometry_runtime()?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let preview = request(
        &runtime,
        scene["view"].as_str(),
        "recycle",
        json!({"kind":"preview_removal","value":{"target":{"kind":"occurrence","id":occurrence}}}),
    )?;
    request(
        &runtime,
        scene["view"].as_str(),
        "recycle",
        json!({"kind":"commit","value":{"review":preview["review"]}}),
    )?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let choices: Vec<_> = scene["canvas_view"]["nodes"].as_array().ok_or("nodes")?.iter().map(|n| json!({"occurrence":n["occurrence"]["id"],"geometry":{"shape":"circle","width":160,"height":160}})).collect();
    request(
        &runtime,
        scene["view"].as_str(),
        "upgrade_geometry",
        json!({"choices":choices}),
    )?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let trash = request(
        &runtime,
        scene["view"].as_str(),
        "recycle",
        json!({"kind":"list"}),
    )?;
    let entry = &trash["entries"][0];
    assert_eq!(entry["graph_schema"], 1);
    let before = platform.files.lock().map_err(|_| "files")?.clone();
    let args =
        json!({"trash":trash["trash"],"entry":entry["entry"],"placements":[],"content_path":null});
    assert!(
        request(
            &runtime,
            scene["view"].as_str(),
            "recycle",
            json!({"kind":"preview_restoration","value":args})
        )
        .is_err()
    );
    let mut args = args;
    let choice =
        json!({"occurrence":occurrence,"geometry":{"shape":"capsule","width":240,"height":96}});
    args["geometry"] = json!([choice, choice]);
    assert!(
        request(
            &runtime,
            scene["view"].as_str(),
            "recycle",
            json!({"kind":"preview_restoration","value":args})
        )
        .is_err()
    );
    assert_eq!(*platform.files.lock().map_err(|_| "files")?, before);
    args["geometry"] = json!([choice]);
    let preview = request(
        &runtime,
        scene["view"].as_str(),
        "recycle",
        json!({"kind":"preview_restoration","value":args}),
    )?;
    request(
        &runtime,
        scene["view"].as_str(),
        "recycle",
        json!({"kind":"commit","value":{"review":preview["review"]}}),
    )?;
    let loaded = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(
        loaded["graph"]["occurrences"][occurrence.to_string()]["shape"],
        "capsule"
    );
    let archive = dian_application::RecycleResource::Archive(
        entry["entry"].as_str().ok_or("entry")?.parse()?,
    )
    .path();
    assert_eq!(
        platform.files.lock().map_err(|_| "files")?.get(&archive),
        before.get(&archive)
    );
    Ok(())
}

#[test]
fn canvas_history_undo_redo_uses_new_transactions_and_keeps_point_archives() -> TestResult {
    let GeometryRuntime {
        platform,
        runtime,
        canvas,
        occurrence,
    } = geometry_runtime()?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    request(
        &runtime,
        scene["view"].as_str(),
        "graph",
        json!({"create":false,"edits":[{"kind":"set_collapsed","value":{"occurrence":occurrence,"collapsed":true}}]}),
    )?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(scene["history"]["undo"], 1);
    let undone = request(
        &runtime,
        scene["view"].as_str(),
        "history",
        json!({"redo":false}),
    )?;
    assert_eq!(undone["result"]["kind"], "committed");
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(scene["history"]["redo"], 1);
    assert_eq!(
        scene["graph"]["occurrences"][occurrence.to_string()]["collapsed"],
        false
    );
    request(
        &runtime,
        scene["view"].as_str(),
        "history",
        json!({"redo":true}),
    )?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let preview = request(
        &runtime,
        scene["view"].as_str(),
        "recycle",
        json!({"kind":"preview_removal","value":{"target":{"kind":"point","id":occurrence}}}),
    )?;
    request(
        &runtime,
        scene["view"].as_str(),
        "recycle",
        json!({"kind":"commit","value":{"review":preview["review"]}}),
    )?;
    for redo in [false, true, false] {
        let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
        request(
            &runtime,
            scene["view"].as_str(),
            "history",
            json!({"redo":redo}),
        )?;
    }
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert!(
        scene["graph"]["occurrences"]
            .get(occurrence.to_string())
            .is_some()
    );
    let files = platform.files.lock().map_err(|_| "files")?;
    assert!(files.keys().any(|p| p.starts_with(".dian/trash/")));
    Ok(())
}
#[test]
fn external_graph_changes_invalidate_history_and_color_undo_preserves_later_body_edits()
-> TestResult {
    let GeometryRuntime {
        platform,
        runtime,
        canvas,
        occurrence,
    } = geometry_runtime()?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let module = scene["graph"]["occurrences"][occurrence.to_string()]["module"]
        .as_str()
        .ok_or("module")?;
    request(
        &runtime,
        scene["view"].as_str(),
        "set_color",
        json!({"module":module,"color":"#ff0000"}),
    )?;
    let path = format!("{module}.md");
    {
        let mut files = platform.files.lock().map_err(|_| "files")?;
        let mut doc = dian_core::Document::parse(files.get(&path).ok_or("document")?)?;
        doc.body = "Later body survives".into();
        files.insert(path.clone(), doc.render()?);
    }
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    request(
        &runtime,
        scene["view"].as_str(),
        "history",
        json!({"redo":false}),
    )?;
    let doc = dian_core::Document::parse(
        platform
            .files
            .lock()
            .map_err(|_| "files")?
            .get(&path)
            .ok_or("document")?,
    )?;
    assert_eq!(doc.body, "Later body survives");
    assert_eq!(doc.front.dian.color.hex(), "#123456");
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    {
        let mut files = platform.files.lock().map_err(|_| "files")?;
        let source = files.get(".dian/graph.json").ok_or("graph")?.clone();
        files.insert(".dian/graph.json".into(), format!(" {source}"));
    }
    let refreshed = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(refreshed["history"]["redo"], 0);
    assert!(
        request(
            &runtime,
            refreshed["view"].as_str(),
            "history",
            json!({"redo":true})
        )
        .is_err()
    );
    assert_ne!(scene["view"], refreshed["view"]);
    Ok(())
}

#[test]
fn undo_new_empty_node_recycles_its_file_but_edited_empty_files_are_preserved() -> TestResult {
    for edited in [false, true] {
        let GeometryRuntime {
            platform,
            runtime,
            canvas,
            ..
        } = geometry_runtime()?;
        let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
        let module = ModuleId::new();
        let id = OccurrenceId::new();
        request(
            &runtime,
            scene["view"].as_str(),
            "create_module",
            json!({"module":module,"title":"","body":"","color":"#123456"}),
        )?;
        let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
        request(
            &runtime,
            scene["view"].as_str(),
            "graph",
            json!({"create":false,"edits":[{"kind":"add_occurrence","value":{
            "id":id,"module":module,"canvas":canvas,"parent":null,"x":0,"y":0,"pinned":false,"collapsed":false,"hide_subcanvas":false,"date":null,"segment":null,"order":0}}]}),
        )?;
        if edited {
            for body in ["edited", ""] {
                let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
                let editor = request(
                    &runtime,
                    scene["view"].as_str(),
                    "begin_edit",
                    json!({"module":module}),
                )?;
                request(
                    &runtime,
                    scene["view"].as_str(),
                    "save_edit",
                    json!({"edit":editor["edit"],"title":"","color":"#123456","body":body}),
                )?;
            }
        }
        let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
        request(
            &runtime,
            scene["view"].as_str(),
            "history",
            json!({"redo":false}),
        )?;
        let path = format!("{module}.md");
        assert_eq!(
            platform
                .files
                .lock()
                .map_err(|_| "files")?
                .contains_key(&path),
            edited
        );
        let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
        request(
            &runtime,
            scene["view"].as_str(),
            "history",
            json!({"redo":true}),
        )?;
        assert!(
            platform
                .files
                .lock()
                .map_err(|_| "files")?
                .contains_key(&path)
        );
        let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
        request(
            &runtime,
            scene["view"].as_str(),
            "history",
            json!({"redo":false}),
        )?;
        assert_eq!(
            platform
                .files
                .lock()
                .map_err(|_| "files")?
                .contains_key(&path),
            edited
        );
    }
    Ok(())
}

#[test]
fn visible_previews_are_bounded_read_only_and_missing_batches_can_be_loaded_without_an_editor()
-> TestResult {
    let GeometryRuntime {
        platform,
        runtime,
        canvas,
        ..
    } = geometry_runtime()?;
    let mut graph = dian_core::GraphState::parse(
        platform
            .files
            .lock()
            .map_err(|_| "files")?
            .get(".dian/graph.json")
            .ok_or("graph")?,
    )?
    .graph()
    .clone();
    graph.occurrences.clear();
    let mut modules = Vec::new();
    {
        let mut files = platform.files.lock().map_err(|_| "files")?;
        for _ in 0..200 {
            let mut doc = dian_core::Document::new("Preview".into(), "#123456".parse()?);
            doc.body = "字".repeat(1100);
            let id = OccurrenceId::new();
            let template = json!({"id":id,"module":doc.id(),"canvas":canvas,"parent":null,"x":0,"y":0,"pinned":true,"collapsed":false,"hide_subcanvas":false,"date":null,"segment":null,"order":0});
            graph
                .occurrences
                .insert(id, serde_json::from_value(template)?);
            modules.push(doc.id());
            files.insert(format!("{}.md", doc.id()), doc.render()?);
        }
        files.insert(
            ".dian/graph.json".into(),
            dian_core::GraphState::new(graph)?.render()?,
        );
    }
    let before = platform.files.lock().map_err(|_| "files")?.clone();
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert!(serde_json::to_vec(&scene["previews"])?.len() <= 512 * 1024);
    assert_eq!(scene["previews"]["complete"], false);
    let omitted = modules
        .into_iter()
        .find(|id| scene["previews"]["items"].get(id.to_string()).is_none())
        .ok_or("omitted preview")?;
    let page = request(
        &runtime,
        scene["view"].as_str(),
        "previews",
        json!({"modules":[omitted]}),
    )?;
    assert_eq!(page["complete"], true);
    assert_eq!(
        page["items"][omitted.to_string()]["text"]
            .as_str()
            .ok_or("text")?
            .chars()
            .count(),
        1024
    );
    assert_eq!(page["items"][omitted.to_string()]["truncated"], true);
    assert_eq!(*platform.files.lock().map_err(|_| "files")?, before);
    assert!(
        runtime
            .checkpoint_draft(
                OperationId::new().to_string(),
                OperationId::new().to_string(),
                "".into(),
                "#123456".into(),
                "".into()
            )
            .is_err()
    );
    Ok(())
}

#[test]
fn external_color_changes_and_noop_color_edits_keep_history_consistent() -> TestResult {
    let GeometryRuntime {
        platform,
        runtime,
        canvas,
        occurrence,
    } = geometry_runtime()?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let module = scene["graph"]["occurrences"][occurrence.to_string()]["module"]
        .as_str()
        .ok_or("module")?;
    request(
        &runtime,
        scene["view"].as_str(),
        "set_color",
        json!({"module":module,"color":"#123456"}),
    )?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(scene["history"]["undo"], 0);
    request(
        &runtime,
        scene["view"].as_str(),
        "set_color",
        json!({"module":module,"color":"#ff0000"}),
    )?;
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(scene["history"]["undo"], 1);
    let path = format!("{module}.md");
    {
        let mut files = platform.files.lock().map_err(|_| "files")?;
        let mut doc = dian_core::Document::parse(files.get(&path).ok_or("document")?)?;
        doc.front.dian.color = "#00ff00".parse()?;
        files.insert(path, doc.render()?);
    }
    let observed = request(
        &runtime,
        scene["view"].as_str(),
        "observe",
        json!({"canvas":canvas}),
    )?;
    assert_eq!(observed["history"]["undo"], 0);
    assert_eq!(observed["history"]["invalidated"], true);
    assert!(
        request(
            &runtime,
            observed["view"].as_str(),
            "history",
            json!({"redo":false}),
        )
        .is_err()
    );
    Ok(())
}

#[test]
fn history_redo_color_invalidation_and_clear_semantics() -> TestResult {
    let GeometryRuntime {
        platform,
        runtime,
        canvas,
        occurrence,
    } = geometry_runtime()?;
    // External graph change with empty history never sets invalidated.
    {
        let mut files = platform.files.lock().map_err(|_| "files")?;
        let source = files.get(".dian/graph.json").ok_or("graph")?.clone();
        files.insert(".dian/graph.json".into(), format!(" {source}"));
    }
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(scene["history"]["undo"], 0);
    assert_eq!(scene["history"]["redo"], 0);
    assert_eq!(scene["history"]["invalidated"], false);

    // Internal color edit via SaveEdit clears non-empty history without marking external invalidation.
    let module = scene["graph"]["occurrences"][occurrence.to_string()]["module"]
        .as_str()
        .ok_or("module")?
        .to_string();
    request(
        &runtime,
        scene["view"].as_str(),
        "set_color",
        json!({"module":module,"color":"#ff0000"}),
    )?;
    let loaded = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(loaded["history"]["undo"], 1);
    let edit = request(
        &runtime,
        loaded["view"].as_str(),
        "begin_edit",
        json!({"module":module}),
    )?;
    request(
        &runtime,
        loaded["view"].as_str(),
        "save_edit",
        json!({
            "edit": edit["edit"],
            "title": edit["title"],
            "color": "#00aa88",
            "body": edit["body"]
        }),
    )?;
    let after_save = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(after_save["history"]["undo"], 0);
    assert_eq!(after_save["history"]["invalidated"], false);

    // Color entry on the redo stack stays valid across matching reload, then invalidates on external change.
    request(
        &runtime,
        after_save["view"].as_str(),
        "set_color",
        json!({"module":module,"color":"#223344"}),
    )?;
    let colored = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(colored["history"]["undo"], 1);
    request(
        &runtime,
        colored["view"].as_str(),
        "history",
        json!({"redo":false}),
    )?;
    let undone = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(undone["history"]["undo"], 0);
    assert_eq!(undone["history"]["redo"], 1);
    assert_eq!(undone["history"]["invalidated"], false);
    let path = format!("{module}.md");
    {
        let mut files = platform.files.lock().map_err(|_| "files")?;
        let mut doc = dian_core::Document::parse(files.get(&path).ok_or("document")?)?;
        doc.front.dian.color = "#556677".parse()?;
        files.insert(path, doc.render()?);
    }
    let observed = request(
        &runtime,
        undone["view"].as_str(),
        "observe",
        json!({"canvas":canvas}),
    )?;
    assert_eq!(observed["history"]["redo"], 0);
    assert_eq!(observed["history"]["invalidated"], true);
    Ok(())
}

#[test]
fn batch_recycle_preview_rejects_invalid_batches_counts_distinct_impacts_and_keeps_blank_docs()
-> TestResult {
    let platform = Arc::new(MemoryPlatform::default());
    let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
    let scene = request(&runtime, None, "load", json!({"canvas":null}))?;
    let shared = ModuleId::new();
    let other_mod = ModuleId::new();
    let blank_mod = ModuleId::new();
    for (id, title, body) in [
        (shared, "Shared", "keep me\n"),
        (other_mod, "Other", "other keep\n"),
        (blank_mod, "", ""),
    ] {
        request(
            &runtime,
            scene["view"].as_str(),
            "create_module",
            json!({"module":id,"title":title,"color":"#123456","body":body}),
        )?;
    }
    let scene = request(&runtime, None, "load", json!({"canvas":null}))?;
    let (main, other, sub, timeline) = (
        CanvasId::new(),
        CanvasId::new(),
        CanvasId::new(),
        CanvasId::new(),
    );
    let (root, a, b, c, blank, sub_node, other_node) = (
        OccurrenceId::new(),
        OccurrenceId::new(),
        OccurrenceId::new(),
        OccurrenceId::new(),
        OccurrenceId::new(),
        OccurrenceId::new(),
        OccurrenceId::new(),
    );
    let (t1, t2, t3) = (
        OccurrenceId::new(),
        OccurrenceId::new(),
        OccurrenceId::new(),
    );
    let edge = dian_core::EdgeId::new();
    let mut edits = vec![
        json!({"kind":"create_canvas","value":{"id":main,"title":"Main","narrative":"mindmap","owner":null}}),
        json!({"kind":"create_canvas","value":{"id":other,"title":"Other","narrative":"mindmap","owner":null}}),
        json!({"kind":"create_canvas","value":{"id":timeline,"title":"Timeline","narrative":"timeline","owner":null}}),
    ];
    for (id, module, canvas, parent) in [
        (root, shared, main, None),
        (a, shared, main, Some(root)),
        (b, other_mod, main, Some(a)),
        (c, other_mod, main, Some(b)),
        (blank, blank_mod, main, Some(root)),
        (other_node, shared, other, None),
    ] {
        edits.push(json!({"kind":"add_occurrence","value":{"id":id,"module":module,"canvas":canvas,"parent":parent,"x":0.0,"y":0.0,"pinned":true,"collapsed":false,"hide_subcanvas":false,"date":null,"segment":null,"order":0}}));
    }
    edits.push(json!({"kind":"create_canvas","value":{"id":sub,"title":"Sub","narrative":"mindmap","owner":a}}));
    edits.push(json!({"kind":"add_occurrence","value":{"id":sub_node,"module":shared,"canvas":sub,"parent":null,"x":0.0,"y":0.0,"pinned":true,"collapsed":false,"hide_subcanvas":false,"date":null,"segment":null,"order":0}}));
    edits.push(json!({"kind":"add_relationship","value":{"id":edge,"from":a,"to":b}}));
    for (index, id) in [t1, t2, t3].into_iter().enumerate() {
        edits.push(json!({"kind":"insert_timeline","value":{"id":id,"module":shared,"canvas":timeline,"parent":null,"x":0.0,"y":0.0,"pinned":true,"collapsed":false,"hide_subcanvas":false,"date":{"day":"2026-11-18","time":"19:30"},"segment":null,"order":index}}));
    }
    request(
        &runtime,
        scene["view"].as_str(),
        "graph",
        json!({"create":true,"edits":edits}),
    )?;

    let main_scene = request(&runtime, None, "load", json!({"canvas":main}))?;
    let before = platform.files.lock().map_err(|_| "files")?.clone();
    for bad in [
        json!([]),
        json!([a, a]),
        json!(["not-a-uuid"]),
        json!(["00000000-0000-0000-0000-000000000000"]),
        json!([OccurrenceId::new()]),
        json!([a, other_node]),
        json!(vec![a; dian_core::MAX_RECYCLE_BATCH_POINTS + 1]),
    ] {
        let err = runtime
            .execute(
                json!({
                    "schema": 1,
                    "operation": OperationId::new(),
                    "view": main_scene["view"],
                    "command": {"kind":"recycle","value":{"kind":"preview_removal","value":{"target":{"kind":"points","id":bad}}}}
                })
                .to_string(),
            )
            .err()
            .ok_or("expected batch input failure")?;
        assert!(
            matches!(err, NativeFailure::Input(_)),
            "expected NativeFailure::Input for {bad}, got {err:?}"
        );
    }
    assert_eq!(*platform.files.lock().map_err(|_| "files")?, before);

    // Unsorted selection including blank just-created node is canonicalized and never deletes `.md`.
    let preview = request(
        &runtime,
        main_scene["view"].as_str(),
        "recycle",
        json!({"kind":"preview_removal","value":{"target":{"kind":"points","id":[blank, b, a]}}}),
    )?;
    assert_eq!(*platform.files.lock().map_err(|_| "files")?, before);
    let summary = &preview["summary"];
    assert_eq!(summary["target"]["kind"], "points");
    let mut expected_ids = vec![a.to_string(), b.to_string(), blank.to_string()];
    expected_ids.sort();
    assert_eq!(summary["target"]["id"], json!(expected_ids));
    assert!(summary["content_target"].is_null());
    assert_eq!(summary["selected_count"], 3);
    assert_eq!(summary["closure_count"], 4);
    assert_eq!(summary["distinct_module_count"], 3);
    assert_eq!(summary["subcanvas_count"], 1);
    assert_eq!(summary["reparented_count"], 1);
    assert_eq!(summary["parent_edge_count"], 4);
    assert_eq!(summary["timechain_count"], 0);
    assert_eq!(summary["relationships"].as_array().ok_or("rels")?.len(), 1);

    let tl_scene = request(&runtime, None, "load", json!({"canvas":timeline}))?;
    let tl_preview = request(
        &runtime,
        tl_scene["view"].as_str(),
        "recycle",
        json!({"kind":"preview_removal","value":{"target":{"kind":"points","id":[t2, t1]}}}),
    )?;
    assert_eq!(tl_preview["summary"]["selected_count"], 2);
    assert_eq!(tl_preview["summary"]["timechain_count"], 2);
    assert_eq!(tl_preview["summary"]["parent_edge_count"], 0);
    assert_eq!(tl_preview["summary"]["reparented_count"], 0);
    Ok(())
}

#[test]
fn batch_recycle_preflight_rejects_over_budget_content_and_unundoable_inverse_restore_without_writes()
-> TestResult {
    let platform = Arc::new(MemoryPlatform::default());
    let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
    let canvas = CanvasId::new();
    let mut graph = dian_core::Graph::default();
    graph.canvases.insert(
        canvas,
        dian_core::Canvas {
            id: canvas,
            title: "budget".into(),
            narrative: dian_core::Narrative::Mindmap,
            owner: None,
            direction: None,
        },
    );
    let mut ids = Vec::new();
    {
        let mut files = platform.files.lock().map_err(|_| "files")?;
        for index in 0..3 {
            let mut doc = dian_core::Document::new(format!("Doc{index}"), "#123456".parse()?);
            // Total ~2.9 MiB raw (< 8 MiB MAX_RECYCLE_CONTENT_BYTES, archive < 16 MiB, forward Remove < 16 MiB),
            // while backslash JSON escaping expands archive (4x) + guards (2x) so inverse Restore > 16 MiB.
            doc.body = "\\".repeat(970_000);
            let occ = OccurrenceId::new();
            ids.push(occ);
            graph.occurrences.insert(
                occ,
                dian_core::Occurrence {
                    id: occ,
                    module: doc.id(),
                    canvas,
                    parent: None,
                    x: 0.0,
                    y: 0.0,
                    pinned: true,
                    collapsed: false,
                    hide_subcanvas: false,
                    date: None,
                    segment: None,
                    order: 0,
                    shape: None,
                    width: None,
                    height: None,
                    track: None,
                    schedule: None,
                },
            );
            files.insert(format!("{}.md", doc.id()), doc.render()?);
        }
        files.insert(
            ".dian/graph.json".into(),
            dian_core::GraphState::new(graph)?.render()?,
        );
    }
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let before = platform.files.lock().map_err(|_| "files")?.clone();
    let err = request(
        &runtime,
        scene["view"].as_str(),
        "recycle",
        json!({"kind":"preview_removal","value":{"target":{"kind":"points","id":ids}}}),
    )
    .err()
    .ok_or("expected inverse restore budget rejection")?;
    assert!(err.to_string().contains("limit"));
    assert_eq!(*platform.files.lock().map_err(|_| "files")?, before);

    // Also reject when exceeding MAX_RECYCLE_CONTENT_BYTES directly (~2.91 MiB + 2 * 2.8 MiB > 8 MiB),
    // while keeping each individual Markdown document below the 4 MiB single-document limit.
    {
        let mut files = platform.files.lock().map_err(|_| "files")?;
        let mut g = dian_core::GraphState::parse(&files[".dian/graph.json"])?
            .graph()
            .clone();
        for index in 0..2 {
            let extra_occ = OccurrenceId::new();
            let mut doc = dian_core::Document::new(format!("DocExtra{index}"), "#123456".parse()?);
            doc.body = "x".repeat(2_800_000);
            g.occurrences.insert(
                extra_occ,
                dian_core::Occurrence {
                    id: extra_occ,
                    module: doc.id(),
                    canvas,
                    parent: None,
                    x: 0.0,
                    y: 0.0,
                    pinned: true,
                    collapsed: false,
                    hide_subcanvas: false,
                    date: None,
                    segment: None,
                    order: 0,
                    shape: None,
                    width: None,
                    height: None,
                    track: None,
                    schedule: None,
                },
            );
            files.insert(format!("{}.md", doc.id()), doc.render()?);
            ids.push(extra_occ);
        }
        files.insert(
            ".dian/graph.json".into(),
            dian_core::GraphState::new(g)?.render()?,
        );
    }
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let before = platform.files.lock().map_err(|_| "files")?.clone();
    assert!(
        request(
            &runtime,
            scene["view"].as_str(),
            "recycle",
            json!({"kind":"preview_removal","value":{"target":{"kind":"points","id":ids}}}),
        )
        .is_err()
    );
    assert_eq!(*platform.files.lock().map_err(|_| "files")?, before);

    // Dangling occurrence whose Markdown file is missing cannot pass inverse-restore guard preflight.
    let missing_mod = ModuleId::new();
    let missing_occ = OccurrenceId::new();
    {
        let mut files = platform.files.lock().map_err(|_| "files")?;
        let mut g = dian_core::GraphState::parse(&files[".dian/graph.json"])?
            .graph()
            .clone();
        g.occurrences.insert(
            missing_occ,
            dian_core::Occurrence {
                id: missing_occ,
                module: missing_mod,
                canvas,
                parent: None,
                x: 0.0,
                y: 0.0,
                pinned: true,
                collapsed: false,
                hide_subcanvas: false,
                date: None,
                segment: None,
                order: 0,
                shape: None,
                width: None,
                height: None,
                track: None,
                schedule: None,
            },
        );
        files.insert(
            ".dian/graph.json".into(),
            dian_core::GraphState::new(g)?.render()?,
        );
    }
    let missing_scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let before_missing = platform.files.lock().map_err(|_| "files")?.clone();
    let missing_err = runtime
        .execute(
            json!({
                "schema": 1,
                "operation": OperationId::new(),
                "view": missing_scene["view"],
                "command": {"kind":"recycle","value":{"kind":"preview_removal","value":{"target":{"kind":"points","id":[missing_occ]}}}}
            })
            .to_string(),
        )
        .err()
        .ok_or("expected missing doc preflight error")?;
    assert!(matches!(missing_err, NativeFailure::Protocol(_)));
    assert_eq!(*platform.files.lock().map_err(|_| "files")?, before_missing);
    Ok(())
}

#[test]
fn batch_recycle_guards_stay_immutable_detect_reparent_conflicts_and_support_multi_root_choices()
-> TestResult {
    for choice in ["complete_original", "restore_before"] {
        let f = ActiveRecycle::new()?;
        let scene = f.scene()?;
        let preview = f.action(
            &scene,
            "preview_removal",
            json!({"target":{"kind":"points","id":[f.root, f.branch]}}),
        )?;
        let path = format!("{}.md", f.module);
        {
            let mut files = f.platform.files.lock().map_err(|_| "files")?;
            let mut doc = dian_core::Document::parse(&files[&path])?;
            doc.body = "externally modified\n".into();
            files.insert(path.clone(), doc.render()?);
        }
        let external = f.files()?;
        assert_eq!(
            f.action(&scene, "commit", json!({"review":preview["review"]}))?["kind"],
            "pending_conflict"
        );
        let conflicted = f.files()?;
        assert!(conflicted.contains_key(".dian/pending.jsonl"));
        assert_eq!(conflicted[".dian/graph.json"], external[".dian/graph.json"]);
        assert_eq!(conflicted[&path], external[&path]);
        assert_eq!(
            conflicted.get(".dian/trash-index.json"),
            external.get(".dian/trash-index.json")
        );
        assert!(!conflicted.keys().any(|k| k.starts_with(".dian/trash/")));

        // Stale view token or reused preview token cannot commit.
        assert!(
            f.action(&scene, "commit", json!({"review":preview["review"]}))
                .is_err()
        );
        let review = request(&f.runtime, None, "review_recycle", Value::Null)?;
        let resolved = request(
            &f.runtime,
            None,
            "resolve_recycle",
            json!({"review":review["review"],"choice":choice}),
        )?;
        assert_eq!(resolved["kind"], "committed");
        let after = f.files()?;
        assert_eq!(after[&path], external[&path]);
        let graph = dian_core::GraphState::parse(&after[".dian/graph.json"])?;
        assert_eq!(
            graph.graph().occurrences.contains_key(&f.root),
            choice == "restore_before"
        );
        assert_eq!(
            graph.graph().occurrences.contains_key(&f.branch),
            choice == "restore_before"
        );
    }

    // Reparent conflict and multi-root destination restore through native trash flow.
    let f = ActiveRecycle::new()?;
    let scene = f.scene()?;
    let other_canvas = CanvasId::new();
    let mid = OccurrenceId::new();
    let leaf = OccurrenceId::new();
    request(
        &f.runtime,
        scene["view"].as_str(),
        "graph",
        json!({"create":false,"edits":[
            {"kind":"create_canvas","value":{"id":other_canvas,"title":"Other","narrative":"mindmap","owner":null}},
            {"kind":"add_occurrence","value":{"id":mid,"module":f.module,"canvas":f.canvas,"parent":f.root,"x":0,"y":0,"pinned":true,"collapsed":false,"hide_subcanvas":false,"date":null,"segment":null,"order":0}},
            {"kind":"add_occurrence","value":{"id":leaf,"module":f.module,"canvas":f.canvas,"parent":mid,"x":0,"y":0,"pinned":true,"collapsed":false,"hide_subcanvas":false,"date":null,"segment":null,"order":0}},
        ]}),
    )?;
    let scene = f.scene()?;
    let preview = f.action(
        &scene,
        "preview_removal",
        json!({"target":{"kind":"points","id":[f.root, leaf]}}),
    )?;
    f.action(&scene, "commit", json!({"review":preview["review"]}))?;
    // Commit consumes the review token; retrying with same review must fail.
    assert!(
        f.action(&scene, "commit", json!({"review":preview["review"]}))
            .is_err()
    );

    // Externally reparenting surviving `mid` to `peer` blocks restoration with ReparentConflict.
    let scene = f.scene()?;
    request(
        &f.runtime,
        scene["view"].as_str(),
        "graph",
        json!({"create":false,"edits":[{"kind":"reparent","value":{"occurrence":mid,"parent":f.peer}}]}),
    )?;
    let scene = f.scene()?;
    let trash = f.action(&scene, "list", Value::Null)?;
    let entry = &trash["entries"][0];
    assert_eq!(entry["roots"].as_array().ok_or("roots")?.len(), 2);
    assert!(
        f.action(
            &scene,
            "preview_restoration",
            json!({"trash":trash["trash"],"entry":entry["entry"],"placements":[],"content_path":null}),
        )
        .is_err()
    );
    // Revert external reparent and restore with explicit multi-root placements to `other_canvas`.
    request(
        &f.runtime,
        scene["view"].as_str(),
        "graph",
        json!({"create":false,"edits":[{"kind":"reparent","value":{"occurrence":mid,"parent":null}}]}),
    )?;
    let scene = f.scene()?;
    let trash = f.action(&scene, "list", Value::Null)?;
    // Moving `root` to `other_canvas` while `mid` stays on `f.canvas` still triggers ReparentConflict.
    assert!(
        f.action(
            &scene,
            "preview_restoration",
            json!({"trash":trash["trash"],"entry":entry["entry"],"placements":[
                {"occurrence":f.root,"canvas":other_canvas,"parent":null},
                {"occurrence":leaf,"canvas":other_canvas,"parent":f.root},
            ],"content_path":null}),
        )
        .is_err()
    );
    let restore_preview = f.action(
        &scene,
        "preview_restoration",
        json!({"trash":trash["trash"],"entry":entry["entry"],"placements":[],"content_path":null}),
    )?;
    assert_eq!(
        restore_preview["destinations"]
            .as_array()
            .ok_or("destinations")?
            .len(),
        2
    );
    f.action(
        &scene,
        "commit",
        json!({"review":restore_preview["review"]}),
    )?;
    let restored_graph = dian_core::GraphState::parse(&f.files()?[".dian/graph.json"])?;
    assert_eq!(restored_graph.graph().node(mid)?.parent, Some(f.root));
    assert_eq!(restored_graph.graph().node(leaf)?.parent, Some(mid));

    // Disconnected two-root batch: split placements reject, while moving whole batch to
    // `other_canvas` succeeds and preserves exact undo/redo across the new canvas.
    let scene = f.scene()?;
    let third_canvas = CanvasId::new();
    let d1 = OccurrenceId::new();
    let d2 = OccurrenceId::new();
    request(
        &f.runtime,
        scene["view"].as_str(),
        "graph",
        json!({"create":false,"edits":[
            {"kind":"create_canvas","value":{"id":third_canvas,"title":"Third","narrative":"mindmap","owner":null}},
            {"kind":"add_occurrence","value":{"id":d1,"module":f.module,"canvas":f.canvas,"parent":null,"x":1.0,"y":2.0,"pinned":true,"collapsed":false,"hide_subcanvas":false,"date":null,"segment":null,"order":0}},
            {"kind":"add_occurrence","value":{"id":d2,"module":f.module,"canvas":f.canvas,"parent":null,"x":3.0,"y":4.0,"pinned":true,"collapsed":false,"hide_subcanvas":false,"date":null,"segment":null,"order":0}},
        ]}),
    )?;
    let scene = f.scene()?;
    let d_preview = f.action(
        &scene,
        "preview_removal",
        json!({"target":{"kind":"points","id":[d1, d2]}}),
    )?;
    let d_commit = f.action(&scene, "commit", json!({"review":d_preview["review"]}))?;
    let d_entry = d_commit["operation"].as_str().ok_or("entry")?;
    let scene = f.scene()?;
    let trash = f.action(&scene, "list", Value::Null)?;
    let before_split = f.files()?;
    assert!(
        f.action(
            &scene,
            "preview_restoration",
            json!({"trash":trash["trash"],"entry":d_entry,"placements":[
                {"occurrence":d1,"canvas":other_canvas,"parent":null},
                {"occurrence":d2,"canvas":third_canvas,"parent":null},
            ],"content_path":null}),
        )
        .is_err()
    );
    assert_eq!(f.files()?, before_split);

    let moved_preview = f.action(
        &scene,
        "preview_restoration",
        json!({"trash":trash["trash"],"entry":d_entry,"placements":[
            {"occurrence":d1,"canvas":other_canvas,"parent":null},
            {"occurrence":d2,"canvas":other_canvas,"parent":null},
        ],"content_path":null}),
    )?;
    f.action(&scene, "commit", json!({"review":moved_preview["review"]}))?;
    let after_move = dian_core::GraphState::parse(&f.files()?[".dian/graph.json"])?;
    assert_eq!(after_move.graph().node(d1)?.canvas, other_canvas);
    assert_eq!(after_move.graph().node(d2)?.canvas, other_canvas);

    // Undo removes both from `other_canvas`; Redo restores both back onto `other_canvas`.
    let moved_scene = f.scene()?;
    let undo_move = request(
        &f.runtime,
        moved_scene["view"].as_str(),
        "history",
        json!({"redo":false}),
    )?;
    assert_eq!(undo_move["result"]["kind"], "committed");
    let after_undo_move = dian_core::GraphState::parse(&f.files()?[".dian/graph.json"])?;
    assert!(!after_undo_move.graph().occurrences.contains_key(&d1));
    assert!(!after_undo_move.graph().occurrences.contains_key(&d2));

    let after_undo_scene = f.scene()?;
    let redo_move = request(
        &f.runtime,
        after_undo_scene["view"].as_str(),
        "history",
        json!({"redo":true}),
    )?;
    assert_eq!(redo_move["result"]["kind"], "committed");
    let after_redo_move = dian_core::GraphState::parse(&f.files()?[".dian/graph.json"])?;
    assert_eq!(after_redo_move.graph().node(d1)?.canvas, other_canvas);
    assert_eq!(after_redo_move.graph().node(d2)?.canvas, other_canvas);
    Ok(())
}

#[test]
fn history_batch_recycle_undo_redo_is_atomic_excludes_media_bytes_and_ignores_replayed_receipts()
-> TestResult {
    let platform = Arc::new(MemoryPlatform::default());
    let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
    let doc_a = dian_core::Document::new("LargeA".into(), "#112233".parse()?);
    let mut doc_b = dian_core::Document::new("LargeB".into(), "#445566".parse()?);
    // 2.5 MiB preserved document body (< 16 MiB inverse restore, demonstrates media/doc bytes
    // are excluded from SessionHistory's 32 MiB budget across repeated operations).
    doc_b.body = "m".repeat(2_500_000);
    let canvas = CanvasId::new();
    let sub = CanvasId::new();
    let (a, b, child, sub_node) = (
        OccurrenceId::new(),
        OccurrenceId::new(),
        OccurrenceId::new(),
        OccurrenceId::new(),
    );
    let edge = dian_core::EdgeId::new();
    let make = |id, module, c_id, parent| dian_core::Occurrence {
        id,
        module,
        canvas: c_id,
        parent,
        x: 10.0,
        y: 20.0,
        pinned: true,
        collapsed: false,
        hide_subcanvas: false,
        date: None,
        segment: None,
        order: 0,
        shape: None,
        width: None,
        height: None,
        track: None,
        schedule: None,
    };
    let mut graph = dian_core::Graph::default();
    for c in [
        dian_core::Canvas {
            id: canvas,
            title: "Main".into(),
            narrative: dian_core::Narrative::Mindmap,
            owner: None,
            direction: None,
        },
        dian_core::Canvas {
            id: sub,
            title: "Sub".into(),
            narrative: dian_core::Narrative::Mindmap,
            owner: Some(a),
            direction: None,
        },
    ] {
        graph.canvases.insert(c.id, c);
    }
    for o in [
        make(a, doc_a.id(), canvas, None),
        make(b, doc_b.id(), canvas, Some(a)),
        make(child, doc_a.id(), canvas, Some(b)),
        make(sub_node, doc_b.id(), sub, None),
    ] {
        graph.occurrences.insert(o.id, o);
    }
    graph.relationships.insert(
        edge,
        dian_core::Relationship {
            id: edge,
            from: a,
            to: child,
        },
    );
    let initial_graph = dian_core::GraphState::new(graph)?.render()?;
    {
        let mut files = platform.files.lock().map_err(|_| "files")?;
        files.insert(format!("{}.md", doc_a.id()), doc_a.render()?);
        files.insert(format!("{}.md", doc_b.id()), doc_b.render()?);
        files.insert(".dian/graph.json".into(), initial_graph.clone());
    }

    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let preview = request(
        &runtime,
        scene["view"].as_str(),
        "recycle",
        json!({"kind":"preview_removal","value":{"target":{"kind":"points","id":[b, a]}}}),
    )?;
    let commit = request(
        &runtime,
        scene["view"].as_str(),
        "recycle",
        json!({"kind":"commit","value":{"review":preview["review"]}}),
    )?;
    assert_eq!(commit["kind"], "committed");
    assert_eq!(commit["replayed"], false);

    let after_remove = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(after_remove["history"]["undo"], 1);
    assert_eq!(after_remove["history"]["redo"], 0);
    assert_eq!(after_remove["history"]["truncated"], false);
    assert_eq!(
        after_remove["graph"]["occurrences"][child.to_string()]["parent"],
        Value::Null
    );
    assert!(
        !after_remove["graph"]["canvases"]
            .as_object()
            .ok_or("canvases")?
            .contains_key(&sub.to_string())
    );
    assert!(
        platform
            .files
            .lock()
            .map_err(|_| "files")?
            .contains_key(&format!("{}.md", doc_b.id()))
    );

    // Single Undo restores entire batch atomically.
    let undo_res = request(
        &runtime,
        after_remove["view"].as_str(),
        "history",
        json!({"redo":false}),
    )?;
    assert_eq!(undo_res["result"]["kind"], "committed");
    assert_eq!(undo_res["history"]["undo"], 0);
    assert_eq!(undo_res["history"]["redo"], 1);
    let after_undo = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(
        platform.files.lock().map_err(|_| "files")?[".dian/graph.json"],
        initial_graph
    );
    assert_eq!(
        after_undo["graph"]["occurrences"][child.to_string()]["parent"],
        b.to_string()
    );
    assert!(
        after_undo["graph"]["relationships"]
            .as_object()
            .ok_or("rels")?
            .contains_key(&edge.to_string())
    );

    // Single Redo removes entire batch atomically again.
    let redo_res = request(
        &runtime,
        after_undo["view"].as_str(),
        "history",
        json!({"redo":true}),
    )?;
    assert_eq!(redo_res["result"]["kind"], "committed");
    assert_eq!(redo_res["history"]["undo"], 1);
    assert_eq!(redo_res["history"]["redo"], 0);
    let after_redo = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert!(
        !after_redo["graph"]["occurrences"]
            .as_object()
            .ok_or("occurrences")?
            .contains_key(&a.to_string())
    );
    assert!(
        !after_redo["graph"]["occurrences"]
            .as_object()
            .ok_or("occurrences")?
            .contains_key(&b.to_string())
    );

    // Second Undo uses the newly created Redo archive receipt.
    let undo_again = request(
        &runtime,
        after_redo["view"].as_str(),
        "history",
        json!({"redo":false}),
    )?;
    assert_eq!(undo_again["result"]["kind"], "committed");
    assert_eq!(
        platform.files.lock().map_err(|_| "files")?[".dian/graph.json"],
        initial_graph
    );

    // Corrupting the archive referenced by history fails Undo without mutating graph.
    let scene_for_corrupt = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let p2 = request(
        &runtime,
        scene_for_corrupt["view"].as_str(),
        "recycle",
        json!({"kind":"preview_removal","value":{"target":{"kind":"points","id":[b, a]}}}),
    )?;
    let c2 = request(
        &runtime,
        scene_for_corrupt["view"].as_str(),
        "recycle",
        json!({"kind":"commit","value":{"review":p2["review"]}}),
    )?;
    let archive_path = format!(".dian/trash/{}.json", c2["operation"].as_str().ok_or("op")?);
    {
        let mut files = platform.files.lock().map_err(|_| "files")?;
        files.insert(archive_path, "corrupt".into());
    }
    let ready_to_undo = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert!(
        request(
            &runtime,
            ready_to_undo["view"].as_str(),
            "history",
            json!({"redo":false}),
        )
        .is_err()
    );
    let after_failed_undo = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(after_failed_undo["history"]["undo"], 0);

    // Replayed commit receipt must not register in history.
    let p3 = request(
        &runtime,
        after_failed_undo["view"].as_str(),
        "recycle",
        json!({"kind":"preview_removal","value":{"target":{"kind":"point","id":child}}}),
    )?;
    let fixed_op = OperationId::new();
    // Simulate completed operation already recorded with identical journal:
    let first_commit = serde_json::from_str::<Value>(&runtime.execute(
        json!({
            "schema": 1,
            "operation": fixed_op,
            "view": after_failed_undo["view"],
            "command": {"kind":"recycle","value":{"kind":"commit","value":{"review":p3["review"]}}}
        })
        .to_string(),
    )?)?["result"]
        .clone();
    assert_eq!(first_commit["replayed"], false);
    // Keep same operation via pending replay: re-stage pending with same op, call recover/commit check.
    let completed_journal = platform
        .files
        .lock()
        .map_err(|_| "files")?
        .get(&format!(".dian/completed/{fixed_op}.jsonl"))
        .ok_or("completed")?
        .clone();
    platform
        .files
        .lock()
        .map_err(|_| "files")?
        .insert(".dian/pending.jsonl".into(), completed_journal);
    let recovered = request(&runtime, None, "recover", Value::Null)?;
    assert_eq!(recovered["replayed"], true);
    let after_replay = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(after_replay["history"]["undo"], 0);
    Ok(())
}

#[test]
fn history_batch_recycle_external_change_invalidates_and_single_large_doc_stays_undoable()
-> TestResult {
    // 1. Standalone small fixture for external graph invalidation.
    let f = ActiveRecycle::new()?;
    let scene = f.scene()?;
    let preview = f.action(
        &scene,
        "preview_removal",
        json!({"target":{"kind":"points","id":[f.root, f.branch]}}),
    )?;
    f.action(&scene, "commit", json!({"review":preview["review"]}))?;
    {
        let mut files = f.platform.files.lock().map_err(|_| "files")?;
        let g = files.get(".dian/graph.json").ok_or("graph")?.clone();
        files.insert(".dian/graph.json".into(), format!(" {g}"));
    }
    let invalidated = f.scene()?;
    assert_eq!(invalidated["history"]["undo"], 0);
    assert_eq!(invalidated["history"]["invalidated"], true);

    // 2. Single 3 MiB preserved Markdown body still completes batch commit/undo/redo once quickly.
    let platform = Arc::new(MemoryPlatform::default());
    let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
    let mut doc = dian_core::Document::new("MediaNote".into(), "#123456".parse()?);
    doc.body = "m".repeat(3 * 1024 * 1024);
    let canvas = CanvasId::new();
    let occ = OccurrenceId::new();
    let mut graph = dian_core::Graph::default();
    graph.canvases.insert(
        canvas,
        dian_core::Canvas {
            id: canvas,
            title: "Media".into(),
            narrative: dian_core::Narrative::Mindmap,
            owner: None,
            direction: None,
        },
    );
    graph.occurrences.insert(
        occ,
        dian_core::Occurrence {
            id: occ,
            module: doc.id(),
            canvas,
            parent: None,
            x: 0.0,
            y: 0.0,
            pinned: true,
            collapsed: false,
            hide_subcanvas: false,
            date: None,
            segment: None,
            order: 0,
            shape: None,
            width: None,
            height: None,
            track: None,
            schedule: None,
        },
    );
    {
        let mut files = platform.files.lock().map_err(|_| "files")?;
        files.insert(format!("{}.md", doc.id()), doc.render()?);
        files.insert(
            ".dian/graph.json".into(),
            dian_core::GraphState::new(graph)?.render()?,
        );
    }
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let p = request(
        &runtime,
        scene["view"].as_str(),
        "recycle",
        json!({"kind":"preview_removal","value":{"target":{"kind":"points","id":[occ]}}}),
    )?;
    request(
        &runtime,
        scene["view"].as_str(),
        "recycle",
        json!({"kind":"commit","value":{"review":p["review"]}}),
    )?;
    let after = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(after["history"]["undo"], 1);
    assert_eq!(after["history"]["truncated"], false);
    assert_eq!(
        request(
            &runtime,
            after["view"].as_str(),
            "history",
            json!({"redo":false})
        )?["result"]["kind"],
        "committed"
    );
    let restored = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(restored["history"]["redo"], 1);
    assert_eq!(
        request(
            &runtime,
            restored["view"].as_str(),
            "history",
            json!({"redo":true}),
        )?["result"]["kind"],
        "committed"
    );
    Ok(())
}

#[test]
fn history_batch_redo_rejects_oversized_inverse_restore_without_writes() -> TestResult {
    let platform = Arc::new(MemoryPlatform::default());
    let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
    let canvas = CanvasId::new();
    let big_occ_1 = OccurrenceId::new();
    let big_occ_2 = OccurrenceId::new();
    let mut graph = dian_core::Graph::default();
    graph.canvases.insert(
        canvas,
        dian_core::Canvas {
            id: canvas,
            title: "Main".into(),
            narrative: dian_core::Narrative::Mindmap,
            owner: None,
            direction: None,
        },
    );
    // Split across two valid <4 MiB documents (< 8 MiB total content cap) using contiguous
    // ASCII + backslashes so initial inverse Restore sits < 160 bytes below 16 MiB without
    // spending >60s on per-byte backslash escaping in debug mode.
    let tail_escapes = "\\".repeat(14_491);
    let prefix = "x".repeat(4_150_000);
    {
        let mut files = platform.files.lock().map_err(|_| "files")?;
        for (index, occ) in [(1, big_occ_1), (2, big_occ_2)] {
            let mut doc = dian_core::Document::new(format!("Big{index}"), "#123456".parse()?);
            doc.body = format!("{prefix}{tail_escapes}");
            graph.occurrences.insert(
                occ,
                dian_core::Occurrence {
                    id: occ,
                    module: doc.id(),
                    canvas,
                    parent: None,
                    x: 0.0,
                    y: 0.0,
                    pinned: true,
                    collapsed: false,
                    hide_subcanvas: false,
                    date: None,
                    segment: None,
                    order: 0,
                    shape: None,
                    width: None,
                    height: None,
                    track: None,
                    schedule: None,
                },
            );
            files.insert(format!("{}.md", doc.id()), doc.render()?);
        }
        files.insert(
            ".dian/graph.json".into(),
            dian_core::GraphState::new(graph)?.render()?,
        );
    }

    // 1. Delete batch while trash catalog is empty (fits within <160 B of 16 MiB inverse budget)
    // and undo it once; Undo(Remove) must skip extra future-Remove check and succeed.
    let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let p_big = request(
        &runtime,
        scene["view"].as_str(),
        "recycle",
        json!({"kind":"preview_removal","value":{"target":{"kind":"points","id":[big_occ_1, big_occ_2]}}}),
    )?;
    let big_commit = request(
        &runtime,
        scene["view"].as_str(),
        "recycle",
        json!({"kind":"commit","value":{"review":p_big["review"]}}),
    )?;
    let big_op = big_commit["operation"].as_str().ok_or("big_op")?.to_owned();
    let after_del = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(after_del["history"]["undo"], 1);
    let undo_op = OperationId::new();
    let undo_res = serde_json::from_str::<Value>(
        &runtime.execute(
            json!({
                "schema": 1,
                "operation": undo_op,
                "view": after_del["view"],
                "command": {"kind":"history","value":{"redo":false}}
            })
            .to_string(),
        )?,
    )?["result"]
        .clone();
    assert_eq!(undo_res["result"]["kind"], "committed");
    let undo_journal_len = platform
        .files
        .lock()
        .map_err(|_| "files")?
        .get(&format!(".dian/completed/{undo_op}.jsonl"))
        .ok_or("undo completed journal")?
        .len();
    assert!(
        undo_journal_len <= dian_native::MAX_NATIVE_SOURCE_BYTES
            && dian_native::MAX_NATIVE_SOURCE_BYTES - undo_journal_len < 160,
        "expected near-limit Undo journal headroom < 160 B, got {}",
        dian_native::MAX_NATIVE_SOURCE_BYTES - undo_journal_len
    );

    // 2. Append 80 valid checked Restored catalog entries + archives generated from a lightweight
    // standalone workspace fixture (~14 KiB catalog growth > ~8 KiB remaining headroom).
    {
        let seed_platform = Arc::new(MemoryPlatform::default());
        let seed_rt = WorkspaceRuntime::new(seed_platform.clone(), true)?;
        let small_doc = dian_core::Document::new("Seed".into(), "#654321".parse()?);
        let seed_canvas = CanvasId::new();
        let seed_occ = OccurrenceId::new();
        let mut seed_graph = dian_core::Graph::default();
        seed_graph.canvases.insert(
            seed_canvas,
            dian_core::Canvas {
                id: seed_canvas,
                title: "Seed".into(),
                narrative: dian_core::Narrative::Mindmap,
                owner: None,
                direction: None,
            },
        );
        seed_graph.occurrences.insert(
            seed_occ,
            dian_core::Occurrence {
                id: seed_occ,
                module: small_doc.id(),
                canvas: seed_canvas,
                parent: None,
                x: 0.0,
                y: 0.0,
                pinned: true,
                collapsed: false,
                hide_subcanvas: false,
                date: None,
                segment: None,
                order: 0,
                shape: None,
                width: None,
                height: None,
                track: None,
                schedule: None,
            },
        );
        {
            let mut sfiles = seed_platform.files.lock().map_err(|_| "sfiles")?;
            sfiles.insert(format!("{}.md", small_doc.id()), small_doc.render()?);
            sfiles.insert(
                ".dian/graph.json".into(),
                dian_core::GraphState::new(seed_graph)?.render()?,
            );
        }
        let s_scene = request(&seed_rt, None, "load", json!({"canvas":seed_canvas}))?;
        let s_prev = request(
            &seed_rt,
            s_scene["view"].as_str(),
            "recycle",
            json!({"kind":"preview_removal","value":{"target":{"kind":"points","id":[seed_occ]}}}),
        )?;
        let s_commit = request(
            &seed_rt,
            s_scene["view"].as_str(),
            "recycle",
            json!({"kind":"commit","value":{"review":s_prev["review"]}}),
        )?;
        let seed_op = s_commit["operation"].as_str().ok_or("seed_op")?.to_owned();
        let seed_archive: Value = serde_json::from_str(
            &seed_platform.files.lock().map_err(|_| "sfiles")?
                [&format!(".dian/trash/{seed_op}.json")],
        )?;

        let mut files = platform.files.lock().map_err(|_| "files")?;
        let ws_id = dian_core::WorkspaceManifest::parse(&files[".dian/workspace.json"])?.id();
        let mut catalog_json: Value = serde_json::from_str(&files[".dian/trash-index.json"])?;
        let items = catalog_json["items"].as_array_mut().ok_or("items")?;
        let _ = (big_op, items.len());
        for _ in 0..80 {
            let op = OperationId::new();
            let restore_op = OperationId::new();
            let mut archive = seed_archive.clone();
            archive["workspace"] = json!(ws_id);
            archive["operation"] = json!(op);
            let archive_source = serde_json::to_string(&archive)?;
            let sha = dian_core::fingerprint(archive_source.as_bytes());
            files.insert(format!(".dian/trash/{op}.json"), archive_source);
            items.push(json!({
                "operation": op,
                "archive_sha256": sha,
                "status": {"kind": "restored", "operation": restore_op},
            }));
        }
        let updated_catalog = serde_json::to_string(&catalog_json)?;
        dian_application::TrashCatalog::parse(&updated_catalog)?;
        files.insert(".dian/trash-index.json".into(), updated_catalog);
    }

    // 3. Redo runs the same bilateral preflight and rejects oversized inverse restore with zero writes.
    let before_redo_scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(before_redo_scene["history"]["redo"], 1);
    let before_redo_files = platform.files.lock().map_err(|_| "files")?.clone();
    let err = request(
        &runtime,
        before_redo_scene["view"].as_str(),
        "history",
        json!({"redo":true}),
    )
    .err()
    .ok_or("expected redo inverse restore budget rejection")?;
    assert!(err.to_string().contains("limit"));
    assert_eq!(
        *platform.files.lock().map_err(|_| "files")?,
        before_redo_files
    );
    Ok(())
}

#[test]
fn history_batch_explicit_restore_redo_rejects_oversized_inverse_removal_without_writes()
-> TestResult {
    let f = ActiveRecycle::new()?;
    let scene = f.scene()?;
    let m1 = ModuleId::new();
    let m2 = ModuleId::new();
    for (index, module) in [(1, m1), (2, m2)] {
        request(
            &f.runtime,
            scene["view"].as_str(),
            "create_module",
            json!({"module":module,"title":format!("Extra{index}"),"color":"#234567","body":"small\n"}),
        )?;
    }
    let scene = f.scene()?;
    let (o1, k1, o2, k2) = (
        OccurrenceId::new(),
        OccurrenceId::new(),
        OccurrenceId::new(),
        OccurrenceId::new(),
    );
    let edits: Vec<_> = [(o1, m1), (k1, m1), (o2, m2), (k2, m2)]
        .into_iter()
        .map(|(id, module)| json!({"kind":"add_occurrence","value":{"id":id,"module":module,"canvas":f.canvas,"parent":null,"x":0.0,"y":0.0,"pinned":true,"collapsed":false,"hide_subcanvas":false,"date":null,"segment":null,"order":0}}))
        .collect();
    request(
        &f.runtime,
        scene["view"].as_str(),
        "graph",
        json!({"create":false,"edits":edits}),
    )?;

    // 1. Remove and explicitly restore the small batch, then verify normal Undo/Redo and leave it undone.
    let scene = f.scene()?;
    let base_undo = scene["history"]["undo"].as_u64().ok_or("undo")?;
    let rm_preview = f.action(
        &scene,
        "preview_removal",
        json!({"target":{"kind":"points","id":[f.root, o1, o2]}}),
    )?;
    let rm_commit = f.action(&scene, "commit", json!({"review":rm_preview["review"]}))?;
    let entry_op = rm_commit["operation"]
        .as_str()
        .ok_or("entry_op")?
        .to_owned();
    let scene = f.scene()?;
    let trash = f.action(&scene, "list", Value::Null)?;
    let restore_preview = f.action(
        &scene,
        "preview_restoration",
        json!({"trash":trash["trash"],"entry":entry_op,"placements":[],"content_path":null}),
    )?;
    assert_eq!(
        f.action(
            &scene,
            "commit",
            json!({"review":restore_preview["review"]})
        )?["kind"],
        "committed"
    );

    let restored_scene = f.scene()?;
    assert_eq!(restored_scene["history"]["undo"], base_undo + 2);
    assert_eq!(
        request(
            &f.runtime,
            restored_scene["view"].as_str(),
            "history",
            json!({"redo":false})
        )?["result"]["kind"],
        "committed"
    );
    let undone_scene = f.scene()?;
    assert_eq!(
        request(
            &f.runtime,
            undone_scene["view"].as_str(),
            "history",
            json!({"redo":true})
        )?["result"]["kind"],
        "committed"
    );
    let restored_again = f.scene()?;
    assert_eq!(
        request(
            &f.runtime,
            restored_again["view"].as_str(),
            "history",
            json!({"redo":false})
        )?["result"]["kind"],
        "committed"
    );

    // 2. Externally grow the three preserved same-identity Markdown docs above 8 MiB total
    // (< 4 MiB each, so Redo's Restore journal is ~8.4 MiB < 16 MiB while inverse Remove > 8 MiB).
    {
        let mut files = f.platform.files.lock().map_err(|_| "files")?;
        let mut total = 0usize;
        for module in [f.module, m1, m2] {
            let path = format!("{module}.md");
            let mut doc = dian_core::Document::parse(&files[&path])?;
            doc.body = "a".repeat(2_800_000);
            let rendered = doc.render()?;
            assert!(rendered.len() < dian_core::MAX_DOCUMENT_BYTES);
            total += rendered.len();
            files.insert(path, rendered);
        }
        assert!(total > dian_application::MAX_RECYCLE_CONTENT_BYTES);
    }

    // 3. Redo of the undone explicit Restore rejects with zero writes to any persistent resource.
    let ready_redo = f.scene()?;
    assert_eq!(ready_redo["history"]["redo"], 1);
    assert_eq!(ready_redo["history"]["invalidated"], false);
    let before_redo = f.files()?;
    let err = request(
        &f.runtime,
        ready_redo["view"].as_str(),
        "history",
        json!({"redo":true}),
    )
    .err()
    .ok_or("expected Redo of explicit Restore to reject un-undoable batch")?;
    assert!(err.to_string().contains("limit"), "{err}");
    assert_eq!(f.files()?, before_redo);
    let after_err = f.scene()?;
    assert_eq!(after_err["history"]["undo"], 0);
    assert_eq!(after_err["history"]["redo"], 0);
    let graph = dian_core::GraphState::parse(&f.files()?[".dian/graph.json"])?;
    for id in [f.root, o1, o2] {
        assert!(!graph.graph().occurrences.contains_key(&id));
    }
    for id in [f.branch, f.peer, k1, k2] {
        assert!(graph.graph().occurrences.contains_key(&id));
    }
    Ok(())
}

#[test]
fn history_replayed_commit_and_history_receipts_never_register() -> TestResult {
    // 1. Replayed Commit receipt (after clear_pending failure) must not register in history.
    let f = ActiveRecycle::new()?;
    let scene = f.scene()?;
    let preview = f.action(
        &scene,
        "preview_removal",
        json!({"target":{"kind":"points","id":[f.root, f.branch]}}),
    )?;
    let op = OperationId::new();
    *f.platform.fail_once.lock().map_err(|_| "fail")? =
        Some(("remove".into(), ".dian/pending.jsonl".into()));
    let commit_req = json!({
        "schema": 1,
        "operation": op,
        "view": scene["view"],
        "command": {"kind":"recycle","value":{"kind":"commit","value":{"review":preview["review"]}}}
    })
    .to_string();
    assert!(f.runtime.execute(commit_req.clone()).is_err());
    let replayed_commit =
        serde_json::from_str::<Value>(&f.runtime.execute(commit_req)?)?["result"].clone();
    assert_eq!(replayed_commit["kind"], "committed");
    assert_eq!(replayed_commit["replayed"], true);
    let after_commit = f.scene()?;
    assert_eq!(after_commit["history"]["undo"], 0);
    assert_eq!(after_commit["history"]["redo"], 0);

    // 2. Replayed History receipt must not advance/acknowledge undo/redo stacks.
    let f2 = ActiveRecycle::new()?;
    let scene2 = f2.scene()?;
    let base_undo2 = scene2["history"]["undo"].as_u64().ok_or("undo")?;
    let p2 = f2.action(
        &scene2,
        "preview_removal",
        json!({"target":{"kind":"points","id":[f2.root, f2.branch]}}),
    )?;
    let remove_op = f2.action(&scene2, "commit", json!({"review":p2["review"]}))?["operation"]
        .as_str()
        .ok_or("op")?
        .parse::<OperationId>()?;
    let after_remove2 = f2.scene()?;
    assert_eq!(after_remove2["history"]["undo"], base_undo2 + 1);
    let hist_op = OperationId::new();
    let files_snapshot = f2.files()?;
    let restore_journal = {
        // Prepare matching Restore transaction using a standalone MemoryPlatform over the same files.
        let mirror = Arc::new(MemoryPlatform::default());
        *mirror.files.lock().map_err(|_| "files")? = files_snapshot;
        let mirror_rt = WorkspaceRuntime::new(mirror.clone(), false)?;
        let m_scene = request(&mirror_rt, None, "load", json!({"canvas":f2.canvas}))?;
        let m_trash = request(
            &mirror_rt,
            m_scene["view"].as_str(),
            "recycle",
            json!({"kind":"list"}),
        )?;
        let m_prev = request(
            &mirror_rt,
            m_scene["view"].as_str(),
            "recycle",
            json!({"kind":"preview_restoration","value":{"trash":m_trash["trash"],"entry":remove_op,"placements":[],"content_path":null}}),
        )?;
        mirror_rt.execute(
            json!({
                "schema": 1,
                "operation": hist_op,
                "view": m_scene["view"],
                "command": {"kind":"recycle","value":{"kind":"commit","value":{"review":m_prev["review"]}}}
            })
            .to_string(),
        )?;
        mirror
            .files
            .lock()
            .map_err(|_| "files")?
            .get(&format!(".dian/completed/{hist_op}.jsonl"))
            .ok_or("mirror completed")?
            .clone()
    };
    f2.platform
        .files
        .lock()
        .map_err(|_| "files")?
        .insert(format!(".dian/completed/{hist_op}.jsonl"), restore_journal);
    let hist_reply = serde_json::from_str::<Value>(
        &f2.runtime.execute(
            json!({
                "schema": 1,
                "operation": hist_op,
                "view": after_remove2["view"],
                "command": {"kind":"history","value":{"redo":false}}
            })
            .to_string(),
        )?,
    )?["result"]
        .clone();
    assert_eq!(hist_reply["result"]["kind"], "committed");
    assert_eq!(hist_reply["result"]["replayed"], true);
    assert_eq!(hist_reply["history"]["undo"], 0);
    assert_eq!(hist_reply["history"]["redo"], 0);
    Ok(())
}

#[test]
fn history_review_trash_entry_rejects_corrupt_missing_changed_and_pending_states() -> TestResult {
    for case in [
        "missing_catalog",
        "missing_entry",
        "missing_archive",
        "corrupt_archive",
        "hash_mismatch",
        "catalog_changed",
        "pending",
    ] {
        let f = ActiveRecycle::new()?;
        let scene = f.scene()?;
        let base_undo = scene["history"]["undo"].as_u64().ok_or("undo")?;
        let preview = f.action(
            &scene,
            "preview_removal",
            json!({"target":{"kind":"points","id":[f.root, f.branch]}}),
        )?;
        let committed = f.action(&scene, "commit", json!({"review":preview["review"]}))?;
        let op = committed["operation"].as_str().ok_or("op")?.to_owned();
        let scene = f.scene()?;
        assert_eq!(scene["history"]["undo"], base_undo + 1);
        let archive_path = format!(".dian/trash/{op}.json");
        let completed_path = format!(".dian/completed/{op}.jsonl");
        match case {
            "missing_catalog" => {
                f.platform
                    .files
                    .lock()
                    .map_err(|_| "files")?
                    .remove(".dian/trash-index.json");
            }
            "missing_entry" => {
                let mut files = f.platform.files.lock().map_err(|_| "files")?;
                let empty_catalog = dian_application::TrashCatalog::empty(
                    dian_core::WorkspaceManifest::parse(&files[".dian/workspace.json"])?.id(),
                )
                .render()?;
                files.insert(".dian/trash-index.json".into(), empty_catalog);
            }
            "missing_archive" => {
                f.platform
                    .files
                    .lock()
                    .map_err(|_| "files")?
                    .remove(&archive_path);
            }
            "corrupt_archive" => {
                f.platform
                    .files
                    .lock()
                    .map_err(|_| "files")?
                    .insert(archive_path, "not json".into());
            }
            "hash_mismatch" => {
                let mut files = f.platform.files.lock().map_err(|_| "files")?;
                let source = files[&archive_path].clone();
                files.insert(archive_path, format!("{source} "));
            }
            "catalog_changed" => {
                let files = f.platform.files.lock().map_err(|_| "files")?;
                let changed_catalog = format!("{} ", files[".dian/trash-index.json"]);
                drop(files);
                *f.platform.after_read.lock().map_err(|_| "after")? = Some((
                    archive_path,
                    ".dian/trash-index.json".into(),
                    changed_catalog,
                ));
            }
            "pending" => {
                let mut files = f.platform.files.lock().map_err(|_| "files")?;
                let pending = files[&completed_path].clone();
                files.insert(".dian/pending.jsonl".into(), pending);
            }
            _ => return Err("unexpected case".into()),
        }
        assert!(
            request(
                &f.runtime,
                scene["view"].as_str(),
                "history",
                json!({"redo":false}),
            )
            .is_err(),
            "{case}"
        );
        if case != "pending" {
            let after = f.scene()?;
            assert_eq!(after["history"]["undo"], 0, "{case}");
        }
    }
    Ok(())
}

#[test]
fn batch_restore_preflight_rejects_unundoable_grown_backslash_and_content_cap_without_writes()
-> TestResult {
    // 1. Single valid document (~2.82 MB backslashes < 4 MiB doc limit): small-archive Restore
    // journal fits under 16 MiB, but the subsequent Undo Remove builds a new archive whose
    // inverse Restore exceeds 16 MiB (4x archive + 2x guard). Explicit Restore preview must reject.
    {
        let platform = Arc::new(MemoryPlatform::default());
        let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
        let doc = dian_core::Document::new("Small".into(), "#123456".parse()?);
        let doc_path = format!("{}.md", doc.id());
        let canvas = CanvasId::new();
        let occ = OccurrenceId::new();
        let mut graph = dian_core::Graph::default();
        graph.canvases.insert(
            canvas,
            dian_core::Canvas {
                id: canvas,
                title: "Main".into(),
                narrative: dian_core::Narrative::Mindmap,
                owner: None,
                direction: None,
            },
        );
        graph.occurrences.insert(
            occ,
            dian_core::Occurrence {
                id: occ,
                module: doc.id(),
                canvas,
                parent: None,
                x: 0.0,
                y: 0.0,
                pinned: true,
                collapsed: false,
                hide_subcanvas: false,
                date: None,
                segment: None,
                order: 0,
                shape: None,
                width: None,
                height: None,
                track: None,
                schedule: None,
            },
        );
        {
            let mut files = platform.files.lock().map_err(|_| "files")?;
            files.insert(doc_path.clone(), doc.render()?);
            files.insert(
                ".dian/graph.json".into(),
                dian_core::GraphState::new(graph)?.render()?,
            );
        }
        let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
        let preview = request(
            &runtime,
            scene["view"].as_str(),
            "recycle",
            json!({"kind":"preview_removal","value":{"target":{"kind":"points","id":[occ]}}}),
        )?;
        let removed = request(
            &runtime,
            scene["view"].as_str(),
            "recycle",
            json!({"kind":"commit","value":{"review":preview["review"]}}),
        )?;
        assert_eq!(removed["kind"], "committed");
        let entry = removed["operation"].as_str().ok_or("op")?.to_owned();

        // Externally expand the same-identity Markdown file to ~2.82 MB backslashes (< 4 MiB).
        {
            let mut files = platform.files.lock().map_err(|_| "files")?;
            let mut grown = dian_core::Document::parse(&files[&doc_path])?;
            grown.body = "\\".repeat(2_820_000);
            let rendered = grown.render()?;
            assert!(rendered.len() < dian_core::MAX_DOCUMENT_BYTES);
            files.insert(doc_path, rendered);
        }

        let after_grow = request(&runtime, None, "load", json!({"canvas":canvas}))?;
        let trash = request(
            &runtime,
            after_grow["view"].as_str(),
            "recycle",
            json!({"kind":"list"}),
        )?;
        let before_restore = platform.files.lock().map_err(|_| "files")?.clone();
        let err = request(
            &runtime,
            after_grow["view"].as_str(),
            "recycle",
            json!({"kind":"preview_restoration","value":{"trash":trash["trash"],"entry":entry,"placements":[],"content_path":null}}),
        )
        .err()
        .ok_or("expected unundoable backslash restore preflight rejection")?;
        assert!(err.to_string().contains("limit"), "{err}");
        assert_eq!(*platform.files.lock().map_err(|_| "files")?, before_restore);
    }

    // 2. Three valid ASCII documents totaling just over 8 MiB MAX_RECYCLE_CONTENT_BYTES:
    // small-archive Restore journal (~8.4 MiB < 16 MiB) would commit, then Undo Remove fails at 8 MiB.
    {
        let platform = Arc::new(MemoryPlatform::default());
        let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
        let canvas = CanvasId::new();
        let mut graph = dian_core::Graph::default();
        graph.canvases.insert(
            canvas,
            dian_core::Canvas {
                id: canvas,
                title: "Ascii3".into(),
                narrative: dian_core::Narrative::Mindmap,
                owner: None,
                direction: None,
            },
        );
        let mut paths = Vec::new();
        let mut occs = Vec::new();
        {
            let mut files = platform.files.lock().map_err(|_| "files")?;
            for index in 0..3 {
                let doc = dian_core::Document::new(format!("Small{index}"), "#123456".parse()?);
                let path = format!("{}.md", doc.id());
                let occ = OccurrenceId::new();
                paths.push(path.clone());
                occs.push(occ);
                graph.occurrences.insert(
                    occ,
                    dian_core::Occurrence {
                        id: occ,
                        module: doc.id(),
                        canvas,
                        parent: None,
                        x: 0.0,
                        y: 0.0,
                        pinned: true,
                        collapsed: false,
                        hide_subcanvas: false,
                        date: None,
                        segment: None,
                        order: 0,
                        shape: None,
                        width: None,
                        height: None,
                        track: None,
                        schedule: None,
                    },
                );
                files.insert(path, doc.render()?);
            }
            files.insert(
                ".dian/graph.json".into(),
                dian_core::GraphState::new(graph)?.render()?,
            );
        }
        let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
        let preview = request(
            &runtime,
            scene["view"].as_str(),
            "recycle",
            json!({"kind":"preview_removal","value":{"target":{"kind":"points","id":occs}}}),
        )?;
        let removed = request(
            &runtime,
            scene["view"].as_str(),
            "recycle",
            json!({"kind":"commit","value":{"review":preview["review"]}}),
        )?;
        let entry = removed["operation"].as_str().ok_or("op")?.to_owned();

        // Each document is ~2.80 MB ASCII (< 4 MiB), total ~8.40 MB > 8 MiB MAX_RECYCLE_CONTENT_BYTES.
        {
            let mut files = platform.files.lock().map_err(|_| "files")?;
            let mut total = 0usize;
            for path in &paths {
                let mut grown = dian_core::Document::parse(&files[path])?;
                grown.body = "a".repeat(2_800_000);
                let rendered = grown.render()?;
                assert!(rendered.len() < dian_core::MAX_DOCUMENT_BYTES);
                total += rendered.len();
                files.insert(path.clone(), rendered);
            }
            assert!(total > dian_application::MAX_RECYCLE_CONTENT_BYTES);
        }

        let after_grow = request(&runtime, None, "load", json!({"canvas":canvas}))?;
        let trash = request(
            &runtime,
            after_grow["view"].as_str(),
            "recycle",
            json!({"kind":"list"}),
        )?;
        let before_restore = platform.files.lock().map_err(|_| "files")?.clone();
        let err = request(
            &runtime,
            after_grow["view"].as_str(),
            "recycle",
            json!({"kind":"preview_restoration","value":{"trash":trash["trash"],"entry":entry,"placements":[],"content_path":null}}),
        )
        .err()
        .ok_or("expected 8 MiB content cap rejection on explicit restore preview")?;
        assert!(err.to_string().contains("limit"), "{err}");
        assert_eq!(*platform.files.lock().map_err(|_| "files")?, before_restore);
    }

    // 3. Positive control: grown same-identity document that still fits inverse removal + restore
    // succeeds on explicit restore preview/commit and remains undoable and redoable.
    {
        let platform = Arc::new(MemoryPlatform::default());
        let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
        let doc = dian_core::Document::new("Growable".into(), "#123456".parse()?);
        let doc_path = format!("{}.md", doc.id());
        let canvas = CanvasId::new();
        let occ = OccurrenceId::new();
        let mut graph = dian_core::Graph::default();
        graph.canvases.insert(
            canvas,
            dian_core::Canvas {
                id: canvas,
                title: "Main".into(),
                narrative: dian_core::Narrative::Mindmap,
                owner: None,
                direction: None,
            },
        );
        graph.occurrences.insert(
            occ,
            dian_core::Occurrence {
                id: occ,
                module: doc.id(),
                canvas,
                parent: None,
                x: 0.0,
                y: 0.0,
                pinned: true,
                collapsed: false,
                hide_subcanvas: false,
                date: None,
                segment: None,
                order: 0,
                shape: None,
                width: None,
                height: None,
                track: None,
                schedule: None,
            },
        );
        {
            let mut files = platform.files.lock().map_err(|_| "files")?;
            files.insert(doc_path.clone(), doc.render()?);
            files.insert(
                ".dian/graph.json".into(),
                dian_core::GraphState::new(graph)?.render()?,
            );
        }
        let scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
        let preview = request(
            &runtime,
            scene["view"].as_str(),
            "recycle",
            json!({"kind":"preview_removal","value":{"target":{"kind":"points","id":[occ]}}}),
        )?;
        let removed = request(
            &runtime,
            scene["view"].as_str(),
            "recycle",
            json!({"kind":"commit","value":{"review":preview["review"]}}),
        )?;
        let entry = removed["operation"].as_str().ok_or("op")?.to_owned();
        {
            let mut files = platform.files.lock().map_err(|_| "files")?;
            let mut grown = dian_core::Document::parse(&files[&doc_path])?;
            grown.body = format!("{}{}", "m".repeat(400_000), "\\".repeat(50_000));
            files.insert(doc_path, grown.render()?);
        }
        let after_grow = request(&runtime, None, "load", json!({"canvas":canvas}))?;
        let trash = request(
            &runtime,
            after_grow["view"].as_str(),
            "recycle",
            json!({"kind":"list"}),
        )?;
        let restore_preview = request(
            &runtime,
            after_grow["view"].as_str(),
            "recycle",
            json!({"kind":"preview_restoration","value":{"trash":trash["trash"],"entry":entry,"placements":[],"content_path":null}}),
        )?;
        assert_eq!(
            request(
                &runtime,
                after_grow["view"].as_str(),
                "recycle",
                json!({"kind":"commit","value":{"review":restore_preview["review"]}}),
            )?["kind"],
            "committed"
        );
        let restored_scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
        assert_eq!(
            request(
                &runtime,
                restored_scene["view"].as_str(),
                "history",
                json!({"redo":false}),
            )?["result"]["kind"],
            "committed"
        );
        let undone_scene = request(&runtime, None, "load", json!({"canvas":canvas}))?;
        assert_eq!(
            request(
                &runtime,
                undone_scene["view"].as_str(),
                "history",
                json!({"redo":true}),
            )?["result"]["kind"],
            "committed"
        );
    }
    Ok(())
}

#[test]
fn batch_recycle_v13_missing_guard_blocks_only_node_restoring_choice_and_keeps_pending()
-> TestResult {
    // 1. Remove v13: external deletion of guard rejects RestoreBefore and keeps pending,
    // while CompleteOriginal preserves external absence and exits pending.
    {
        let f = ActiveRecycle::new()?;
        let scene = f.scene()?;
        let preview = f.action(
            &scene,
            "preview_removal",
            json!({"target":{"kind":"points","id":[f.root, f.branch]}}),
        )?;
        let path = format!("{}.md", f.module);
        f.platform.files.lock().map_err(|_| "files")?.remove(&path);
        assert_eq!(
            f.action(&scene, "commit", json!({"review":preview["review"]}))?["kind"],
            "pending_conflict"
        );
        let pending_before = f.files()?[".dian/pending.jsonl"].clone();
        let review = request(&f.runtime, None, "review_recycle", Value::Null)?;
        assert!(review["complete_error"].is_null(), "{review}");
        assert!(review["restore_error"].is_string(), "{review}");

        let err = request(
            &f.runtime,
            None,
            "resolve_recycle",
            json!({"review":review["review"],"choice":"restore_before"}),
        )
        .err()
        .ok_or("expected missing guard rejection for Remove + RestoreBefore")?;
        assert!(!err.to_string().is_empty());
        assert_eq!(f.files()?[".dian/pending.jsonl"], pending_before);
        assert!(!f.files()?.contains_key(&path));

        let committed = request(
            &f.runtime,
            None,
            "resolve_recycle",
            json!({"review":review["review"],"choice":"complete_original"}),
        )?;
        assert_eq!(committed["kind"], "committed");
        let after = f.files()?;
        assert!(!after.contains_key(".dian/pending.jsonl"));
        assert!(!after.contains_key(&path));
        let graph = dian_core::GraphState::parse(&after[".dian/graph.json"])?;
        assert!(!graph.graph().occurrences.contains_key(&f.root));
        assert!(!graph.graph().occurrences.contains_key(&f.branch));
    }

    // 2. Restore v13: external deletion of guard rejects CompleteOriginal and keeps pending,
    // while RestoreBefore preserves external absence and exits pending.
    {
        let f = ActiveRecycle::new()?;
        let scene = f.scene()?;
        let rm_preview = f.action(
            &scene,
            "preview_removal",
            json!({"target":{"kind":"points","id":[f.root, f.branch]}}),
        )?;
        let rm_commit = f.action(&scene, "commit", json!({"review":rm_preview["review"]}))?;
        let entry = rm_commit["operation"].as_str().ok_or("entry")?.to_owned();
        let scene = f.scene()?;
        let trash = f.action(&scene, "list", Value::Null)?;
        let restore_preview = f.action(
            &scene,
            "preview_restoration",
            json!({"trash":trash["trash"],"entry":entry,"placements":[],"content_path":null}),
        )?;
        let path = format!("{}.md", f.module);
        f.platform.files.lock().map_err(|_| "files")?.remove(&path);
        assert_eq!(
            f.action(
                &scene,
                "commit",
                json!({"review":restore_preview["review"]})
            )?["kind"],
            "pending_conflict"
        );
        let pending_before = f.files()?[".dian/pending.jsonl"].clone();
        let review = request(&f.runtime, None, "review_recycle", Value::Null)?;
        assert_eq!(review["restoration"], true);
        assert!(review["complete_error"].is_string(), "{review}");
        assert!(review["restore_error"].is_null(), "{review}");

        let err = request(
            &f.runtime,
            None,
            "resolve_recycle",
            json!({"review":review["review"],"choice":"complete_original"}),
        )
        .err()
        .ok_or("expected missing guard rejection for Restore + CompleteOriginal")?;
        assert!(!err.to_string().is_empty());
        assert_eq!(f.files()?[".dian/pending.jsonl"], pending_before);
        assert!(!f.files()?.contains_key(&path));

        let committed = request(
            &f.runtime,
            None,
            "resolve_recycle",
            json!({"review":review["review"],"choice":"restore_before"}),
        )?;
        assert_eq!(committed["kind"], "committed");
        let after = f.files()?;
        assert!(!after.contains_key(".dian/pending.jsonl"));
        assert!(!after.contains_key(&path));
        let graph = dian_core::GraphState::parse(&after[".dian/graph.json"])?;
        assert!(!graph.graph().occurrences.contains_key(&f.root));
        assert!(!graph.graph().occurrences.contains_key(&f.branch));
    }
    Ok(())
}

#[test]
fn part4_multitrack_points_commands_promotion_restore_and_exact_history() -> TestResult {
    let platform = Arc::new(MemoryPlatform::default());
    let runtime = WorkspaceRuntime::new(platform.clone(), true)?;

    // 1. Create schema-3 timeline workspace via Command::Graph with multitrack_graph=true.
    let tl = CanvasId::new();
    let initial = request(&runtime, None, "load", json!({"canvas":null}))?;
    request(
        &runtime,
        initial["view"].as_str(),
        "graph",
        json!({
            "create": true,
            "multitrack_graph": true,
            "edits": [{
                "kind": "create_canvas",
                "value": {
                    "id": tl,
                    "title": "时间线3",
                    "narrative": "timeline",
                    "owner": null,
                    "direction": "vertical"
                }
            }]
        }),
    )?;
    let s0 = request(&runtime, None, "load", json!({"canvas":tl}))?;
    assert_eq!(s0["graph"]["schema"], 3);
    assert_eq!(s0["canvas_view"]["canvas"]["direction"], "vertical");

    // 2. Point creation: create Track A + first event (with AppointmentIncomplete) atomically,
    //    test idempotent Place retry and modified document rejection, then Undo/Redo atomically.
    let tr_a = TrackId::new();
    let prep1 = request(
        &runtime,
        s0["view"].as_str(),
        "points",
        json!({
            "kind": "prepare",
            "canvas": tl,
            "parent": null,
            "x": 0.0,
            "y": 0.0,
            "geometry": {"shape":"circle","width":160.0,"height":160.0},
            "color": "#225588",
            "date": {"day":"2026-09-01","time":"09:00"},
            "new_track": {"id": tr_a, "name": "工作", "color": "#225588", "position": 0.0},
            "schedule": "appointment_incomplete"
        }),
    )?;
    assert_eq!(prep1["track"], tr_a.to_string());
    let mod1 = prep1["module"].as_str().ok_or("mod1")?;
    let occ1 = prep1["occurrence"].as_str().ok_or("occ1")?;
    let s_doc1 = request(&runtime, None, "load", json!({"canvas":tl}))?;
    let doc_op = OperationId::new().to_string();
    let doc_req = json!({
        "schema": 1,
        "operation": doc_op,
        "view": s_doc1["view"].as_str(),
        "command": {"kind":"create_module","value":{"module":mod1,"title":"","color":"#225588","body":""}}
    })
    .to_string();
    assert_eq!(
        serde_json::from_str::<Value>(&runtime.execute(doc_req)?)?["result"]["kind"],
        "committed"
    );
    // Retrying with mismatched title/color must fail cleanly.
    let bad_req = json!({
        "schema": 1,
        "operation": OperationId::new(),
        "view": Value::Null,
        "command": {"kind":"create_module","value":{"module":mod1,"title":"tampered","color":"#225588","body":""}}
    })
    .to_string();
    assert!(runtime.execute(bad_req).is_err());
    let s_place1 = request(&runtime, None, "load", json!({"canvas":tl}))?;
    let place_op = OperationId::new().to_string();
    let place_req = json!({
        "schema": 1,
        "operation": place_op,
        "view": s_place1["view"].as_str(),
        "command": {"kind":"points","value":{"kind":"place","prepared":prep1["prepared"],"layout":[]}}
    })
    .to_string();
    let placed =
        serde_json::from_str::<Value>(&runtime.execute(place_req.clone())?)?["result"].clone();
    assert_eq!(placed["kind"], "committed");
    // Exact retry with same operation ID replays without error.
    let replayed = serde_json::from_str::<Value>(&runtime.execute(place_req)?)?["result"].clone();
    assert_eq!(replayed, placed);

    let s1 = request(&runtime, None, "load", json!({"canvas":tl}))?;
    assert_eq!(s1["canvas_view"]["tracks"].as_array().ok_or("t")?.len(), 1);
    assert_eq!(
        s1["canvas_view"]["nodes"][0]["occurrence"]["schedule"],
        "appointment_incomplete"
    );

    // Undo removes both Track A and first event together; Redo restores both together!
    let undo_track = request(
        &runtime,
        s1["view"].as_str(),
        "history",
        json!({"redo":false}),
    )?;
    assert_eq!(undo_track["result"]["kind"], "committed");
    let s_undone = request(&runtime, None, "load", json!({"canvas":tl}))?;
    assert_eq!(
        s_undone["canvas_view"]
            .get("tracks")
            .and_then(Value::as_array)
            .map_or(0, Vec::len),
        0
    );
    assert_eq!(
        s_undone["canvas_view"]["nodes"]
            .as_array()
            .ok_or("n")?
            .len(),
        0
    );
    let redo_track = request(
        &runtime,
        s_undone["view"].as_str(),
        "history",
        json!({"redo":true}),
    )?;
    assert_eq!(redo_track["result"]["kind"], "committed");

    // 3. Add Track B + second event + reference shared mod1 with different ScheduleStatus + add free child with absent date.
    let s2 = request(&runtime, None, "load", json!({"canvas":tl}))?;
    let tr_b = TrackId::new();
    let ev_b = OccurrenceId::new();
    let free_c1 = OccurrenceId::new();
    let free_c2 = OccurrenceId::new();
    request(
        &runtime,
        s2["view"].as_str(),
        "graph",
        json!({
            "create": false,
            "edits": [
                {
                    "kind": "create_track_with_event",
                    "value": {
                        "track": {"id": tr_b, "canvas": tl, "name": "个人", "color": "#448866", "position": 240.0},
                        "event": {
                            "id": ev_b, "module": mod1, "canvas": tl, "parent": null,
                            "x": 0.0, "y": 200.0, "pinned": false, "collapsed": false, "hide_subcanvas": false,
                            "date": {"day":"2026-09-01","time":"09:00"}, "segment": null, "order": u64::MAX,
                            "shape": "circle", "width": 160.0, "height": 160.0,
                            "track": tr_b, "schedule": "todo_complete"
                        }
                    }
                },
                {
                    "kind": "add_free_child",
                    "value": {
                        "id": free_c1, "module": mod1, "canvas": tl, "parent": occ1,
                        "x": 180.0, "y": 40.0, "pinned": false, "collapsed": false, "hide_subcanvas": false,
                        "date": null, "segment": null, "order": 0,
                        "shape": "rounded_rectangle", "width": 140.0, "height": 96.0,
                        "schedule": "todo_incomplete"
                    }
                },
                {
                    "kind": "add_free_child",
                    "value": {
                        "id": free_c2, "module": mod1, "canvas": tl, "parent": free_c1,
                        "x": 340.0, "y": 80.0, "pinned": false, "collapsed": false, "hide_subcanvas": false,
                        "date": {"day":"2020-01-01","time":null}, "segment": null, "order": 0,
                        "shape": "rounded_rectangle", "width": 140.0, "height": 96.0,
                        "schedule": "normal"
                    }
                }
            ]
        }),
    )?;

    let s3 = request(&runtime, None, "load", json!({"canvas":tl}))?;
    let nodes = s3["canvas_view"]["nodes"].as_array().ok_or("nodes")?;
    assert_eq!(nodes.len(), 4);
    // Verify u64::MAX preserved as string in canvas_view and free children keep derived_track & stay outside main ordering.
    let ev_b_json = nodes
        .iter()
        .find(|n| n["occurrence"]["id"] == ev_b.to_string())
        .ok_or("ev_b")?;
    assert_eq!(ev_b_json["occurrence"]["order"], u64::MAX.to_string());
    assert_eq!(ev_b_json["occurrence"]["schedule"], "todo_complete");
    let fc2_json = nodes
        .iter()
        .find(|n| n["occurrence"]["id"] == free_c2.to_string())
        .ok_or("fc2")?;
    assert_eq!(fc2_json["derived_track"], tr_a.to_string());
    assert_eq!(fc2_json["occurrence"]["schedule"], "normal");

    // 4. Delete promotion: deleting occ1 via `point` promotes BOTH surviving direct children (undated
    //    free_c1 inheriting occ1.date & keeping free_c2 under it, plus dated free_c_dated preserving date),
    //    reports promoted_count == 2 in preview, and undoes/redoes back with exact parent/date/order!
    let free_c_dated = OccurrenceId::new();
    request(
        &runtime,
        s3["view"].as_str(),
        "graph",
        json!({
            "create": false,
            "edits": [{
                "kind": "add_free_child",
                "value": {
                    "id": free_c_dated, "module": mod1, "canvas": tl, "parent": occ1,
                    "x": 180.0, "y": -40.0, "pinned": false, "collapsed": false, "hide_subcanvas": false,
                    "date": {"day":"2026-08-25","time":null}, "segment": null, "order": 0,
                    "shape": "rounded_rectangle", "width": 140.0, "height": 96.0,
                    "schedule": "todo_complete"
                }
            }]
        }),
    )?;
    let s3_with_dated = request(&runtime, None, "load", json!({"canvas":tl}))?;
    let root_del = request(
        &runtime,
        s3_with_dated["view"].as_str(),
        "recycle",
        json!({"kind":"preview_removal","value":{"target":{"kind":"points","id":[occ1]}}}),
    )?;
    assert_eq!(root_del["summary"]["promoted_count"], 2);
    assert_eq!(root_del["summary"]["reparented_count"], 2);
    request(
        &runtime,
        s3_with_dated["view"].as_str(),
        "recycle",
        json!({"kind":"commit","value":{"review":root_del["review"]}}),
    )?;
    let s_promoted = request(&runtime, None, "load", json!({"canvas":tl}))?;
    let prom_nodes = s_promoted["canvas_view"]["nodes"]
        .as_array()
        .ok_or("nodes")?;
    let fc1_prom = prom_nodes
        .iter()
        .find(|n| n["occurrence"]["id"] == free_c1.to_string())
        .ok_or("fc1")?;
    assert_eq!(fc1_prom["occurrence"]["parent"], Value::Null);
    assert_eq!(fc1_prom["occurrence"]["track"], tr_a.to_string());
    assert_eq!(fc1_prom["occurrence"]["date"]["day"], "2026-09-01");
    let fc_dated_prom = prom_nodes
        .iter()
        .find(|n| n["occurrence"]["id"] == free_c_dated.to_string())
        .ok_or("fcd")?;
    assert_eq!(fc_dated_prom["occurrence"]["parent"], Value::Null);
    assert_eq!(fc_dated_prom["occurrence"]["date"]["day"], "2026-08-25");
    let fc2_after_prom = prom_nodes
        .iter()
        .find(|n| n["occurrence"]["id"] == free_c2.to_string())
        .ok_or("fc2")?;
    assert_eq!(fc2_after_prom["occurrence"]["parent"], free_c1.to_string());
    assert_eq!(fc2_after_prom["derived_track"], tr_a.to_string());

    // Exact Undo demotes both survivors back to original parent/nullable date/order, Redo re-promotes, Undo again.
    assert_eq!(
        request(
            &runtime,
            s_promoted["view"].as_str(),
            "history",
            json!({"redo":false})
        )?["result"]["kind"],
        "committed"
    );
    let s_restored_root = request(&runtime, None, "load", json!({"canvas":tl}))?;
    let fc1_back = s_restored_root["canvas_view"]["nodes"]
        .as_array()
        .ok_or("n")?
        .iter()
        .find(|n| n["occurrence"]["id"] == free_c1.to_string())
        .ok_or("fc1")?;
    assert_eq!(fc1_back["occurrence"]["parent"], occ1);
    assert_eq!(fc1_back["occurrence"]["date"], Value::Null);
    assert_eq!(
        request(
            &runtime,
            s_restored_root["view"].as_str(),
            "history",
            json!({"redo":true})
        )?["result"]["kind"],
        "committed"
    );
    let s_rep = request(&runtime, None, "load", json!({"canvas":tl}))?;
    assert_eq!(
        request(
            &runtime,
            s_rep["view"].as_str(),
            "history",
            json!({"redo":false})
        )?["result"]["kind"],
        "committed"
    );
    let s_mid = request(&runtime, None, "load", json!({"canvas":tl}))?;
    let rm_dated = request(
        &runtime,
        s_mid["view"].as_str(),
        "recycle",
        json!({"kind":"preview_removal","value":{"target":{"kind":"occurrence","id":free_c_dated}}}),
    )?;
    request(
        &runtime,
        s_mid["view"].as_str(),
        "recycle",
        json!({"kind":"commit","value":{"review":rm_dated["review"]}}),
    )?;

    let s3_clean = request(&runtime, None, "load", json!({"canvas":tl}))?;
    let p_del = request(
        &runtime,
        s3_clean["view"].as_str(),
        "recycle",
        json!({"kind":"preview_removal","value":{"target":{"kind":"point","id":free_c1}}}),
    )?;
    request(
        &runtime,
        s3_clean["view"].as_str(),
        "recycle",
        json!({"kind":"commit","value":{"review":p_del["review"]}}),
    )?;
    let s4 = request(&runtime, None, "load", json!({"canvas":tl}))?;
    let fc2_promoted = s4["canvas_view"]["nodes"]
        .as_array()
        .ok_or("nodes")?
        .iter()
        .find(|n| n["occurrence"]["id"] == free_c2.to_string())
        .ok_or("fc2")?;
    assert_eq!(fc2_promoted["occurrence"]["parent"], occ1);

    // Undo restores free_c1 and reattaches free_c2 -> free_c1; check Trash entry metadata after removing whole branch!
    assert_eq!(
        request(
            &runtime,
            s4["view"].as_str(),
            "history",
            json!({"redo":false})
        )?["result"]["kind"],
        "committed"
    );
    let s5 = request(&runtime, None, "load", json!({"canvas":tl}))?;
    assert_eq!(
        s5["canvas_view"]["nodes"]
            .as_array()
            .ok_or("n")?
            .iter()
            .find(|n| n["occurrence"]["id"] == free_c2.to_string())
            .ok_or("fc2")?["occurrence"]["parent"],
        free_c1.to_string()
    );

    // Whole-branch delete on occ1 removes occ1 + free_c1 + free_c2; trash payload lists timeline_occurrences and restores cleanly!
    let branch_del = request(
        &runtime,
        s5["view"].as_str(),
        "recycle",
        json!({"kind":"preview_removal","value":{"target":{"kind":"occurrence","id":occ1}}}),
    )?;
    let branch_commit = request(
        &runtime,
        s5["view"].as_str(),
        "recycle",
        json!({"kind":"commit","value":{"review":branch_del["review"]}}),
    )?;
    let entry_id = branch_commit["operation"]
        .as_str()
        .ok_or("entry")?
        .to_owned();
    let s6 = request(&runtime, None, "load", json!({"canvas":tl}))?;
    let trash = request(
        &runtime,
        s6["view"].as_str(),
        "recycle",
        json!({"kind":"list"}),
    )?;
    let entry_obj = trash["entries"]
        .as_array()
        .ok_or("entries")?
        .iter()
        .find(|e| e["entry"] == entry_id)
        .ok_or("entry")?;
    assert_eq!(entry_obj["graph_schema"], 3);
    assert_eq!(
        entry_obj["timeline_occurrences"]
            .as_array()
            .ok_or("to")?
            .len(),
        3
    );

    // Restore onto Track B explicitly via PreviewRestoration tracks mapping!
    let r_prev = request(
        &runtime,
        s6["view"].as_str(),
        "recycle",
        json!({
            "kind": "preview_restoration",
            "value": {
                "trash": trash["trash"],
                "entry": entry_id,
                "placements": [],
                "tracks": [{"occurrence": occ1, "track": tr_b}],
                "content_path": null
            }
        }),
    )?;
    request(
        &runtime,
        s6["view"].as_str(),
        "recycle",
        json!({"kind":"commit","value":{"review":r_prev["review"]}}),
    )?;
    let s7 = request(&runtime, None, "load", json!({"canvas":tl}))?;
    let restored_nodes = s7["canvas_view"]["nodes"].as_array().ok_or("nodes")?;
    assert_eq!(restored_nodes.len(), 4);
    assert_eq!(
        restored_nodes
            .iter()
            .find(|n| n["occurrence"]["id"] == free_c2.to_string())
            .ok_or("fc2")?["derived_track"],
        tr_b.to_string()
    );

    // 5. Checked commands & Undo/Redo: SetSchedule, SetFreeChildDate, ChangeTimelineDirection, SetTrackPosition, InsertTimeline, ReorderTimelineGroup, Split/Join, and UpgradeMultitrack.
    let ev_b2 = OccurrenceId::new();
    let seg_extra = SegmentId::new();
    let s8 = request(&runtime, None, "load", json!({"canvas":tl}))?;
    request(
        &runtime,
        s8["view"].as_str(),
        "graph",
        json!({
            "create": false,
            "edits": [
                {"kind": "change_timeline_direction", "value": {"canvas": tl, "direction": "horizontal"}},
                {"kind": "set_track_position", "value": {"track": tr_b, "position": 360.0}},
                {"kind": "set_schedule", "value": {"occurrence": free_c2, "schedule": "todo_complete"}},
                {"kind": "set_free_child_date", "value": {"occurrence": free_c2, "date": null}},
                {
                    "kind": "insert_timeline",
                    "value": {
                        "id": ev_b2, "module": mod1, "canvas": tl, "parent": null,
                        "x": 200.0, "y": 360.0, "pinned": false, "collapsed": false, "hide_subcanvas": false,
                        "date": {"day":"2026-09-01","time":"09:00"}, "segment": null, "order": u64::MAX - 1,
                        "shape": "circle", "width": 160.0, "height": 160.0,
                        "track": tr_b, "schedule": "normal"
                    }
                }
            ]
        }),
    )?;
    let s9 = request(&runtime, None, "load", json!({"canvas":tl}))?;
    assert_eq!(s9["canvas_view"]["canvas"]["direction"], "horizontal");
    request(
        &runtime,
        s9["view"].as_str(),
        "graph",
        json!({
            "create": false,
            "edits": [
                {"kind": "reorder_timeline_group", "value": {"canvas": tl, "track": tr_b, "date": {"day":"2026-09-01","time":"09:00"}, "occurrences": [ev_b, ev_b2, occ1]}},
                {"kind": "join_timeline", "value": {"from": ev_b, "to": ev_b2}}
            ]
        }),
    )?;
    let s9_joined = request(&runtime, None, "load", json!({"canvas":tl}))?;
    assert_eq!(
        s9_joined["canvas_view"]["timechain"]
            .as_array()
            .ok_or("tc")?
            .len(),
        2
    );
    request(
        &runtime,
        s9_joined["view"].as_str(),
        "graph",
        json!({
            "create": false,
            "edits": [
                {"kind": "split_timeline", "value": {"from": ev_b, "to": ev_b2, "segment": seg_extra}}
            ]
        }),
    )?;
    let s10 = request(&runtime, None, "load", json!({"canvas":tl}))?;
    assert_eq!(
        s10["canvas_view"]["timechain"]
            .as_array()
            .ok_or("tc")?
            .len(),
        1
    );
    // Undo split cleanly, then redo cleanly.
    request(
        &runtime,
        s10["view"].as_str(),
        "history",
        json!({"redo":false}),
    )?;
    let s11 = request(&runtime, None, "load", json!({"canvas":tl}))?;
    assert_eq!(
        s11["canvas_view"]["timechain"]
            .as_array()
            .ok_or("tc")?
            .len(),
        2
    );
    request(
        &runtime,
        s11["view"].as_str(),
        "history",
        json!({"redo":true}),
    )?;

    // Separate runtime: explicit schema 2 -> 3 upgrade via Command::UpgradeMultitrack preserves legacy guard & blocks implicit upgrade.
    let p2_plat = Arc::new(MemoryPlatform::default());
    let rt2 = WorkspaceRuntime::new(p2_plat.clone(), true)?;
    let tl2 = CanvasId::new();
    let tr2 = TrackId::new();
    let init2 = request(&rt2, None, "load", json!({"canvas":null}))?;
    request(
        &rt2,
        init2["view"].as_str(),
        "graph",
        json!({"create":true,"geometry_graph":true,"edits":[{"kind":"create_canvas","value":{"id":tl2,"title":"S2","narrative":"timeline","owner":null}}]}),
    )?;
    let loaded2 = request(&rt2, None, "load", json!({"canvas":tl2}))?;
    assert_eq!(loaded2["graph"]["schema"], 2);
    request(
        &rt2,
        loaded2["view"].as_str(),
        "upgrade_multitrack",
        json!({
            "canvases": [{"canvas": tl2, "upgrade": {"direction": "vertical", "tracks": [{"id": tr2, "name": "主线", "color": "#112233", "position": 0.0}]}}],
            "occurrence_tracks": []
        }),
    )?;
    assert_eq!(
        request(&rt2, None, "load", json!({"canvas":tl2}))?["graph"]["schema"],
        3
    );

    // Terminal first-track audit: surviving empty track accepts PointCommand::Prepare/Place,
    // survives deleting its terminal occurrence, accepts re-placement, and replays exact Undo/Redo.
    let s_t0 = request(&rt2, None, "load", json!({"canvas":tl2}))?;
    assert_eq!(
        s_t0["canvas_view"]["tracks"].as_array().ok_or("t")?.len(),
        1
    );
    let prep_t1 = request(
        &rt2,
        s_t0["view"].as_str(),
        "points",
        json!({
            "kind": "prepare",
            "canvas": tl2, "parent": null, "x": 0.0, "y": 0.0,
            "geometry": {"shape":"circle","width":160.0,"height":160.0},
            "color": "#112233", "date": {"day":"2026-10-01","time":"08:00"},
            "track": tr2, "schedule": "todo_incomplete"
        }),
    )?;
    let mod_t1 = prep_t1["module"].as_str().ok_or("mod_t1")?;
    let occ_t1 = prep_t1["occurrence"].as_str().ok_or("occ_t1")?;
    let s_td1 = request(&rt2, None, "load", json!({"canvas":tl2}))?;
    request(
        &rt2,
        s_td1["view"].as_str(),
        "create_module",
        json!({"module":mod_t1,"title":"","color":"#112233","body":""}),
    )?;
    let s_tp1 = request(&rt2, None, "load", json!({"canvas":tl2}))?;
    request(
        &rt2,
        s_tp1["view"].as_str(),
        "points",
        json!({"kind":"place","prepared":prep_t1["prepared"],"layout":[]}),
    )?;
    let s_t1 = request(&rt2, None, "load", json!({"canvas":tl2}))?;
    assert_eq!(s_t1["canvas_view"]["nodes"].as_array().ok_or("n")?.len(), 1);
    let del_term = request(
        &rt2,
        s_t1["view"].as_str(),
        "recycle",
        json!({"kind":"preview_removal","value":{"target":{"kind":"occurrence","id":occ_t1}}}),
    )?;
    request(
        &rt2,
        s_t1["view"].as_str(),
        "recycle",
        json!({"kind":"commit","value":{"review":del_term["review"]}}),
    )?;
    let s_empty = request(&rt2, None, "load", json!({"canvas":tl2}))?;
    assert_eq!(
        s_empty["canvas_view"]["tracks"]
            .as_array()
            .ok_or("t")?
            .len(),
        1
    );
    assert_eq!(
        s_empty["canvas_view"]["nodes"].as_array().ok_or("n")?.len(),
        0
    );
    let prep_t2 = request(
        &rt2,
        s_empty["view"].as_str(),
        "points",
        json!({
            "kind": "prepare",
            "canvas": tl2, "parent": null, "x": 0.0, "y": 120.0,
            "geometry": {"shape":"circle","width":160.0,"height":160.0},
            "color": "#112233", "date": {"day":"2026-10-02","time":null},
            "track": tr2, "schedule": "normal"
        }),
    )?;
    let mod_t2 = prep_t2["module"].as_str().ok_or("mod_t2")?;
    let occ_t2 = prep_t2["occurrence"].as_str().ok_or("occ_t2")?;
    let s_td2 = request(&rt2, None, "load", json!({"canvas":tl2}))?;
    request(
        &rt2,
        s_td2["view"].as_str(),
        "create_module",
        json!({"module":mod_t2,"title":"","color":"#112233","body":""}),
    )?;
    let s_tp2 = request(&rt2, None, "load", json!({"canvas":tl2}))?;
    request(
        &rt2,
        s_tp2["view"].as_str(),
        "points",
        json!({"kind":"place","prepared":prep_t2["prepared"],"layout":[]}),
    )?;
    let s_t2 = request(&rt2, None, "load", json!({"canvas":tl2}))?;
    assert_eq!(s_t2["canvas_view"]["nodes"].as_array().ok_or("n")?.len(), 1);
    assert_eq!(s_t2["canvas_view"]["nodes"][0]["occurrence"]["id"], occ_t2);
    // Undo Place -> empty track; Undo Delete -> occ_t1 back on track; Redo x2 -> occ_t2 back cleanly.
    assert_eq!(
        request(
            &rt2,
            s_t2["view"].as_str(),
            "history",
            json!({"redo":false})
        )?["result"]["kind"],
        "committed"
    );
    let s_u1 = request(&rt2, None, "load", json!({"canvas":tl2}))?;
    assert_eq!(
        s_u1["canvas_view"]["tracks"].as_array().ok_or("t")?.len(),
        1
    );
    assert_eq!(s_u1["canvas_view"]["nodes"].as_array().ok_or("n")?.len(), 0);
    assert_eq!(
        request(
            &rt2,
            s_u1["view"].as_str(),
            "history",
            json!({"redo":false})
        )?["result"]["kind"],
        "committed"
    );
    let s_u2 = request(&rt2, None, "load", json!({"canvas":tl2}))?;
    assert_eq!(s_u2["canvas_view"]["nodes"].as_array().ok_or("n")?.len(), 1);
    assert_eq!(s_u2["canvas_view"]["nodes"][0]["occurrence"]["id"], occ_t1);
    assert_eq!(
        request(&rt2, s_u2["view"].as_str(), "history", json!({"redo":true}))?["result"]["kind"],
        "committed"
    );
    let s_r1 = request(&rt2, None, "load", json!({"canvas":tl2}))?;
    assert_eq!(s_r1["canvas_view"]["nodes"].as_array().ok_or("n")?.len(), 0);
    assert_eq!(
        request(&rt2, s_r1["view"].as_str(), "history", json!({"redo":true}))?["result"]["kind"],
        "committed"
    );
    assert_eq!(
        request(&rt2, None, "load", json!({"canvas":tl2}))?["canvas_view"]["nodes"][0]["occurrence"]
            ["id"],
        occ_t2
    );
    Ok(())
}

#[test]
fn native_quick_edit_segments_and_card_previews_preserve_markers_and_reject_tampering() -> TestResult
{
    use dian_core::{BlockId, Document};
    let platform = Arc::new(MemoryPlatform::default());
    let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
    let b1 = BlockId::new();
    let b2 = BlockId::new();
    let mut doc = Document::new("QuickNote".into(), "#3b6e8c".parse()?);
    doc.body = format!(
        "<!-- dian:block:{b1} -->\n# 标题区\n- [ ] 待办行\n\n<!-- dian:block:{b2} -->\n> 引用 **加粗**\n"
    );
    let path = format!("{}.md", doc.id());
    platform
        .files
        .lock()
        .map_err(|_| "files")?
        .insert(path.clone(), doc.render()?);

    let scene = request(&runtime, None, "load", json!({"canvas":null}))?;
    let previews = request(
        &runtime,
        scene["view"].as_str(),
        "previews",
        json!({"modules":[doc.id()]}),
    )?;
    let entry = &previews["items"][doc.id().to_string()];
    assert_eq!(entry["status"], "ready");
    assert_eq!(entry["card_truncated"], false);
    assert!(entry["blocks"].as_array().ok_or("blocks")?.len() >= 3);

    let begin = request(
        &runtime,
        scene["view"].as_str(),
        "begin_edit",
        json!({"module":doc.id()}),
    )?;
    assert_eq!(begin["quick_body"]["kind"], "marked_segments");
    assert_eq!(
        begin["quick_body"]["segments"]
            .as_array()
            .ok_or("segs")?
            .len(),
        2
    );

    // Mismatched body vs segments must be rejected before any write.
    let before_save = platform.files.lock().map_err(|_| "files")?[&path].clone();
    assert!(
        request(
            &runtime,
            scene["view"].as_str(),
            "save_edit",
            json!({
                "edit": begin["edit"],
                "title": "QuickNote",
                "color": "#3b6e8c",
                "body": "mismatched body",
                "quick_segments": [
                    {"id": b1, "text": "# 修改后"},
                    {"id": b2, "text": "> 引用 **加粗**"}
                ]
            })
        )
        .is_err()
    );
    assert_eq!(
        platform.files.lock().map_err(|_| "files")?[&path],
        before_save
    );

    let expected_body = format!(
        "<!-- dian:block:{b1} -->\n# 修改后\n\n<!-- dian:block:{b2} -->\n> 引用 **加粗**\n"
    );
    let committed = request(
        &runtime,
        scene["view"].as_str(),
        "save_edit",
        json!({
            "edit": begin["edit"],
            "title": "QuickRenamed",
            "color": "#112233",
            "body": expected_body,
            "quick_segments": [
                {"id": b1, "text": "# 修改后"},
                {"id": b2, "text": "> 引用 **加粗**"}
            ]
        }),
    )?;
    assert_eq!(committed["kind"], "committed");
    let saved_doc = Document::parse(&platform.files.lock().map_err(|_| "files")?[&path])?;
    assert_eq!(saved_doc.front.dian.title, "QuickRenamed");
    assert_eq!(saved_doc.paragraphs()?.len(), 2);
    assert_eq!(saved_doc.paragraphs()?[0].id, b1);
    assert_eq!(saved_doc.paragraphs()?[0].text, "# 修改后");
    Ok(())
}

#[test]
fn native_media_publication_video_rebind_and_guarded_orphan_cleanup_work_end_to_end() -> TestResult
{
    use dian_core::Document;
    let platform = Arc::new(MemoryPlatform::default());
    let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
    let mut doc = Document::new("MediaNote".into(), "#123456".parse()?);
    doc.body = "initial\n".into();
    platform
        .files
        .lock()
        .map_err(|_| "files poisoned")?
        .insert("sub/note.md".into(), doc.render()?);

    let scene = request(&runtime, None, "load", json!({"canvas":null}))?;
    let begin = request(
        &runtime,
        scene["view"].as_str(),
        "begin_edit",
        json!({"module":doc.id()}),
    )?;
    assert_eq!(begin["target"], "sub/note.md");

    // Stale edit token fails BEFORE any asset write.
    let stale_op = OperationId::new();
    let stale_res = runtime.publish_media(
        json!({
            "schema": 1,
            "operation": stale_op,
            "edit": OperationId::new(),
            "kind": "image",
            "extension": "webp",
            "label": "封面"
        })
        .to_string(),
        b"RIFF\x1a\x00\x00\x00WEBPVP8 \x0e\x00\x00\x00\x00\x00\x00\x00".to_vec(),
    );
    assert!(matches!(stale_res, Err(NativeFailure::StaleSession)));
    assert!(platform.assets.lock().map_err(|_| "assets")?.is_empty());

    // Valid image + audio + video link publication.
    let webp = b"RIFF\x1a\x00\x00\x00WEBPVP8 \x0e\x00\x00\x00\x00\x00\x00\x00".to_vec();
    let img_reply: Value = serde_json::from_str(
        &runtime.publish_media(
            json!({
                "schema": 1,
                "operation": OperationId::new(),
                "edit": begin["edit"],
                "kind": "image",
                "extension": "webp",
                "label": "封面"
            })
            .to_string(),
            webp.clone(),
        )?,
    )?;
    assert!(
        img_reply["result"]["relative_target"]
            .as_str()
            .ok_or("rel")?
            .starts_with("../assets/images/")
    );

    let orphan_aud_op = OperationId::new();
    let m4a = b"\x00\x00\x00\x18ftypM4A \x00\x00\x00\x00M4A isom".to_vec();
    let aud_reply: Value = serde_json::from_str(
        &runtime.publish_media(
            json!({
                "schema": 1,
                "operation": orphan_aud_op,
                "edit": begin["edit"],
                "kind": "audio",
                "extension": "m4a",
                "label": "🎙 00:03"
            })
            .to_string(),
            m4a,
        )?,
    )?;
    let orphan_audio_asset = aud_reply["result"]["asset_path"]
        .as_str()
        .ok_or("aud")?
        .to_owned();

    let vid_reply: Value = serde_json::from_str(
        &runtime.publish_video_link(
            json!({
                "schema": 1,
                "operation": OperationId::new(),
                "edit": begin["edit"],
                "uri": "content://media/external/video/media/42",
                "display_name": "vlog.mp4",
                "mime_type": "video/mp4",
                "duration_ms": 5000,
                "poster_extension": "webp"
            })
            .to_string(),
            webp.clone(),
        )?,
    )?;
    let vid_asset = vid_reply["result"]["asset_path"]
        .as_str()
        .ok_or("vid")?
        .to_owned();
    let vid_poster = vid_reply["result"]["poster_path"]
        .as_str()
        .ok_or("poster")?
        .to_owned();

    // Save note referencing image + video (omitting audio so audio is an orphan).
    let body = format!(
        "{}\n{}\n",
        img_reply["result"]["markdown"].as_str().ok_or("img md")?,
        vid_reply["result"]["markdown"].as_str().ok_or("vid md")?,
    );
    request(
        &runtime,
        scene["view"].as_str(),
        "save_edit",
        json!({
            "edit": begin["edit"],
            "title": "MediaNote",
            "color": "#123456",
            "body": body,
        }),
    )?;

    // Rebinding video descriptor updates .video.json without touching note.md.
    let rebind: Value = serde_json::from_str(
        &runtime.rebind_video_link(
            json!({
                "schema": 1,
                "operation": OperationId::new(),
                "asset_path": vid_asset,
                "uri": "content://media/external/video/media/99",
                "display_name": "vlog-new.mp4",
                "mime_type": "video/mp4",
                "duration_ms": 6200,
                "poster_extension": null
            })
            .to_string(),
            Vec::new(),
        )?,
    )?;
    assert_eq!(
        rebind["result"]["descriptor"]["uri"],
        "content://media/external/video/media/99"
    );
    assert_eq!(rebind["result"]["descriptor"]["poster"], vid_poster);
    let read_desc: Value =
        serde_json::from_str(&runtime.read_media_descriptor(vid_asset.clone())?)?;
    assert_eq!(
        read_desc["descriptor"]["uri"],
        "content://media/external/video/media/99"
    );

    // Non-guarded provider reports candidates but blocks deletion.
    *platform
        .disallow_guarded_delete
        .lock()
        .map_err(|_| "disallow")? = true;
    let ro_review = request(
        &runtime,
        None,
        "media",
        json!({"kind":"review_orphans","value":{"drafts":[],"unverified_drafts":false}}),
    )?;
    assert_eq!(ro_review["deletion_supported"], false);
    assert_eq!(ro_review["candidates"].as_array().ok_or("cands")?.len(), 1);
    assert_eq!(ro_review["candidates"][0]["path"], orphan_audio_asset);
    assert!(
        request(
            &runtime,
            None,
            "media",
            json!({
                "kind":"commit_orphan_cleanup",
                "value": {
                    "review": ro_review["review"],
                    "selected": [orphan_audio_asset],
                    "drafts": [],
                    "unverified_drafts": false
                }
            }),
        )
        .is_err()
    );

    // Guarded delete deletes only unreferenced audio, preserving live image, video, and poster.
    *platform
        .disallow_guarded_delete
        .lock()
        .map_err(|_| "disallow")? = false;
    let review = request(
        &runtime,
        None,
        "media",
        json!({"kind":"review_orphans","value":{"drafts":[],"unverified_drafts":false}}),
    )?;
    assert_eq!(review["deletion_supported"], true);
    assert_eq!(review["candidates"].as_array().ok_or("cands")?.len(), 1);
    let cleanup = request(
        &runtime,
        None,
        "media",
        json!({
            "kind":"commit_orphan_cleanup",
            "value": {
                "review": review["review"],
                "selected": [orphan_audio_asset],
                "drafts": [],
                "unverified_drafts": false
            }
        }),
    )?;
    assert_eq!(cleanup["deleted"], json!([orphan_audio_asset]));
    let assets = platform.assets.lock().map_err(|_| "assets")?;
    assert!(!assets.contains_key(&orphan_audio_asset));
    assert!(assets.contains_key(&vid_asset));
    assert!(assets.contains_key(&vid_poster));
    Ok(())
}

#[test]
fn native_purge_trash_validates_token_clears_archives_and_resets_history() -> TestResult {
    let platform = Arc::new(MemoryPlatform::default());
    let runtime = WorkspaceRuntime::new(platform.clone(), true)?;
    let empty = request(&runtime, None, "load", json!({"canvas":null}))?;
    request(
        &runtime,
        empty["view"].as_str(),
        "graph",
        json!({"create":true,"edits":[]}),
    )?;
    let loaded = request(&runtime, None, "load", json!({"canvas":null}))?;
    let canvas = CanvasId::new();
    let module = ModuleId::new();
    let occ = OccurrenceId::new();
    request(
        &runtime,
        loaded["view"].as_str(),
        "create_module",
        json!({"module":module,"title":"TrashItem","color":"#123456","body":"hello\n"}),
    )?;
    let loaded = request(&runtime, None, "load", json!({"canvas":null}))?;
    request(
        &runtime,
        loaded["view"].as_str(),
        "graph",
        json!({
            "create": false,
            "edits": [
                {"kind":"create_canvas","value":{"id":canvas,"title":"Main","narrative":"mindmap","owner":null}},
                {"kind":"add_occurrence","value":{"id":occ,"module":module,"canvas":canvas,"parent":null,"x":0.0,"y":0.0,"pinned":false,"collapsed":false,"hide_subcanvas":false,"date":null,"segment":null,"order":0}}
            ]
        }),
    )?;
    let loaded = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    let preview = request(
        &runtime,
        loaded["view"].as_str(),
        "recycle",
        json!({"kind":"preview_removal","value":{"target":{"kind":"module","id":module}}}),
    )?;
    request(
        &runtime,
        loaded["view"].as_str(),
        "recycle",
        json!({"kind":"commit","value":{"review":preview["review"]}}),
    )?;
    let reloaded = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(reloaded["history"]["undo"], 2);

    let trash = request(
        &runtime,
        reloaded["view"].as_str(),
        "recycle",
        json!({"kind":"list"}),
    )?;
    assert_eq!(trash["entries"].as_array().ok_or("entries")?.len(), 1);
    let trash_token = trash["trash"].as_str().ok_or("trash")?.to_owned();

    // Wrong trash token fails with StaleSession without touching trash.
    assert!(matches!(
        runtime.execute(
            json!({
                "schema": 1,
                "operation": OperationId::new(),
                "view": reloaded["view"],
                "command": {
                    "kind": "recycle",
                    "value": {"kind":"purge_trash","value":{"trash":OperationId::new()}}
                }
            })
            .to_string(),
        ),
        Err(NativeFailure::StaleSession)
    ));

    let purged = request(
        &runtime,
        reloaded["view"].as_str(),
        "recycle",
        json!({"kind":"purge_trash","value":{"trash":trash_token}}),
    )?;
    assert_eq!(purged["kind"], "trash_purged");
    assert_eq!(purged["purged_entries"], 1);
    assert_eq!(purged["deleted_archives"], 1);
    assert!(purged["freed_bytes"].as_u64().ok_or("bytes")? > 0);

    // Reusing the same trash token after purge fails closed with StaleSession.
    assert!(matches!(
        runtime.execute(
            json!({
                "schema": 1,
                "operation": OperationId::new(),
                "view": reloaded["view"],
                "command": {
                    "kind": "recycle",
                    "value": {"kind":"purge_trash","value":{"trash":trash_token}}
                }
            })
            .to_string(),
        ),
        Err(NativeFailure::StaleSession)
    ));

    let after = request(&runtime, None, "load", json!({"canvas":canvas}))?;
    assert_eq!(after["history"]["undo"], 0);
    let empty_trash = request(
        &runtime,
        after["view"].as_str(),
        "recycle",
        json!({"kind":"list"}),
    )?;
    assert!(
        empty_trash["entries"]
            .as_array()
            .ok_or("entries")?
            .is_empty()
    );
    Ok(())
}

#[test]
fn native_constrained_mount_validates_identity_manifest_and_race_without_unwanted_writes()
-> TestResult {
    let manifest_a = WorkspaceManifest::new();
    let id_a = manifest_a.id();
    let json_a = manifest_a.render()?;
    let manifest_b = WorkspaceManifest::new();
    let id_b = manifest_b.id();
    let json_b = manifest_b.render()?;

    // 1. Invalid expected UUID fails with Input before touching storage.
    let invalid_platform = Arc::new(MemoryPlatform::default());
    assert!(matches!(
        WorkspaceRuntime::open_expected(invalid_platform.clone(), "not-a-uuid".into()),
        Err(NativeFailure::Input(_))
    ));
    assert!(
        invalid_platform
            .calls
            .lock()
            .map_err(|_| "calls")?
            .is_empty()
    );

    // 2. Formal manifest matching expected ID succeeds after 1 guarded probe.
    let matching_platform = Arc::new(MemoryPlatform::default());
    matching_platform
        .files
        .lock()
        .map_err(|_| "files")?
        .insert(".dian/workspace.json".into(), json_a.clone());
    let runtime = WorkspaceRuntime::open_expected(matching_platform.clone(), id_a.to_string())?;
    assert_eq!(runtime.workspace_identity()?, id_a.to_string());
    assert_eq!(
        *matching_platform.probe_requests.lock().map_err(|_| "pr")?,
        1
    );
    assert_eq!(
        *matching_platform
            .probe_executions
            .lock()
            .map_err(|_| "pe")?,
        1
    );

    // 3. Matching .part-only staged manifest succeeds and promotes formal manifest cleanly.
    let staged_platform = Arc::new(MemoryPlatform::default());
    staged_platform
        .files
        .lock()
        .map_err(|_| "files")?
        .insert(".dian/workspace.json.part".into(), json_a.clone());
    let runtime = WorkspaceRuntime::open_expected(staged_platform.clone(), id_a.to_string())?;
    assert_eq!(runtime.workspace_identity()?, id_a.to_string());
    assert_eq!(
        *staged_platform.probe_executions.lock().map_err(|_| "pe")?,
        1
    );
    {
        let files = staged_platform.files.lock().map_err(|_| "files")?;
        assert_eq!(files.get(".dian/workspace.json"), Some(&json_a));
        assert!(!files.contains_key(".dian/workspace.json.part"));
    }

    // 4. Identity mismatch rejects with WorkspaceMismatch, zero probes, and preserves B's staged .part.
    let mismatch_platform = Arc::new(MemoryPlatform::default());
    mismatch_platform
        .files
        .lock()
        .map_err(|_| "files")?
        .insert(".dian/workspace.json.part".into(), json_b.clone());
    assert!(matches!(
        WorkspaceRuntime::open_expected(mismatch_platform.clone(), id_a.to_string()),
        Err(NativeFailure::WorkspaceMismatch(_))
    ));
    assert_eq!(
        *mismatch_platform.probe_requests.lock().map_err(|_| "pr")?,
        0
    );
    assert_eq!(
        mismatch_platform
            .files
            .lock()
            .map_err(|_| "files")?
            .get(".dian/workspace.json.part"),
        Some(&json_b)
    );

    // 5. Missing manifest or restore-incomplete rejects with MissingWorkspace and zero probes.
    let empty_platform = Arc::new(MemoryPlatform::default());
    assert!(matches!(
        WorkspaceRuntime::open_expected(empty_platform.clone(), id_a.to_string()),
        Err(NativeFailure::MissingWorkspace(_))
    ));
    assert_eq!(*empty_platform.probe_requests.lock().map_err(|_| "pr")?, 0);

    let restoring_platform = Arc::new(MemoryPlatform::default());
    {
        let mut files = restoring_platform.files.lock().map_err(|_| "files")?;
        files.insert(".dian/workspace.json".into(), json_a.clone());
        files.insert(dian_core::RESTORE_MARKER.into(), "1".into());
    }
    assert!(matches!(
        WorkspaceRuntime::open_expected(restoring_platform.clone(), id_a.to_string()),
        Err(NativeFailure::MissingWorkspace(_))
    ));
    assert_eq!(
        *restoring_platform.probe_requests.lock().map_err(|_| "pr")?,
        0
    );

    // 6. Change before guarded probe aborts probe execution and formal manifest publication.
    let pre_probe_race = Arc::new(MemoryPlatform::default());
    pre_probe_race
        .files
        .lock()
        .map_err(|_| "files")?
        .insert(".dian/workspace.json.part".into(), json_a.clone());
    *pre_probe_race.after_read.lock().map_err(|_| "after_read")? = Some((
        ".dian/workspace.json.part".into(),
        ".dian/workspace.json.part".into(),
        json_b.clone(),
    ));
    assert!(matches!(
        WorkspaceRuntime::open_expected(pre_probe_race.clone(), id_a.to_string()),
        Err(NativeFailure::ManifestChanged(_))
    ));
    assert_eq!(*pre_probe_race.probe_requests.lock().map_err(|_| "pr")?, 1);
    assert_eq!(
        *pre_probe_race.probe_executions.lock().map_err(|_| "pe")?,
        0
    );
    assert!(
        !pre_probe_race
            .files
            .lock()
            .map_err(|_| "files")?
            .contains_key(".dian/workspace.json")
    );

    // 7. Change after guarded probe aborts before formal publication and preserves files.
    let post_probe_race = Arc::new(MemoryPlatform::default());
    post_probe_race
        .files
        .lock()
        .map_err(|_| "files")?
        .insert(".dian/workspace.json.part".into(), json_a.clone());
    *post_probe_race
        .post_probe_mutate
        .lock()
        .map_err(|_| "post_probe")? = Some((".dian/workspace.json.part".into(), Some(json_b)));
    assert!(matches!(
        WorkspaceRuntime::open_expected(post_probe_race.clone(), id_a.to_string()),
        Err(NativeFailure::ManifestChanged(_))
    ));
    assert_eq!(
        *post_probe_race.probe_executions.lock().map_err(|_| "pe")?,
        1
    );
    assert!(
        !post_probe_race
            .files
            .lock()
            .map_err(|_| "files")?
            .contains_key(".dian/workspace.json")
    );

    // 8. verify_expected_workspace validates without promoting staged manifest.
    let verify_only = Arc::new(MemoryPlatform::default());
    verify_only
        .files
        .lock()
        .map_err(|_| "files")?
        .insert(".dian/workspace.json.part".into(), json_a.clone());
    dian_native::verify_expected_workspace(verify_only.clone(), id_a.to_string())?;
    assert_eq!(*verify_only.probe_executions.lock().map_err(|_| "pe")?, 1);
    {
        let files = verify_only.files.lock().map_err(|_| "files")?;
        assert!(!files.contains_key(".dian/workspace.json"));
        assert_eq!(files.get(".dian/workspace.json.part"), Some(&json_a));
    }
    assert!(matches!(
        dian_native::verify_expected_workspace(verify_only, id_b.to_string()),
        Err(NativeFailure::WorkspaceMismatch(_))
    ));
    Ok(())
}

//! Checked, isolated import fixtures for Android acceptance; never overwrites a workspace.
use dian_application::{
    Coordinator, GraphTransaction, RecycleChoice, RecycleOutcome, RecycleResource,
    RecycleTransaction, WorkspaceIo, WorkspaceSnapshot,
};
use dian_core::{
    Canvas, CanvasId, Document, EventDate, Graph, GraphState, MIN_NODE_SIZE,
    MULTITRACK_GRAPH_SCHEMA, MediaKind, ModuleId, Narrative, NodeShape, Occurrence, OccurrenceId,
    OperationId, RecycleTarget, ScheduleStatus, SegmentId, TimelineDirection, Track, TrackId,
    WorkspaceManifest, allocate_asset_path,
};
use dian_host_fs::HostFs;
use std::{collections::BTreeMap, error::Error, fs, path::Path};

type FixtureResult<T> = Result<T, Box<dyn Error>>;

fn main() -> FixtureResult<()> {
    let arguments: Vec<_> = std::env::args().skip(1).collect();
    if arguments.len() != 2
        || !matches!(
            arguments[1].as_str(),
            "quick"
                | "small"
                | "tags"
                | "links"
                | "media"
                | "backup"
                | "scale"
                | "recovery"
                | "recycle"
                | "recycle-prefix"
                | "recycle-restore"
                | "recycle-choice"
                | "recycle-undo"
                | "recycle-resolved"
        )
    {
        return Err("usage: device_fixture <new-output-directory> <small|media|backup|scale|recovery|recycle|recycle-prefix|recycle-restore|recycle-choice|recycle-undo|recycle-resolved>".into());
    }
    build(Path::new(&arguments[0]), &arguments[1])
}

fn build(root: &Path, mode: &str) -> FixtureResult<()> {
    let manifest = WorkspaceManifest::new();
    fs::create_dir(root)?;
    fs::create_dir(root.join(".dian"))?;
    fs::write(root.join(".dian/workspace.json"), manifest.render()?)?;
    let module_count = if mode == "scale" { 10_000 } else { 6 };
    let mut modules = Vec::with_capacity(module_count);
    for index in 0..module_count {
        let title = if mode == "scale" {
            format!("Scale{index:05}")
        } else {
            [
                "RootShared",
                "Branch",
                "Peer",
                "EventA",
                "EventB",
                "LibraryOnly",
            ][index]
                .into()
        };
        let mut document = Document::new(title, "#8bb8a8".parse()?);
        document.body = format!("Original body {index}\n");
        modules.push(document.id());
        fs::write(
            root.join(format!("{}.md", document.id())),
            document.render()?,
        )?;
    }
    let graph = if mode == "scale" {
        scale_graph(&modules)?
    } else {
        small_graph(&modules)?
    };
    let mut state = GraphState::new(if mode == "tags" {
        tag_fixture(root, graph, &modules)?
    } else {
        graph
    })?;
    if mode == "quick" {
        state = quick_graph(state)?;
    }
    if mode == "links" {
        link_fixture(root, &modules)?;
    }
    if mode == "media" {
        media_fixture(root, &modules)?;
    }
    if mode == "recovery" {
        let transaction = GraphTransaction::create(manifest.id(), OperationId::new(), &state)?;
        fs::write(
            root.join(".dian/pending.jsonl"),
            transaction.render_journal()?,
        )?;
    } else {
        fs::write(root.join(".dian/graph.json"), state.render()?)?;
    }
    if mode == "backup" {
        fs::create_dir_all(root.join("empty/nested"))?;
        fs::create_dir(root.join(".dian/empty-history"))?;
        fs::write(root.join("binary.dat"), [0, 255, 128, 1, 13, 10])?;
        backup_media_fixture(root, &modules)?;
    }
    if mode.starts_with("recycle") {
        pending_recycle(root, mode, modules[2])?;
    }
    fs::write(
        root.join("fixture-mode.txt"),
        format!("{mode}\n{module_count}\n"),
    )?;
    println!(
        "Created checked {mode} fixture: {} modules at {}",
        module_count,
        root.display()
    );
    Ok(())
}

fn link_fixture(root: &Path, modules: &[ModuleId]) -> FixtureResult<()> {
    let branch_path = root.join(format!("{}.md", modules[1]));
    let marked = Document::mark_paragraphs(&fs::read_to_string(&branch_path)?)?;
    let branch = Document::parse(&marked)?;
    let paragraph = branch
        .paragraphs()?
        .first()
        .ok_or("link fixture paragraph")?
        .id;
    fs::write(branch_path, marked)?;
    let path = root.join(format!("{}.md", modules[0]));
    let mut doc = Document::parse(&fs::read_to_string(&path)?)?;
    doc.body = format!(
        "# Editable heading\n\n- [ ] Task\n- [x] Done\n\n{}\n{}\n{}\n[Invalid](phosmesh://module/not-id)\n[Web](https://example.com)\n",
        dian_core::module_reference(modules[5], "Go Library", None),
        dian_core::module_reference(modules[1], "Go Paragraph", Some(paragraph)),
        dian_core::module_reference(ModuleId::new(), "Gone", None)
    );
    fs::write(path, doc.render()?)?;
    Ok(())
}

fn tag_fixture(root: &Path, mut graph: Graph, modules: &[ModuleId]) -> FixtureResult<Graph> {
    use dian_core::{BlockId, Tag, TagId};
    let a = TagId::new();
    let b = TagId::new();
    for (id, title, color) in [(a, "AlphaDevice", "#cf334b"), (b, "BetaDevice", "#355ed8")] {
        graph.tags.insert(
            id,
            Tag {
                id,
                title: title.into(),
                color: color.parse()?,
            },
        );
    }
    for (index, module) in modules
        .iter()
        .enumerate()
        .filter(|(i, _)| matches!(i, 0 | 1 | 5))
    {
        let path = root.join(format!("{module}.md"));
        let mut doc = Document::parse(&fs::read_to_string(&path)?)?;
        if index == 5 {
            doc.front.dian.tags.insert(b);
        } else {
            doc.front.dian.tags.insert(a);
            let paragraph = BlockId::new();
            doc.body = format!(
                "<!-- dian:block:{paragraph} -->\n{} needle α\n",
                if index == 0 { "Shared" } else { "Branch" }
            );
            doc.front.dian.paragraph_tags.insert(paragraph, [b].into());
            if index == 1 {
                doc.front
                    .dian
                    .paragraph_tags
                    .insert(BlockId::new(), [b].into());
            }
        }
        fs::write(path, doc.render()?)?;
    }
    let owner = graph
        .canvases
        .values()
        .find(|c| c.title == "DeviceChild")
        .and_then(|c| c.owner)
        .ok_or("tag fixture owner")?;
    let node = graph
        .occurrences
        .get_mut(&owner)
        .ok_or("tag fixture node")?;
    node.collapsed = true;
    node.hide_subcanvas = true;
    Ok(graph)
}

fn pending_recycle(root: &Path, mode: &str, module: ModuleId) -> FixtureResult<()> {
    let mut coordinator = Coordinator::new(HostFs::open(root)?);
    let view =
        coordinator.load_graph_workspace(&WorkspaceSnapshot::empty(coordinator.workspace_id()))?;
    let removal = RecycleTransaction::prepare_removal(
        &view,
        OperationId::new(),
        RecycleTarget::Module(module),
        None,
    )?;
    let mut tx = if mode == "recycle-restore" {
        if !matches!(
            coordinator.commit_recycle(&removal)?,
            RecycleOutcome::Committed(_)
        ) {
            return Err("fixture removal did not commit".into());
        }
        let view = coordinator.load_graph_workspace(view.documents())?;
        RecycleTransaction::prepare_restoration(
            &view,
            OperationId::new(),
            &fs::read_to_string(root.join(RecycleResource::Archive(removal.operation()).path()))?,
            &fs::read_to_string(root.join(RecycleResource::Catalog.path()))?,
            &BTreeMap::new(),
            None,
        )?
    } else {
        removal
    };
    drop(coordinator);
    let mut journal = tx.render_journal()?;
    fs::write(root.join(".dian/pending.jsonl"), &journal)?;
    if matches!(mode, "recycle-choice" | "recycle-undo" | "recycle-resolved") {
        if mode == "recycle-undo" {
            for effect in tx.effects()? {
                if !matches!(effect.resource(), RecycleResource::Document(_)) {
                    let path = root.join(effect.resource().path());
                    fs::create_dir_all(path.parent().ok_or("fixture parent")?)?;
                    fs::write(path, effect.proposed().ok_or("fixture proposal")?)?;
                }
            }
        }
        let archived = tx.archive()?;
        let original = &archived.documents()[&module];
        let mut document = Document::parse(original.source())?;
        document.body = "External first recycle\n".into();
        fs::write(root.join(original.path().as_str()), document.render()?)?;
        if mode == "recycle-resolved" {
            let mut c = Coordinator::new(HostFs::open(root)?);
            let successor = c
                .review_recycle_conflict()?
                .prepare(OperationId::new(), RecycleChoice::CompleteOriginal)?;
            let mut io = c.into_io();
            io.supersede_pending(&journal, &successor.render_journal()?)?;
            drop(io);
            tx = successor;
            journal = tx.render_journal()?;
        }
    }
    if matches!(mode, "recycle-prefix" | "recycle-resolved") {
        // Checked crash image: archive, graph and deletion completed, catalog pending.
        // Android must resync the absent content before acknowledging completion.
        for effect in tx.effects()? {
            if matches!(effect.resource(), RecycleResource::Catalog) {
                break;
            }
            let path = root.join(effect.resource().path());
            if let Some(source) = effect.proposed() {
                fs::create_dir_all(path.parent().ok_or("fixture resource parent")?)?;
                fs::write(path, source)?;
            } else {
                fs::remove_file(path)?;
            }
        }
    }
    let document = tx.archive()?.documents()[&module].source().to_owned();
    let effects = tx.effects()?;
    let proposed_graph = effects
        .iter()
        .find(|e| matches!(e.resource(), RecycleResource::Graph))
        .and_then(|e| e.proposed())
        .ok_or("fixture graph")?;
    let before_graph = effects
        .iter()
        .find(|e| matches!(e.resource(), RecycleResource::Graph))
        .and_then(|e| e.expected())
        .ok_or("fixture original graph")?;
    let archive = effects
        .iter()
        .find(|e| matches!(e.resource(), RecycleResource::Archive(_)))
        .and_then(|e| e.proposed())
        .ok_or("fixture archive")?;
    fs::write(
        root.join("fixture-recycle.json"),
        serde_json::to_string(&serde_json::json!({
            "operation": tx.operation(), "archive_operation": tx.archive()?.operation(),
            "module": module, "source": document, "journal": journal,
            "restoration": tx.is_restoration(),
            "graph": proposed_graph, "archive": archive,
            "before_graph": before_graph,
        }))?,
    )?;
    Ok(())
}

fn canvas(
    graph: &mut Graph,
    title: &str,
    narrative: Narrative,
    owner: Option<OccurrenceId>,
) -> CanvasId {
    let id = CanvasId::new();
    graph.canvases.insert(
        id,
        Canvas {
            id,
            title: title.into(),
            narrative,
            owner,
            direction: None,
        },
    );
    id
}

fn node(module: ModuleId, canvas: CanvasId, x: f64, y: f64) -> Occurrence {
    Occurrence {
        id: OccurrenceId::new(),
        module,
        canvas,
        parent: None,
        x,
        y,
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
    }
}

fn small_graph(modules: &[ModuleId]) -> FixtureResult<Graph> {
    let mut graph = Graph::default();
    let mindmap = canvas(&mut graph, "DeviceMindmap", Narrative::Mindmap, None);
    // Paint the root before its overlapping neighbors, so resize checks exercise occlusion.
    let mut root = node(modules[0], mindmap, -100.0, 0.0);
    root.id = "00000000-0000-4000-8000-000000000001".parse()?;
    let mut branch = node(modules[1], mindmap, 70.0, 80.0);
    branch.id = "00000000-0000-4000-8000-000000000002".parse()?;
    branch.parent = Some(root.id);
    branch.pinned = false;
    let mut peer = node(modules[2], mindmap, -100.0, 160.0);
    peer.id = "00000000-0000-4000-8000-000000000003".parse()?;
    peer.pinned = false;
    let child = canvas(&mut graph, "DeviceChild", Narrative::Mindmap, Some(root.id));
    let shared = node(modules[0], child, 0.0, 0.0);
    let timeline = canvas(&mut graph, "DeviceTimeline", Narrative::Timeline, None);
    let segment = SegmentId::new();
    let mut event_a = node(modules[3], timeline, 0.0, 0.0);
    event_a.pinned = false;
    event_a.date = Some(EventDate::new("2026-01-01", None)?);
    event_a.segment = Some(segment);
    let mut event_b = node(modules[4], timeline, 0.0, 0.0);
    event_b.pinned = false;
    event_b.date = Some(EventDate::new("2026-01-01", None)?);
    event_b.segment = Some(segment);
    event_b.order = u64::MAX;
    for occurrence in [root, branch, peer, shared, event_a, event_b] {
        graph.occurrences.insert(occurrence.id, occurrence);
    }
    Ok(graph)
}

fn scale_graph(modules: &[ModuleId]) -> FixtureResult<Graph> {
    let mut graph = Graph {
        schema: MULTITRACK_GRAPH_SCHEMA,
        ..Graph::default()
    };
    let canvas_id = canvas(&mut graph, "DeviceScale200", Narrative::Mindmap, None);
    let root_id = OccurrenceId::new();
    for (index, module) in modules.iter().take(200).enumerate() {
        let column = u32::try_from(index % 10)?;
        let row = u32::try_from(index / 10)?;
        let mut occurrence = scale_node(
            *module,
            canvas_id,
            (f64::from(column) - 5.0) * 170.0,
            (f64::from(row) - 10.0) * 135.0,
        );
        occurrence.width = Some(140.0);
        occurrence.height = Some(MIN_NODE_SIZE);
        if index == 0 {
            occurrence.id = root_id;
        } else {
            occurrence.parent = Some(root_id);
        }
        graph.occurrences.insert(occurrence.id, occurrence);
    }
    let diary = canvas(&mut graph, "2020 日记", Narrative::Timeline, None);
    graph
        .canvases
        .get_mut(&diary)
        .ok_or("diary canvas")?
        .direction = Some(TimelineDirection::Vertical);
    let track = TrackId::new();
    graph.tracks.insert(
        track,
        Track {
            id: track,
            canvas: diary,
            name: "日记".into(),
            color: "#8bb8a8".parse()?,
            position: 0.0,
        },
    );
    let segment = SegmentId::new();
    for (index, module) in modules.iter().skip(200).take(800).enumerate() {
        let mut occurrence = scale_node(*module, diary, 0.0, 0.0);
        occurrence.track = Some(track);
        occurrence.segment = Some(segment);
        let day = index / 3;
        let date = format!("2020-{:02}-{:02}", day / 28 + 1, day % 28 + 1);
        occurrence.date = Some(EventDate::new(&date, None)?);
        occurrence.order = u64::try_from(index)?;
        graph.occurrences.insert(occurrence.id, occurrence);
    }
    Ok(graph)
}

fn scale_node(module: ModuleId, canvas: CanvasId, x: f64, y: f64) -> Occurrence {
    Occurrence {
        pinned: false,
        shape: Some(NodeShape::RoundedRectangle),
        width: Some(160.0),
        height: Some(160.0),
        schedule: Some(ScheduleStatus::Normal),
        ..node(module, canvas, x, y)
    }
}

fn quick_graph(state: GraphState) -> FixtureResult<GraphState> {
    let geometry = dian_core::NodeGeometry::new(dian_core::NodeShape::Circle, 160.0, 160.0)?;
    let choices = state
        .graph()
        .occurrences
        .keys()
        .map(|id| (*id, geometry))
        .collect();
    let state = state.with_geometry(&choices)?;
    let mut graph = state.graph().clone();
    let main = graph
        .canvases
        .values()
        .find(|c| c.title == "DeviceMindmap")
        .ok_or("main")?
        .id;
    for node in graph.occurrences.values_mut().filter(|n| n.canvas == main) {
        if node.parent.is_some() {
            node.x = 120.0;
            node.y = 0.0;
            node.pinned = false;
        }
    }
    canvas(&mut graph, "DeviceQuick", Narrative::Mindmap, None);
    canvas(&mut graph, "DeviceQuickTime", Narrative::Timeline, None);
    Ok(GraphState::new(graph)?)
}

fn fixture_webp() -> &'static [u8] {
    &[
        82, 73, 70, 70, 46, 0, 0, 0, 87, 69, 66, 80, 86, 80, 56, 32, 34, 0, 0, 0, 48, 1, 0, 157, 1,
        42, 1, 0, 1, 0, 2, 0, 52, 37, 160, 0, 3, 112, 0, 254, 240, 108, 127, 255, 252, 43, 95, 202,
        215, 242, 181, 45, 128, 0,
    ]
}

fn mp4_box(tag: &[u8; 4], payload: &[u8]) -> Vec<u8> {
    let total = u32::try_from(8 + payload.len()).unwrap_or(u32::MAX);
    let mut out = Vec::with_capacity(8 + payload.len());
    out.extend_from_slice(&total.to_be_bytes());
    out.extend_from_slice(tag);
    out.extend_from_slice(payload);
    out
}

fn mp4_full_box(tag: &[u8; 4], version_flags: u32, payload: &[u8]) -> Vec<u8> {
    let mut full = Vec::with_capacity(4 + payload.len());
    full.extend_from_slice(&version_flags.to_be_bytes());
    full.extend_from_slice(payload);
    mp4_box(tag, &full)
}

fn fixture_m4a(samples: u32) -> Vec<u8> {
    const STSD: [u8; 106] = [
        0, 0, 0, 106, 115, 116, 115, 100, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 90, 109, 112, 52, 97, 0,
        0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 16, 0, 0, 0, 0, 172, 68, 0, 0, 0, 0,
        0, 54, 101, 115, 100, 115, 0, 0, 0, 0, 3, 128, 128, 128, 37, 0, 1, 0, 4, 128, 128, 128, 23,
        64, 21, 0, 0, 0, 0, 0, 250, 0, 0, 0, 5, 208, 5, 128, 128, 128, 5, 18, 8, 86, 229, 0, 6,
        128, 128, 128, 1, 2,
    ];
    const UNITY_MATRIX: [u32; 9] = [0x0001_0000, 0, 0, 0, 0x0001_0000, 0, 0, 0, 0x4000_0000];
    let ftyp = mp4_box(b"ftyp", b"M4A \x00\x00\x02\x00M4A isom");
    let frame = [0x00u8, 0x00, 0x20, 0x07];
    let mdat_payload = frame.repeat(samples as usize);
    let mdat = mp4_box(b"mdat", &mdat_payload);
    let mdat_offset = u32::try_from(ftyp.len() + 8).unwrap_or(0);
    let dur = samples.saturating_mul(1024);

    let mut mvhd_payload = Vec::new();
    for v in [0u32, 0, 44_100, dur, 0x0001_0000, 0x0100_0000] {
        mvhd_payload.extend_from_slice(&v.to_be_bytes());
    }
    mvhd_payload.extend_from_slice(&[0u8; 8]);
    for v in UNITY_MATRIX {
        mvhd_payload.extend_from_slice(&v.to_be_bytes());
    }
    mvhd_payload.extend_from_slice(&[0u8; 24]);
    mvhd_payload.extend_from_slice(&2u32.to_be_bytes());
    let mvhd = mp4_full_box(b"mvhd", 0, &mvhd_payload);

    let mut tkhd_payload = Vec::new();
    for v in [0u32, 0, 1, 0, dur] {
        tkhd_payload.extend_from_slice(&v.to_be_bytes());
    }
    tkhd_payload.extend_from_slice(&[0u8; 8]);
    tkhd_payload.extend_from_slice(&0u32.to_be_bytes());
    tkhd_payload.extend_from_slice(&0x0100u16.to_be_bytes());
    tkhd_payload.extend_from_slice(&0u16.to_be_bytes());
    for v in UNITY_MATRIX {
        tkhd_payload.extend_from_slice(&v.to_be_bytes());
    }
    tkhd_payload.extend_from_slice(&[0u8; 8]);
    let tkhd = mp4_full_box(b"tkhd", 3, &tkhd_payload);

    let mut mdhd_payload = Vec::new();
    for v in [0u32, 0, 44_100, dur] {
        mdhd_payload.extend_from_slice(&v.to_be_bytes());
    }
    mdhd_payload.extend_from_slice(&0x55c4u16.to_be_bytes());
    mdhd_payload.extend_from_slice(&0u16.to_be_bytes());
    let mdhd = mp4_full_box(b"mdhd", 0, &mdhd_payload);

    let mut hdlr_payload = Vec::new();
    hdlr_payload.extend_from_slice(&0u32.to_be_bytes());
    hdlr_payload.extend_from_slice(b"soun");
    hdlr_payload.extend_from_slice(&[0u8; 12]);
    hdlr_payload.extend_from_slice(b"SoundHandler\0");
    let hdlr = mp4_full_box(b"hdlr", 0, &hdlr_payload);

    let smhd = mp4_full_box(b"smhd", 0, &[0u8; 4]);
    let url = mp4_full_box(b"url ", 1, &[]);
    let mut dref_payload = 1u32.to_be_bytes().to_vec();
    dref_payload.extend_from_slice(&url);
    let dinf = mp4_box(b"dinf", &mp4_full_box(b"dref", 0, &dref_payload));

    let stts = mp4_full_box(
        b"stts",
        0,
        &[1u32, samples, 1024]
            .into_iter()
            .flat_map(u32::to_be_bytes)
            .collect::<Vec<_>>(),
    );
    let stsc = mp4_full_box(
        b"stsc",
        0,
        &[1u32, 1, samples, 1]
            .into_iter()
            .flat_map(u32::to_be_bytes)
            .collect::<Vec<_>>(),
    );
    let stsz = mp4_full_box(
        b"stsz",
        0,
        &[4u32, samples]
            .into_iter()
            .flat_map(u32::to_be_bytes)
            .collect::<Vec<_>>(),
    );
    let stco = mp4_full_box(
        b"stco",
        0,
        &[1u32, mdat_offset]
            .into_iter()
            .flat_map(u32::to_be_bytes)
            .collect::<Vec<_>>(),
    );
    let mut stbl_payload = STSD.to_vec();
    for child in [&stts, &stsc, &stsz, &stco] {
        stbl_payload.extend_from_slice(child);
    }
    let stbl = mp4_box(b"stbl", &stbl_payload);

    let mut minf_payload = smhd;
    minf_payload.extend_from_slice(&dinf);
    minf_payload.extend_from_slice(&stbl);
    let minf = mp4_box(b"minf", &minf_payload);

    let mut mdia_payload = mdhd;
    mdia_payload.extend_from_slice(&hdlr);
    mdia_payload.extend_from_slice(&minf);
    let mdia = mp4_box(b"mdia", &mdia_payload);

    let mut trak_payload = tkhd;
    trak_payload.extend_from_slice(&mdia);
    let trak = mp4_box(b"trak", &trak_payload);

    let mut moov_payload = mvhd;
    moov_payload.extend_from_slice(&trak);
    let moov = mp4_box(b"moov", &moov_payload);

    let mut out = ftyp;
    out.extend_from_slice(&mdat);
    out.extend_from_slice(&moov);
    out
}

fn write_asset(root: &Path, path: &str, bytes: &[u8]) -> FixtureResult<()> {
    let full = root.join(path);
    if let Some(parent) = full.parent() {
        fs::create_dir_all(parent)?;
    }
    fs::write(full, bytes)?;
    Ok(())
}

fn media_fixture(root: &Path, modules: &[ModuleId]) -> FixtureResult<()> {
    let shared_image = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    let nested_image = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    let orphan_image = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    let audio1 = allocate_asset_path(MediaKind::Audio, "m4a", OperationId::new())?;
    let audio2 = allocate_asset_path(MediaKind::Audio, "m4a", OperationId::new())?;
    let orphan_audio = allocate_asset_path(MediaKind::Audio, "m4a", OperationId::new())?;
    let video_op = OperationId::new();
    let video_desc = allocate_asset_path(MediaKind::Video, "video.json", video_op)?;
    let video_poster = allocate_asset_path(MediaKind::VideoPoster, "webp", video_op)?;

    write_asset(root, shared_image.as_str(), fixture_webp())?;
    write_asset(root, nested_image.as_str(), fixture_webp())?;
    write_asset(root, orphan_image.as_str(), fixture_webp())?;
    write_asset(root, audio1.as_str(), &fixture_m4a(55))?;
    write_asset(root, audio2.as_str(), &fixture_m4a(75))?;
    write_asset(root, orphan_audio.as_str(), &fixture_m4a(45))?;
    write_asset(root, video_poster.as_str(), fixture_webp())?;
    write_asset(
        root,
        video_desc.as_str(),
        serde_json::to_string(&serde_json::json!({
            "schema": 1,
            "uri": "content://com.dian.missing/video.mp4",
            "display_name": "missing-clip.mp4",
            "mime_type": "video/mp4",
            "duration_ms": 4200,
            "poster": video_poster.as_str(),
        }))?
        .as_bytes(),
    )?;

    let root_path = root.join(format!("{}.md", modules[0]));
    let mut root_doc = Document::parse(&fs::read_to_string(&root_path)?)?;
    root_doc.body = format!(
        "![Shared]({})\n[🎙 00:01 · 第一段语音]({})\n[🎬 missing-clip.mp4]({})\n",
        shared_image.as_str(),
        audio1.as_str(),
        video_desc.as_str(),
    );
    fs::write(root_path, root_doc.render()?)?;

    let branch_path = root.join(format!("{}.md", modules[1]));
    let mut branch_doc = Document::parse(&fs::read_to_string(&branch_path)?)?;
    branch_doc.body = format!(
        "![Shared]({})\n[🎙 00:02 · 第二段语音]({})\n",
        shared_image.as_str(),
        audio2.as_str(),
    );
    fs::write(branch_path, branch_doc.render()?)?;

    let mut nested_doc = Document::new("NestedMedia".into(), "#4b6357".parse()?);
    nested_doc.body = format!("![Nested](../{})\n", nested_image.as_str());
    write_asset(root, "nested/sub.md", nested_doc.render()?.as_bytes())?;

    fs::write(
        root.join("fixture-media.json"),
        serde_json::to_string(&serde_json::json!({
            "shared_image": shared_image.as_str(),
            "nested_image": nested_image.as_str(),
            "orphan_image": orphan_image.as_str(),
            "audio1": audio1.as_str(),
            "audio2": audio2.as_str(),
            "orphan_audio": orphan_audio.as_str(),
            "video_desc": video_desc.as_str(),
            "video_poster": video_poster.as_str(),
        }))?,
    )?;
    Ok(())
}

fn backup_media_fixture(root: &Path, modules: &[ModuleId]) -> FixtureResult<()> {
    let img = allocate_asset_path(MediaKind::Image, "webp", OperationId::new())?;
    let aud = allocate_asset_path(MediaKind::Audio, "m4a", OperationId::new())?;
    let vid = allocate_asset_path(MediaKind::Video, "video.json", OperationId::new())?;
    write_asset(root, img.as_str(), fixture_webp())?;
    write_asset(root, aud.as_str(), &fixture_m4a(50))?;
    write_asset(
        root,
        vid.as_str(),
        serde_json::to_string(&serde_json::json!({
            "schema": 1,
            "uri": "content://com.dian.backup/video.mp4",
            "display_name": "backup-video.mp4",
            "mime_type": "video/mp4",
            "duration_ms": 3000,
            "poster": serde_json::Value::Null,
        }))?
        .as_bytes(),
    )?;
    let root_path = root.join(format!("{}.md", modules[0]));
    let mut doc = Document::parse(&fs::read_to_string(&root_path)?)?;
    doc.body = format!(
        "![BackupImg]({})\n[🎙 00:01]({})\n[🎬 backup]({})\n",
        img.as_str(),
        aud.as_str(),
        vid.as_str(),
    );
    fs::write(root_path, doc.render()?)?;
    Ok(())
}

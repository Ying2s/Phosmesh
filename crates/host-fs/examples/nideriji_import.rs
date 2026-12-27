//! Converts the `myself/markdown` directory from nideriji-download into a new workspace.
//! Missing images stop the import unless `--allow-missing-images` is supplied.
use dian_application::{AssetIo, Coordinator, MAX_SCAN_DOCUMENTS, WorkspaceSnapshot};
use dian_core::{
    AssetPath, Canvas, CanvasId, Color, Document, EventDate, Graph, GraphState, LARGE_NODE_SIZE,
    MAX_DOCUMENT_BYTES, MAX_IMAGE_ASSET_BYTES, MAX_MANAGED_ASSETS, MEDIUM_NODE_SIZE,
    MULTITRACK_GRAPH_SCHEMA, MediaKind, ModuleId, Narrative, NodeShape, Occurrence, OccurrenceId,
    OperationId, ScheduleStatus, SegmentId, TimelineDirection, Track, TrackId, allocate_asset_path,
    fingerprint, relative_markdown_target, validate_media_bytes,
};
use dian_host_fs::HostFs;
use std::{
    collections::BTreeMap,
    error::Error,
    fs::{self, File},
    io::{self, Read, Write},
    path::{Path, PathBuf},
};

type ImportResult<T> = Result<T, Box<dyn Error>>;

fn main() -> ImportResult<()> {
    let mut args = std::env::args_os().skip(1);
    let source = args.next().map(PathBuf::from);
    let destination = args.next().map(PathBuf::from);
    let option = args.next();
    let allow_missing = option.as_deref() == Some("--allow-missing-images".as_ref());
    let (Some(source), Some(destination)) = (source, destination) else {
        return Err(usage());
    };
    if (option.is_some() && !allow_missing) || args.next().is_some() {
        return Err(usage());
    }
    let parent = fs::canonicalize(
        destination
            .parent()
            .filter(|p| !p.as_os_str().is_empty())
            .unwrap_or(Path::new(".")),
    )?;
    for ancestor in parent.ancestors() {
        match fs::symlink_metadata(ancestor.join(".dian/workspace.json")) {
            Ok(_) => return Err("choose an output outside any existing workspace".into()),
            Err(error) if error.kind() == io::ErrorKind::NotFound => {}
            Err(error) => return Err(error.into()),
        }
    }
    let destination = parent.join(destination.file_name().ok_or("missing workspace name")?);
    match fs::symlink_metadata(&destination) {
        Ok(_) => return Err("workspace destination already exists".into()),
        Err(error) if error.kind() == io::ErrorKind::NotFound => {}
        Err(error) => return Err(error.into()),
    }
    let source = fs::canonicalize(source)?;
    if parent.starts_with(&source) {
        return Err("choose an output outside the Markdown export directory".into());
    }
    let staged = parent.join(format!(".nideriji-import-{}", OperationId::new()));
    fs::create_dir(&staged)?;
    let build = build_workspace(&source, &staged, allow_missing);
    let result = build.and_then(|counts| {
        // The destination is reserved exclusively. Publish the manifest only after content.
        fs::create_dir(&destination)?;
        for entry in fs::read_dir(&staged)? {
            let entry = entry?;
            if entry.file_name() != ".dian" {
                fs::rename(entry.path(), destination.join(entry.file_name()))?;
            }
        }
        fs::rename(staged.join(".dian"), destination.join(".dian"))?;
        Ok(counts)
    });
    let cleanup = fs::remove_dir_all(&staged);
    let (notes, images, missing) = result?;
    cleanup?;
    println!(
        "Imported {notes} diaries, {images} image files and {missing} missing image references."
    );
    Ok(())
}

fn usage() -> Box<dyn Error> {
    "usage: nideriji_import <export-markdown-directory> <new-workspace-directory> [--allow-missing-images]".into()
}

fn build_workspace(
    source: &Path,
    target: &Path,
    allow_missing: bool,
) -> ImportResult<(usize, usize, usize)> {
    let mut graph = Graph {
        schema: MULTITRACK_GRAPH_SCHEMA,
        ..Graph::default()
    };
    let mut years = BTreeMap::<String, (CanvasId, TrackId, SegmentId)>::new();
    let color: Color = "#5C806C".parse()?;
    let paths = diary_paths(source)?;
    let mut host = HostFs::create(target)?;
    let mut assets = BTreeMap::new();
    let mut missing = 0;
    for (order, path) in paths.iter().enumerate() {
        let filename = path
            .file_name()
            .and_then(|p| p.to_str())
            .ok_or("invalid diary filename")?;
        let day = filename
            .get(..10)
            .ok_or("expected a YYYY-MM-DD diary filename")?;
        let suffix = filename.get(10..).ok_or("invalid diary filename")?;
        let valid_suffix = suffix == ".md"
            || suffix
                .strip_prefix('-')
                .and_then(|s| s.strip_suffix(".md"))
                .is_some_and(|id| {
                    !id.is_empty()
                        && id
                            .bytes()
                            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_'))
                });
        if !valid_suffix
            || path
                .parent()
                .and_then(Path::file_name)
                .and_then(|p| p.to_str())
                != day.get(..7)
        {
            return Err(format!("diary filename does not match its month: {filename}").into());
        }
        let date = EventDate::new(day, None)?;
        let year = date.day().get(..4).ok_or("invalid diary year")?;
        let (canvas, track, segment) = *years.entry(year.to_owned()).or_insert_with(|| {
            let canvas = CanvasId::new();
            let track = TrackId::new();
            graph.canvases.insert(
                canvas,
                Canvas {
                    id: canvas,
                    title: format!("{year} 日记"),
                    narrative: Narrative::Timeline,
                    owner: None,
                    direction: Some(TimelineDirection::Vertical),
                },
            );
            graph.tracks.insert(
                track,
                Track {
                    id: track,
                    canvas,
                    name: "日记".into(),
                    color: color.clone(),
                    position: 0.0,
                },
            );
            (canvas, track, SegmentId::new())
        });
        let raw = String::from_utf8(read_bounded(path, MAX_DOCUMENT_BYTES)?)?;
        let raw = raw.strip_prefix('\u{feff}').unwrap_or(&raw);
        let title = raw
            .lines()
            .skip(1)
            .find(|line| !line.trim().is_empty())
            .and_then(|line| line.strip_prefix("# "))
            .filter(|title| !title.trim().is_empty())
            .unwrap_or(day);
        let mut document = Document::new(title.to_owned(), color.clone());
        let note_path = format!("{}/{filename}", &date.day()[..7]);
        let pictures = path
            .parent()
            .ok_or("missing export month")?
            .join("Pictures");
        document.body = rewrite_images(raw, |id, extension| {
            let Some((actual_extension, bytes)) = picture(&pictures, id, extension)? else {
                if !allow_missing {
                    return Err(format!("missing Pictures/{id}.{extension} for {filename}").into());
                }
                missing += 1;
                return Ok(format!("[原日记配图未能取回（图片{id}）]"));
            };
            let hash = fingerprint(&bytes);
            let asset = if let Some(asset) = assets.get(&hash) {
                asset
            } else {
                if assets.len() >= MAX_MANAGED_ASSETS {
                    return Err("too many managed images".into());
                }
                let asset =
                    allocate_asset_path(MediaKind::Image, actual_extension, OperationId::new())?;
                host.create_asset(&asset, &bytes)?;
                assets.entry(hash).or_insert(asset)
            };
            let relative = relative_markdown_target(&note_path, asset)?;
            Ok(format!("![图片{id}]({relative})"))
        })?;
        let output = target.join(note_path);
        fs::create_dir_all(output.parent().ok_or("missing workspace month")?)?;
        write_file(&output, &document.render()?)?;
        let node = occurrence(
            document.id(),
            date,
            canvas,
            track,
            segment,
            u64::try_from(order)?,
        );
        graph.occurrences.insert(node.id, node);
    }
    write_file(
        &target.join(".dian/graph.json"),
        &GraphState::new(graph)?.render()?,
    )?;
    verify_workspace(host, paths.len(), &assets)?;
    Ok((paths.len(), assets.len(), missing))
}

fn diary_paths(source: &Path) -> ImportResult<Vec<PathBuf>> {
    let mut paths = Vec::new();
    for month in fs::read_dir(source)? {
        let month = month?;
        if !month.file_type()?.is_dir() {
            continue;
        }
        for entry in fs::read_dir(month.path())? {
            let entry = entry?;
            if entry.path().extension().is_some_and(|ext| ext == "md") {
                if !entry.file_type()?.is_file() || paths.len() >= MAX_SCAN_DOCUMENTS {
                    return Err(
                        "irregular diary entry or document count exceeds the workspace limit"
                            .into(),
                    );
                }
                paths.push(entry.path());
            }
        }
    }
    if paths.is_empty() {
        return Err("no diaries found in YYYY-MM folders".into());
    }
    paths.sort();
    Ok(paths)
}

fn occurrence(
    module: ModuleId,
    date: EventDate,
    canvas: CanvasId,
    track: TrackId,
    segment: SegmentId,
    order: u64,
) -> Occurrence {
    Occurrence {
        id: OccurrenceId::new(),
        module,
        canvas,
        parent: None,
        x: 0.0,
        y: 0.0,
        pinned: false,
        collapsed: false,
        hide_subcanvas: false,
        date: Some(date),
        segment: Some(segment),
        order,
        shape: Some(NodeShape::RoundedRectangle),
        width: Some(LARGE_NODE_SIZE),
        height: Some(MEDIUM_NODE_SIZE),
        track: Some(track),
        schedule: Some(ScheduleStatus::Normal),
    }
}

fn rewrite_images(
    source: &str,
    mut replace: impl FnMut(&str, &str) -> ImportResult<String>,
) -> ImportResult<String> {
    let mut output = String::with_capacity(source.len());
    for line in source.split_inclusive('\n') {
        let mut end = 0;
        for (start, rest) in line.match_indices("![图片") {
            let rest = &line[start + rest.len()..];
            let Some((id, target)) = rest.split_once("](Pictures/") else {
                continue;
            };
            if id.is_empty() || !id.bytes().all(|b| b.is_ascii_digit()) {
                continue;
            }
            let Some((filename, _)) = target.split_once(')') else {
                continue;
            };
            let Some(extension) = filename
                .strip_prefix(id)
                .and_then(|name| name.strip_prefix('.'))
            else {
                continue;
            };
            let link_end = line.len() - target.len() + filename.len() + 1;
            if line[..start].trim().is_empty() && line[link_end..].trim().is_empty() {
                output.push_str(&replace(id, extension)?);
                end = link_end;
                break;
            }
            output.push_str(&line[end..start]);
            output.push_str("\n\n");
            output.push_str(&replace(id, extension)?);
            output.push_str("\n\n");
            end = link_end;
        }
        output.push_str(&line[end..]);
    }
    Ok(output)
}

fn picture<'a>(
    pictures: &Path,
    id: &str,
    requested: &'a str,
) -> ImportResult<Option<(&'a str, Vec<u8>)>> {
    const EXTENSIONS: [&str; 4] = ["jpg", "jpeg", "png", "webp"];
    if !EXTENSIONS.contains(&requested) {
        return Err("unsupported image extension in the Markdown export".into());
    }
    match fs::symlink_metadata(pictures) {
        Ok(meta) if meta.is_dir() => {}
        Ok(_) => return Err("Pictures must be a regular directory".into()),
        Err(err) if err.kind() == io::ErrorKind::NotFound => return Ok(None),
        Err(err) => return Err(err.into()),
    }
    let mut fallback = None;
    for extension in
        std::iter::once(requested).chain(EXTENSIONS.into_iter().filter(|ext| *ext != requested))
    {
        let path = pictures.join(format!("{id}.{extension}"));
        match fs::symlink_metadata(&path) {
            Ok(meta) if meta.is_file() => {}
            Ok(_) => return Err("image must be a regular file".into()),
            Err(err) if err.kind() == io::ErrorKind::NotFound => continue,
            Err(err) => return Err(err.into()),
        }
        let bytes = read_bounded(&path, MAX_IMAGE_ASSET_BYTES)?;
        validate_media_bytes(MediaKind::Image, extension, &bytes)?;
        if extension == requested {
            return Ok(Some((extension, bytes)));
        }
        if fallback.replace((extension, bytes)).is_some() {
            return Err(format!("multiple images match Pictures/{id}.{requested}").into());
        }
    }
    Ok(fallback)
}

fn read_bounded(path: &Path, limit: usize) -> ImportResult<Vec<u8>> {
    let mut contents = Vec::new();
    File::open(path)?
        .take(u64::try_from(limit)? + 1)
        .read_to_end(&mut contents)?;
    if contents.len() > limit {
        return Err(format!("input exceeds the {limit}-byte limit: {}", path.display()).into());
    }
    Ok(contents)
}

fn write_file(path: &Path, source: &str) -> ImportResult<()> {
    let mut file = File::create_new(path)?;
    file.write_all(source.as_bytes())?;
    file.sync_all()?;
    Ok(())
}

fn verify_workspace(
    host: HostFs,
    expected: usize,
    assets: &BTreeMap<String, AssetPath>,
) -> ImportResult<()> {
    let empty = WorkspaceSnapshot::empty(host.workspace_id());
    let mut coordinator = Coordinator::new(host);
    let workspace = coordinator.load_graph_workspace(&empty)?;
    if workspace.documents().documents().len() != expected
        || workspace
            .session()
            .ok_or("missing imported graph")?
            .state()
            .graph()
            .occurrences
            .len()
            != expected
        || !workspace.missing_modules().is_empty()
        || !workspace.unreferenced_modules().is_empty()
    {
        return Err("workspace readback does not match imported documents".into());
    }
    let mut host = coordinator.into_io();
    for (expected, asset) in assets {
        let bytes = host
            .read_asset(asset, MAX_IMAGE_ASSET_BYTES)?
            .ok_or("missing imported image")?;
        if fingerprint(&bytes) != *expected {
            return Err("image readback does not match its source".into());
        }
    }
    Ok(())
}

use dian_application::{BackupCoordinator, BackupIo, BackupNode, BackupRunError, BackupTree};
use dian_core::{
    BackupError, MAX_BACKUP_SOURCE_BYTES, RESTORE_MARKER, WorkspaceBackup, WorkspaceManifest,
};
use std::{collections::BTreeMap, io};
type TestResult = Result<(), Box<dyn std::error::Error>>;
type Tree = BTreeMap<String, Option<Vec<u8>>>;
#[derive(Clone, Default)]
struct Memory {
    source: Tree,
    destination: Tree,
    archive: Option<Vec<u8>>,
    started: bool,
    durable: usize,
    fail_at: Option<usize>,
    list_count: usize,
    change_source: bool,
    corrupt_archive: bool,
    corrupt_copy: bool,
    oversized_chunk: bool,
    full_chunks: bool,
    grow_copy: bool,
    reads: usize,
    source_reads: BTreeMap<String, usize>,
}
impl Memory {
    fn fixture() -> Result<Self, Box<dyn std::error::Error>> {
        let manifest = WorkspaceManifest::new();
        Ok(Self {
            source: BTreeMap::from([
                (".dian".into(), None),
                (
                    ".dian/workspace.json".into(),
                    Some(manifest.render()?.into_bytes()),
                ),
                (".dian/pending.jsonl".into(), Some(vec![255, 0, 1])),
                ("empty".into(), None),
                ("empty/zero.bin".into(), Some(Vec::new())),
                (
                    "binary.bin".into(),
                    Some((0..=255).cycle().take(200_007).collect()),
                ),
            ]),
            ..Self::default()
        })
    }
    fn workspace(&self) -> Result<dian_core::WorkspaceId, Box<dyn std::error::Error>> {
        let source = self.source[".dian/workspace.json"]
            .as_ref()
            .ok_or("manifest")?;
        Ok(WorkspaceManifest::parse(std::str::from_utf8(source)?)?.id())
    }
    fn step(&mut self) -> io::Result<()> {
        self.durable += 1;
        if self.fail_at == Some(self.durable) {
            Err(io::Error::other("injected durable interruption"))
        } else {
            Ok(())
        }
    }
    fn tree(&self, tree: BackupTree) -> &Tree {
        match tree {
            BackupTree::Source => &self.source,
            BackupTree::Destination => &self.destination,
            BackupTree::Archive => unreachable!("archive is not a tree"),
        }
    }
}
impl BackupIo for Memory {
    type Error = io::Error;
    fn list(&mut self, tree: BackupTree) -> io::Result<Vec<BackupNode>> {
        self.list_count += 1;
        if self.change_source && self.list_count == 2 {
            self.source.insert("new.bin".into(), Some(vec![42]));
        }
        Ok(self
            .tree(tree)
            .iter()
            .map(|(path, bytes)| BackupNode {
                path: path.clone(),
                directory: bytes.is_none(),
            })
            .collect())
    }
    fn read_chunk(
        &mut self,
        tree: BackupTree,
        path: &str,
        offset: usize,
        limit: usize,
    ) -> io::Result<Vec<u8>> {
        self.reads += 1;
        assert!(limit <= 65536);
        if self.oversized_chunk {
            return Ok(vec![0; limit + 1]);
        }
        let bytes = match tree {
            BackupTree::Archive => self.archive.as_ref(),
            _ => self.tree(tree).get(path).and_then(Option::as_ref),
        }
        .ok_or_else(|| io::Error::other("missing resource"))?;
        let mut bytes = bytes
            .get(offset..)
            .unwrap_or_default()
            .iter()
            .copied()
            .take(if self.full_chunks {
                limit
            } else {
                limit.min(12345)
            })
            .collect::<Vec<_>>();
        if self.corrupt_copy
            && matches!(tree, BackupTree::Destination)
            && path == "binary.bin"
            && !bytes.is_empty()
        {
            bytes[0] ^= 1;
        }
        if matches!(tree, BackupTree::Source) {
            *self.source_reads.entry(path.into()).or_default() += bytes.len();
        }
        Ok(bytes)
    }
    fn create_archive(&mut self) -> io::Result<()> {
        if self.archive.is_some() {
            return Err(io::Error::other("archive occupied"));
        }
        self.archive = Some(Vec::new());
        self.step()
    }
    fn begin_restore(&mut self, forbidden: &str) -> io::Result<()> {
        assert_eq!(forbidden, ".dian/workspace.json");
        if self.started || !self.destination.is_empty() {
            return Err(io::Error::other("destination occupied"));
        }
        self.started = true;
        self.step()
    }
    fn create_directory(&mut self, path: &str) -> io::Result<()> {
        if self.destination.contains_key(path) {
            return Err(io::Error::other("directory occupied"));
        }
        self.destination.insert(path.into(), None);
        self.step()
    }
    fn create_file(&mut self, path: &str) -> io::Result<()> {
        if self.destination.contains_key(path) {
            return Err(io::Error::other("file occupied"));
        }
        self.destination.insert(path.into(), Some(Vec::new()));
        self.step()
    }
    fn append(
        &mut self,
        tree: BackupTree,
        path: &str,
        offset: usize,
        bytes: &[u8],
    ) -> io::Result<()> {
        assert!(bytes.len() <= 65536);
        let out = match tree {
            BackupTree::Archive => self.archive.as_mut(),
            BackupTree::Destination => self.destination.get_mut(path).and_then(Option::as_mut),
            BackupTree::Source => return Err(io::Error::other("source must never be modified")),
        }
        .ok_or_else(|| io::Error::other("missing output"))?;
        if out.len() != offset {
            return Err(io::Error::other("changed output offset"));
        }
        out.extend_from_slice(bytes);
        self.step()
    }
    fn sync(&mut self, tree: BackupTree, path: &str) -> io::Result<()> {
        if self.corrupt_archive && matches!(tree, BackupTree::Archive) {
            self.archive
                .as_mut()
                .ok_or_else(|| io::Error::other("archive"))?
                .push(b' ');
        }
        if self.grow_copy && matches!(tree, BackupTree::Destination) && path == "binary.bin" {
            self.destination
                .get_mut(path)
                .and_then(Option::as_mut)
                .ok_or_else(|| io::Error::other("copy"))?
                .push(42);
        }
        self.step()
    }
    fn clear_marker(&mut self, expected: &[u8]) -> io::Result<()> {
        if self
            .destination
            .get(RESTORE_MARKER)
            .and_then(Option::as_deref)
            != Some(expected)
        {
            return Err(io::Error::other("changed marker"));
        }
        self.destination.remove(RESTORE_MARKER);
        self.step()
    }
}
#[test]
fn portable_backup_roundtrip_preserves_binary_empty_directories_and_raw_pending_bytes() -> TestResult
{
    let mut original = Memory::fixture()?;
    original.full_chunks = true;
    let workspace = original.workspace()?;
    let mut coordinator = BackupCoordinator::new(original.clone());
    let receipt = coordinator.export(workspace)?;
    let exported = coordinator.into_io();
    assert_eq!(original.source, exported.source);
    let archive = exported.archive.as_ref().ok_or("archive")?;
    assert_eq!(receipt.sha256, dian_core::fingerprint(archive));
    WorkspaceBackup::read_stream(archive.as_slice())?;
    let mut restore = BackupCoordinator::new(exported);
    let restored = restore.restore()?;
    assert_eq!(restored.sha256, receipt.sha256);
    let io = restore.into_io();
    assert_eq!(io.source, io.destination);
    assert!(!io.destination.contains_key(RESTORE_MARKER));
    Ok(())
}
#[test]
fn changed_source_or_archive_readback_never_returns_a_backup_receipt() -> TestResult {
    for mode in ["source", "archive", "chunk"] {
        let mut io = Memory::fixture()?;
        let workspace = io.workspace()?;
        io.change_source = mode == "source";
        io.corrupt_archive = mode == "archive";
        io.oversized_chunk = mode == "chunk";
        let mut c = BackupCoordinator::new(io);
        let error = c
            .export(workspace)
            .err()
            .ok_or("unexpected backup receipt")?;
        if mode == "chunk" {
            assert!(
                matches!(error, BackupRunError::Invalid(BackupError::Io(ref e))
                if e.to_string().contains("backup callback exceeded chunk budget"))
            );
        }
        let io = c.into_io();
        if mode != "archive" {
            assert!(io.archive.is_none());
        }
    }
    Ok(())
}
#[test]
fn every_actual_durable_interruption_keeps_source_and_archive_and_never_claims_success()
-> TestResult {
    let original = Memory::fixture()?;
    let workspace = original.workspace()?;
    let mut export = BackupCoordinator::new(original.clone());
    export.export(workspace)?;
    let mut exported = export.into_io();
    let export_steps = exported.durable;
    for n in 1..=export_steps {
        let mut io = original.clone();
        io.fail_at = Some(n);
        let mut c = BackupCoordinator::new(io);
        assert!(c.export(workspace).is_err());
        assert_eq!(c.into_io().source, original.source);
    }
    exported.durable = 0;
    let mut restore = BackupCoordinator::new(exported.clone());
    restore.restore()?;
    let restore_steps = restore.into_io().durable;
    for n in 1..=restore_steps {
        let mut io = exported.clone();
        io.fail_at = Some(n);
        let mut c = BackupCoordinator::new(io);
        assert!(c.restore().is_err(), "step {n}");
        let io = c.into_io();
        assert_eq!(io.source, original.source);
        assert_eq!(io.archive, exported.archive);
        if io.destination.contains_key("binary.bin") && io.destination != original.source {
            assert!(io.destination.contains_key(RESTORE_MARKER));
        }
    }
    Ok(())
}
#[test]
fn corrupt_input_and_occupied_destinations_are_rejected_before_replacing_any_content() -> TestResult
{
    let original = Memory::fixture()?;
    let workspace = original.workspace()?;
    let mut c = BackupCoordinator::new(original.clone());
    // The pinned identity is checked against captured manifest bytes.
    assert!(c.export(dian_core::WorkspaceId::new()).is_err());
    let mut c = BackupCoordinator::new(original);
    c.export(workspace)?;
    let exported = c.into_io();
    for mode in ["corrupt", "occupied", "readback", "grew"] {
        let mut io = exported.clone();
        if mode == "corrupt" {
            io.archive = Some(b"{bad archive}".to_vec());
        }
        if mode == "occupied" {
            io.destination
                .insert("existing.txt".into(), Some(b"keep".to_vec()));
        }
        io.corrupt_copy = mode == "readback";
        io.grow_copy = mode == "grew";
        let mut c = BackupCoordinator::new(io);
        assert!(c.restore().is_err());
        let io = c.into_io();
        if mode == "corrupt" {
            assert!(!io.started);
        }
        if mode == "occupied" {
            assert_eq!(
                io.destination["existing.txt"].as_deref(),
                Some(b"keep".as_slice())
            );
        }
        if mode == "readback" {
            assert!(io.destination.contains_key(RESTORE_MARKER));
        }
        if mode == "grew" {
            assert!(io.destination.contains_key(RESTORE_MARKER));
            assert!(!io.destination.contains_key("empty"));
        }
    }
    Ok(())
}

#[test]
fn portable_entry_budget_includes_restore_marker_and_rejects_oversized_listing_before_reads()
-> TestResult {
    let mut io = Memory::fixture()?;
    let workspace = io.workspace()?;
    for n in io.source.len()..50000 {
        io.source.insert(format!("empty-{n:05}"), None);
    }
    let mut c = BackupCoordinator::new(io);
    assert_eq!(c.export(workspace)?.entries, 50000);
    let exported = c.into_io();
    let mut restore = BackupCoordinator::new(exported.clone());
    restore.restore()?;
    let restored = restore.into_io();
    assert_eq!(restored.source, restored.destination);
    let mut too_many = exported;
    too_many.archive = None;
    too_many.reads = 0;
    too_many.source.insert("one-more".into(), None);
    let mut c = BackupCoordinator::new(too_many);
    assert!(c.export(workspace).is_err());
    let rejected = c.into_io();
    assert_eq!(rejected.reads, 0);
    assert!(rejected.archive.is_none());
    Ok(())
}

#[test]
fn portable_source_byte_budget_preserves_exact_content_and_rejects_the_next_byte() -> TestResult {
    let mut io = Memory::fixture()?;
    let workspace = io.workspace()?;
    io.source.remove("binary.bin");
    let used: usize = io
        .source
        .values()
        .filter_map(Option::as_ref)
        .map(Vec::len)
        .sum();
    let bytes = vec![0xab; 67108864 - used];
    io.source.insert("large.bin".into(), Some(bytes));
    let mut c = BackupCoordinator::new(io);
    c.export(workspace)?;
    let mut exact = c.into_io();
    let decoded =
        WorkspaceBackup::read_stream(exact.archive.as_ref().ok_or("archive")?.as_slice())?.0;
    assert_eq!(
        decoded
            .entries()
            .find(|e| e.path() == "large.bin")
            .ok_or("large entry")?
            .contents(),
        exact.source["large.bin"].as_deref()
    );
    drop(decoded);
    exact.archive = None;
    exact
        .source
        .get_mut("large.bin")
        .and_then(Option::as_mut)
        .ok_or("large")?
        .push(0xac);
    let mut c = BackupCoordinator::new(exact);
    assert!(c.export(workspace).is_err());
    assert!(c.into_io().archive.is_none());
    Ok(())
}

#[test]
fn portable_capture_exhausts_aggregate_budget_before_reading_later_resources() -> TestResult {
    let mut io = Memory::fixture()?;
    let workspace = io.workspace()?;
    io.source.remove("binary.bin");
    let metadata_bytes: usize = io
        .source
        .values()
        .filter_map(Option::as_ref)
        .map(Vec::len)
        .sum();
    let first_bytes = MAX_BACKUP_SOURCE_BYTES / 2;
    io.source
        .insert("first.bin".into(), Some(vec![0xab; first_bytes]));
    io.source.insert(
        "second.bin".into(),
        Some(vec![0xcd; first_bytes + first_bytes / 2]),
    );
    io.source.insert("zz-never.bin".into(), Some(vec![42]));
    let mut c = BackupCoordinator::new(io);
    assert!(matches!(
        c.export(workspace),
        Err(BackupRunError::Invalid(BackupError::Limit {
            kind: "source bytes",
            limit: MAX_BACKUP_SOURCE_BYTES,
        }))
    ));
    let rejected = c.into_io();
    let remaining = MAX_BACKUP_SOURCE_BYTES - metadata_bytes - first_bytes;
    // A platform chunk may contain bytes beyond the logical read limit, but
    // capture must stop without fetching the rest of this file or any next file.
    let read = *rejected
        .source_reads
        .get("second.bin")
        .ok_or("second read")?;
    assert!(read > remaining);
    assert!(read <= remaining + dian_application::BACKUP_CHUNK_BYTES);
    assert!(!rejected.source_reads.contains_key("zz-never.bin"));
    assert_eq!(rejected.list_count, 1);
    assert!(rejected.archive.is_none());
    assert_eq!(rejected.durable, 0);
    Ok(())
}

#[test]
fn portable_backup_preflight_counts_managed_assets_external_videos_and_budget_limits() -> TestResult
{
    let mut io = Memory::fixture()?;
    io.full_chunks = true;
    io.source.remove("binary.bin");
    io.source.insert("assets".into(), None);
    io.source.insert("assets/images".into(), None);
    io.source.insert(
        "assets/images/11111111-1111-4111-8111-111111111111.webp".into(),
        Some(vec![1; 4096]),
    );
    io.source.insert("assets/videos".into(), None);
    io.source
        .insert("assets/videos/readme.txt".into(), Some(b"note".to_vec()));
    io.source.insert(
        "assets/videos/22222222-2222-4222-8222-222222222222.video.json".into(),
        Some(b"{\"schema\":1}".to_vec()),
    );
    let workspace = io.workspace()?;
    let expected_entries = io.source.len();
    let mut c = BackupCoordinator::new(io.clone());
    let preflight = c.inspect(workspace)?;
    assert_eq!(preflight.workspace, workspace);
    assert_eq!(preflight.entries, expected_entries);
    assert_eq!(preflight.managed_asset_files, 3);
    assert_eq!(
        preflight.managed_asset_bytes,
        4096 + b"note".len() + b"{\"schema\":1}".len()
    );
    assert_eq!(preflight.external_video_links, 1);
    assert!(preflight.over_limit_reason.is_none());

    // Manifest size bounds: exact MAX_WORKSPACE_BYTES succeeds; +1 trailing byte rejects.
    let base_manifest = std::str::from_utf8(
        io.source
            .get(".dian/workspace.json")
            .and_then(Option::as_ref)
            .ok_or("manifest")?,
    )?
    .to_owned();
    let trimmed = base_manifest.trim_end();
    let body = trimmed.strip_suffix('}').ok_or("closing brace")?;
    let pad = dian_core::MAX_WORKSPACE_BYTES - body.len() - 1;
    let exact_manifest = format!("{body}{}}}", " ".repeat(pad));
    assert_eq!(exact_manifest.len(), dian_core::MAX_WORKSPACE_BYTES);
    let mut manifest_io = io.clone();
    manifest_io.source.insert(
        ".dian/workspace.json".into(),
        Some(exact_manifest.as_bytes().to_vec()),
    );
    assert!(
        BackupCoordinator::new(manifest_io.clone())
            .inspect(workspace)?
            .over_limit_reason
            .is_none()
    );
    manifest_io.source.insert(
        ".dian/workspace.json".into(),
        Some(format!("{exact_manifest} ").into_bytes()),
    );
    assert!(
        BackupCoordinator::new(manifest_io)
            .inspect(workspace)
            .is_err()
    );

    // Exact 64 MiB limit passes; +1 byte (either in fill.m4a or a trailing file) triggers over_limit_reason.
    let used: usize = io
        .source
        .values()
        .filter_map(Option::as_ref)
        .map(Vec::len)
        .sum();
    let filler = MAX_BACKUP_SOURCE_BYTES - used;
    io.source.insert("assets/audio".into(), None);
    io.source
        .insert("assets/audio/fill.m4a".into(), Some(vec![7; filler]));
    let exact = BackupCoordinator::new(io.clone()).inspect(workspace)?;
    assert_eq!(exact.source_bytes, MAX_BACKUP_SOURCE_BYTES);
    assert!(exact.over_limit_reason.is_none());

    let mut trailing_io = io.clone();
    trailing_io
        .source
        .insert("zzz-trailing.txt".into(), Some(vec![9; 10]));
    let trailing_over = BackupCoordinator::new(trailing_io).inspect(workspace)?;
    assert_eq!(trailing_over.source_bytes, MAX_BACKUP_SOURCE_BYTES + 1);
    let reason = trailing_over.over_limit_reason.as_deref().unwrap_or("");
    assert!(reason.contains("> 64.00 MB"));
    assert!(reason.contains("64.00 MB"));
    assert!(!reason.contains("字节"));

    // Exact MAX_BACKUP_ENTRIES passes; +2 entries fails budget cleanly without IO explosion.
    let mut entry_io = io;
    entry_io.source.remove("assets/audio/fill.m4a");
    let mut seq = 0usize;
    while entry_io.source.len() < dian_core::MAX_BACKUP_ENTRIES {
        entry_io.source.insert(format!("d{seq:05}"), None);
        seq += 1;
    }
    let at_cap = BackupCoordinator::new(entry_io.clone()).inspect(workspace)?;
    assert_eq!(at_cap.entries, dian_core::MAX_BACKUP_ENTRIES);
    assert!(at_cap.over_limit_reason.is_none());

    entry_io.source.insert(format!("d{seq:05}"), None);
    entry_io.source.insert(format!("d{:05}", seq + 1), None);
    let over_cap = BackupCoordinator::new(entry_io).inspect(workspace)?;
    assert_eq!(over_cap.entries, dian_core::MAX_BACKUP_ENTRIES + 2);
    assert!(over_cap.over_limit_reason.is_some());
    Ok(())
}

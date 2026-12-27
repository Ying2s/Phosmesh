//! Controlled workspace asset publication, descriptor rebinding, and fail-closed orphan cleanup.
use crate::{
    AssetEntry, Coordinator, EditDraft, Error, ProtocolError, RecycleArchive, RecycleIo,
    RecycleResource, ScanIo, ScanResult, TrashStatus, WorkspaceIo, WorkspaceSnapshot, storage,
};
use dian_core::{
    AssetPath, Document, MAX_AUDIO_ASSET_BYTES, MAX_CLEANUP_CANDIDATES, MAX_MANAGED_ASSETS,
    MAX_VIDEO_DESCRIPTOR_BYTES, MediaKind, ModuleId, VideoDescriptor, WorkspaceId,
    extract_media_references, fingerprint, validate_media_bytes,
};
use serde::Serialize;
use std::collections::{BTreeMap, BTreeSet};

pub trait AssetIo: WorkspaceIo + ScanIo + RecycleIo {
    fn list_assets(&mut self) -> Result<Vec<AssetEntry>, Self::Error>;
    fn read_asset(
        &mut self,
        path: &AssetPath,
        limit: usize,
    ) -> Result<Option<Vec<u8>>, Self::Error>;
    fn create_asset(&mut self, path: &AssetPath, bytes: &[u8]) -> Result<(), Self::Error>;
    fn replace_asset(
        &mut self,
        path: &AssetPath,
        expected: &[u8],
        proposed: &[u8],
    ) -> Result<bool, Self::Error>;
    fn remove_asset(
        &mut self,
        path: &AssetPath,
        expected_sha256: &str,
        expected_len: usize,
    ) -> Result<bool, Self::Error>;
    fn supports_guarded_asset_delete(&self) -> bool {
        true
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct PublishedAsset {
    pub path: AssetPath,
    pub kind: MediaKind,
    pub bytes: usize,
    pub sha256: String,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct OrphanAssetCandidate {
    pub path: AssetPath,
    pub kind: Option<MediaKind>,
    pub bytes: usize,
    pub sha256: String,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct OrphanAssetReview {
    pub workspace: WorkspaceId,
    pub candidates: BTreeMap<AssetPath, OrphanAssetCandidate>,
    pub total_bytes: usize,
    pub deletion_supported: bool,
    pub blocked_reason: Option<String>,
    pub truncated: bool,
    pub document_fingerprints: BTreeMap<ModuleId, (String, String)>,
    pub trash_catalog_sha256: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct OrphanCleanupReceipt {
    pub deleted: Vec<AssetPath>,
    pub skipped: Vec<AssetPath>,
    pub freed_bytes: usize,
}

impl<S: AssetIo> Coordinator<S> {
    pub fn publish_asset(
        &mut self,
        path: &AssetPath,
        kind: MediaKind,
        extension: &str,
        bytes: &[u8],
    ) -> Result<PublishedAsset, Error<S::Error>> {
        self.ensure_no_pending()?;
        validate_media_bytes(kind, extension, bytes).map_err(ProtocolError::from)?;
        let sha256 = fingerprint(bytes);
        storage(self.io.create_asset(path, bytes), "publish managed asset")?;
        Ok(PublishedAsset {
            path: path.clone(),
            kind,
            bytes: bytes.len(),
            sha256,
        })
    }

    pub fn read_video_descriptor(
        &mut self,
        path: &AssetPath,
    ) -> Result<VideoDescriptor, Error<S::Error>> {
        if !path.is_video_descriptor() {
            return Err(ProtocolError::Media("not a managed video descriptor path".into()).into());
        }
        let bytes = storage(
            self.io.read_asset(path, MAX_VIDEO_DESCRIPTOR_BYTES),
            "read video descriptor",
        )?
        .ok_or_else(|| {
            ProtocolError::Media(format!("missing video descriptor: {}", path.as_str()))
        })?;
        let source = std::str::from_utf8(&bytes)
            .map_err(|_| ProtocolError::Media("video descriptor must be UTF-8".into()))?;
        VideoDescriptor::parse(source)
            .map_err(ProtocolError::from)
            .map_err(Into::into)
    }

    pub fn rebind_video_descriptor(
        &mut self,
        path: &AssetPath,
        updated: &VideoDescriptor,
    ) -> Result<VideoDescriptor, Error<S::Error>> {
        self.ensure_no_pending()?;
        if !path.is_video_descriptor() {
            return Err(ProtocolError::Media("not a managed video descriptor path".into()).into());
        }
        let old_bytes = storage(
            self.io.read_asset(path, MAX_VIDEO_DESCRIPTOR_BYTES),
            "read existing video descriptor",
        )?
        .ok_or_else(|| {
            ProtocolError::Media(format!("missing video descriptor: {}", path.as_str()))
        })?;
        let old_source = std::str::from_utf8(&old_bytes)
            .map_err(|_| ProtocolError::Media("video descriptor must be UTF-8".into()))?;
        VideoDescriptor::parse(old_source).map_err(ProtocolError::from)?;
        let proposed_source = updated.render().map_err(ProtocolError::from)?;
        let replaced = storage(
            self.io
                .replace_asset(path, &old_bytes, proposed_source.as_bytes()),
            "rebind video descriptor",
        )?;
        if !replaced {
            return Err(Error::ReviewChanged);
        }
        Ok(updated.clone())
    }

    pub fn rollback_published_asset(
        &mut self,
        asset: &PublishedAsset,
    ) -> Result<bool, Error<S::Error>> {
        self.ensure_no_pending()?;
        if !self.io.supports_guarded_asset_delete() {
            return Ok(false);
        }
        storage(
            self.io
                .remove_asset(&asset.path, &asset.sha256, asset.bytes),
            "rollback published asset",
        )
    }

    pub fn review_orphan_assets(
        &mut self,
        draft_sources: &[String],
        unverified_drafts: bool,
    ) -> Result<OrphanAssetReview, Error<S::Error>> {
        let workspace = self.workspace_id();
        let deletion_supported = self.io.supports_guarded_asset_delete();
        let blocked = |reason: String| OrphanAssetReview {
            workspace,
            candidates: BTreeMap::new(),
            total_bytes: 0,
            deletion_supported,
            blocked_reason: Some(reason),
            truncated: false,
            document_fingerprints: BTreeMap::new(),
            trash_catalog_sha256: None,
        };
        if storage(self.io.pending(), "check pending before orphan audit")?.is_some() {
            return Ok(blocked(
                "工作区存在待恢复事务，为保障恢复完整已保留全部媒体文件".into(),
            ));
        }
        if unverified_drafts {
            return Ok(blocked(
                "存在未能核实的本地编辑草稿，为防止误删已保留全部媒体文件".into(),
            ));
        }

        let mut live_assets = BTreeSet::new();
        if let Err(reason) = collect_draft_assets(workspace, draft_sources, &mut live_assets) {
            return Ok(blocked(reason));
        }

        let snapshot = match self.scan(&WorkspaceSnapshot::empty(workspace)) {
            Ok(ScanResult::Published { snapshot, .. }) => snapshot,
            Ok(ScanResult::Rejected { .. }) => {
                return Ok(blocked(
                    "工作区笔记扫描不完整或存在损坏文件，已保留全部媒体文件".into(),
                ));
            }
            Err(Error::Pending(_)) => {
                return Ok(blocked(
                    "工作区存在待恢复事务，为保障恢复完整已保留全部媒体文件".into(),
                ));
            }
            Err(error) => return Err(error),
        };

        let mut document_fingerprints = BTreeMap::new();
        for doc in snapshot.documents().values() {
            document_fingerprints.insert(
                doc.document().id(),
                (doc.path().as_str().to_owned(), doc.fingerprint().to_owned()),
            );
            match extract_media_references(doc.path().as_str(), &doc.document().body) {
                Ok(audit) if audit.ambiguous.is_empty() => {
                    live_assets.extend(audit.managed);
                }
                _ => {
                    return Ok(blocked(format!(
                        "笔记 {} 存在归属不明确的媒体引用，已保留全部媒体文件",
                        doc.path().as_str()
                    )));
                }
            }
        }

        let trash_catalog_sha256 = storage(
            self.io.read_recycle(&RecycleResource::Catalog),
            "read trash catalog during orphan audit",
        )?
        .map(|s| fingerprint(s.as_bytes()));

        match self.review_trash() {
            Ok(trash) => {
                if let Err(reason) = collect_trash_assets(&trash, &mut live_assets) {
                    return Ok(blocked(reason));
                }
            }
            Err(Error::Storage { step, source }) => return Err(Error::Storage { step, source }),
            Err(Error::WorkspaceMismatch { expected, actual }) => {
                return Err(Error::WorkspaceMismatch { expected, actual });
            }
            Err(Error::Pending(_)) => {
                return Ok(blocked(
                    "工作区存在待恢复事务，为保障恢复完整已保留全部媒体文件".into(),
                ));
            }
            Err(_) => {
                return Ok(blocked(
                    "回收站档案校验失败，为保障恢复能力已保留全部媒体文件".into(),
                ));
            }
        }

        let entries = storage(self.io.list_assets(), "list workspace assets")?;
        if entries.len() > MAX_MANAGED_ASSETS {
            return Ok(blocked(
                "受控媒体文件数量超出预算，已保留全部媒体文件".into(),
            ));
        }
        let mut all_assets = BTreeMap::new();
        for entry in entries {
            let Ok(asset) = AssetPath::new(&entry.path) else {
                return Ok(blocked(format!(
                    "受控媒体目录包含非法路径 {}，已保留全部媒体文件",
                    entry.path
                )));
            };
            if all_assets.insert(asset, entry.bytes).is_some() {
                return Ok(blocked(
                    "受控媒体目录包含重复路径，已保留全部媒体文件".into(),
                ));
            }
        }

        let live_videos: Vec<AssetPath> = live_assets
            .iter()
            .filter(|path| path.is_video_descriptor() || path.kind() == Some(MediaKind::Video))
            .cloned()
            .collect();
        for video_path in live_videos {
            if !all_assets.contains_key(&video_path) {
                return Ok(blocked(
                    "受引用的视频描述文件缺失，已保留全部媒体文件".into(),
                ));
            }
            let Some(bytes) = storage(
                self.io.read_asset(&video_path, MAX_VIDEO_DESCRIPTOR_BYTES),
                "read live video descriptor",
            )?
            else {
                return Ok(blocked(
                    "受引用的视频描述文件缺失，已保留全部媒体文件".into(),
                ));
            };
            let Ok(source) = std::str::from_utf8(&bytes) else {
                return Ok(blocked(
                    "受引用的视频描述文件编码无效，已保留全部媒体文件".into(),
                ));
            };
            let Ok(desc) = VideoDescriptor::parse(source) else {
                return Ok(blocked(
                    "受引用的视频描述文件格式损坏，已保留全部媒体文件".into(),
                ));
            };
            if let Some(poster) = desc.poster {
                let Ok(poster_path) = AssetPath::new(&poster) else {
                    return Ok(blocked("视频封面路径无效，已保留全部媒体文件".into()));
                };
                live_assets.insert(poster_path);
            }
        }

        let mut candidates = BTreeMap::new();
        let mut total_bytes = 0usize;
        let mut truncated = false;
        for (path, _) in all_assets {
            if live_assets.contains(&path) {
                continue;
            }
            let bytes = match self.io.read_asset(&path, MAX_AUDIO_ASSET_BYTES) {
                Ok(Some(bytes)) => bytes,
                Ok(None) => return Ok(blocked("枚举过程中受控媒体消失，请重试审查".into())),
                Err(source) => {
                    return Err(Error::Storage {
                        step: "read orphan asset candidate",
                        source,
                    });
                }
            };
            total_bytes = total_bytes.saturating_add(bytes.len());
            if candidates.len() >= MAX_CLEANUP_CANDIDATES {
                truncated = true;
                continue;
            }
            let sha256 = fingerprint(&bytes);
            let kind = path.kind();
            candidates.insert(
                path.clone(),
                OrphanAssetCandidate {
                    path,
                    kind,
                    bytes: bytes.len(),
                    sha256,
                },
            );
        }

        if storage(self.io.pending(), "recheck pending after orphan audit")?.is_some() {
            return Ok(blocked(
                "审查期间工作区出现待恢复事务，已保留全部媒体文件".into(),
            ));
        }

        Ok(OrphanAssetReview {
            workspace,
            candidates,
            total_bytes,
            deletion_supported,
            blocked_reason: None,
            truncated,
            document_fingerprints,
            trash_catalog_sha256,
        })
    }

    pub fn delete_orphan_assets(
        &mut self,
        review: &OrphanAssetReview,
        selected: &[AssetPath],
        draft_sources: &[String],
        unverified_drafts: bool,
    ) -> Result<OrphanCleanupReceipt, Error<S::Error>> {
        if review.workspace != self.workspace_id() {
            return Err(Error::WorkspaceMismatch {
                expected: self.workspace_id(),
                actual: review.workspace,
            });
        }
        if let Some(reason) = &review.blocked_reason {
            return Err(ProtocolError::Media(reason.clone()).into());
        }
        if !review.deletion_supported || !self.io.supports_guarded_asset_delete() {
            return Err(ProtocolError::Media(
                "当前目录提供方不支持受保护的媒体删除边界，仅列出可清理候选".into(),
            )
            .into());
        }
        if selected.is_empty() {
            return Err(ProtocolError::Media("未选择任何待清理媒体文件".into()).into());
        }
        let mut seen = BTreeSet::new();
        for path in selected {
            if !seen.insert(path) {
                return Err(ProtocolError::Media("清理列表包含重复媒体路径".into()).into());
            }
            if !review.candidates.contains_key(path) {
                return Err(ProtocolError::Media(format!(
                    "媒体路径不在当前审查候选中: {}",
                    path.as_str()
                ))
                .into());
            }
        }

        let fresh = self.review_orphan_assets(draft_sources, unverified_drafts)?;
        if fresh.blocked_reason.is_some()
            || !fresh.deletion_supported
            || fresh.document_fingerprints != review.document_fingerprints
            || fresh.trash_catalog_sha256 != review.trash_catalog_sha256
        {
            return Err(Error::ReviewChanged);
        }
        for path in selected {
            if fresh.candidates.get(path) != review.candidates.get(path) {
                return Err(Error::ReviewChanged);
            }
        }

        let mut deleted = Vec::new();
        let mut skipped = Vec::new();
        let mut freed_bytes = 0usize;
        for path in selected {
            let candidate = &review.candidates[path];
            if storage(
                self.io
                    .remove_asset(path, &candidate.sha256, candidate.bytes),
                "remove orphan asset",
            )? {
                deleted.push(path.clone());
                freed_bytes = freed_bytes.saturating_add(candidate.bytes);
            } else {
                skipped.push(path.clone());
            }
        }
        Ok(OrphanCleanupReceipt {
            deleted,
            skipped,
            freed_bytes,
        })
    }
}

fn collect_draft_assets(
    workspace: WorkspaceId,
    draft_sources: &[String],
    live_assets: &mut BTreeSet<AssetPath>,
) -> Result<(), String> {
    for source in draft_sources {
        let Ok(draft) = EditDraft::parse(source) else {
            return Err("存在损坏的本地编辑草稿，为防止误删已保留全部媒体文件".into());
        };
        if draft.workspace_id() != workspace {
            return Err("草稿工作区身份不匹配，已保留全部媒体文件".into());
        }
        let doc_path = draft.target().as_str();
        let Ok(baseline) = Document::parse(draft.baseline()) else {
            return Err("草稿基线损坏，已保留全部媒体文件".into());
        };
        for body in [&baseline.body, &draft.fields().body] {
            match extract_media_references(doc_path, body) {
                Ok(audit) if audit.ambiguous.is_empty() => {
                    live_assets.extend(audit.managed);
                }
                _ => {
                    return Err("本地编辑草稿包含归属不明确的媒体引用，已保留全部媒体文件".into());
                }
            }
        }
    }
    Ok(())
}

fn collect_trash_assets(
    trash: &crate::TrashReview,
    live_assets: &mut BTreeSet<AssetPath>,
) -> Result<(), String> {
    for item in trash.catalog().items().values() {
        if item.status != TrashStatus::Removed {
            continue;
        }
        let Some(archive_src) = trash.archives().get(&item.operation) else {
            return Err("回收站归档缺失，已保留全部媒体文件".into());
        };
        let Ok(archive) = RecycleArchive::parse(archive_src) else {
            return Err("回收站归档损坏，已保留全部媒体文件".into());
        };
        for doc in archive.documents().values() {
            let Ok(parsed) = Document::parse(doc.source()) else {
                return Err("回收站归档笔记格式损坏，已保留全部媒体文件".into());
            };
            match extract_media_references(doc.path().as_str(), &parsed.body) {
                Ok(audit) if audit.ambiguous.is_empty() => {
                    live_assets.extend(audit.managed);
                }
                _ => {
                    return Err("回收站归档包含归属不明确的媒体引用，已保留全部媒体文件".into());
                }
            }
        }
    }
    Ok(())
}

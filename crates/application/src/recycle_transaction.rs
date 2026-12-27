//! Recomputed trash transaction plans. These are not receipts or durable publication.
use crate::{DocumentPath, GraphWorkspace, ProtocolError, RecycleArchive};
use dian_core::{
    CanvasId, Document, GraphState, ModuleId, OccurrenceId, OperationId, RecycleTarget,
    RestorePlacement, WorkspaceId, fingerprint,
};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

type Result<T> = std::result::Result<T, ProtocolError>;
pub const MAX_TRASH_CATALOG_BYTES: usize = dian_core::MAX_GRAPH_BYTES;
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case", deny_unknown_fields)]
pub enum TrashStatus {
    Removed,
    Restored { operation: OperationId },
}
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct TrashItem {
    pub operation: OperationId,
    pub archive_sha256: String,
    pub status: TrashStatus,
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TrashCatalog {
    workspace: WorkspaceId,
    items: BTreeMap<OperationId, TrashItem>,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct CatalogWire {
    schema: u32,
    workspace: WorkspaceId,
    items: Vec<TrashItem>,
}
impl TrashCatalog {
    pub fn empty(workspace: WorkspaceId) -> Self {
        Self {
            workspace,
            items: BTreeMap::new(),
        }
    }
    pub fn workspace_id(&self) -> WorkspaceId {
        self.workspace
    }
    pub fn items(&self) -> &BTreeMap<OperationId, TrashItem> {
        &self.items
    }
    pub fn parse(source: &str) -> Result<Self> {
        if source.len() > MAX_TRASH_CATALOG_BYTES {
            return Err(dian_core::Error::Limit(MAX_TRASH_CATALOG_BYTES).into());
        }
        let wire: CatalogWire = serde_json::from_str(source).map_err(invalid)?;
        if wire.schema != 1 {
            return Err(ProtocolError::Schema(wire.schema));
        }
        let mut catalog = Self::empty(wire.workspace);
        let mut operations = BTreeSet::new();
        for item in wire.items {
            if item.archive_sha256.len() != 64
                || !item
                    .archive_sha256
                    .bytes()
                    .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
            {
                return Err(invalid("invalid archive fingerprint"));
            }
            if !operations.insert(item.operation)
                || catalog.items.insert(item.operation, item.clone()).is_some()
            {
                return Err(invalid("duplicate trash operation"));
            }
            if let TrashStatus::Restored { operation } = item.status
                && (operation == item.operation || !operations.insert(operation))
            {
                return Err(invalid("reused restoration operation"));
            }
        }
        Ok(catalog)
    }
    pub fn render(&self) -> Result<String> {
        let source = serde_json::to_string(&CatalogWire {
            schema: 1,
            workspace: self.workspace,
            items: self.items.values().cloned().collect(),
        })
        .map_err(invalid)?;
        if source.len() > MAX_TRASH_CATALOG_BYTES {
            return Err(dian_core::Error::Limit(MAX_TRASH_CATALOG_BYTES).into());
        }
        Ok(source)
    }
    pub(super) fn require_new(&self, operation: OperationId) -> Result<()> {
        if self.items.contains_key(&operation) || self.items.values().any(|item| matches!(item.status, TrashStatus::Restored { operation: old } if old == operation)) {
            return Err(invalid("operation already belongs to trash history"));
        }
        Ok(())
    }
}
fn invalid(error: impl std::fmt::Display) -> ProtocolError {
    ProtocolError::Recycle(error.to_string())
}
fn required<'de, D, T>(d: D) -> std::result::Result<Option<T>, D::Error>
where
    D: serde::Deserializer<'de>,
    T: Deserialize<'de>,
{
    Option::<T>::deserialize(d)
}

/// The only resources a derived transaction can touch. Caller paths cannot select journals,
/// workspace identity, receipts or arbitrary metadata resources.
#[derive(Clone, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub enum RecycleResource {
    Archive(OperationId),
    Graph,
    Catalog,
    Document(DocumentPath),
}
impl RecycleResource {
    pub fn byte_limit(&self) -> usize {
        match self {
            Self::Archive(_) => crate::MAX_RECYCLE_ARCHIVE_BYTES,
            Self::Graph => dian_core::MAX_GRAPH_BYTES,
            Self::Catalog => MAX_TRASH_CATALOG_BYTES,
            Self::Document(_) => dian_core::MAX_DOCUMENT_BYTES,
        }
    }
    pub fn path(&self) -> String {
        match self {
            Self::Archive(operation) => format!(".dian/trash/{operation}.json"),
            Self::Graph => ".dian/graph.json".into(),
            Self::Catalog => ".dian/trash-index.json".into(),
            Self::Document(path) => path.as_str().into(),
        }
    }
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct RecycleEffect {
    pub(super) resource: RecycleResource,
    pub(super) expected: Option<String>,
    pub(super) proposed: Option<String>,
}
impl RecycleEffect {
    pub fn resource(&self) -> &RecycleResource {
        &self.resource
    }
    pub fn expected(&self) -> Option<&str> {
        self.expected.as_deref()
    }
    pub fn proposed(&self) -> Option<&str> {
        self.proposed.as_deref()
    }
}
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Placement {
    occurrence: OccurrenceId,
    canvas: CanvasId,
    #[serde(deserialize_with = "required")]
    parent: Option<OccurrenceId>,
}
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Guard {
    module: ModuleId,
    path: String,
    source: String,
}
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case", deny_unknown_fields)]
pub(super) enum Intent {
    Remove {
        archive: String,
        #[serde(deserialize_with = "required")]
        catalog_before: Option<String>,
    },
    Restore {
        archive: String,
        catalog_before: String,
        graph_before: String,
        placements: Vec<Placement>,
        guards: Vec<Guard>,
        #[serde(
            default,
            skip_serializing_if = "Option::is_none",
            deserialize_with = "present_string"
        )]
        geometry: Option<String>,
        #[serde(
            default,
            skip_serializing_if = "Option::is_none",
            deserialize_with = "present_string"
        )]
        tracks: Option<String>,
        #[serde(
            default,
            skip_serializing_if = "Option::is_none",
            deserialize_with = "present_string"
        )]
        canvas_tracks: Option<String>,
        #[serde(deserialize_with = "required")]
        content_path: Option<String>,
    },
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct GeometryChoice {
    occurrence: OccurrenceId,
    geometry: dian_core::NodeGeometry,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct TrackChoice {
    occurrence: OccurrenceId,
    track: dian_core::TrackId,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct CanvasTrackChoice {
    canvas: dian_core::CanvasId,
    upgrade: dian_core::TimelineCanvasUpgrade,
}
fn present_string<'de, D: serde::Deserializer<'de>>(
    d: D,
) -> std::result::Result<Option<String>, D::Error> {
    String::deserialize(d).map(Some)
}
fn parse_geometry(source: Option<&str>) -> Result<BTreeMap<OccurrenceId, dian_core::NodeGeometry>> {
    let Some(source) = source else {
        return Ok(BTreeMap::new());
    };
    if source.len() > dian_core::MAX_GRAPH_BYTES {
        return Err(dian_core::Error::Limit(dian_core::MAX_GRAPH_BYTES).into());
    }
    let choices: Vec<GeometryChoice> = serde_json::from_str(source).map_err(invalid)?;
    let mut result = BTreeMap::new();
    for choice in choices {
        if result.insert(choice.occurrence, choice.geometry).is_some() {
            return Err(invalid("duplicate restoration geometry"));
        }
    }
    Ok(result)
}
fn parse_tracks(source: Option<&str>) -> Result<BTreeMap<OccurrenceId, dian_core::TrackId>> {
    let Some(source) = source else {
        return Ok(BTreeMap::new());
    };
    if source.len() > dian_core::MAX_GRAPH_BYTES {
        return Err(dian_core::Error::Limit(dian_core::MAX_GRAPH_BYTES).into());
    }
    let choices: Vec<TrackChoice> = serde_json::from_str(source).map_err(invalid)?;
    let mut result = BTreeMap::new();
    for choice in choices {
        if result.insert(choice.occurrence, choice.track).is_some() {
            return Err(invalid("duplicate restoration track"));
        }
    }
    Ok(result)
}
fn parse_canvas_tracks(
    source: Option<&str>,
) -> Result<BTreeMap<dian_core::CanvasId, dian_core::TimelineCanvasUpgrade>> {
    let Some(source) = source else {
        return Ok(BTreeMap::new());
    };
    if source.len() > dian_core::MAX_GRAPH_BYTES {
        return Err(dian_core::Error::Limit(dian_core::MAX_GRAPH_BYTES).into());
    }
    let choices: Vec<CanvasTrackChoice> = serde_json::from_str(source).map_err(invalid)?;
    let mut result = BTreeMap::new();
    for choice in choices {
        if result.insert(choice.canvas, choice.upgrade).is_some() {
            return Err(invalid("duplicate restoration timeline canvas upgrade"));
        }
    }
    Ok(result)
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct RecycleTransaction {
    pub(super) workspace: WorkspaceId,
    pub(super) operation: OperationId,
    pub(super) intent: Intent,
    pub(super) resolution: Option<Box<crate::recycle_resolution::Resolution>>,
}
#[derive(Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
enum Target {
    Recycle,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Header {
    schema: u32,
    workspace: WorkspaceId,
    operation: OperationId,
    target: Target,
}
impl RecycleTransaction {
    pub fn prepare_removal(
        view: &GraphWorkspace,
        operation: OperationId,
        target: RecycleTarget,
        catalog_before: Option<&str>,
    ) -> Result<Self> {
        let archive = view
            .review_recycle(operation, target)
            .map_err(invalid)?
            .render()
            .map_err(invalid)?;
        Self::prepare_removal_archive(
            view.documents().workspace_id(),
            operation,
            archive,
            catalog_before,
        )
    }
    pub fn prepare_removal_created(
        view: &GraphWorkspace,
        operation: OperationId,
        target: RecycleTarget,
        catalog_before: Option<&str>,
        creation: String,
    ) -> Result<Self> {
        let archive = view
            .review_recycle_created(operation, target, Some(creation))
            .map_err(invalid)?
            .render()
            .map_err(invalid)?;
        Self::prepare_removal_archive(
            view.documents().workspace_id(),
            operation,
            archive,
            catalog_before,
        )
    }
    fn prepare_removal_archive(
        workspace: WorkspaceId,
        operation: OperationId,
        archive: String,
        catalog_before: Option<&str>,
    ) -> Result<Self> {
        let tx = Self {
            workspace,
            operation,
            resolution: None,
            intent: Intent::Remove {
                archive,
                catalog_before: catalog_before.map(str::to_owned),
            },
        };
        tx.effects()?;
        tx.render_journal()?;
        Ok(tx)
    }
    pub fn prepare_restoration(
        view: &GraphWorkspace,
        operation: OperationId,
        archive: &str,
        catalog_before: &str,
        placements: &BTreeMap<OccurrenceId, RestorePlacement>,
        content_path: Option<&DocumentPath>,
    ) -> Result<Self> {
        Self::prepare_restoration_inner(
            view,
            operation,
            archive,
            catalog_before,
            placements,
            content_path,
            None,
            None,
            None,
        )
    }
    pub fn prepare_restoration_with_geometry(
        view: &GraphWorkspace,
        operation: OperationId,
        archive: &str,
        catalog_before: &str,
        placements: &BTreeMap<OccurrenceId, RestorePlacement>,
        content_path: Option<&DocumentPath>,
        geometry: &BTreeMap<OccurrenceId, dian_core::NodeGeometry>,
    ) -> Result<Self> {
        let choices: Vec<_> = geometry
            .iter()
            .map(|(id, geometry)| GeometryChoice {
                occurrence: *id,
                geometry: *geometry,
            })
            .collect();
        let evidence = serde_json::to_string(&choices).map_err(invalid)?;
        Self::prepare_restoration_inner(
            view,
            operation,
            archive,
            catalog_before,
            placements,
            content_path,
            Some(evidence),
            None,
            None,
        )
    }
    pub fn prepare_restoration_with_options(
        view: &GraphWorkspace,
        operation: OperationId,
        archive: &str,
        catalog_before: &str,
        options: &dian_core::RestoreOptions,
        content_path: Option<&DocumentPath>,
    ) -> Result<Self> {
        let geometry = (!options.geometry.is_empty())
            .then(|| {
                let choices: Vec<_> = options
                    .geometry
                    .iter()
                    .map(|(id, geometry)| GeometryChoice {
                        occurrence: *id,
                        geometry: *geometry,
                    })
                    .collect();
                serde_json::to_string(&choices).map_err(invalid)
            })
            .transpose()?;
        let tracks = (!options.tracks.is_empty())
            .then(|| {
                let choices: Vec<_> = options
                    .tracks
                    .iter()
                    .map(|(id, track)| TrackChoice {
                        occurrence: *id,
                        track: *track,
                    })
                    .collect();
                serde_json::to_string(&choices).map_err(invalid)
            })
            .transpose()?;
        let canvas_tracks = (!options.canvas_tracks.is_empty())
            .then(|| {
                let choices: Vec<_> = options
                    .canvas_tracks
                    .iter()
                    .map(|(canvas, upgrade)| CanvasTrackChoice {
                        canvas: *canvas,
                        upgrade: upgrade.clone(),
                    })
                    .collect();
                serde_json::to_string(&choices).map_err(invalid)
            })
            .transpose()?;
        Self::prepare_restoration_inner(
            view,
            operation,
            archive,
            catalog_before,
            &options.placements,
            content_path,
            geometry,
            tracks,
            canvas_tracks,
        )
    }
    #[allow(clippy::too_many_arguments)]
    fn prepare_restoration_inner(
        view: &GraphWorkspace,
        operation: OperationId,
        archive: &str,
        catalog_before: &str,
        placements: &BTreeMap<OccurrenceId, RestorePlacement>,
        content_path: Option<&DocumentPath>,
        geometry: Option<String>,
        tracks: Option<String>,
        canvas_tracks: Option<String>,
    ) -> Result<Self> {
        let archive_value = RecycleArchive::parse(archive).map_err(invalid)?;
        archive_value
            .require_workspace(view.documents().workspace_id())
            .map_err(invalid)?;
        for (_, relation) in archive_value.plan().archived_relations() {
            for module in [relation.from, relation.to] {
                if Some(module) != archive_value.plan().impact().content_target
                    && view.documents().get(module).is_none()
                {
                    return Err(ProtocolError::MissingModule(module));
                }
            }
        }
        let content_target = archive_value.plan().impact().content_target;
        let content_path = if let Some(module) = content_target {
            if view.documents().get(module).is_some() {
                return Err(invalid("restored module identity is already occupied"));
            }
            let original = archive_value
                .documents()
                .get(&module)
                .ok_or(ProtocolError::MissingModule(module))?
                .path();
            let path = content_path.unwrap_or(original);
            if view
                .documents()
                .documents()
                .values()
                .any(|document| document.path() == path)
            {
                return Err(invalid("restore path is already occupied"));
            }
            Some(path.as_str().to_owned())
        } else {
            if content_path.is_some() {
                return Err(invalid("local restoration cannot replace shared content"));
            }
            None
        };
        let mut guards = Vec::new();
        for module in restored_modules(&archive_value) {
            if Some(module) == content_target {
                continue;
            }
            let document = view
                .documents()
                .get(module)
                .ok_or(ProtocolError::MissingModule(module))?;
            guards.push(Guard {
                module,
                path: document.path().as_str().into(),
                source: document.source().into(),
            });
        }
        let tx = Self {
            workspace: view.documents().workspace_id(),
            operation,
            resolution: None,
            intent: Intent::Restore {
                archive: archive.into(),
                catalog_before: catalog_before.into(),
                graph_before: view
                    .session()
                    .ok_or(ProtocolError::MissingGraph)?
                    .baseline()
                    .into(),
                placements: placements
                    .iter()
                    .map(|(occurrence, p)| Placement {
                        occurrence: *occurrence,
                        canvas: p.canvas,
                        parent: p.parent,
                    })
                    .collect(),
                guards,
                geometry,
                tracks,
                canvas_tracks,
                content_path,
            },
        };
        tx.effects()?;
        tx.render_journal()?;
        Ok(tx)
    }
    pub fn workspace_id(&self) -> WorkspaceId {
        self.workspace
    }
    pub fn operation(&self) -> OperationId {
        self.operation
    }
    pub fn archive(&self) -> Result<RecycleArchive> {
        let (Intent::Remove { archive, .. } | Intent::Restore { archive, .. }) = &self.intent;
        let archive = RecycleArchive::parse(archive).map_err(invalid)?;
        archive.require_workspace(self.workspace).map_err(invalid)?;
        Ok(archive)
    }
    pub fn is_restoration(&self) -> bool {
        matches!(self.intent, Intent::Restore { .. })
    }
    /// Recompute every proposed byte from checked intent. External journals never supply a
    /// trusted effects list, successful receipt, deletion count or replacement graph.
    pub fn effects(&self) -> Result<Vec<RecycleEffect>> {
        if self.resolution.is_some() {
            return self.resolved_effects();
        }
        let archive = self.archive()?;
        let mut effects = Vec::new();
        let archive_source = match &self.intent {
            Intent::Remove { archive, .. } | Intent::Restore { archive, .. } => archive,
        };
        let (catalog_before, graph_before, graph_after, mut catalog) = match &self.intent {
            Intent::Remove { catalog_before, .. } => {
                if self.operation != archive.operation() {
                    return Err(invalid("removal operation differs from archive route"));
                }
                let mut catalog = load_catalog(self.workspace, catalog_before.as_deref())?;
                catalog.require_new(self.operation)?;
                catalog.items.insert(
                    self.operation,
                    TrashItem {
                        operation: self.operation,
                        archive_sha256: fingerprint(archive_source.as_bytes()),
                        status: TrashStatus::Removed,
                    },
                );
                effects.push(effect(
                    RecycleResource::Archive(archive.operation()),
                    None,
                    Some(archive_source.clone()),
                ));
                for (module, document) in archive.documents() {
                    if Some(*module) != archive.plan().impact().content_target {
                        effects.push(effect(
                            RecycleResource::Document(document.path().clone()),
                            Some(document.source().into()),
                            Some(document.source().into()),
                        ));
                    }
                }
                let after = if archive.plan().remaining() == archive.plan().original() {
                    archive.graph_baseline().into()
                } else {
                    archive.plan().remaining().render()?
                };
                (
                    catalog_before.clone(),
                    archive.graph_baseline().into(),
                    after,
                    catalog,
                )
            }
            Intent::Restore {
                catalog_before,
                graph_before,
                placements,
                guards,
                geometry,
                tracks,
                canvas_tracks,
                content_path,
                ..
            } => {
                let mut catalog = load_catalog(self.workspace, Some(catalog_before))?;
                catalog.require_new(self.operation)?;
                let item = catalog
                    .items
                    .get_mut(&archive.operation())
                    .ok_or_else(|| invalid("trash item is not in the catalog"))?;
                if item.archive_sha256 != fingerprint(archive_source.as_bytes())
                    || item.status != TrashStatus::Removed
                {
                    return Err(invalid("trash item changed or has already been restored"));
                }
                item.status = TrashStatus::Restored {
                    operation: self.operation,
                };
                let before = GraphState::parse(graph_before)?;
                if geometry.is_some()
                    && !(archive.plan().original().graph().schema == dian_core::GRAPH_SCHEMA
                        && before.graph().schema >= dian_core::GEOMETRY_GRAPH_SCHEMA)
                {
                    return Err(invalid(
                        "geometry choices require legacy-to-geometry restoration",
                    ));
                }
                if tracks.is_some() && before.graph().schema < dian_core::MULTITRACK_GRAPH_SCHEMA {
                    return Err(invalid(
                        "track choices require multitrack graph restoration",
                    ));
                }
                if canvas_tracks.is_some()
                    && before.graph().schema < dian_core::MULTITRACK_GRAPH_SCHEMA
                {
                    return Err(invalid(
                        "timeline subcanvas track choices require multitrack graph restoration",
                    ));
                }
                let mut choices = BTreeMap::new();
                for p in placements {
                    if choices
                        .insert(
                            p.occurrence,
                            RestorePlacement {
                                canvas: p.canvas,
                                parent: p.parent,
                            },
                        )
                        .is_some()
                    {
                        return Err(invalid("duplicate restoration placement"));
                    }
                }
                let after = archive
                    .plan()
                    .restore_into_with_options(
                        &before,
                        &dian_core::RestoreOptions {
                            placements: choices,
                            geometry: parse_geometry(geometry.as_deref())?,
                            tracks: parse_tracks(tracks.as_deref())?,
                            canvas_tracks: parse_canvas_tracks(canvas_tracks.as_deref())?,
                        },
                    )
                    .map_err(invalid)?;
                validate_guards(&archive, guards)?;
                effects.push(effect(
                    RecycleResource::Archive(archive.operation()),
                    Some(archive_source.clone()),
                    Some(archive_source.clone()),
                ));
                for guard in guards {
                    effects.push(effect(
                        RecycleResource::Document(DocumentPath::new(&guard.path)?),
                        Some(guard.source.clone()),
                        Some(guard.source.clone()),
                    ));
                }
                if archive.plan().impact().content_target.is_none() && content_path.is_some() {
                    return Err(invalid("unexpected content restoration"));
                }
                let after = if after == before {
                    graph_before.clone()
                } else {
                    after.render()?
                };
                (
                    Some(catalog_before.clone()),
                    graph_before.clone(),
                    after,
                    catalog,
                )
            }
        };
        effects.push(effect(
            RecycleResource::Graph,
            Some(graph_before),
            Some(graph_after),
        ));
        if let Some(module) = archive.plan().impact().content_target {
            let document = archive
                .documents()
                .get(&module)
                .ok_or(ProtocolError::MissingModule(module))?;
            match &self.intent {
                Intent::Remove { .. } => effects.push(effect(
                    RecycleResource::Document(document.path().clone()),
                    Some(document.source().into()),
                    None,
                )),
                Intent::Restore { content_path, .. } => {
                    let path = DocumentPath::new(
                        content_path
                            .as_deref()
                            .ok_or_else(|| invalid("missing explicit content destination"))?,
                    )?;
                    if !path.as_str().to_ascii_lowercase().ends_with(".md") {
                        return Err(invalid("restored content requires a Markdown path"));
                    }
                    effects.push(effect(
                        RecycleResource::Document(path),
                        None,
                        Some(document.source().into()),
                    ));
                }
            }
        }
        let next = catalog.render()?;
        // Reparse so serialization cannot admit catalog states the reader would reject.
        catalog = TrashCatalog::parse(&next)?;
        if catalog.workspace_id() != self.workspace {
            return Err(invalid("catalog workspace changed"));
        }
        effects.push(effect(RecycleResource::Catalog, catalog_before, Some(next)));
        let mut resources = BTreeSet::new();
        for effect in &effects {
            if let RecycleResource::Document(path) = &effect.resource
                && (!path.as_str().to_ascii_lowercase().ends_with(".md")
                    || path
                        .as_str()
                        .split('/')
                        .any(|part| part.eq_ignore_ascii_case(".dian")))
            {
                return Err(ProtocolError::Path(path.as_str().into()));
            }
            if !resources.insert(effect.resource.clone()) {
                return Err(invalid("duplicate effect resource"));
            }
        }
        Ok(effects)
    }
    pub fn render_journal(&self) -> Result<String> {
        if self.resolution.is_some() {
            return self.render_resolution();
        }
        let header = serde_json::to_string(&Header {
            schema: self.envelope_schema(false)?,
            workspace: self.workspace,
            operation: self.operation,
            target: Target::Recycle,
        })
        .map_err(invalid)?;
        let source = format!(
            "{header}\n{}",
            serde_json::to_string(&self.intent).map_err(invalid)?
        );
        if source.len() > crate::MAX_TRANSACTION_BYTES {
            return Err(dian_core::Error::Limit(crate::MAX_TRANSACTION_BYTES).into());
        }
        Ok(source)
    }
    pub fn parse_journal(source: &str) -> Result<Self> {
        if source.len() > crate::MAX_TRANSACTION_BYTES {
            return Err(dian_core::Error::Limit(crate::MAX_TRANSACTION_BYTES).into());
        }
        let (header, intent) = source
            .split_once('\n')
            .ok_or_else(|| invalid("missing recycle envelope"))?;
        if header.len() > 4096 {
            return Err(dian_core::Error::Limit(4096).into());
        }
        let version: crate::Version = serde_json::from_str(header).map_err(invalid)?;
        if matches!(version.schema, 7 | 9 | 11 | 13 | 15) {
            return Self::parse_resolution(header, intent);
        }
        let header: Header = serde_json::from_str(header).map_err(invalid)?;
        if !matches!(header.schema, 6 | 8 | 10 | 12 | 14) {
            return Err(ProtocolError::Schema(header.schema));
        }
        let tx = Self {
            workspace: header.workspace,
            operation: header.operation,
            intent: serde_json::from_str(intent).map_err(invalid)?,
            resolution: None,
        };
        if header.schema != tx.envelope_schema(false)? {
            return Err(invalid("evidence does not match recycle envelope version"));
        }
        tx.effects()?;
        Ok(tx)
    }
    pub(super) fn envelope_schema(&self, resolution: bool) -> Result<u32> {
        let archive = self.archive()?;
        let multitrack = match &self.intent {
            Intent::Remove { .. } => {
                archive.plan().original().graph().schema >= dian_core::MULTITRACK_GRAPH_SCHEMA
            }
            Intent::Restore { graph_before, .. } => {
                archive.plan().original().graph().schema >= dian_core::MULTITRACK_GRAPH_SCHEMA
                    || GraphState::parse(graph_before)?.graph().schema
                        >= dian_core::MULTITRACK_GRAPH_SCHEMA
            }
        };
        let base = if multitrack {
            14
        } else {
            match archive.plan().target() {
                RecycleTarget::Relation(_) => {
                    return Err(invalid("relation requires shared graph"));
                }
                RecycleTarget::Points(_) => 12,
                RecycleTarget::Point(_) | RecycleTarget::CreatedPoint { .. } => 10,
                RecycleTarget::Occurrence(_) | RecycleTarget::Module(_) => {
                    if self.geometry_evidence().is_some() {
                        8
                    } else {
                        6
                    }
                }
            }
        };
        Ok(base + u32::from(resolution))
    }
    pub fn preflight_inverse_restore_bytes(&self, view: &GraphWorkspace) -> Result<usize> {
        let Intent::Remove { archive, .. } = &self.intent else {
            return Ok(self.render_journal()?.len());
        };
        let archive_value = self.archive()?;
        let effects = self.effects()?;
        let catalog_after = effects
            .iter()
            .find(|e| *e.resource() == RecycleResource::Catalog)
            .and_then(|e| e.proposed())
            .ok_or_else(|| invalid("missing catalog proposal"))?;
        let graph_after = effects
            .iter()
            .find(|e| *e.resource() == RecycleResource::Graph)
            .and_then(|e| e.proposed())
            .ok_or_else(|| invalid("missing graph proposal"))?;
        let content_target = archive_value.plan().impact().content_target;
        let content_path = match content_target {
            Some(module) => Some(
                archive_value
                    .documents()
                    .get(&module)
                    .ok_or(ProtocolError::MissingModule(module))?
                    .path()
                    .as_str()
                    .to_owned(),
            ),
            None => None,
        };
        let mut guards = Vec::new();
        for module in restored_modules(&archive_value) {
            if Some(module) == content_target {
                continue;
            }
            let document = view
                .documents()
                .get(module)
                .ok_or(ProtocolError::MissingModule(module))?;
            guards.push(Guard {
                module,
                path: document.path().as_str().into(),
                source: document.source().into(),
            });
        }
        let inverse = Self {
            workspace: self.workspace,
            operation: OperationId::new(),
            resolution: None,
            intent: Intent::Restore {
                archive: archive.clone(),
                catalog_before: catalog_after.into(),
                graph_before: graph_after.into(),
                placements: Vec::new(),
                guards,
                geometry: None,
                tracks: None,
                canvas_tracks: None,
                content_path,
            },
        };
        inverse.effects()?;
        Ok(inverse.render_journal()?.len())
    }
    /// Virtually construct the next real `Remove` from the current reviewed document snapshot
    /// plus this unresolved batch-points restoration's proposed graph and catalog so preflight
    /// can enforce bilateral budgets without assuming unchanged Markdown for other scopes.
    pub fn prepare_inverse_removal(
        &self,
        view: &GraphWorkspace,
        operation: OperationId,
    ) -> Result<(GraphWorkspace, Self)> {
        if self.resolution.is_some() || !self.is_restoration() {
            return Err(invalid(
                "inverse removal requires an unresolved restoration transaction",
            ));
        }
        view.session().ok_or(ProtocolError::MissingGraph)?;
        let archive = self.archive()?;
        let target = archive.plan().target();
        if !matches!(target, RecycleTarget::Points(_)) {
            return Err(invalid(
                "inverse removal requires a batch points restoration",
            ));
        }
        let effects = self.effects()?;
        let graph_after = effects
            .iter()
            .find(|e| *e.resource() == RecycleResource::Graph)
            .and_then(|e| e.proposed())
            .ok_or_else(|| invalid("missing graph proposal"))?;
        let catalog_after = effects
            .iter()
            .find(|e| *e.resource() == RecycleResource::Catalog)
            .and_then(|e| e.proposed())
            .ok_or_else(|| invalid("missing catalog proposal"))?;
        let session = crate::GraphSession::from_baseline(self.workspace, graph_after.into())?;
        let next_view = GraphWorkspace::new(Some(session.into()), view.documents().clone())?;
        let removal = Self::prepare_removal(&next_view, operation, target, Some(catalog_after))?;
        Ok((next_view, removal))
    }
    pub(super) fn geometry_evidence(&self) -> Option<&str> {
        match &self.intent {
            Intent::Restore { geometry, .. } => geometry.as_deref(),
            _ => None,
        }
    }
}
fn effect(
    resource: RecycleResource,
    expected: Option<String>,
    proposed: Option<String>,
) -> RecycleEffect {
    RecycleEffect {
        resource,
        expected,
        proposed,
    }
}
fn load_catalog(workspace: WorkspaceId, source: Option<&str>) -> Result<TrashCatalog> {
    let catalog = match source {
        Some(source) => TrashCatalog::parse(source)?,
        None => TrashCatalog::empty(workspace),
    };
    if catalog.workspace != workspace {
        return Err(invalid("catalog belongs to another workspace"));
    }
    Ok(catalog)
}
fn restored_modules(archive: &RecycleArchive) -> BTreeSet<ModuleId> {
    let plan = archive.plan();
    let mut required: BTreeSet<_> = plan
        .impact()
        .occurrences
        .iter()
        .map(|id| plan.original().graph().occurrences[id].module)
        .collect();
    // A global module archive can also own previously hidden relations. Guard the
    // surviving endpoints so restoring one module cannot resurrect a deleted peer.
    if matches!(plan.target(), RecycleTarget::Module(_)) {
        required.extend(plan.archived_relations().flat_map(|(_, r)| [r.from, r.to]));
    }
    required
}
fn validate_guards(archive: &RecycleArchive, guards: &[Guard]) -> Result<()> {
    let mut required = restored_modules(archive);
    if let Some(module) = archive.plan().impact().content_target {
        required.remove(&module);
    }
    let mut found = BTreeSet::new();
    for guard in guards {
        DocumentPath::new(&guard.path)?;
        if Document::parse(&guard.source)?.id() != guard.module || !found.insert(guard.module) {
            return Err(invalid("invalid or duplicate content guard"));
        }
    }
    if found != required {
        return Err(invalid("restoration content guards do not match graph"));
    }
    Ok(())
}

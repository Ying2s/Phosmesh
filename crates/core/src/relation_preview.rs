//! Offline rehearsal only. This envelope is deliberately not a Graph or a GraphWritePlan.
pub(crate) mod group;
mod history;
pub use history::{RelationDelta, RelationRemovalReview};

use crate::{
    CanvasId, EdgeId, Error, Graph, GraphEdit, GraphRecyclePlan, GraphState, MAX_GRAPH_BYTES,
    ModuleId, OccurrenceId, RecycleError, RecycleTarget, RelationId, Relationship, Result,
    WorkspaceId, graph_store::unique_map,
};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

const PREVIEW_VERSION: u32 = 1;

/// Ordinary directed relation. The source may no longer exist; never resolve it by title.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SharedRelation {
    pub from: ModuleId,
    pub to: ModuleId,
    pub source: CanvasId,
    #[serde(
        skip_serializing_if = "Option::is_none",
        default,
        deserialize_with = "crate::graph_store::present_field"
    )]
    pub name: Option<String>,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        deserialize_with = "crate::graph_store::present_field"
    )]
    pub preset: Option<crate::RelationPreset>,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Candidate {
    preview_version: u32,
    workspace: WorkspaceId,
    graph: Graph,
    #[serde(deserialize_with = "unique_map")]
    relations: BTreeMap<RelationId, SharedRelation>,
    #[serde(deserialize_with = "unique_map")]
    bindings: BTreeMap<EdgeId, RelationId>,
}

#[derive(Clone, Debug, PartialEq)]
pub struct RelationPreview(Candidate);

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct RelationSummary {
    pub original_schema: u32,
    pub relations: usize,
    pub displays: usize,
    pub hidden: usize,
    pub control_points: usize,
    pub fixed_ends: usize,
}

/// Kept in memory only. Existing recycle records have no place for shared identities.
#[derive(Clone, Debug)]
pub struct OccurrenceRelationArchive {
    workspace: WorkspaceId,
    plan: GraphRecyclePlan,
    bindings: BTreeMap<EdgeId, RelationId>,
}

impl RelationPreview {
    pub fn migrate(workspace: WorkspaceId, state: &GraphState) -> Result<Self> {
        let graph = state.graph();
        let (relations, bindings) = crate::shared_relations::legacy_catalog(graph)?;
        Self::checked(Candidate {
            preview_version: PREVIEW_VERSION,
            workspace,
            graph: graph.clone(),
            relations,
            bindings,
        })
    }

    pub fn parse(workspace: WorkspaceId, source: &str) -> Result<Self> {
        check_budget(source.len())?;
        let raw: Candidate =
            serde_json::from_str(source).map_err(|e| Error::Graph(e.to_string()))?;
        if raw.workspace != workspace {
            return Err(Error::Workspace("foreign relation preview".into()));
        }
        Self::checked(raw)
    }

    fn checked(raw: Candidate) -> Result<Self> {
        if raw.preview_version != PREVIEW_VERSION {
            return Err(Error::Schema(raw.preview_version));
        }
        raw.graph.validate()?;
        if raw.graph.schema >= crate::SHARED_GRAPH_SCHEMA {
            return Err(Error::Schema(raw.graph.schema));
        }
        crate::shared_relations::validate_catalog(&raw.graph, &raw.relations, &raw.bindings)?;
        let preview = Self(raw);
        preview.render()?;
        Ok(preview)
    }

    pub fn render(&self) -> Result<String> {
        let encoded = serde_json::to_string(&self.0).map_err(|e| Error::Graph(e.to_string()))?;
        check_budget(encoded.len())?;
        Ok(encoded)
    }

    pub fn graph(&self) -> &Graph {
        &self.0.graph
    }
    pub fn relations(&self) -> &BTreeMap<RelationId, SharedRelation> {
        &self.0.relations
    }
    pub fn bindings(&self) -> &BTreeMap<EdgeId, RelationId> {
        &self.0.bindings
    }

    pub fn summary(&self) -> RelationSummary {
        let visible: BTreeSet<_> = self.bindings().values().collect();
        RelationSummary {
            original_schema: self.graph().schema,
            relations: self.relations().len(),
            displays: self.bindings().len(),
            hidden: self.relations().len() - visible.len(),
            control_points: self
                .graph()
                .relationship_curves
                .values()
                .map(Vec::len)
                .sum(),
            fixed_ends: self
                .graph()
                .relationship_anchors
                .values()
                .flatten()
                .flatten()
                .count(),
        }
    }

    pub fn rename(&self, id: RelationId, name: Option<String>) -> Result<Self> {
        let mut raw = self.0.clone();
        raw.relations
            .get_mut(&id)
            .ok_or_else(|| Error::Missing(id.to_string()))?
            .name = name;
        Self::checked(raw)
    }

    /// Repeating an identical reference returns the original display and its local geometry.
    pub fn show(&self, id: RelationId, display: Relationship) -> Result<(Self, EdgeId)> {
        let edge = display.id;
        if let Some(occupied) = self.graph().relationships.get(&edge)
            && (occupied != &display || self.bindings()[&edge] != id)
        {
            return Err(Error::Duplicate(edge.to_string()));
        }
        for (key, bound) in self.bindings() {
            let existing = &self.graph().relationships[key];
            if *bound == id && existing.from == display.from && existing.to == display.to {
                return Ok((self.clone(), *key));
            }
        }
        let mut raw = self.0.clone();
        raw.graph.relationships.insert(edge, display);
        raw.bindings.insert(edge, id);
        Ok((Self::checked(raw)?, edge))
    }

    /// An explicit copy gets its own identity and source. It never clones a module or path.
    pub fn copy_to(
        &self,
        original: RelationId,
        new_id: RelationId,
        display: Relationship,
    ) -> Result<Self> {
        if self.relations().contains_key(&new_id) {
            return Err(Error::Duplicate(new_id.to_string()));
        }
        let mut relation = self
            .relations()
            .get(&original)
            .ok_or_else(|| Error::Missing(original.to_string()))?
            .clone();
        relation.source = self.graph().node(display.from)?.canvas;
        let mut raw = self.0.clone();
        raw.relations.insert(new_id, relation);
        if raw.bindings.insert(display.id, new_id).is_some() {
            return Err(Error::Duplicate(display.id.to_string()));
        }
        raw.graph.relationships.insert(display.id, display);
        Self::checked(raw)
    }

    pub fn hide(&self, edge: EdgeId) -> Result<Self> {
        let mut raw = self.0.clone();
        let state = GraphState::new(raw.graph)?.apply(GraphEdit::RemoveRelationship { edge })?;
        raw.graph = state.graph().clone();
        raw.bindings.remove(&edge);
        Self::checked(raw)
    }

    pub fn recycle_occurrence(
        &self,
        occurrence: OccurrenceId,
    ) -> std::result::Result<(Self, OccurrenceRelationArchive), RecycleError> {
        let mut raw = self.0.clone();
        let plan = GraphRecyclePlan::new(
            &GraphState::new(raw.graph)?,
            RecycleTarget::Occurrence(occurrence),
        )?;
        raw.graph = plan.remaining().graph().clone();
        let mut bindings = BTreeMap::new();
        for edge in &plan.impact().relationships {
            let id = raw
                .bindings
                .remove(edge)
                .ok_or_else(|| Error::Missing(edge.to_string()))?;
            bindings.insert(*edge, id);
        }
        let archive = OccurrenceRelationArchive {
            workspace: raw.workspace,
            plan,
            bindings,
        };
        Ok((Self::checked(raw)?, archive))
    }

    pub fn restore_occurrence(
        &self,
        archive: &OccurrenceRelationArchive,
    ) -> std::result::Result<Self, RecycleError> {
        if self.0.workspace != archive.workspace {
            return Err(Error::Workspace("foreign occurrence archive".into()).into());
        }
        let mut raw = self.0.clone();
        let restored = archive
            .plan
            .restore_into(&GraphState::new(raw.graph)?, &BTreeMap::new())?;
        raw.graph = restored.graph().clone();
        raw.bindings.extend(&archive.bindings);
        Ok(Self::checked(raw)?)
    }
}

fn check_budget(bytes: usize) -> Result<()> {
    if bytes > MAX_GRAPH_BYTES {
        return Err(Error::Limit(MAX_GRAPH_BYTES));
    }
    Ok(())
}

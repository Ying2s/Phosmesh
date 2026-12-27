//! Dry-run history merges only records that were part of the reviewed change.
use super::{RelationPreview, SharedRelation};
use crate::{
    CanvasId, EdgeId, Error, GraphDelta, GraphState, RelationId, Result, WorkspaceId,
    graph_delta::{Change, changes, patch},
};
use std::collections::{BTreeMap, BTreeSet};

#[derive(Clone, Debug)]
pub struct RelationDelta {
    workspace: WorkspaceId,
    graph: GraphDelta,
    relations: BTreeMap<RelationId, Change<SharedRelation>>,
    bindings: BTreeMap<EdgeId, Change<RelationId>>,
}

impl RelationDelta {
    pub fn between(before: &RelationPreview, after: &RelationPreview) -> Result<Self> {
        if before.0.workspace != after.0.workspace {
            return Err(Error::Workspace("foreign relation history".into()));
        }
        Ok(Self {
            workspace: before.0.workspace,
            graph: GraphDelta::between(
                &GraphState::new(before.graph().clone())?,
                &GraphState::new(after.graph().clone())?,
            )?,
            relations: changes(before.relations(), after.relations()),
            bindings: changes(before.bindings(), after.bindings()),
        })
    }

    pub fn apply(&self, current: &RelationPreview, reverse: bool) -> Result<RelationPreview> {
        if current.0.workspace != self.workspace {
            return Err(Error::Workspace("foreign relation history".into()));
        }
        let mut raw = current.0.clone();
        patch(&mut raw.relations, &self.relations, reverse)?;
        patch(&mut raw.bindings, &self.bindings, reverse)?;
        let graph = self.graph.apply(&GraphState::new(raw.graph)?, reverse)?;
        raw.graph = graph.graph().clone();
        RelationPreview::checked(raw)
    }
}

/// In-memory evidence for explicit relation removal. Hiding a line never creates this review.
#[derive(Clone, Debug)]
pub struct RelationRemovalReview {
    delta: RelationDelta,
    canvases: BTreeSet<CanvasId>,
}

impl RelationRemovalReview {
    pub fn canvases(&self) -> &BTreeSet<CanvasId> {
        &self.canvases
    }
    pub fn displays(&self) -> usize {
        self.delta.bindings.len()
    }

    pub fn remove(&self, current: &RelationPreview) -> Result<RelationPreview> {
        self.delta.apply(current, false)
    }

    pub fn restore(&self, current: &RelationPreview) -> Result<RelationPreview> {
        self.delta.apply(current, true)
    }
}

impl RelationPreview {
    pub fn review_removal(&self, id: RelationId) -> Result<RelationRemovalReview> {
        let mut raw = self.0.clone();
        raw.relations
            .remove(&id)
            .ok_or_else(|| Error::Missing(id.to_string()))?;
        let mut canvases = BTreeSet::new();
        for (edge, bound) in self.bindings() {
            if *bound != id {
                continue;
            }
            let display = &self.graph().relationships[edge];
            canvases.insert(self.graph().node(display.from)?.canvas);
            raw.bindings.remove(edge);
            raw.graph.relationships.remove(edge);
            raw.graph.relationship_curves.remove(edge);
            raw.graph.relationship_anchors.remove(edge);
        }
        let after = Self::checked(raw)?;
        Ok(RelationRemovalReview {
            canvases,
            delta: RelationDelta::between(self, &after)?,
        })
    }
}

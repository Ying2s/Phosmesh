use crate::{
    EdgeId, Error, Graph, GraphState, RelationId, Relationship, Result, SharedRelation,
    graph::check_label,
};
use std::collections::{BTreeMap, BTreeSet};
pub const SEMANTIC_GRAPH_SCHEMA: u32 = 7;

#[derive(Clone, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RelationPreset {
    Directed,
    Bidirectional,
    Subordinate,
    Opposed,
    Weak,
    Custom(String),
}

pub const SHARED_GRAPH_SCHEMA: u32 = 6;
type Relations = BTreeMap<RelationId, SharedRelation>;
type Bindings = BTreeMap<EdgeId, RelationId>;

pub(crate) fn legacy_catalog(graph: &Graph) -> Result<(Relations, Bindings)> {
    if graph.schema >= SHARED_GRAPH_SCHEMA {
        return Err(Error::Schema(graph.schema));
    }
    let mut relations = BTreeMap::new();
    let mut bindings = BTreeMap::new();
    for edge in graph.relationships.values() {
        let from = graph.node(edge.from)?;
        let to = graph.node(edge.to)?;
        // Reuse the non-nil UUID in a separate namespace, never infer equivalence.
        let id = RelationId::try_from(uuid::Uuid::from(edge.id))?;
        relations.insert(
            id,
            SharedRelation {
                from: from.module,
                to: to.module,
                source: from.canvas,
                name: None,
                preset: None,
            },
        );
        bindings.insert(edge.id, id);
    }
    Ok((relations, bindings))
}

pub(crate) fn validate_catalog(
    graph: &Graph,
    relations: &Relations,
    bindings: &Bindings,
) -> Result<()> {
    if !graph.relationships.keys().eq(bindings.keys()) {
        return Err(Error::Graph(
            "every display needs exactly one binding".into(),
        ));
    }
    for relation in relations.values() {
        if relation.preset.is_some() && graph.schema != SEMANTIC_GRAPH_SCHEMA {
            return Err(Error::Schema(graph.schema));
        }
        if let Some(RelationPreset::Custom(label)) = &relation.preset {
            check_label(label, "invalid custom preset")?;
        }
        if let Some(name) = &relation.name {
            check_label(name, "invalid relation name")?;
        }
    }
    let mut pairs = BTreeSet::new();
    for (edge, id) in bindings {
        let relation = relations
            .get(id)
            .ok_or_else(|| Error::Missing(id.to_string()))?;
        let display = &graph.relationships[edge];
        if graph.node(display.from)?.module != relation.from
            || graph.node(display.to)?.module != relation.to
        {
            return Err(Error::Graph(
                "display does not match directed relation".into(),
            ));
        }
        if !pairs.insert((*id, display.from, display.to)) {
            return Err(Error::Duplicate(edge.to_string()));
        }
    }
    Ok(())
}

impl GraphState {
    pub fn with_relation_presets(&self) -> Result<Self> {
        let mut graph = if self.graph().schema == SHARED_GRAPH_SCHEMA {
            self.graph().clone()
        } else {
            self.with_shared_relations()?.graph().clone()
        };
        graph.schema = SEMANTIC_GRAPH_SCHEMA;
        let upgraded = Self::new(graph)?;
        upgraded.render()?;
        Ok(upgraded)
    }

    /// The existing geometry and track upgrades require independent user choices.
    pub fn with_shared_relations(&self) -> Result<Self> {
        let mut graph = self.graph().clone();
        if graph.schema < crate::MULTITRACK_GRAPH_SCHEMA {
            return Err(Error::Schema(graph.schema));
        }
        (graph.shared_relations, graph.relation_bindings) = legacy_catalog(&graph)?;
        graph.schema = SHARED_GRAPH_SCHEMA;
        let next = Self::new(graph)?;
        next.render()?;
        Ok(next)
    }
}

impl Graph {
    pub fn relation_modules(&self) -> impl Iterator<Item = crate::ModuleId> + '_ {
        self.shared_relations.values().flat_map(|r| [r.from, r.to])
    }
    pub(crate) fn validate_shared_relations(&self) -> Result<()> {
        if self.schema >= SHARED_GRAPH_SCHEMA {
            validate_catalog(self, &self.shared_relations, &self.relation_bindings)
        } else if self.shared_relations.is_empty() && self.relation_bindings.is_empty() {
            Ok(())
        } else {
            Err(Error::Schema(self.schema))
        }
    }

    pub(crate) fn bind_new_relation(&mut self, edge: &Relationship) -> Result<()> {
        let id = RelationId::try_from(uuid::Uuid::from(edge.id))?;
        let from = self.node(edge.from)?;
        let relation = SharedRelation {
            from: from.module,
            to: self.node(edge.to)?.module,
            source: from.canvas,
            name: None,
            preset: None,
        };
        if self.shared_relations.insert(id, relation).is_some() {
            return Err(Error::Duplicate(id.to_string()));
        }
        self.relation_bindings.insert(edge.id, id);
        Ok(())
    }
}

impl Graph {
    pub(crate) fn binding(&self, edge: EdgeId) -> Result<RelationId> {
        self.relation_bindings
            .get(&edge)
            .copied()
            .ok_or_else(|| Error::Missing(edge.to_string()))
    }

    pub(crate) fn show_relation(
        &mut self,
        relation: RelationId,
        display: Relationship,
    ) -> Result<()> {
        if !self.shared_relations.contains_key(&relation) {
            return Err(Error::Missing(relation.to_string()));
        }
        if let Some(old) = self.relationships.get(&display.id)
            && (old != &display || self.binding(display.id)? != relation)
        {
            return Err(Error::Duplicate(display.id.to_string()));
        }
        if self.relationships.values().any(|e| {
            e.from == display.from
                && e.to == display.to
                && self.relation_bindings[&e.id] == relation
        }) {
            return Ok(());
        }
        self.relation_bindings.insert(display.id, relation);
        self.relationships.insert(display.id, display);
        Ok(())
    }

    pub(crate) fn reconnect_relation(&mut self, display: Relationship) -> Result<()> {
        let id = self.binding(display.id)?;
        let old = &self.relationships[&display.id];
        let from = self.node(display.from)?;
        let to = self.node(display.to)?;
        if self.node(old.from)?.canvas != from.canvas {
            return Err(Error::Graph(
                "cannot redirect a display across canvases".into(),
            ));
        }
        let modules = (from.module, to.module);
        let current = &self.shared_relations[&id];
        if modules != (current.from, current.to) {
            if self
                .relation_bindings
                .values()
                .filter(|value| **value == id)
                .count()
                != 1
            {
                return Err(Error::Graph(
                    "shared relation needs compatible endpoints on every canvas".into(),
                ));
            }
            let relation = self
                .shared_relations
                .get_mut(&id)
                .ok_or_else(|| Error::Missing(id.to_string()))?;
            (relation.from, relation.to) = modules;
        }
        let reverse = old.from == display.to && old.to == display.from;
        if let Some(anchors) = self.relationship_anchors.get_mut(&display.id) {
            if reverse {
                anchors.swap(0, 1);
            } else {
                if old.from != display.from {
                    anchors[0] = None;
                }
                if old.to != display.to {
                    anchors[1] = None;
                }
            }
            if *anchors == [None, None] {
                self.relationship_anchors.remove(&display.id);
            }
        }
        if reverse && let Some(points) = self.relationship_curves.get_mut(&display.id) {
            points.reverse();
            for point in points {
                point.ratio = 1.0 - point.ratio;
                point.perpendicular_offset = -point.perpendicular_offset;
            }
        }
        self.relationships.insert(display.id, display);
        Ok(())
    }
}

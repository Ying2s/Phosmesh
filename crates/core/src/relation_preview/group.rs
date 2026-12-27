use super::RelationPreview;
use crate::{
    CanvasId, EdgeId, Error, Narrative, NodeLayout, OccurrenceId, Relationship, Result,
    graph_geometry::check_node_coordinates,
};
use std::collections::{BTreeMap, BTreeSet};

impl RelationPreview {
    /// Rehearse one group placement using an explicit old-to-new occurrence mapping.
    /// Layout proposals come from the caller. No timeline constraints are silently dropped.
    pub fn reference_group(
        &self,
        destination: CanvasId,
        placements: &BTreeMap<OccurrenceId, NodeLayout>,
    ) -> Result<Self> {
        let mut raw = self.0.clone();
        place_group(
            self.graph(),
            self.bindings(),
            &mut raw.graph,
            &mut raw.bindings,
            destination,
            placements,
        )?;
        Self::checked(raw)
    }
}

use crate::{Graph, RelationId};

pub(crate) fn place_group(
    original: &Graph,
    bindings: &BTreeMap<EdgeId, RelationId>,
    graph: &mut Graph,
    output: &mut BTreeMap<EdgeId, RelationId>,
    destination: CanvasId,
    placements: &BTreeMap<OccurrenceId, NodeLayout>,
) -> Result<()> {
    let first = placements
        .keys()
        .next()
        .ok_or_else(|| Error::Graph("empty selection".into()))?;
    let source = original.node(*first)?.canvas;
    for canvas in [source, destination] {
        let board = original
            .canvases
            .get(&canvas)
            .ok_or_else(|| Error::Missing(canvas.to_string()))?;
        if board.narrative != Narrative::Mindmap {
            return Err(Error::Graph(
                "timeline references require an explicit track and date plan".into(),
            ));
        }
    }

    let mut targets = BTreeSet::new();
    for (source_id, target) in placements {
        let mut node = original.node(*source_id)?.clone();
        if node.canvas != source {
            return Err(Error::Graph("selection spans multiple canvases".into()));
        }
        let id = target.occurrence;
        if placements.contains_key(&id) || !targets.insert(id) {
            return Err(Error::Duplicate(id.to_string()));
        }
        check_node_coordinates(target.x, target.y)?;
        node.id = id;
        node.canvas = destination;
        node.parent = node
            .parent
            .and_then(|parent| placements.get(&parent).map(|p| p.occurrence));
        node.x = target.x;
        node.y = target.y;
        node.pinned = target.pinned;
        node.collapsed = false;
        node.hide_subcanvas = false;
        if graph
            .occurrences
            .get(&id)
            .is_some_and(|existing| existing != &node)
        {
            return Err(Error::Duplicate(id.to_string()));
        }
        graph.occurrences.insert(id, node);
    }
    let mut bound = BTreeSet::new();
    for (key, edge) in &original.relationships {
        bound.insert((bindings[key], edge.from, edge.to));
    }
    for (key, edge) in &original.relationships {
        let (Some(from), Some(to)) = (placements.get(&edge.from), placements.get(&edge.to)) else {
            continue;
        };
        let relation = bindings[key];
        if !bound.insert((relation, from.occurrence, to.occurrence)) {
            continue;
        }
        let id = EdgeId::new();
        if output.insert(id, relation).is_some() {
            return Err(Error::Duplicate(id.to_string()));
        }
        graph.relationships.insert(
            id,
            Relationship {
                id,
                from: from.occurrence,
                to: to.occurrence,
            },
        );
    }
    Ok(())
}

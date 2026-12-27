use crate::{
    Canvas, CanvasId, Graph, GraphState, Occurrence, OccurrenceId, Relationship, Result, Track,
    TrackId,
};
use serde::Serialize;
use std::collections::{BTreeMap, BTreeSet};

#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct VisibleNode {
    pub occurrence: Occurrence,
    pub hidden_descendants: usize,
    /// Kept even when its entrance is hidden, so details can still navigate to it.
    pub subcanvas: Option<CanvasId>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub derived_track: Option<TrackId>,
}
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct CanvasView {
    pub canvas: Canvas,
    pub breadcrumbs: Vec<CanvasId>,
    pub nodes: Vec<VisibleNode>,
    pub parents: Vec<(OccurrenceId, OccurrenceId)>,
    pub relationships: Vec<Relationship>,
    pub timechain: Vec<(OccurrenceId, OccurrenceId)>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub tracks: Vec<Track>,
    #[serde(skip_serializing_if = "BTreeMap::is_empty")]
    pub relationship_anchors: BTreeMap<crate::EdgeId, crate::EdgeAnchors>,
    #[serde(skip_serializing_if = "BTreeMap::is_empty")]
    pub relationship_curves: BTreeMap<crate::EdgeId, Vec<crate::CurvePoint>>,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub free_lines: Vec<crate::FreeLine>,
}
impl GraphState {
    /// Read-only projection: expand the target's ancestor chain without changing graph facts.
    pub fn focused_view(
        &self,
        occurrence: OccurrenceId,
        module: crate::ModuleId,
    ) -> Result<CanvasView> {
        let node = self.graph().node(occurrence)?;
        if node.module != module {
            return Err(crate::Error::Graph(
                "located occurrence now refers to a different module".into(),
            ));
        }
        let mut expanded = BTreeSet::new();
        let mut at = node.parent;
        while let Some(id) = at {
            expanded.insert(id);
            at = self.graph().node(id)?.parent;
        }
        self.project_canvas(node.canvas, &expanded)
    }
    pub fn canvas_view(&self, canvas: CanvasId) -> Result<CanvasView> {
        self.project_canvas(canvas, &BTreeSet::new())
    }
    fn project_canvas(
        &self,
        canvas: CanvasId,
        expanded: &BTreeSet<OccurrenceId>,
    ) -> Result<CanvasView> {
        let graph = self.graph();
        let target = graph
            .canvases
            .get(&canvas)
            .ok_or_else(|| crate::Error::Missing(canvas.to_string()))?;
        let mut breadcrumbs = vec![canvas];
        let mut at = target;
        while let Some(owner) = at.owner {
            let parent = graph.node(owner)?.canvas;
            breadcrumbs.push(parent);
            at = graph
                .canvases
                .get(&parent)
                .ok_or_else(|| crate::Error::Missing(parent.to_string()))?;
        }
        breadcrumbs.reverse();
        let multitrack_timeline = graph.schema >= crate::MULTITRACK_GRAPH_SCHEMA
            && target.narrative == crate::Narrative::Timeline;
        let mut nodes = visible_nodes(graph, canvas, expanded, multitrack_timeline);
        let visible: BTreeSet<_> = nodes.iter().map(|node| node.occurrence.id).collect();
        nodes.sort_by_key(|n| {
            if multitrack_timeline {
                let is_free = n.occurrence.parent.is_some();
                (
                    is_free,
                    n.derived_track,
                    if is_free {
                        None
                    } else {
                        n.occurrence.date.clone()
                    },
                    if is_free { 0 } else { n.occurrence.order },
                    n.occurrence.id,
                )
            } else {
                (
                    false,
                    None,
                    n.occurrence.date.clone(),
                    n.occurrence.order,
                    n.occurrence.id,
                )
            }
        });
        let mut tracks: Vec<_> = graph
            .tracks
            .values()
            .filter(|t| t.canvas == canvas)
            .cloned()
            .collect();
        tracks.sort_by(|a, b| {
            a.position
                .total_cmp(&b.position)
                .then_with(|| a.id.cmp(&b.id))
        });
        let relationships: Vec<_> = graph
            .relationships
            .values()
            .filter(|e| visible.contains(&e.from) && visible.contains(&e.to))
            .cloned()
            .collect();
        let relationship_anchors = relationships
            .iter()
            .filter_map(|edge| {
                graph
                    .relationship_anchors
                    .get(&edge.id)
                    .map(|pair| (edge.id, *pair))
            })
            .collect();
        let relationship_curves = relationships
            .iter()
            .filter_map(|edge| {
                graph
                    .relationship_curves
                    .get(&edge.id)
                    .map(|points| (edge.id, points.clone()))
            })
            .collect();
        Ok(CanvasView {
            canvas: target.clone(),
            breadcrumbs,
            parents: nodes
                .iter()
                .filter_map(|n| n.occurrence.parent.map(|p| (p, n.occurrence.id)))
                .collect(),
            nodes,
            relationships,
            relationship_anchors,
            relationship_curves,
            free_lines: graph
                .free_lines
                .values()
                .filter(|line| line.canvas == canvas)
                .copied()
                .collect(),
            // Valid timelines exclude free children from timechain. Mindmaps have no dated events
            // or automatic timechain.
            timechain: graph.timechain(canvas),
            tracks,
        })
    }
}

fn visible_nodes(
    graph: &Graph,
    canvas: CanvasId,
    expanded: &BTreeSet<OccurrenceId>,
    multitrack_timeline: bool,
) -> Vec<VisibleNode> {
    let subcanvases: BTreeMap<_, _> = graph
        .canvases
        .values()
        .filter_map(|c| c.owner.map(|owner| (owner, c.id)))
        .collect();
    let mut children = BTreeMap::<_, Vec<_>>::new();
    let mut pending = Vec::new();
    for node in graph
        .occurrences
        .values()
        .filter(|node| node.canvas == canvas)
    {
        if let Some(parent) = node.parent {
            children.entry(parent).or_default().push(node);
        } else {
            pending.push((node, None::<usize>, None));
        }
    }
    let mut nodes = Vec::<VisibleNode>::new();
    // GraphState has already checked that the parent forest is acyclic and canvas-local.
    while let Some((node, hidden_by, inherited_track)) = pending.pop() {
        let track = node.track.or(inherited_track);
        let hidden_by = if let Some(index) = hidden_by {
            nodes[index].hidden_descendants += 1;
            Some(index)
        } else {
            let index = nodes.len();
            let mut occurrence = node.clone();
            occurrence.collapsed &= !expanded.contains(&node.id);
            let hides_children = occurrence.collapsed;
            nodes.push(VisibleNode {
                occurrence,
                hidden_descendants: 0,
                subcanvas: subcanvases.get(&node.id).copied(),
                derived_track: if multitrack_timeline { track } else { None },
            });
            hides_children.then_some(index)
        };
        if let Some(children) = children.get(&node.id) {
            pending.extend(children.iter().map(|&child| (child, hidden_by, track)));
        }
    }
    nodes
}

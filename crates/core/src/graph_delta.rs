//! Guarded record deltas: inverse edits merge changed records, never replace an old whole graph.
use crate::{
    Canvas, CanvasId, EdgeId, Error, GraphState, Occurrence, OccurrenceId, Relationship, Result,
    Tag, TagId, Track, TrackId,
};
use serde::Serialize;
use std::collections::{BTreeMap, BTreeSet};

#[derive(Clone, Debug, PartialEq, Serialize)]
pub(crate) struct Change<V> {
    before: Option<V>,
    after: Option<V>,
}
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct GraphDelta {
    schema: u32,
    canvases: BTreeMap<CanvasId, Change<Canvas>>,
    occurrences: BTreeMap<OccurrenceId, Change<Occurrence>>,
    relationships: BTreeMap<EdgeId, Change<Relationship>>,
    tags: BTreeMap<TagId, Change<Tag>>,
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    tracks: BTreeMap<TrackId, Change<Track>>,
    #[serde(skip_serializing_if = "BTreeMap::is_empty")]
    shared_relations: BTreeMap<crate::RelationId, Change<crate::SharedRelation>>,
    #[serde(skip_serializing_if = "BTreeMap::is_empty")]
    relation_bindings: BTreeMap<EdgeId, Change<crate::RelationId>>,
    #[serde(skip_serializing_if = "BTreeMap::is_empty")]
    relationship_anchors: BTreeMap<EdgeId, Change<crate::EdgeAnchors>>,
    #[serde(skip_serializing_if = "BTreeMap::is_empty")]
    relationship_curves: BTreeMap<EdgeId, Change<Vec<crate::CurvePoint>>>,
    #[serde(skip_serializing_if = "BTreeMap::is_empty")]
    free_lines: BTreeMap<crate::FreeLineId, Change<crate::FreeLine>>,
}
impl GraphDelta {
    pub fn between(before: &GraphState, after: &GraphState) -> Result<Self> {
        if before.graph().schema != after.graph().schema {
            return Err(Error::Graph(
                "history cannot reverse a format migration".into(),
            ));
        }
        before.render()?;
        after.render()?;
        let a = before.graph();
        let b = after.graph();
        Ok(Self {
            schema: a.schema,
            canvases: changes(&a.canvases, &b.canvases),
            occurrences: changes(&a.occurrences, &b.occurrences),
            relationships: changes(&a.relationships, &b.relationships),
            tags: changes(&a.tags, &b.tags),
            tracks: changes(&a.tracks, &b.tracks),
            shared_relations: changes(&a.shared_relations, &b.shared_relations),
            relation_bindings: changes(&a.relation_bindings, &b.relation_bindings),
            relationship_anchors: changes(&a.relationship_anchors, &b.relationship_anchors),
            relationship_curves: changes(&a.relationship_curves, &b.relationship_curves),
            free_lines: changes(&a.free_lines, &b.free_lines),
        })
    }
    pub fn added_occurrence(&self) -> Option<OccurrenceId> {
        if !self.canvases.is_empty()
            || !self.relationships.is_empty()
            || !self.tags.is_empty()
            || !self.tracks.is_empty()
            || !self.shared_relations.is_empty()
            || !self.relation_bindings.is_empty()
            || !self.relationship_anchors.is_empty()
            || !self.relationship_curves.is_empty()
            || !self.free_lines.is_empty()
            || self.occurrences.len() != 1
        {
            return None;
        }
        self.occurrences.iter().find_map(|(id, change)| {
            (change.before.is_none() && change.after.is_some()).then_some(*id)
        })
    }
    /// Matches a quick-create transaction that inserted one occurrence and optionally shifted
    /// existing neighbors via local collision avoidance, with zero removals or structural changes.
    pub fn single_added_occurrence(&self) -> Option<(OccurrenceId, Self)> {
        if !self.canvases.is_empty()
            || !self.relationships.is_empty()
            || !self.tags.is_empty()
            || !self.tracks.is_empty()
            || !self.shared_relations.is_empty()
            || !self.relation_bindings.is_empty()
            || !self.relationship_anchors.is_empty()
            || !self.relationship_curves.is_empty()
            || !self.free_lines.is_empty()
        {
            return None;
        }
        let mut added = None;
        let mut companion = BTreeMap::new();
        for (id, change) in &self.occurrences {
            match (&change.before, &change.after) {
                (None, Some(_)) if added.is_none() => added = Some(*id),
                (Some(_), Some(_)) => {
                    companion.insert(*id, change.clone());
                }
                _ => return None,
            }
        }
        added.map(|id| {
            (
                id,
                Self {
                    schema: self.schema,
                    canvases: BTreeMap::new(),
                    occurrences: companion,
                    relationships: BTreeMap::new(),
                    tags: BTreeMap::new(),
                    tracks: BTreeMap::new(),
                    shared_relations: BTreeMap::new(),
                    relation_bindings: BTreeMap::new(),
                    relationship_anchors: BTreeMap::new(),
                    relationship_curves: BTreeMap::new(),
                    free_lines: BTreeMap::new(),
                },
            )
        })
    }
    pub fn is_empty(&self) -> bool {
        self.canvases.is_empty()
            && self.occurrences.is_empty()
            && self.relationships.is_empty()
            && self.tags.is_empty()
            && self.tracks.is_empty()
            && self.shared_relations.is_empty()
            && self.relation_bindings.is_empty()
            && self.relationship_anchors.is_empty()
            && self.relationship_curves.is_empty()
            && self.free_lines.is_empty()
    }
    pub fn evidence_bytes(&self) -> Result<usize> {
        serde_json::to_vec(self)
            .map(|v| v.len())
            .map_err(|e| Error::Graph(e.to_string()))
    }
    pub fn apply(&self, current: &GraphState, reverse: bool) -> Result<GraphState> {
        if current.graph().schema != self.schema {
            return Err(Error::Graph("history graph version changed".into()));
        }
        let mut graph = current.graph().clone();
        patch(&mut graph.canvases, &self.canvases, reverse)?;
        patch(&mut graph.occurrences, &self.occurrences, reverse)?;
        patch(&mut graph.shared_relations, &self.shared_relations, reverse)?;
        patch(
            &mut graph.relation_bindings,
            &self.relation_bindings,
            reverse,
        )?;
        patch(&mut graph.relationships, &self.relationships, reverse)?;
        patch(&mut graph.tags, &self.tags, reverse)?;
        patch(&mut graph.tracks, &self.tracks, reverse)?;
        patch(
            &mut graph.relationship_curves,
            &self.relationship_curves,
            reverse,
        )?;
        patch(
            &mut graph.relationship_anchors,
            &self.relationship_anchors,
            reverse,
        )?;
        patch(&mut graph.free_lines, &self.free_lines, reverse)?;
        GraphState::new(graph)
    }
}
pub(crate) fn changes<K: Ord + Copy, V: Clone + PartialEq>(
    before: &BTreeMap<K, V>,
    after: &BTreeMap<K, V>,
) -> BTreeMap<K, Change<V>> {
    before
        .keys()
        .chain(after.keys())
        .copied()
        .collect::<BTreeSet<_>>()
        .into_iter()
        .filter_map(|id| {
            let a = before.get(&id);
            let b = after.get(&id);
            (a != b).then(|| {
                (
                    id,
                    Change {
                        before: a.cloned(),
                        after: b.cloned(),
                    },
                )
            })
        })
        .collect()
}
pub(crate) fn patch<K: Ord + std::fmt::Display + Copy, V: Clone + PartialEq>(
    current: &mut BTreeMap<K, V>,
    changes: &BTreeMap<K, Change<V>>,
    reverse: bool,
) -> Result<()> {
    for (id, change) in changes {
        let (expected, proposed) = if reverse {
            (&change.after, &change.before)
        } else {
            (&change.before, &change.after)
        };
        if current.get(id) != expected.as_ref() {
            return Err(Error::Graph(format!("history target changed: {id}")));
        }
        match proposed {
            Some(value) => {
                current.insert(*id, value.clone());
            }
            None => {
                current.remove(id);
            }
        }
    }
    Ok(())
}

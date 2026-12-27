/* Behavior Contract:
Capability: structural graph validation; owner: dian-core; priority: P0.
Given a valid graph, validation accepts it; parent and nested-canvas cycles are rejected.
Observable outcome: typed failure without mutating any graph facts.
Excludes: rendering, filesystem and Android lifecycle.
Protocol: docs/protocols/graph-operations.md.
*/
#[cfg(test)]
mod tests {
    use dian_core::*;
    use std::error::Error;

    fn fixture() -> (Graph, CanvasId, OccurrenceId, OccurrenceId) {
        let mut graph = Graph::default();
        let canvas = CanvasId::new();
        graph.canvases.insert(
            canvas,
            Canvas {
                id: canvas,
                title: "学习".into(),
                narrative: Narrative::Mindmap,
                owner: None,
                direction: None,
            },
        );
        let a = OccurrenceId::new();
        let b = OccurrenceId::new();
        for id in [a, b] {
            graph.occurrences.insert(
                id,
                Occurrence {
                    id,
                    module: ModuleId::new(),
                    canvas,
                    parent: None,
                    x: 0.0,
                    y: 0.0,
                    pinned: false,
                    collapsed: false,
                    hide_subcanvas: false,
                    date: None,
                    segment: None,
                    order: 0,
                    shape: None,
                    width: None,
                    height: None,
                    track: None,
                    schedule: None,
                },
            );
        }
        (graph, canvas, a, b)
    }
    #[test]
    fn valid_tree_accepts_cross_links() -> std::result::Result<(), Box<dyn Error>> {
        let (mut graph, _, a, b) = fixture();
        graph.occurrences.get_mut(&b).ok_or("missing b")?.parent = Some(a);
        let id = EdgeId::new();
        graph
            .relationships
            .insert(id, Relationship { id, from: b, to: a });
        graph.validate()?;
        Ok(())
    }
    #[test]
    fn parent_cycle_is_rejected() -> std::result::Result<(), Box<dyn Error>> {
        let (mut graph, _, a, b) = fixture();
        graph.occurrences.get_mut(&a).ok_or("missing a")?.parent = Some(b);
        graph.occurrences.get_mut(&b).ok_or("missing b")?.parent = Some(a);
        assert!(matches!(graph.validate(), Err(dian_core::Error::Graph(_))));
        Ok(())
    }
    #[test]
    fn child_canvas_cannot_contain_its_own_owner() -> std::result::Result<(), Box<dyn Error>> {
        let (mut graph, canvas, a, _) = fixture();
        graph
            .canvases
            .get_mut(&canvas)
            .ok_or("missing canvas")?
            .owner = Some(a);
        assert!(matches!(graph.validate(), Err(dian_core::Error::Graph(_))));
        Ok(())
    }
}

use crate::{
    CanvasId, Error, EventDate, Graph, MULTITRACK_GRAPH_SCHEMA, Narrative, Occurrence,
    OccurrenceId, Result, ScheduleStatus, SegmentId, TimelineDirection, Track, TrackId,
};

fn ordered_track(
    graph: &Graph,
    canvas: CanvasId,
    track: Option<TrackId>,
) -> Result<Vec<&Occurrence>> {
    let target = graph
        .canvases
        .get(&canvas)
        .ok_or_else(|| Error::Missing(canvas.to_string()))?;
    if target.narrative != Narrative::Timeline {
        return Err(Error::Graph("operation requires a timeline".into()));
    }
    let mut nodes: Vec<_> = if graph.schema >= MULTITRACK_GRAPH_SCHEMA {
        let Some(track_id) = track else {
            return Err(Error::Graph("multitrack operation requires a track".into()));
        };
        if graph.track(track_id)?.canvas != canvas {
            return Err(Error::Graph("track belongs to another canvas".into()));
        }
        graph
            .occurrences
            .values()
            .filter(|n| n.canvas == canvas && n.parent.is_none() && n.track == Some(track_id))
            .collect()
    } else {
        if track.is_some() {
            return Err(Error::Graph("track requires graph schema 3".into()));
        }
        graph
            .occurrences
            .values()
            .filter(|n| n.canvas == canvas)
            .collect()
    };
    nodes.sort_by_key(|n| (&n.date, n.order, n.id));
    Ok(nodes)
}

pub(crate) fn insert_timeline(graph: &mut Graph, mut node: Occurrence) -> Result<()> {
    if graph.occurrences.contains_key(&node.id) {
        return Err(Error::Duplicate(node.id.to_string()));
    }
    if node.segment.is_some() {
        return Err(Error::Graph(
            "new timeline event infers its segment; caller must omit it".into(),
        ));
    }
    if graph.schema >= MULTITRACK_GRAPH_SCHEMA && node.parent.is_some() {
        return Err(Error::Graph(
            "use AddFreeChild for timeline free children".into(),
        ));
    }
    let nodes = ordered_track(graph, node.canvas, node.track)?;
    // Insertion inherits the chronological predecessor's segment on the same track, or the first
    // segment before all existing events. Equal date/order joins the latest matching segment,
    // independently of a newly generated UUID. Final GraphState validation rejects missing
    // dates and tree parents before any candidate state can be published.
    node.segment = nodes
        .iter()
        .rev()
        .find(|n| (&n.date, n.order) <= (&node.date, node.order))
        .or_else(|| nodes.first())
        .and_then(|n| n.segment)
        .or_else(|| Some(SegmentId::new()));
    graph.occurrences.insert(node.id, node);
    Ok(())
}

pub(crate) fn create_track_with_event(
    graph: &mut Graph,
    track: Track,
    mut event: Occurrence,
) -> Result<()> {
    if graph.schema < MULTITRACK_GRAPH_SCHEMA {
        return Err(Error::Graph("tracks require graph schema 3".into()));
    }
    if graph.tracks.contains_key(&track.id) {
        return Err(Error::Duplicate(track.id.to_string()));
    }
    if graph.occurrences.contains_key(&event.id) {
        return Err(Error::Duplicate(event.id.to_string()));
    }
    let canvas = graph
        .canvases
        .get(&track.canvas)
        .ok_or_else(|| Error::Missing(track.canvas.to_string()))?;
    if canvas.narrative != Narrative::Timeline {
        return Err(Error::Graph("track requires a timeline canvas".into()));
    }
    if event.canvas != track.canvas || event.track != Some(track.id) {
        return Err(Error::Graph(
            "first track event must belong to the created track and canvas".into(),
        ));
    }
    if event.parent.is_some() {
        return Err(Error::Graph(
            "first track event cannot have a parent".into(),
        ));
    }
    if event.segment.is_some() {
        return Err(Error::Graph(
            "first track event infers its segment; caller must omit it".into(),
        ));
    }
    crate::graph_geometry::check_node_coordinates(track.position, 0.0)?;
    crate::graph_geometry::check_node_coordinates(event.x, event.y)?;
    event.segment = Some(SegmentId::new());
    graph.tracks.insert(track.id, track);
    graph.occurrences.insert(event.id, event);
    Ok(())
}

pub(crate) fn add_free_child(graph: &mut Graph, node: Occurrence) -> Result<()> {
    if graph.schema < MULTITRACK_GRAPH_SCHEMA {
        return Err(Error::Graph(
            "timeline free children require graph schema 3".into(),
        ));
    }
    if graph.occurrences.contains_key(&node.id) {
        return Err(Error::Duplicate(node.id.to_string()));
    }
    let canvas = graph
        .canvases
        .get(&node.canvas)
        .ok_or_else(|| Error::Missing(node.canvas.to_string()))?;
    if canvas.narrative != Narrative::Timeline {
        return Err(Error::Graph("free child requires a timeline canvas".into()));
    }
    let Some(parent_id) = node.parent else {
        return Err(Error::Graph("free child requires a parent".into()));
    };
    if graph.node(parent_id)?.canvas != node.canvas {
        return Err(Error::Graph("parent belongs to another canvas".into()));
    }
    if node.track.is_some() || node.segment.is_some() {
        return Err(Error::Graph(
            "timeline free child derives track from ancestor and has no segment".into(),
        ));
    }
    crate::graph_geometry::check_node_coordinates(node.x, node.y)?;
    graph.occurrences.insert(node.id, node);
    Ok(())
}

pub(crate) fn set_event(
    graph: &mut Graph,
    id: OccurrenceId,
    date: EventDate,
    order: u64,
) -> Result<()> {
    let existing = graph.node(id)?;
    let canvas = existing.canvas;
    let track = existing.track;
    if graph.schema >= MULTITRACK_GRAPH_SCHEMA && existing.parent.is_some() {
        return Err(Error::Graph(
            "free child does not participate in timeline main-axis ordering".into(),
        ));
    }
    ordered_track(graph, canvas, track)?;
    let node = graph
        .occurrences
        .get_mut(&id)
        .ok_or_else(|| Error::Missing(id.to_string()))?;
    node.date = Some(date);
    node.order = order;
    Ok(())
}

pub(crate) fn set_event_date(graph: &mut Graph, id: OccurrenceId, date: EventDate) -> Result<()> {
    let existing = graph.node(id)?;
    if graph.schema >= MULTITRACK_GRAPH_SCHEMA && existing.parent.is_some() {
        return Err(Error::Graph(
            "use SetFreeChildDate for timeline free children".into(),
        ));
    }
    let canvas = existing.canvas;
    let track = existing.track;
    let group: Vec<_> = ordered_track(graph, canvas, track)?
        .into_iter()
        .filter(|n| n.id != id && n.date.as_ref() == Some(&date))
        .map(|n| n.id)
        .collect();
    if graph.node(id)?.date.as_ref() == Some(&date) {
        return Ok(());
    }
    let next_order = match group.last().copied() {
        None => 0,
        Some(last) => match graph.node(last)?.order.checked_add(1) {
            Some(next) => next,
            None => {
                for (index, member) in group.iter().enumerate() {
                    let item = graph
                        .occurrences
                        .get_mut(member)
                        .ok_or_else(|| Error::Missing(member.to_string()))?;
                    item.order = u64::try_from(index)
                        .map_err(|_| Error::Graph("timeline group exceeds u64 order".into()))?;
                }
                u64::try_from(group.len())
                    .map_err(|_| Error::Graph("timeline group exceeds u64 order".into()))?
            }
        },
    };
    let node = graph
        .occurrences
        .get_mut(&id)
        .ok_or_else(|| Error::Missing(id.to_string()))?;
    node.date = Some(date);
    node.order = next_order;
    Ok(())
}

pub(crate) fn set_free_child_date(
    graph: &mut Graph,
    id: OccurrenceId,
    date: Option<EventDate>,
) -> Result<()> {
    if graph.schema < MULTITRACK_GRAPH_SCHEMA {
        return Err(Error::Graph(
            "timeline free children require graph schema 3".into(),
        ));
    }
    let existing = graph.node(id)?;
    let canvas = graph
        .canvases
        .get(&existing.canvas)
        .ok_or_else(|| Error::Missing(existing.canvas.to_string()))?;
    if canvas.narrative != Narrative::Timeline || existing.parent.is_none() {
        return Err(Error::Graph(
            "operation requires a timeline free child".into(),
        ));
    }
    let node = graph
        .occurrences
        .get_mut(&id)
        .ok_or_else(|| Error::Missing(id.to_string()))?;
    node.date = date;
    Ok(())
}

pub(crate) fn reorder_timeline_group(
    graph: &mut Graph,
    canvas: CanvasId,
    track: Option<TrackId>,
    date: &EventDate,
    occurrences: &[OccurrenceId],
) -> Result<()> {
    let expected: std::collections::BTreeSet<_> = ordered_track(graph, canvas, track)?
        .into_iter()
        .filter(|n| n.date.as_ref() == Some(date))
        .map(|n| n.id)
        .collect();
    if expected.is_empty() {
        return Err(Error::Graph("timeline reorder group is empty".into()));
    }
    let mut seen = std::collections::BTreeSet::new();
    for id in occurrences {
        if !seen.insert(*id) {
            return Err(Error::Duplicate(id.to_string()));
        }
        if !expected.contains(id) {
            return Err(Error::Graph(
                "timeline reorder requires the same date and time group".into(),
            ));
        }
    }
    if seen.len() != expected.len() {
        return Err(Error::Graph(
            "timeline reorder must include every event in the group".into(),
        ));
    }
    for (index, id) in occurrences.iter().enumerate() {
        let node = graph
            .occurrences
            .get_mut(id)
            .ok_or_else(|| Error::Missing(id.to_string()))?;
        node.order = u64::try_from(index)
            .map_err(|_| Error::Graph("timeline group exceeds u64 order".into()))?;
    }
    Ok(())
}

pub(crate) fn split_timeline(
    graph: &mut Graph,
    from: OccurrenceId,
    to: OccurrenceId,
    segment: SegmentId,
) -> Result<()> {
    let from_node = graph.node(from)?;
    let to_node = graph.node(to)?;
    if from_node.parent.is_some() || to_node.parent.is_some() {
        return Err(Error::Graph(
            "free children cannot join or split a timechain".into(),
        ));
    }
    let canvas = from_node.canvas;
    let track = to_node.track;
    let nodes = ordered_track(graph, canvas, track)?;
    if !graph.timechain(canvas).contains(&(from, to)) {
        return Err(Error::Graph(
            "cut requires adjacent events in one timechain".into(),
        ));
    }
    if graph
        .occurrences
        .values()
        .any(|n| n.segment == Some(segment))
    {
        return Err(Error::Duplicate(segment.to_string()));
    }
    let old = graph.node(to)?.segment;
    let suffix: Vec<_> = nodes
        .iter()
        .skip_while(|n| n.id != to)
        .filter(|n| n.segment == old)
        .map(|n| n.id)
        .collect();
    for id in suffix {
        graph
            .occurrences
            .get_mut(&id)
            .ok_or_else(|| Error::Missing(id.to_string()))?
            .segment = Some(segment);
    }
    Ok(())
}

pub(crate) fn join_timeline(graph: &mut Graph, from: OccurrenceId, to: OccurrenceId) -> Result<()> {
    let a = graph.node(from)?;
    let b = graph.node(to)?;
    if a.parent.is_some() || b.parent.is_some() {
        return Err(Error::Graph(
            "free children cannot join or split a timechain".into(),
        ));
    }
    if a.canvas != b.canvas {
        return Err(Error::Graph(
            "join requires different segments on one timeline".into(),
        ));
    }
    if a.track != b.track {
        return Err(Error::Graph(
            "join requires events on the same track".into(),
        ));
    }
    if a.segment == b.segment {
        return Err(Error::Graph(
            "join requires different segments on one timeline".into(),
        ));
    }
    let nodes = ordered_track(graph, a.canvas, a.track)?;
    if !nodes.windows(2).any(|p| p[0].id == from && p[1].id == to) {
        return Err(Error::Graph(
            "join requires chronologically adjacent events".into(),
        ));
    }
    let keep = a.segment;
    let replaced = b.segment;
    let canvas = a.canvas;
    let track = a.track;
    for node in graph.occurrences.values_mut().filter(|n| {
        n.canvas == canvas && n.parent.is_none() && n.track == track && n.segment == replaced
    }) {
        node.segment = keep;
    }
    Ok(())
}

pub(crate) fn change_timeline_direction(
    graph: &mut Graph,
    canvas: CanvasId,
    direction: TimelineDirection,
) -> Result<()> {
    if graph.schema < MULTITRACK_GRAPH_SCHEMA {
        return Err(Error::Graph(
            "timeline direction requires graph schema 3".into(),
        ));
    }
    let target = graph
        .canvases
        .get_mut(&canvas)
        .ok_or_else(|| Error::Missing(canvas.to_string()))?;
    if target.narrative != Narrative::Timeline {
        return Err(Error::Graph("operation requires a timeline".into()));
    }
    target.direction = Some(direction);
    Ok(())
}

pub(crate) fn set_track_position(
    graph: &mut Graph,
    track_id: TrackId,
    position: f64,
) -> Result<()> {
    if graph.schema < MULTITRACK_GRAPH_SCHEMA {
        return Err(Error::Graph("tracks require graph schema 3".into()));
    }
    crate::graph_geometry::check_node_coordinates(position, 0.0)?;
    let track = graph
        .tracks
        .get_mut(&track_id)
        .ok_or_else(|| Error::Missing(track_id.to_string()))?;
    track.position = position;
    Ok(())
}

pub(crate) fn set_schedule(
    graph: &mut Graph,
    id: OccurrenceId,
    schedule: ScheduleStatus,
) -> Result<()> {
    if graph.schema < MULTITRACK_GRAPH_SCHEMA {
        return Err(Error::Graph(
            "occurrence schedule requires graph schema 3".into(),
        ));
    }
    let node = graph
        .occurrences
        .get_mut(&id)
        .ok_or_else(|| Error::Missing(id.to_string()))?;
    node.schedule = Some(schedule);
    Ok(())
}

package com.dian.data

import com.dian.model.EventFields
import com.dian.model.GraphAction
import java.math.BigInteger
import org.json.JSONArray
import org.json.JSONObject

private fun event(value: EventFields?) = value?.let { obj("day" to it.day, "time" to it.time) }

internal fun encodeGraph(action: GraphAction): JSONObject =
    when (action) {
        is GraphAction.CreateCanvas ->
            command(
                "create_canvas",
                obj(
                        "id" to action.id,
                        "title" to action.title,
                        "narrative" to action.narrative.name.lowercase(),
                        "owner" to action.owner,
                    )
                    .apply { action.direction?.let { put("direction", it.wireName) } },
            )
        is GraphAction.RenameCanvas ->
            command("rename_canvas", obj("canvas" to action.canvas, "title" to action.title))
        is GraphAction.AddNode ->
            command(
                if (action.event == null) "add_occurrence" else "insert_timeline",
                occurrenceJson(action),
            )
        is GraphAction.Relation ->
            command(
                "add_relationship",
                displayJson(action),
            )
        is GraphAction.RemoveRelation -> command("remove_relationship", obj("edge" to action.id))
        is GraphAction.Line -> command("line", encodeLineEdit(action.action))
        is GraphAction.Reparent ->
            command("reparent", obj("occurrence" to action.id, "parent" to action.parent))
        is GraphAction.SetEvent,
        is GraphAction.SetEventDate,
        is GraphAction.ReorderTimelineGroup,
        is GraphAction.SplitTime,
        is GraphAction.JoinTime -> encodeTimelineGraph(action)
        is GraphAction.CreateTrackWithEvent,
        is GraphAction.AddFreeChild,
        is GraphAction.ChangeTimelineDirection,
        is GraphAction.SetTrackPosition,
        is GraphAction.SetSchedule,
        is GraphAction.SetFreeChildDate -> encodeMultitrackGraph(action)
        else -> encodeGraphPresentation(action)
    }

private fun encodeTimelineGraph(action: GraphAction): JSONObject =
    when (action) {
        is GraphAction.SetEvent ->
            command(
                "set_event",
                obj(
                    "occurrence" to action.id,
                    "date" to event(action.event),
                    "order" to BigInteger(action.order),
                ),
            )
        is GraphAction.SetEventDate ->
            command("set_event_date", obj("occurrence" to action.id, "date" to event(action.event)))
        is GraphAction.ReorderTimelineGroup ->
            command(
                "reorder_timeline_group",
                obj(
                        "canvas" to action.canvas,
                        "date" to event(action.event),
                        "occurrences" to JSONArray(action.occurrences),
                    )
                    .apply { action.track?.let { put("track", it) } },
            )
        is GraphAction.SplitTime ->
            command(
                "split_timeline",
                obj("from" to action.from, "to" to action.to, "segment" to action.segment),
            )
        is GraphAction.JoinTime ->
            command("join_timeline", obj("from" to action.from, "to" to action.to))
        else -> throw IllegalArgumentException("Not a timeline graph action")
    }

private fun encodeGraphPresentation(action: GraphAction): JSONObject =
    when (action) {
        is GraphAction.RenameRelation ->
            command("rename_relation", obj("edge" to action.edge, "name" to action.name))
        is GraphAction.ShowRelation ->
            command(
                "show_relation",
                obj("relation" to action.relation, "display" to displayJson(action.display)),
            )
        is GraphAction.ReconnectRelation ->
            command("reconnect_relation", displayJson(action.display))
        is GraphAction.ReferenceGroup ->
            command(
                "reference_group",
                obj("canvas" to action.canvas, "placements" to placementJson(action.placements)),
            )
        is GraphAction.Resize ->
            command(
                "set_geometry",
                obj("occurrence" to action.id, "geometry" to geometry(action.geometry)),
            )
        is GraphAction.Collapse ->
            command(
                "set_collapsed",
                obj("occurrence" to action.id, "collapsed" to action.collapsed),
            )
        is GraphAction.HideEntrance ->
            command(
                "set_subcanvas_hidden",
                obj("occurrence" to action.id, "hidden" to action.hidden),
            )
        is GraphAction.Layout -> command("update_layout", encodeLayouts(action.nodes))
        else -> throw IllegalArgumentException("Not a graph presentation action")
    }

private fun displayJson(action: GraphAction.Relation) =
    obj("id" to action.id, "from" to action.from, "to" to action.to)

private fun placementJson(placements: Map<String, com.dian.model.LayoutNode>) =
    JSONObject().apply {
        for ((id, node) in placements) put(
            id,
            obj(
                "occurrence" to node.id,
                "x" to node.point.x,
                "y" to node.point.y,
                "pinned" to node.pinned,
            ),
        )
    }

internal fun occurrenceJson(action: GraphAction.AddNode): JSONObject =
    obj(
            "id" to action.id,
            "module" to action.module,
            "canvas" to action.canvas,
            "parent" to action.parent,
            "x" to action.point.x,
            "y" to action.point.y,
            "pinned" to false,
            "collapsed" to false,
            "hide_subcanvas" to false,
            "date" to event(action.event),
            "segment" to null,
            "order" to BigInteger(action.order),
        )
        .apply {
            action.geometry?.let { size ->
                put("shape", size.shape.name.lowercase())
                put("width", size.width)
                put("height", size.height)
            }
            action.track?.let { put("track", it) }
            action.schedule?.let { put("schedule", it.wireName) }
        }

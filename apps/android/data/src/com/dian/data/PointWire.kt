package com.dian.data

import com.dian.model.HitKind
import com.dian.model.PointAction
import com.dian.model.PreparedPoint
import com.dian.model.WorkspaceReply
import org.json.JSONObject

internal fun encodePoint(action: PointAction): JSONObject =
    when (action) {
        is PointAction.Prepare ->
            obj(
                    "kind" to "prepare",
                    "canvas" to action.canvas,
                    "parent" to action.parent,
                    "x" to action.center.x,
                    "y" to action.center.y,
                    "geometry" to geometry(action.style.geometry),
                    "color" to action.style.color,
                    "date" to action.style.event?.let { obj("day" to it.day, "time" to it.time) },
                )
                .apply {
                    action.style.track?.let { put("track", it) }
                    action.style.newTrack?.let { put("new_track", encodeTrackSpecJson(it)) }
                    action.style.schedule?.let { put("schedule", it.wireName) }
                }
        is PointAction.Place ->
            obj(
                "kind" to "place",
                "prepared" to action.prepared,
                "layout" to encodeLayouts(action.layout),
            )
        is PointAction.Link -> encodeLink(action)
        is PointAction.Disconnect -> {
            val hit = action.hit
            val connection =
                when (hit.kind) {
                    HitKind.RELATION ->
                        obj("kind" to "relation", "edge" to requireNotNull(hit.relation))
                    HitKind.PARENT -> obj("kind" to "parent", "from" to hit.from, "to" to hit.to)
                    HitKind.TIME -> obj("kind" to "time", "from" to hit.from, "to" to hit.to)
                    HitKind.NODE,
                    HitKind.FREE ->
                        throw IllegalArgumentException("Target is not a node connection")
                }
            obj("kind" to "disconnect", "connection" to connection)
        }
    }

internal fun decodePoint(value: JSONObject): WorkspaceReply =
    when (value.getString("kind")) {
        "point_prepared" ->
            WorkspaceReply.PointPrepared(
                PreparedPoint(
                    value.getString("prepared"),
                    value.getString("module"),
                    value.getString("occurrence"),
                    value.getString("color"),
                    value.optionalString("track"),
                )
            )
        "existing_relation" -> WorkspaceReply.Linked(value.getString("edge"), null)
        "point_linked" ->
            WorkspaceReply.Linked(value.getString("edge"), decode(value.getJSONObject("result")))
        else -> throw IllegalArgumentException("Unknown point reply")
    }

private fun encodeLink(action: PointAction.Link) =
    obj("kind" to "link", "from" to action.from, "to" to action.to).apply {
        action.preset?.let {
            put("preset", it.custom?.let { name -> obj("custom" to name) } ?: it.kind.wire)
        }
    }

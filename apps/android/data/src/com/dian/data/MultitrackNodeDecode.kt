package com.dian.data

import com.dian.model.EventFields
import com.dian.model.LayoutPoint
import com.dian.model.LocalCollisionSolver
import com.dian.model.NodeInfo
import com.dian.model.TrackInfo
import kotlin.math.abs
import org.json.JSONObject

internal fun decodeAllTracks(graph: JSONObject?): List<TrackInfo> {
    val map = graph?.nullableObject("tracks") ?: return emptyList()
    val result = ArrayList<TrackInfo>()
    map.keys().forEach { key ->
        val item = map.getJSONObject(key)
        val position = item.getDouble("position")
        if (position.isFinite()) {
            result.add(
                TrackInfo(
                    id = item.getString("id"),
                    canvas = item.getString("canvas"),
                    name = item.getString("name"),
                    color = item.getString("color"),
                    position = position,
                )
            )
        }
    }
    return result.sortedWith(compareBy<TrackInfo> { it.position }.thenBy { it.id })
}

private fun JSONObject.nullableObject(key: String): JSONObject? =
    if (!has(key) || isNull(key)) null else getJSONObject(key)

internal fun decodeHiddenNodes(
    graph: JSONObject?,
    schema: Int?,
    canvasId: String?,
    visibleNodes: List<NodeInfo>,
): List<NodeInfo> {
    if (graph == null || canvasId == null) return emptyList()
    val visibleIds = visibleNodes.map { it.id }.toSet()
    val occurrences = graph.getJSONObject("occurrences")
    val result = ArrayList<NodeInfo>()
    occurrences.keys().forEach { key ->
        val n = occurrences.getJSONObject(key)
        val id = n.getString("id")
        val x = n.getDouble("x")
        val y = n.getDouble("y")
        val validCoords =
            x.isFinite() &&
                y.isFinite() &&
                abs(x) <= LocalCollisionSolver.MAX_COORDINATE &&
                abs(y) <= LocalCollisionSolver.MAX_COORDINATE
        if (n.getString("canvas") == canvasId && id !in visibleIds && validCoords) {
            result.add(decodeHiddenNode(n, id, x, y, schema))
        }
    }
    return result
}

private fun decodeHiddenNode(
    n: JSONObject,
    id: String,
    x: Double,
    y: Double,
    schema: Int?,
): NodeInfo {
    val date =
        if (n.isNull("date")) null
        else
            n.getJSONObject("date").let {
                EventFields(
                    it.getString("day"),
                    if (it.isNull("time")) null else it.getString("time"),
                )
            }
    return NodeInfo(
        id = id,
        module = n.getString("module"),
        parent = n.optionalString("parent"),
        point = LayoutPoint(x, y),
        pinned = n.getBoolean("pinned"),
        collapsed = n.getBoolean("collapsed"),
        hiddenEntrance = n.getBoolean("hide_subcanvas"),
        event = date,
        segment = n.optionalString("segment"),
        order = n.get("order").toString(),
        hiddenDescendants = 0,
        subcanvas = null,
        geometry = decodeGeometry(n, schema),
        track = n.optionalString("track"),
        derivedTrack = null,
        schedule = decodeSchedule(n.optionalString("schedule")),
    )
}

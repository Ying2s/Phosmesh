package com.dian.data

import com.dian.model.AssociationCurvePoint
import com.dian.model.CanvasLineEdit
import com.dian.model.EdgeAnchors
import com.dian.model.FreeLineInfo
import com.dian.model.LayoutEdge
import com.dian.model.LayoutPoint
import com.dian.model.NamedLink
import org.json.JSONArray
import org.json.JSONObject

private fun LayoutPoint.lineJson() = obj("x" to x, "y" to y)

internal fun encodeLineEdit(edit: CanvasLineEdit): JSONObject =
    when (edit) {
        is CanvasLineEdit.SetAnchors ->
            command(
                "set_anchors",
                obj(
                    "canvas" to edit.canvas,
                    "edge" to edit.edge,
                    "anchors" to
                        JSONArray()
                            .put(edit.anchors.start ?: JSONObject.NULL)
                            .put(edit.anchors.end ?: JSONObject.NULL),
                ),
            )
        is CanvasLineEdit.SetCurve ->
            command(
                "set_curve",
                obj(
                    "canvas" to edit.canvas,
                    "edge" to edit.edge,
                    "points" to
                        JSONArray(
                            edit.points.map { point ->
                                obj(
                                    "ratio" to point.ratio,
                                    "perpendicular_offset" to point.perpendicularOffset,
                                )
                            }
                        ),
                ),
            )
        is CanvasLineEdit.AddFree ->
            command(
                "add_free",
                obj(
                    "canvas" to edit.canvas,
                    "id" to edit.line.id,
                    "start" to edit.line.start.lineJson(),
                    "end" to edit.line.end.lineJson(),
                ),
            )
        is CanvasLineEdit.MoveFree ->
            command(
                "move_free",
                obj(
                    "canvas" to edit.canvas,
                    "id" to edit.id,
                    "end" to edit.end.name.lowercase(),
                    "point" to edit.point.lineJson(),
                ),
            )
        is CanvasLineEdit.RemoveFree ->
            command("remove_free", obj("canvas" to edit.canvas, "id" to edit.id))
    }

internal fun decodeRelationships(view: JSONObject?): List<NamedLink> {
    val links = view?.getJSONArray("relationships") ?: return emptyList()
    val curves =
        if (view.has("relationship_curves")) view.getJSONObject("relationship_curves") else null
    val anchors =
        if (view.has("relationship_anchors")) view.getJSONObject("relationship_anchors") else null
    return List(links.length()) { index ->
        val link = links.getJSONObject(index)
        val id = link.getString("id")
        val points =
            if (curves?.has(id) == true) decodeCurve(curves.getJSONArray(id)) else emptyList()
        val pair =
            if (anchors?.has(id) == true) decodeAnchors(anchors.getJSONArray(id)) else EdgeAnchors()
        NamedLink(id, LayoutEdge(link.getString("from"), link.getString("to")), points, pair)
    }
}

private fun decodeCurve(points: JSONArray): List<AssociationCurvePoint> =
    List(points.length()) { index ->
        val point = points.getJSONObject(index)
        AssociationCurvePoint(point.getDouble("ratio"), point.getDouble("perpendicular_offset"))
    }

internal fun decodeFreeLines(view: JSONObject?): List<FreeLineInfo> {
    if (view?.has("free_lines") != true) return emptyList()
    val lines = view.getJSONArray("free_lines")
    return List(lines.length()) { index ->
        val line = lines.getJSONObject(index)
        FreeLineInfo(
            line.getString("id"),
            line.getJSONObject("start").linePoint(),
            line.getJSONObject("end").linePoint(),
        )
    }
}

private fun JSONObject.linePoint() = LayoutPoint(getDouble("x"), getDouble("y"))

private fun decodeAnchors(values: JSONArray): EdgeAnchors {
    fun angle(index: Int): Int? =
        if (values.isNull(index)) null
        else values.get(index) as? Int ?: throw org.json.JSONException("Non-integer anchor")
    if (values.length() != 2) throw org.json.JSONException("Invalid anchor count")
    val anchors = EdgeAnchors(angle(0), angle(1))
    if (!anchors.manual || !anchors.valid) throw org.json.JSONException("Invalid anchor pair")
    return anchors
}

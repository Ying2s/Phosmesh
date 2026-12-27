package com.dian.data

import com.dian.model.FailureKind
import com.dian.model.NodeGeometry
import com.dian.model.NodeShape
import com.dian.model.WorkspaceFailure
import org.json.JSONArray
import org.json.JSONObject

internal fun geometry(value: NodeGeometry): JSONObject =
    obj("shape" to value.shape.name.lowercase(), "width" to value.width, "height" to value.height)

internal fun geometryChoices(choices: Map<String, NodeGeometry>): JSONArray =
    JSONArray(choices.map { (id, size) -> obj("occurrence" to id, "geometry" to geometry(size)) })

internal fun decodeGeometry(node: JSONObject, schema: Int?): NodeGeometry? {
    if (schema == 1) return legacyGeometry(node)
    if (schema !in 2..MAX_GRAPH_SCHEMA) {
        throw WorkspaceFailure(FailureKind.PROTOCOL, "不支持的图版本：$schema")
    }
    val shape = node.geometryShape()
    val width = node.geometryNumber("width")
    val height = node.geometryNumber("height")
    return try {
        NodeGeometry(shape, width, height)
    } catch (failure: IllegalArgumentException) {
        throw WorkspaceFailure(FailureKind.PROTOCOL, "无效节点几何", failure)
    }
}

private fun legacyGeometry(node: JSONObject): NodeGeometry? {
    if (listOf("shape", "width", "height").any(node::has))
        throw WorkspaceFailure(FailureKind.PROTOCOL, "旧版图包含新几何字段")
    return null
}

private fun decodeShape(value: String): NodeShape =
    when (value) {
        "circle" -> NodeShape.CIRCLE
        "rounded_rectangle" -> NodeShape.ROUNDED_RECTANGLE
        "capsule" -> NodeShape.CAPSULE
        else -> throw WorkspaceFailure(FailureKind.PROTOCOL, "未知节点形状")
    }

private fun JSONObject.geometryNumber(key: String): Double =
    (opt(key) as? Number)?.toDouble()
        ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "节点几何字段不是数字：$key")

private fun JSONObject.geometryShape(): NodeShape =
    decodeShape(
        opt("shape") as? String ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "节点形状缺失或类型不符")
    )

internal fun decodeGraphSchema(graph: JSONObject?): Int? {
    if (graph == null) return null
    val version = graph.opt("schema")
    if (version !is Int || version !in 1..MAX_GRAPH_SCHEMA) {
        throw WorkspaceFailure(FailureKind.PROTOCOL, "不支持的图版本：$version")
    }
    return version
}

private const val MAX_GRAPH_SCHEMA = com.dian.model.SEMANTIC_GRAPH_SCHEMA

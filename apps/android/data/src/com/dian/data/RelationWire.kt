package com.dian.data

import com.dian.model.FailureKind
import com.dian.model.PresetKind
import com.dian.model.RelationEnd
import com.dian.model.RelationPreset
import com.dian.model.WorkspaceFailure
import com.dian.model.WorkspaceLink
import org.json.JSONObject

/** Project the checked workspace graph, including links hidden by collapsed ancestors. */
internal fun decodeWorkspaceLinks(graph: JSONObject?, canvas: String?): List<WorkspaceLink> {
    if (graph == null || canvas == null) return emptyList()
    val occurrences = graph.getJSONObject("occurrences")
    val edges = graph.getJSONObject("relationships")
    val bindings = graph.optJSONObject("relation_bindings")
    val ends = mutableMapOf<String, RelationEnd>()
    fun endpoint(id: String) =
        ends.getOrPut(id) {
            val node = occurrences.getJSONObject(id)
            if (node.getString("id") != id)
                throw WorkspaceFailure(FailureKind.PROTOCOL, "关联位置身份不一致")
            RelationEnd(id, node.getString("module"), node.getString("canvas"))
        }
    return edges
        .keys()
        .asSequence()
        .map { id ->
            val edge = edges.getJSONObject(id)
            val from = endpoint(edge.getString("from"))
            val to = endpoint(edge.getString("to"))
            if (edge.getString("id") != id || from.canvas != to.canvas || from == to)
                throw WorkspaceFailure(FailureKind.PROTOCOL, "关联与画布位置不一致")
            val relation = bindings?.getString(id)
            val name = relation?.let {
                graph
                    .getJSONObject("shared_relations")
                    .getJSONObject(it)
                    .optString("name")
                    .ifEmpty { null }
            }
            WorkspaceLink(id, from, to, relation, name)
        }
        .toList()
}

internal fun decodeSharedRelations(
    graph: JSONObject?,
    schema: Int?,
): Map<String, com.dian.model.SharedRelationInfo> {
    if (
        graph == null ||
            schema !in com.dian.model.SHARED_GRAPH_SCHEMA..com.dian.model.SEMANTIC_GRAPH_SCHEMA
    )
        return emptyMap()
    val catalog = graph.getJSONObject("shared_relations")
    val bindings = graph.getJSONObject("relation_bindings")
    val displays = bindings.keys().asSequence().groupBy { bindings.getString(it) }
    return catalog.keys().asSequence().associateWith { id ->
        val entry = catalog.getJSONObject(id)
        com.dian.model.SharedRelationInfo(
            id,
            entry.getString("from"),
            entry.getString("to"),
            entry.getString("source"),
            if (entry.has("name")) entry.getString("name") else null,
            displays[id].orEmpty(),
            decodePreset(entry),
        )
    }
}

private fun decodePreset(entry: JSONObject): RelationPreset? {
    if (!entry.has("preset")) return null
    val raw = entry.get("preset")
    return if (raw is JSONObject && raw.length() == 1 && raw.opt("custom") is String)
        RelationPreset(PresetKind.CUSTOM, raw.getString("custom"))
    else builtInPreset(raw)
}

private fun builtInPreset(raw: Any): RelationPreset {
    val kind =
        PresetKind.entries.singleOrNull { it != PresetKind.CUSTOM && it.wire == raw }
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "无法识别关联类型")
    return RelationPreset(kind)
}

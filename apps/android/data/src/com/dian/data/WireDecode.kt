package com.dian.data

import com.dian.model.CanvasInfo
import com.dian.model.Editor
import com.dian.model.EventFields
import com.dian.model.FailureKind
import com.dian.model.LayoutEdge
import com.dian.model.LayoutPoint
import com.dian.model.ModuleInfo
import com.dian.model.Narrative
import com.dian.model.NodeInfo
import com.dian.model.Scene
import com.dian.model.WorkspaceFailure
import com.dian.model.WorkspaceReply
import com.dian.model.graph
import org.json.JSONArray
import org.json.JSONObject

internal fun JSONObject.nullableString(key: String): String? =
    get(key).let { if (it == JSONObject.NULL) null else getString(key) }

private fun JSONObject.nullableObject(key: String): JSONObject? =
    get(key).let { if (it == JSONObject.NULL) null else getJSONObject(key) }

private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

private fun JSONArray.strings(): List<String> = List(length()) { getString(it) }

private fun JSONArray.edges(): List<LayoutEdge> =
    List(length()) { index ->
        val pair = getJSONArray(index)
        require(pair.length() == 2) { "Malformed edge DTO" }
        LayoutEdge(pair.getString(0), pair.getString(1))
    }

internal fun decode(result: JSONObject): WorkspaceReply =
    when (val kind = result.getString("kind")) {
        "point_prepared",
        "existing_relation",
        "point_linked" -> decodePoint(result)
        "unchanged",
        "external_graph_changed",
        "history_result",
        "previews" -> decodeCanvasReply(result)
        "link_card" ->
            WorkspaceReply.CardContent(result.getString("title"), result.getString("body"))
        "canvas_deletion",
        "trash",
        "trash_purged",
        "recycle_action",
        "recycle_review" -> decodeRecycleReply(kind, result)
        "orphan_review",
        "orphan_cleanup" -> decodeMediaReply(kind, result)
        "tag_search" -> WorkspaceReply.TagResults(decodeTagSearch(result))
        "scene" -> WorkspaceReply.Loaded(decodeScene(result))
        "edit" -> WorkspaceReply.Editing(decodeEditor(result))
        else -> decodeTransactionReply(kind, result)
    }

private fun decodeScene(source: JSONObject): Scene {
    val graph = source.nullableObject("graph")
    val schema = decodeGraphSchema(graph)
    val view = source.nullableObject("canvas_view")
    val modules =
        source.getJSONArray("modules").objects().associate { m ->
            m.getString("id") to
                ModuleInfo(m.getString("id"), m.getString("title"), m.getString("color"))
        }
    val canvasId = view?.getJSONObject("canvas")?.getString("id")
    val visibleNodes = decodeNodes(view, schema)
    return Scene(
        source.getString("view"),
        source.getString("workspace"),
        graph != null,
        decodeCanvases(graph),
        modules,
        canvasId,
        view?.getJSONArray("breadcrumbs")?.strings() ?: emptyList(),
        visibleNodes,
        view?.getJSONArray("parents")?.edges() ?: emptyList(),
        decodeRelationships(view),
        view?.getJSONArray("timechain")?.edges() ?: emptyList(),
        source.getJSONObject("missing_modules").keys().asSequence().toSet(),
        source.getJSONArray("unreferenced_modules").strings().toSet(),
        decodeTagDefinitions(graph),
        source.nullableString("temporary_focus"),
        schema,
        decodeHistory(source.getJSONObject("history")),
        decodePreviews(source.getJSONObject("previews")),
        if (graph != null && schema == 1)
            graph.getJSONObject("occurrences").keys().asSequence().toList()
        else emptyList(),
        source.getJSONArray("unsupported_coordinates").strings().toSet(),
        decodeTracks(view),
        timelineOccurrencesCanvasMap(graph, schema),
        decodeHiddenNodes(graph, schema, canvasId, visibleNodes),
        decodeAllTracks(graph),
        decodeFreeLines(view),
        workspaceLinks = decodeWorkspaceLinks(graph, canvasId),
        sharedRelations = decodeSharedRelations(graph, schema),
    )
}

private fun decodeCanvases(graph: JSONObject?): List<CanvasInfo> =
    graph?.getJSONObject("canvases")?.let { map ->
        map.keys()
            .asSequence()
            .map { key ->
                val c = map.getJSONObject(key)
                CanvasInfo(
                    c.getString("id"),
                    c.getString("title"),
                    when (c.getString("narrative")) {
                        "timeline" -> Narrative.TIMELINE
                        "mindmap" -> Narrative.MINDMAP
                        else -> throw WorkspaceFailure(FailureKind.PROTOCOL, "Unknown narrative")
                    },
                    c.nullableString("owner"),
                    decodeDirection(c.optionalString("direction")),
                )
            }
            .toList()
    } ?: emptyList()

private fun decodeNodes(view: JSONObject?, schema: Int?): List<NodeInfo> =
    view?.getJSONArray("nodes")?.objects()?.map { visible ->
        val n = visible.getJSONObject("occurrence")
        val date =
            n.nullableObject("date")?.let {
                EventFields(it.getString("day"), it.nullableString("time"))
            }
        NodeInfo(
            n.getString("id"),
            n.getString("module"),
            n.nullableString("parent"),
            LayoutPoint(n.getDouble("x"), n.getDouble("y")),
            n.getBoolean("pinned"),
            n.getBoolean("collapsed"),
            n.getBoolean("hide_subcanvas"),
            date,
            n.nullableString("segment"),
            n.getString("order"),
            visible.getInt("hidden_descendants"),
            visible.nullableString("subcanvas"),
            decodeGeometry(n, schema),
            n.optionalString("track"),
            visible.optionalString("derived_track"),
            decodeSchedule(n.optionalString("schedule")),
        )
    } ?: emptyList()

private fun decodeEditor(result: JSONObject): Editor =
    Editor(
        result.getString("edit"),
        result.getString("module"),
        result.getString("title"),
        result.getString("color"),
        result.getString("body"),
        result.getJSONArray("tags").strings().toSet(),
        decodeParagraphs(result),
        decodeNoteLinks(result),
        result.getString("reference"),
        decodeQuickBody(result.optJSONObject("quick_body")),
        result.optString("target", ""),
        decodeCardMedia(result.optJSONObject("media")),
    )

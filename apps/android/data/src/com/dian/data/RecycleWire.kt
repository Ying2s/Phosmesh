package com.dian.data

import com.dian.model.FailureKind
import com.dian.model.Narrative
import com.dian.model.RecycleActionPreview
import com.dian.model.RecycleImpact
import com.dian.model.RecycleLanding
import com.dian.model.RecycleLocation
import com.dian.model.RecycleModule
import com.dian.model.RecycleResourceReview
import com.dian.model.RecycleReview
import com.dian.model.RestoreRoot
import com.dian.model.TrashEntry
import com.dian.model.TrashListing
import com.dian.model.TrashPurgeReceipt
import com.dian.model.WorkspaceFailure
import com.dian.model.WorkspaceReply
import org.json.JSONObject

private fun JSONObject.nullable(key: String): String? =
    get(key).let { if (it == JSONObject.NULL) null else getString(key) }

private fun JSONObject.strings(key: String): List<String> =
    getJSONArray(key).let { values ->
        List(values.length()) { values.getString(it) }
    }

private data class DecodedTarget(
    val global: Boolean,
    val pointOnly: Boolean,
    val batch: Boolean,
    val primary: String,
    val selectedTargets: List<String>,
)

private fun decodeTarget(target: JSONObject): DecodedTarget =
    when (val kind = target.getString("kind")) {
        "relation" -> DecodedTarget(false, false, false, target.getString("id"), emptyList())
        "module" ->
            DecodedTarget(
                global = true,
                pointOnly = false,
                batch = false,
                primary = target.getString("id"),
                selectedTargets = emptyList(),
            )
        "occurrence",
        "point" -> {
            val id = target.getString("id")
            DecodedTarget(
                global = false,
                pointOnly = kind == "point",
                batch = false,
                primary = id,
                selectedTargets = listOf(id),
            )
        }
        "points" -> {
            val ids = target.strings("id")
            if (ids.isEmpty()) throw WorkspaceFailure(FailureKind.PROTOCOL, "未知回收目标")
            DecodedTarget(
                global = false,
                pointOnly = true,
                batch = true,
                primary = ids.first(),
                selectedTargets = ids,
            )
        }
        else -> throw WorkspaceFailure(FailureKind.PROTOCOL, "未知回收目标")
    }

private fun decodeImpact(value: JSONObject): RecycleImpact {
    val target = decodeTarget(value.getJSONObject("target"))
    val modules = value.getJSONArray("modules")
    val locations = value.getJSONArray("locations")
    return RecycleImpact(
        relationOnly = value.getJSONObject("target").getString("kind") == "relation",
        relationName =
            if (value.isNull("relation_name")) null else value.getString("relation_name"),
        global = target.global,
        target = target.primary,
        modules =
            List(modules.length()) {
                val module = modules.getJSONObject(it)
                RecycleModule(module.getString("id"), module.getString("title"))
            },
        occurrences = value.strings("occurrences"),
        canvases = value.strings("canvases"),
        relationships = value.strings("relationships"),
        sharedModules = value.strings("shared_modules"),
        contentTarget = value.nullable("content_target"),
        missingModules = value.strings("missing_modules"),
        locations =
            List(locations.length()) {
                val location = locations.getJSONObject(it)
                RecycleLocation(location.getString("canvas_title"), location.getInt("count"))
            },
        pointOnly = target.pointOnly,
        selectedTargets = target.selectedTargets,
        batch = target.batch,
        selectedCount = value.getInt("selected_count"),
        distinctModuleCount = value.getInt("distinct_module_count"),
        reparentedCount = value.getInt("reparented_count"),
        promotedCount = value.optInt("promoted_count", 0),
        parentEdgeCount = value.getInt("parent_edge_count"),
        timechainCount = value.getInt("timechain_count"),
        freeLineCount = value.getInt("free_line_count"),
        archivedRelations = value.getInt("archived_relations"),
    )
}

internal fun decodeRecycleAction(value: JSONObject): RecycleActionPreview {
    val destinations = value.getJSONArray("destinations")
    return RecycleActionPreview(
        value.getString("review"),
        value.getBoolean("restoration"),
        decodeImpact(value.getJSONObject("summary")),
        value.strings("content_paths"),
        List(destinations.length()) {
            val destination = destinations.getJSONObject(it)
            RecycleLanding(
                destination.getString("occurrence"),
                destination.getString("canvas_title"),
                destination.nullable("parent"),
            )
        },
    )
}

internal fun decodeTrash(value: JSONObject): TrashListing {
    val entries = value.getJSONArray("entries")
    return TrashListing(
        value.getString("trash"),
        List(entries.length()) {
            val entry = entries.getJSONObject(it)
            val roots = entry.getJSONArray("roots")
            TrashEntry(
                entry.getString("entry"),
                entry.getBoolean("restored"),
                decodeImpact(entry.getJSONObject("summary")),
                List(roots.length()) { index ->
                    val root = roots.getJSONObject(index)
                    RestoreRoot(
                        root.getString("occurrence"),
                        root.getString("canvas"),
                        root.nullable("parent"),
                        Narrative.valueOf(root.getString("narrative").uppercase()),
                    )
                },
                entry.nullable("content_path"),
                entry.getInt("graph_schema"),
                decodeArchivedTimelineOccurrences(entry),
                if (entry.has("timeline_subcanvases")) entry.strings("timeline_subcanvases")
                else emptyList(),
            )
        },
    )
}

internal fun decodeRecycleReply(kind: String, result: JSONObject): WorkspaceReply =
    when (kind) {
        "canvas_deletion" ->
            WorkspaceReply.CanvasDeletionPrepared(
                com.dian.model.CanvasDeletionReview(
                    result.getString("review"),
                    result.getString("title"),
                    result.getInt("canvases"),
                    result.getInt("exclusive"),
                    result.getInt("shared"),
                )
            )
        "trash" -> WorkspaceReply.TrashLoaded(decodeTrash(result))
        "trash_purged" -> decodeTrashPurged(result)
        "recycle_action" -> WorkspaceReply.RecyclePrepared(decodeRecycleAction(result))
        "recycle_review" -> decodeRecycleReview(result)
        else -> throw WorkspaceFailure(FailureKind.PROTOCOL, "Unknown recycle reply: $kind")
    }

private fun decodeTrashPurged(result: JSONObject): WorkspaceReply.TrashPurged =
    WorkspaceReply.TrashPurged(
        TrashPurgeReceipt(
            purgedEntries = result.getInt("purged_entries"),
            deletedArchives = result.getInt("deleted_archives"),
            skippedArchives = result.strings("skipped_archives"),
            freedBytes = result.getInt("freed_bytes"),
        )
    )

private fun decodeRecycleReview(result: JSONObject): WorkspaceReply.RecycleReviewed {
    val array = result.getJSONArray("resources")
    val resources =
        List(array.length()) { index ->
            val item = array.getJSONObject(index)
            RecycleResourceReview(
                item.getString("path"),
                item.nullable("before"),
                item.nullable("after"),
                item.nullable("observed"),
            )
        }
    return WorkspaceReply.RecycleReviewed(
        RecycleReview(
            result.getString("review"),
            result.getBoolean("restoration"),
            resources,
            result.nullable("complete_error"),
            result.nullable("restore_error"),
        )
    )
}

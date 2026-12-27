package com.dian.data

import com.dian.model.RecycleAction
import org.json.JSONArray
import org.json.JSONObject

internal fun encodeRecycleAction(action: RecycleAction): JSONObject =
    when (action) {
        is RecycleAction.PreviewCanvasDeletion,
        is RecycleAction.DeleteCanvas -> encodeCanvasDeletion(action)
        RecycleAction.ListEntries -> obj("kind" to "list")
        is RecycleAction.PreviewRemoval -> encodeRemoval(action)
        is RecycleAction.PreviewRelation ->
            command(
                "preview_removal",
                obj("target" to obj("kind" to "relation", "id" to action.id)),
            )
        is RecycleAction.PreviewBatchRemoval ->
            obj(
                "kind" to "preview_removal",
                "value" to obj("target" to obj("kind" to "points", "id" to JSONArray(action.ids))),
            )
        is RecycleAction.PreviewRestoration ->
            obj(
                "kind" to "preview_restoration",
                "value" to
                    obj(
                            "trash" to action.trash,
                            "entry" to action.entry,
                            "placements" to
                                JSONArray(
                                    action.placements.map {
                                        obj(
                                            "occurrence" to it.occurrence,
                                            "canvas" to it.canvas,
                                            "parent" to it.parent,
                                        )
                                    }
                                ),
                            "content_path" to action.contentPath,
                        )
                        .apply {
                            action.geometry?.let { put("geometry", geometryChoices(it)) }
                            action.tracks?.let { put("tracks", trackChoicesJson(it)) }
                            action.canvasTracks?.let {
                                put("canvas_tracks", canvasTrackChoicesJson(it))
                            }
                        },
            )
        is RecycleAction.Commit ->
            obj("kind" to "commit", "value" to obj("review" to action.review))
        is RecycleAction.PurgeTrash ->
            obj("kind" to "purge_trash", "value" to obj("trash" to action.trash))
    }

private fun encodeCanvasDeletion(action: RecycleAction): JSONObject =
    when (action) {
        is RecycleAction.PreviewCanvasDeletion ->
            obj("kind" to "preview_canvas_deletion", "value" to obj("canvas" to action.canvas))
        is RecycleAction.DeleteCanvas ->
            obj("kind" to "delete_canvas", "value" to obj("review" to action.review))
        else -> throw IllegalArgumentException("Not a canvas deletion action")
    }

private fun encodeRemoval(action: RecycleAction.PreviewRemoval): JSONObject =
    obj(
        "kind" to "preview_removal",
        "value" to
            obj(
                "target" to
                    obj(
                        "kind" to
                            if (action.global) "module"
                            else if (action.pointOnly) "point" else "occurrence",
                        "id" to action.id,
                    )
            ),
    )

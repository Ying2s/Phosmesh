package com.dian.data

import com.dian.model.LayoutNode
import com.dian.model.WorkspaceCommand
import org.json.JSONArray
import org.json.JSONObject

internal fun obj(vararg pairs: Pair<String, Any?>): JSONObject =
    JSONObject().apply { pairs.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) } }

internal fun command(kind: String, value: Any) = obj("kind" to kind, "value" to value)

internal fun encode(action: WorkspaceCommand): JSONObject =
    when (action) {
        is WorkspaceCommand.Load -> command("load", obj("canvas" to action.canvas))
        is WorkspaceCommand.Navigate -> command("navigate", obj("canvas" to action.canvas))
        is WorkspaceCommand.Points -> command("points", encodePoint(action.action))
        is WorkspaceCommand.Tags -> command("tags", encodeTags(action.action))
        is WorkspaceCommand.Recycle -> command("recycle", encodeRecycleAction(action.action))
        is WorkspaceCommand.ReviewOrphans,
        is WorkspaceCommand.CommitOrphanCleanup -> encodeMediaCommand(action)
        is WorkspaceCommand.Graph ->
            command(
                "graph",
                obj(
                    "create" to action.create,
                    "geometry_graph" to action.geometryGraph,
                    "multitrack_graph" to action.multitrackGraph,
                    "edits" to JSONArray(action.edits.map(::encodeGraph)),
                ),
            )
        is WorkspaceCommand.CreateModule ->
            command(
                "create_module",
                obj(
                    "module" to action.id,
                    "title" to action.title,
                    "color" to action.color,
                    "body" to action.body,
                ),
            )
        is WorkspaceCommand.BeginEdit -> command("begin_edit", obj("module" to action.module))
        is WorkspaceCommand.SaveEdit -> command("save_edit", encodeSaveEdit(action))
        WorkspaceCommand.Recover,
        WorkspaceCommand.ReviewGraph,
        WorkspaceCommand.ReviewDocument,
        WorkspaceCommand.ReviewRecycle,
        is WorkspaceCommand.ResolveRecycle,
        is WorkspaceCommand.Resolve -> encodeRecovery(action)
        else -> encodeCanvasCommand(action)
    }

private fun encodeCanvasCommand(action: WorkspaceCommand): JSONObject =
    when (action) {
        is WorkspaceCommand.Observe -> command("observe", obj("canvas" to action.canvas))
        is WorkspaceCommand.ShowCommittedLayout ->
            command("show_committed_layout", obj("commit" to action.commit))
        is WorkspaceCommand.RebindDocuments ->
            command("rebind_documents", obj("canvas" to action.canvas))
        is WorkspaceCommand.History -> command("history", obj("redo" to action.redo))
        is WorkspaceCommand.Previews ->
            command("previews", obj("modules" to JSONArray(action.modules)))
        is WorkspaceCommand.SetColor ->
            command("set_color", obj("module" to action.module, "color" to action.color))
        else -> encodeUpgradeCommand(action)
    }

private fun encodeUpgradeCommand(action: WorkspaceCommand): JSONObject =
    when (action) {
        is WorkspaceCommand.UpgradeGeometry ->
            command("upgrade_geometry", obj("choices" to geometryChoices(action.choices)))
        is WorkspaceCommand.UpgradeRelations ->
            command(
                "upgrade_relations",
                obj("canvas" to action.canvas, "presets" to action.presets),
            )
        is WorkspaceCommand.UpgradeLines ->
            command("upgrade_lines", obj("canvas" to action.canvas, "anchors" to action.anchors))
        is WorkspaceCommand.UpgradeMultitrack ->
            command(
                "upgrade_multitrack",
                obj(
                    "canvases" to canvasTrackChoicesJson(action.canvases),
                    "occurrence_tracks" to trackChoicesJson(action.occurrenceTracks),
                ),
            )
        else -> encodeStudyCommand(action)
    }

private fun encodeStudyCommand(action: WorkspaceCommand): JSONObject =
    when (action) {
        is WorkspaceCommand.PrepareLinkCard ->
            command("prepare_link_card", obj("input" to action.input))
        is WorkspaceCommand.PrepareVideoNote ->
            command(
                "prepare_video_note",
                obj(
                    "path" to action.path,
                    "uri" to action.uri,
                    "start_ms" to action.startMs,
                    "end_ms" to action.endMs,
                    "thought" to action.thought,
                ),
            )
        is WorkspaceCommand.PreparePaperCard ->
            command(
                "prepare_paper_card",
                obj(
                    "paper" to action.paper,
                    "page" to action.page,
                    "name" to action.name,
                    "text" to action.text,
                    "image" to action.image,
                    "region" to
                        action.region?.let {
                            obj(
                                "left" to it.left,
                                "top" to it.top,
                                "right" to it.right,
                                "bottom" to it.bottom,
                            )
                        },
                ),
            )

        else -> throw IllegalArgumentException("Not a study command")
    }

private fun encodeRecovery(action: WorkspaceCommand): JSONObject =
    when (action) {
        WorkspaceCommand.Recover -> obj("kind" to "recover")
        WorkspaceCommand.ReviewGraph -> obj("kind" to "review_graph")
        WorkspaceCommand.ReviewDocument -> obj("kind" to "review_document")
        WorkspaceCommand.ReviewRecycle -> obj("kind" to "review_recycle")
        is WorkspaceCommand.ResolveRecycle ->
            command(
                "resolve_recycle",
                obj(
                    "review" to action.review,
                    "choice" to
                        if (action.completeOriginal) "complete_original" else "restore_before",
                ),
            )
        is WorkspaceCommand.Resolve ->
            command(
                "resolve",
                obj(
                    "review" to action.review,
                    "choice" to if (action.local) "local" else "external",
                ),
            )
        else -> throw IllegalArgumentException("Not a recovery command")
    }

internal fun encodeLayouts(nodes: List<LayoutNode>): JSONArray =
    JSONArray(
        nodes.map {
            obj(
                "occurrence" to it.id,
                "x" to it.point.x,
                "y" to it.point.y,
                "pinned" to it.pinned,
            )
        }
    )

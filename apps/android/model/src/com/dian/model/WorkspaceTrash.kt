package com.dian.model

import kotlinx.coroutines.flow.update

data class RecycleModule(val id: String, val title: String)

data class RecycleLocation(val canvasTitle: String, val count: Int)

data class RecycleImpact(
    val global: Boolean,
    val target: String,
    val modules: List<RecycleModule>,
    val occurrences: List<String>,
    val canvases: List<String>,
    val relationships: List<String>,
    val sharedModules: List<String>,
    val contentTarget: String?,
    val missingModules: List<String>,
    val locations: List<RecycleLocation> = emptyList(),
    val pointOnly: Boolean = false,
    val selectedTargets: List<String> = emptyList(),
    val batch: Boolean = false,
    val selectedCount: Int =
        if (selectedTargets.isNotEmpty()) selectedTargets.size
        else if (global) occurrences.size else 1,
    val distinctModuleCount: Int = modules.size + missingModules.size,
    val reparentedCount: Int = 0,
    val promotedCount: Int = 0,
    val parentEdgeCount: Int = 0,
    val timechainCount: Int = 0,
    val freeLineCount: Int = 0,
    val relationOnly: Boolean = false,
    val relationName: String? = null,
    val archivedRelations: Int = 0,
)

data class ArchivedTimelineOccurrence(
    val occurrence: String,
    val canvas: String,
    val parent: String?,
    val track: String?,
    val inDeletedCanvas: Boolean,
)

data class RestoreRoot(
    val occurrence: String,
    val canvas: String,
    val parent: String?,
    val narrative: Narrative,
)

data class RestoreDestination(val occurrence: String, val canvas: String, val parent: String?)

data class RestoreExtraChoices(
    val geometry: Map<String, NodeGeometry>? = null,
    val tracks: Map<String, String>? = null,
    val canvasTracks: Map<String, TimelineCanvasUpgradeSpec>? = null,
)

data class TrashEntry(
    val id: String,
    val restored: Boolean,
    val impact: RecycleImpact,
    val roots: List<RestoreRoot>,
    val contentPath: String?,
    val graphSchema: Int = 1,
    val timelineOccurrences: List<ArchivedTimelineOccurrence> = emptyList(),
    val timelineSubcanvases: List<String> = emptyList(),
)

data class TrashListing(val token: String, val entries: List<TrashEntry>)

data class TrashPurgeReceipt(
    val purgedEntries: Int,
    val deletedArchives: Int,
    val skippedArchives: List<String> = emptyList(),
    val freedBytes: Int = 0,
)

data class RecycleActionPreview(
    val token: String,
    val restoration: Boolean,
    val impact: RecycleImpact,
    val contentPaths: List<String>,
    val destinations: List<RecycleLanding> = emptyList(),
)

data class RecycleLanding(val occurrence: String, val canvasTitle: String, val parent: String?)

data class CanvasDeletionReview(
    val token: String,
    val title: String,
    val canvases: Int,
    val exclusive: Int,
    val shared: Int,
)

sealed interface RecycleAction {
    data class PreviewCanvasDeletion(val canvas: String) : RecycleAction

    data class DeleteCanvas(val review: String) : RecycleAction

    data class PreviewRemoval(val id: String, val global: Boolean, val pointOnly: Boolean = false) :
        RecycleAction

    data class PreviewRelation(val id: String) : RecycleAction

    data class PreviewBatchRemoval(val ids: List<String>) : RecycleAction

    data object ListEntries : RecycleAction

    data class PreviewRestoration(
        val trash: String,
        val entry: String,
        val placements: List<RestoreDestination>,
        val contentPath: String?,
        val geometry: Map<String, NodeGeometry>? = null,
        val tracks: Map<String, String>? = null,
        val canvasTracks: Map<String, TimelineCanvasUpgradeSpec>? = null,
    ) : RecycleAction

    data class PurgeTrash(val trash: String) : RecycleAction

    data class Commit(val review: String) : RecycleAction
}

internal fun WorkspaceController.requireRecycleReady() {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或明确放弃草稿，再进行回收操作")
    if (mutable.value.recyclePending) throw WorkspaceFailure(FailureKind.PENDING, "请先完成恢复检查或解决回收冲突")
}

internal suspend fun WorkspaceController.requestRecyclePreview(
    action: RecycleAction,
    token: String? = mutable.value.scene?.token,
): RecycleActionPreview {
    val reply = request(WorkspaceCommand.Recycle(action), token)
    return (reply as? WorkspaceReply.RecyclePrepared)?.preview
        ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "没有返回回收操作预览")
}

internal fun WorkspaceController.previewActiveRemoval(action: RecycleAction) {
    val origin = mutable.value
    work {
        requireRecycleReady()
        val scene = origin.scene ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
        val binding = CanvasGestureBinding(scene, origin.interaction.epoch, origin.activeTool)
        val current = mutable.value
        if (current.reconciliationBlocked) {
            throw WorkspaceFailure(FailureKind.INPUT, "检测到外部图谱变更，请先刷新画布")
        }
        if (!binding.matches(current)) return@work
        val preview = requestRecyclePreview(action, scene.token)
        if (!binding.matches(mutable.value) || mutable.value.reconciliationBlocked) return@work
        if (preview.requiresConfirmation()) {
            mutable.update {
                if (binding.matches(it) && !it.reconciliationBlocked)
                    it.copy(recycleAction = preview)
                else it
            }
        } else {
            commitPreviewedRecycle(preview)
        }
    }
}

fun WorkspaceController.previewRemoval(id: String, global: Boolean, pointOnly: Boolean = false) =
    previewActiveRemoval(RecycleAction.PreviewRemoval(id, global, pointOnly))

fun WorkspaceController.previewBatchRemoval(ids: List<String>) =
    previewActiveRemoval(RecycleAction.PreviewBatchRemoval(ids))

fun WorkspaceController.openTrash() = work {
    requireRecycleReady()
    val reply = request(WorkspaceCommand.Recycle(RecycleAction.ListEntries))
    val listing =
        (reply as? WorkspaceReply.TrashLoaded)?.listing
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "没有返回回收列表")
    mutable.update { it.copy(trash = listing, recycleAction = null) }
}

fun WorkspaceController.previewRestoration(
    entry: String,
    placements: List<RestoreDestination>,
    contentPath: String?,
    geometry: Map<String, NodeGeometry>? = null,
) =
    previewRestorationWithChoices(
        entry,
        placements,
        contentPath,
        RestoreExtraChoices(geometry = geometry),
    )

fun WorkspaceController.closeTrash() {
    mutable.update { it.copy(trash = null, recycleAction = null) }
}

fun WorkspaceController.previewCanvasDeletion(canvas: String) = work {
    requireRecycleReady()
    val result =
        request(WorkspaceCommand.Recycle(RecycleAction.PreviewCanvasDeletion(canvas)))
            as? WorkspaceReply.CanvasDeletionPrepared
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "没有返回画布删除范围")
    mutable.update { it.copy(canvasDeletion = result.review) }
}

fun WorkspaceController.dismissCanvasDeletion() {
    mutable.update { it.copy(canvasDeletion = null) }
}

fun WorkspaceController.deleteReviewedCanvas() = work {
    requireRecycleReady()
    val review = mutable.value.canvasDeletion ?: return@work
    dismissCanvasDeletion()
    if (committed(request(WorkspaceCommand.Recycle(RecycleAction.DeleteCanvas(review.token))))) {
        load(null)
        mutable.update { it.copy(notice = "画布已永久删除") }
    }
}

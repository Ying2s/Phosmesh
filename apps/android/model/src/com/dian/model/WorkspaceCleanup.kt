package com.dian.model

import kotlinx.coroutines.flow.update

private const val FENCE_MIN_LEN = 3

data class MediaRemovalResult(val updatedBody: String, val removedCount: Int)

fun removeMediaReferenceFromBody(
    body: String,
    targetAssetPath: String,
    notePath: String?,
): MediaRemovalResult {
    if (body.isEmpty() || targetAssetPath.isBlank()) return MediaRemovalResult(body, 0)
    val lineEnding = if ("\r\n" in body) "\r\n" else "\n"
    val lines = body.replace("\r\n", "\n").split("\n")
    val kept = ArrayList<String>(lines.size)
    var fenceMarker: Char? = null
    var fenceLen = 0
    var removed = 0
    lines.forEach { line ->
        val trimmed = line.trim()
        val nextFence = updateFenceState(trimmed, fenceMarker, fenceLen)
        val insideFence = fenceMarker != null
        fenceMarker = nextFence.first
        fenceLen = nextFence.second
        val target = if (!insideFence) parseStandaloneMediaTarget(trimmed, notePath) else null
        val matched =
            target != null &&
                (target.assetPath == targetAssetPath || target.fallbackAssetPath == targetAssetPath)
        if (matched) {
            removed += 1
        } else {
            kept.add(line)
        }
    }
    return if (removed == 0) {
        MediaRemovalResult(body, 0)
    } else {
        MediaRemovalResult(compactAdjacentBlankLines(kept).joinToString(lineEnding), removed)
    }
}

private fun updateFenceState(
    trimmed: String,
    currentMarker: Char?,
    currentLen: Int,
): Pair<Char?, Int> {
    val first = trimmed.firstOrNull()
    val result =
        when {
            currentMarker == null && (first == '`' || first == '~') -> {
                val run = trimmed.takeWhile { it == first }.length
                if (run >= FENCE_MIN_LEN) first to run else null to 0
            }
            currentMarker != null && first == currentMarker -> {
                val run = trimmed.takeWhile { it == currentMarker }.length
                val closing = run >= currentLen && trimmed.drop(run).isBlank()
                if (closing) null to 0 else currentMarker to currentLen
            }
            else -> currentMarker to currentLen
        }
    return result
}

private fun compactAdjacentBlankLines(lines: List<String>): List<String> {
    val out = ArrayList<String>(lines.size)
    lines.forEach { line ->
        val skip = line.isBlank() && (out.isEmpty() || out.last().isBlank())
        if (!skip) out.add(line)
    }
    while (out.isNotEmpty() && out.last().isBlank()) out.removeAt(out.lastIndex)
    return out
}

fun WorkspaceController.removeMediaReference(
    moduleId: String,
    assetPath: String,
    onRemoved: () -> Unit = {},
) = work {
    val current = mutable.value
    if (!current.attached) throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    if (current.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或明确放弃当前未保存修改，再移除媒体")
    if (current.reconciliationBlocked || current.recycleOverlay || current.review != null) {
        throw WorkspaceFailure(FailureKind.INPUT, "请先完成当前冲突或恢复检查，再移除媒体")
    }
    val editingSameModule = current.editor?.takeIf { it.module == moduleId }
    val session =
        editingSameModule
            ?: (request(WorkspaceCommand.BeginEdit(moduleId)) as? WorkspaceReply.Editing)?.editor
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "无法打开笔记以移除媒体")
    val removal =
        removeMediaReferenceFromBody(
            body = session.body,
            targetAssetPath = assetPath,
            notePath = session.targetPath.ifBlank { null },
        )
    if (removal.removedCount == 0) {
        throw WorkspaceFailure(FailureKind.INPUT, "未找到该媒体的独立引用行，请进入完整编辑器手动编辑")
    }
    val saveReply =
        request(
            WorkspaceCommand.SaveEdit(
                session.token,
                session.title,
                session.color,
                removal.updatedBody,
            )
        )
    if (committed(saveReply)) {
        finishMediaReferenceRemoval(moduleId, editingSameModule != null)
        onRemoved()
    }
}

private suspend fun WorkspaceController.finishMediaReferenceRemoval(
    moduleId: String,
    keepEditorOpen: Boolean,
) {
    drafts.clear()
    load(mutable.value.scene?.canvas)
    val refreshedEditor =
        if (keepEditorOpen) {
            (request(WorkspaceCommand.BeginEdit(moduleId)) as? WorkspaceReply.Editing)?.editor
        } else {
            null
        }
    val notice = "已从笔记移除该媒体引用（可在「媒体清理」释放原文件）"
    mutable.update { screen ->
        screen.copy(
            editor = if (keepEditorOpen) refreshedEditor ?: screen.editor else screen.editor,
            draft = if (keepEditorOpen) refreshedEditor ?: screen.draft else screen.draft,
            notice = notice,
        )
    }
    loadPreviews(listOf(moduleId))
}

fun WorkspaceController.recycleBlankUnplacedModules(candidateIds: List<String>) = work {
    requireRecycleReady()
    if (mutable.value.reconciliationBlocked || mutable.value.review != null) {
        throw WorkspaceFailure(FailureKind.INPUT, "请先刷新画布或完成恢复检查，再清理空白模块")
    }
    val uniqueIds = candidateIds.distinct()
    if (uniqueIds.isEmpty()) return@work
    val outcome = runBlankUnplacedBatch(uniqueIds)
    if (!outcome.halted) {
        load(mutable.value.scene?.canvas)
        if (mutable.value.search != null || mutable.value.searchOpen) refreshTagSearch()
        mutable.update {
            it.copy(notice = formatBlankCleanupNotice(outcome.recycled, outcome.skipped))
        }
    }
}

private data class BlankBatchOutcome(val recycled: Int, val skipped: Int, val halted: Boolean)

private suspend fun WorkspaceController.runBlankUnplacedBatch(
    uniqueIds: List<String>
): BlankBatchOutcome {
    var recycled = 0
    var skipped = 0
    var halted = false
    for (moduleId in uniqueIds) {
        if (halted) break
        when (recycleSingleBlankUnplaced(moduleId)) {
            BlankCleanupStep.RECYCLED -> recycled += 1
            BlankCleanupStep.SKIPPED -> skipped += 1
            BlankCleanupStep.HALTED -> halted = true
        }
    }
    return BlankBatchOutcome(recycled, skipped, halted)
}

private fun formatBlankCleanupNotice(recycled: Int, skipped: Int): String =
    when {
        recycled > 0 && skipped > 0 -> "已将 $recycled 个空白未放置模块移入回收站（已跳过 $skipped 个非空或已放置模块）"
        recycled > 0 -> "已将 $recycled 个空白未放置模块移入回收站"
        else -> "未发现可清理的空白未放置模块"
    }

private enum class BlankCleanupStep {
    RECYCLED,
    SKIPPED,
    HALTED,
}

private suspend fun WorkspaceController.recycleSingleBlankUnplaced(
    moduleId: String
): BlankCleanupStep {
    val editor = (request(WorkspaceCommand.BeginEdit(moduleId)) as? WorkspaceReply.Editing)?.editor
    val isBlank =
        editor != null && editor.title.isBlank() && editor.body.isBlank() && editor.tags.isEmpty()
    val step =
        when {
            editor == null -> BlankCleanupStep.HALTED
            !isBlank -> BlankCleanupStep.SKIPPED
            else -> commitUnplacedModuleRemoval(moduleId)
        }
    return step
}

private suspend fun WorkspaceController.commitUnplacedModuleRemoval(
    moduleId: String
): BlankCleanupStep {
    val preview =
        requestRecyclePreview(
            RecycleAction.PreviewRemoval(moduleId, global = true),
            mutable.value.scene?.token,
        )
    val unplaced = preview.impact.occurrences.isEmpty() && preview.impact.canvases.isEmpty()
    return if (!unplaced) {
        BlankCleanupStep.SKIPPED
    } else {
        val committedOk =
            committed(request(WorkspaceCommand.Recycle(RecycleAction.Commit(preview.token))))
        if (committedOk) {
            val latest =
                fetchScene(WorkspaceCommand.Load(mutable.value.scene?.canvas), token = null)
            mutable.update { it.copy(scene = latest) }
            BlankCleanupStep.RECYCLED
        } else {
            BlankCleanupStep.HALTED
        }
    }
}

package com.dian.model

import kotlinx.coroutines.flow.update

data class DiaryTarget(
    val workspace: String,
    val canvas: String,
    val track: String?,
    val day: String,
)

internal fun Scene.diaryCandidates(target: DiaryTarget): List<NodeInfo> {
    if (workspace != target.workspace || canvas != target.canvas) return emptyList()
    return nodes.filter { node ->
        val normal = node.schedule == null || node.schedule == ScheduleStatus.NORMAL
        normal && node.parent == null && node.track == target.track && node.event?.day == target.day
    }
}

internal suspend fun WorkspaceController.openExistingDiary(
    scene: Scene,
    target: DiaryTarget,
): Boolean {
    val choices = scene.diaryCandidates(target)
    if (choices.isEmpty()) return false
    val preferred = diarySelections[target]
    val match = choices.singleOrNull() ?: choices.find { it.id == preferred }
    if (match == null) {
        mutable.update { it.copy(diaryChoice = target) }
    } else openDiaryEditor(match)
    return true
}

fun WorkspaceController.diaryChoices(target: DiaryTarget): List<NodeInfo> =
    state.value.scene?.diaryCandidates(target).orEmpty()

fun WorkspaceController.dismissDiaryChoice() {
    mutable.update { it.copy(diaryChoice = null) }
}

fun WorkspaceController.chooseDiary(target: DiaryTarget, id: String) = work {
    val screen = mutable.value
    if (screen.diaryChoice != target || screen.dirty || screen.editor != null) {
        throw WorkspaceFailure(FailureKind.STALE_SESSION, "记录位置已变化，请重新选择")
    }
    val choice =
        diaryChoices(target).singleOrNull { it.id == id }
            ?: throw WorkspaceFailure(FailureKind.STALE_SESSION, "日记已变化，请重新选择")
    openDiaryEditor(choice)
    diarySelections[target] = choice.id
    dismissDiaryChoice()
}

private suspend fun WorkspaceController.openDiaryEditor(node: NodeInfo) {
    drafts.requireEditable()
    val started =
        (request(WorkspaceCommand.BeginEdit(node.module)) as? WorkspaceReply.Editing)?.editor
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "没有返回受检编辑会话")
    mutable.update {
        it.copy(
            selectedNode = node.id,
            activeTool = null,
            editor = started,
            draft = started,
            occurrence = node.id,
            quickOccurrenceEdits = null,
            quickDocumentRefreshPending = false,
            editorPresentation = EditorPresentation.QUICK_SHEET,
            locatedParagraph = null,
        )
    }
    focusTimelineOccurrence(node.id)
}

internal suspend fun WorkspaceController.diaryScene(canvasId: String): Scene {
    val initial = mutable.value.scene
    initial?.canvases?.find { it.id == canvasId && it.narrative == Narrative.TIMELINE }
        ?: throw WorkspaceFailure(FailureKind.INPUT, "请选择有效的时间线画布")
    if (initial.canvas != canvasId) load(canvasId)
    val scene = mutable.value.scene
    if (scene == null || scene.workspace != initial.workspace || scene.canvas != canvasId) {
        throw WorkspaceFailure(FailureKind.STALE_SESSION, "日记位置已变化")
    }
    return scene
}

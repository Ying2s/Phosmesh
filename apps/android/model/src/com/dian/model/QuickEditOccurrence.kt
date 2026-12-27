package com.dian.model

import kotlinx.coroutines.flow.update

private const val SCHEMA_MULTITRACK = 3

fun WorkspaceController.stageQuickOccurrenceEdits(
    occurrenceId: String,
    change: QuickOccurrenceEdits.() -> QuickOccurrenceEdits,
) {
    mutable.update { screen ->
        val editable = !screen.busy && !screen.quickDocumentRefreshPending
        if (!screen.isQuickEditSheet() || !editable || screen.occurrence != occurrenceId) {
            screen
        } else {
            val requested = (screen.quickOccurrenceEdits ?: QuickOccurrenceEdits()).change()
            screen.copy(
                quickOccurrenceEdits = requested.takeUnless { it == QuickOccurrenceEdits() }
            )
        }
    }
}

internal suspend fun WorkspaceController.applyQuickOccurrenceEdits(
    moduleId: String,
    occId: String,
    edits: QuickOccurrenceEdits,
): Boolean {
    val scene = mutable.value.scene ?: throw WorkspaceFailure(FailureKind.CLOSED, "工作区未打开")
    val target =
        scene.nodes.find { it.id == occId && it.module == moduleId }
            ?: throw WorkspaceFailure(FailureKind.INPUT, "原画布位置已不可用，位置修改尚未保存")
    val actions = buildQuickGraphEdits(scene, target, edits)
    if (actions.isNotEmpty() && !committed(request(WorkspaceCommand.Graph(false, actions)))) {
        return false
    }
    mutable.update { it.copy(quickOccurrenceEdits = null) }
    if (actions.isNotEmpty()) {
        mutable.update { it.copy(notice = "位置修改已保存，正在重新读取") }
        load(scene.canvas)
    }
    return true
}

private fun WorkspaceController.buildQuickGraphEdits(
    scene: Scene,
    target: NodeInfo,
    edits: QuickOccurrenceEdits,
): List<GraphAction> {
    val narrative = scene.canvases.find { it.id == scene.canvas }?.narrative
    val graphEdits = mutableListOf<GraphAction>()
    if (edits.geometry != null && target.geometry != edits.geometry) {
        val resolved =
            resolveResizeEdits(scene, target.id, edits.geometry, narrative)
                ?: throw WorkspaceFailure(
                    FailureKind.INPUT,
                    mutable.value.notice ?: "当前节点尺寸调整被冲突约束拒绝",
                )
        graphEdits.addAll(resolved)
    }
    appendQuickScheduleAndDateEdits(scene, target, narrative, edits, graphEdits)
    return graphEdits
}

private fun appendQuickScheduleAndDateEdits(
    scene: Scene,
    target: NodeInfo,
    narrative: Narrative?,
    edits: QuickOccurrenceEdits,
    out: MutableList<GraphAction>,
) {
    if (edits.schedule != null && target.schedule != edits.schedule) {
        out.add(GraphAction.SetSchedule(target.id, edits.schedule))
    }
    val freeChild =
        (scene.graphSchema ?: 1) >= SCHEMA_MULTITRACK &&
            narrative == Narrative.TIMELINE &&
            target.parent != null
    when {
        edits.clearFreeChildDate -> {
            if (target.event != null) out.add(GraphAction.SetFreeChildDate(target.id, null))
        }
        edits.event != null && target.event != edits.event ->
            out.add(
                if (freeChild) GraphAction.SetFreeChildDate(target.id, edits.event)
                else GraphAction.SetEventDate(target.id, edits.event)
            )
    }
}

internal fun buildQuickSaveCommand(editor: Editor, draft: Editor): WorkspaceCommand.SaveEdit =
    when (val plan = editor.quickBody) {
        QuickBodyEditability.FullBody ->
            WorkspaceCommand.SaveEdit(draft.token, draft.title, draft.color, draft.body, null)
        is QuickBodyEditability.MarkedSegments -> {
            val patches =
                QuickBodyCodec.extractSegments(draft.body, plan)
                    ?: throw WorkspaceFailure(FailureKind.INPUT, "区块标记结构已破坏，请在完整编辑器中保存")
            WorkspaceCommand.SaveEdit(draft.token, draft.title, draft.color, draft.body, patches)
        }
        is QuickBodyEditability.Unsupported -> {
            if (draft.body != editor.body) throw WorkspaceFailure(FailureKind.INPUT, plan.reason)
            WorkspaceCommand.SaveEdit(draft.token, draft.title, draft.color, editor.body, null)
        }
    }

internal suspend fun WorkspaceController.beginTodayQuickEdit(
    moduleId: String
): Pair<Editor?, String> {
    val state = mutable.value
    val blockedByDraft = state.draftCandidates.any { it.workspace == state.scene?.workspace }
    if (blockedByDraft || state.dirty) {
        return null to "已记今天，可继续补充标题、内容或日程"
    }
    return try {
        val editor =
            (request(WorkspaceCommand.BeginEdit(moduleId)) as? WorkspaceReply.Editing)?.editor
        val msg = if (editor != null) "已记今天，可直接编辑标题、内容或日程" else "已记今天，可继续补充标题、内容或日程"
        editor to msg
    } catch (failure: WorkspaceFailure) {
        null to (failure.message ?: "已记今天，可继续补充标题、内容或日程")
    }
}

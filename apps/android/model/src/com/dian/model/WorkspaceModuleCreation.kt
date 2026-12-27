package com.dian.model

import kotlinx.coroutines.flow.update

fun WorkspaceController.addModule(
    title: String,
    color: String,
    body: String,
    parent: String?,
    event: EventFields?,
    order: String,
    track: String? = null,
    schedule: ScheduleStatus? = null,
) = work {
    createPlacedModule(
        title,
        color,
        body,
        NodeDraftSpec(
            newIdentity(),
            mutable.value.scene?.canvas ?: throw WorkspaceFailure(FailureKind.INPUT, "请先进入画布"),
            parent,
            event,
            order,
            track,
            schedule,
        ),
    )
}

internal suspend fun WorkspaceController.createPlacedModule(
    title: String,
    color: String,
    body: String,
    spec: NodeDraftSpec,
): Boolean {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或明确放弃草稿")
    drafts.clear()
    val scene = placementScene(spec.canvas)
    val canvas = spec.canvas
    val module = spec.module
    checkedPlacement(scene, spec)
    if (committed(request(WorkspaceCommand.CreateModule(module, title, color, body)))) {
        mutable.update { it.copy(notice = "模块已保存；正在关联到画布") }
        try {
            load(canvas, rebind = true)
            val currentScene = mutable.value.scene ?: scene
            val placement = checkedPlacement(currentScene, spec)
            if (committed(request(WorkspaceCommand.Graph(false, placement.edits)))) {
                load(canvas)
                mutable.update {
                    it.copy(notice = "模块与画布关联已保存", editor = null, draft = null, occurrence = null)
                }
                return true
            }
        } catch (failure: WorkspaceFailure) {
            mutable.update {
                it.copy(notice = "模块已保存，但画布关联未完成；可在画布「引用已有」或检索页重新引用。")
            }
            throw failure
        }
    }
    return false
}

private fun WorkspaceController.placementScene(expectedCanvas: String): Scene {
    val scene = mutable.value.scene ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    val failure =
        when (scene.canvas) {
            expectedCanvas -> return scene
            null -> WorkspaceFailure(FailureKind.INPUT, "请先进入画布")
            else -> WorkspaceFailure(FailureKind.STALE_SESSION, "画布已变化")
        }
    throw failure
}

private fun checkedPlacement(scene: Scene, spec: NodeDraftSpec): PlannedPlacement =
    planNodeEdits(scene, spec).also { plan ->
        plan.rejection?.let { throw WorkspaceFailure(FailureKind.INPUT, it) }
    }

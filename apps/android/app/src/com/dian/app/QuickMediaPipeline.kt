package com.dian.app

import com.dian.model.Editor
import com.dian.model.MediaKind
import com.dian.model.MediaUploadRequest
import com.dian.model.WorkspaceScreen
import com.dian.model.addModule
import com.dian.model.publishMedia
import com.dian.model.publishVideoLink
import com.dian.model.quickEdit
import com.dian.model.saveQuickEdit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val QUICK_STEP_TIMEOUT_MS = 20_000L
private const val VOICE_PREFIX = "🎙 "

internal fun submitQuickMediaCreation(
    host: AppMediaHost,
    session: QuickCreationSession,
    title: String,
    payload: QuickMediaPayload,
    motion: CanvasMotionCoordinator?,
) {
    host.scope.launch {
        val currentScreen = host.controller.state.value
        val scene = validateQuickCreateSession(currentScreen, session)
        if (scene == null) {
            host.onDialogError("工作区或画布状态已变化，已取消创建媒体卡片")
            return@launch
        }
        host.quickMedia.updateVoiceAndRunning(voiceSession = null, runningLabel = "正在创建媒体卡片…")
        val placement = buildQuickNodePlacement(host.controller, currentScreen, scene)
        val baselineIds = scene.nodes.mapTo(HashSet()) { it.id }
        motion?.armStandaloneCreation(scene, highlightCreated = true)
        host.controller.addModule(
            title = title,
            color = currentScreen.interaction.style.color,
            body = "",
            parent = null,
            event = placement.event,
            order = "0",
            track = placement.track,
            schedule = placement.schedule,
        )
        val afterCreate =
            awaitStep(host) { s ->
                !s.busy &&
                    (s.error != null ||
                        s.review != null ||
                        s.scene?.nodes?.any { it.id !in baselineIds } == true)
            }
        val created = afterCreate?.scene?.nodes?.firstOrNull { it.id !in baselineIds }
        if (created == null || afterCreate.error != null || afterCreate.review != null) {
            host.quickMedia.updateVoiceAndRunning(runningLabel = null)
            host.onDialogError(afterCreate?.error?.message ?: "未能创建媒体卡片，请稍后重试")
            return@launch
        }
        attachAndSaveQuickMedia(host, session, created.module, created.id, title, payload)
    }
}

internal fun retryQuickMediaAttachment(host: AppMediaHost, failure: QuickMediaPartialFailure) {
    val session = QuickCreationSession(failure.workspaceId, failure.canvasId)
    val screen = host.controller.state.value
    if (validateQuickCreateSession(screen, session, failure.moduleId) == null) {
        host.onDialogError("当前工作区或画布状态不允许继续附加，原节点已保留")
        return
    }
    host.quickMedia.recordPartialFailure(null)
    host.quickMedia.updateVoiceAndRunning(runningLabel = "正在重试附加媒体…")
    host.scope.launch {
        attachAndSaveQuickMedia(
            host,
            session,
            failure.moduleId,
            failure.nodeId,
            failure.title,
            failure.payload,
        )
    }
}

private suspend fun attachAndSaveQuickMedia(
    host: AppMediaHost,
    session: QuickCreationSession,
    moduleId: String,
    nodeId: String,
    title: String,
    payload: QuickMediaPayload,
) {
    val draftResult = ensureQuickEditDraft(host, moduleId, nodeId)
    val draft = draftResult.getOrNull()
    val stepError =
        if (draft == null) {
            draftResult.exceptionOrNull()?.message ?: "无法打开新建节点草稿"
        } else {
            applyAndSaveQuickMediaDraft(host, draft, payload)
        }
    if (stepError == null) {
        host.quickMedia.updateVoiceAndRunning(runningLabel = null)
        host.quickMedia.recordPartialFailure(null)
    } else {
        host.quickMedia.recordPartialFailure(
            QuickMediaPartialFailure(
                session.workspaceId,
                session.canvasId,
                moduleId,
                nodeId,
                title,
                payload,
                stepError,
            )
        )
    }
}

private suspend fun ensureQuickEditDraft(
    host: AppMediaHost,
    moduleId: String,
    nodeId: String,
): Result<Editor> {
    val initial = host.controller.state.value
    val active =
        if (initial.editor?.module == moduleId && initial.draft?.module == moduleId) {
            initial
        } else {
            host.controller.quickEdit(moduleId, nodeId)
            awaitStep(host) { s ->
                !s.busy && (s.error != null || s.review != null || s.editor?.module == moduleId)
            }
        }
    val draft = active?.draft?.takeIf { it.module == moduleId }
    val error = active?.error?.message ?: "无法打开新建节点草稿"
    return if (draft != null && active.error == null && active.review == null) {
        Result.success(draft)
    } else {
        Result.failure(IllegalStateException(error))
    }
}

private suspend fun applyAndSaveQuickMediaDraft(
    host: AppMediaHost,
    draft: Editor,
    payload: QuickMediaPayload,
): String? {
    val current = host.controller.state.value
    var failureMsg: String? = null
    if (!current.documentDirty && !current.quickDocumentRefreshPending) {
        val inserted = publishPayloadIntoDraft(host, draft.token, payload)
        if (inserted == null) {
            failureMsg = host.controller.state.value.error?.message ?: "写入受控媒体失败"
        } else {
            host.controller.draft(
                draft.title,
                draft.color,
                appendQuickMarkdown(draft.body, inserted),
            )
        }
    }
    return failureMsg ?: saveAndCheckQuickEdit(host)
}

private suspend fun saveAndCheckQuickEdit(host: AppMediaHost): String? {
    host.controller.saveQuickEdit()
    val saved =
        awaitStep(host) { s ->
            !s.busy &&
                (s.error != null || s.review != null || (s.editor == null && s.draft == null))
        }
    val savedHealthy = saved != null && saved.error == null && saved.review == null
    return if (!savedHealthy || saved.editor != null) {
        saved?.error?.message ?: "保存快捷修改失败"
    } else {
        null
    }
}

private suspend fun publishPayloadIntoDraft(
    host: AppMediaHost,
    editToken: String,
    payload: QuickMediaPayload,
): String? {
    var insertedMd: String? = null
    when (payload) {
        is QuickMediaPayload.Image ->
            host.controller.publishMedia(
                MediaUploadRequest(
                    editToken,
                    MediaKind.IMAGE,
                    payload.extension,
                    payload.label,
                    payload.bytes,
                ),
                onInserted = { insertedMd = it },
            )
        is QuickMediaPayload.Audio -> {
            val label = "$VOICE_PREFIX${formatDurationMs(payload.durationMs)}"
            host.controller.publishMedia(
                MediaUploadRequest(editToken, MediaKind.AUDIO, "m4a", label, payload.bytes),
                onInserted = { insertedMd = it },
            )
        }
        is QuickMediaPayload.Video ->
            host.controller.publishVideoLink(editToken, payload.payload) { insertedMd = it }
    }
    awaitStep(host) { s -> !s.busy && (s.error != null || s.review != null || insertedMd != null) }
    return insertedMd
}

private suspend fun awaitStep(
    host: AppMediaHost,
    predicate: (WorkspaceScreen) -> Boolean,
): WorkspaceScreen? =
    withTimeoutOrNull(QUICK_STEP_TIMEOUT_MS) { host.controller.state.first(predicate) }

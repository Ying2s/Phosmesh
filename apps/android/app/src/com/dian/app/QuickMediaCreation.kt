package com.dian.app

import com.dian.model.EventFields
import com.dian.model.Narrative
import com.dian.model.Scene
import com.dian.model.ScheduleStatus
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.currentDay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

private const val MULTITRACK_GRAPH_SCHEMA = 3

internal data class QuickCreationSession(val workspaceId: String, val canvasId: String)

internal sealed interface QuickMediaPayload {
    class Image(val extension: String, val label: String, val bytes: ByteArray) : QuickMediaPayload

    class Video(val payload: com.dian.model.VideoLinkPayload) : QuickMediaPayload

    class Audio(val durationMs: Long, val bytes: ByteArray) : QuickMediaPayload
}

internal data class QuickMediaPartialFailure(
    val workspaceId: String,
    val canvasId: String,
    val moduleId: String,
    val nodeId: String,
    val title: String,
    val payload: QuickMediaPayload,
    val message: String,
)

internal data class QuickMediaUiState(
    val chooserSession: QuickCreationSession? = null,
    val voiceSession: QuickCreationSession? = null,
    val runningLabel: String? = null,
    val partialFailure: QuickMediaPartialFailure? = null,
)

internal data class QuickNodePlacement(
    val event: EventFields?,
    val track: String?,
    val schedule: ScheduleStatus?,
)

internal class QuickMediaCoordinator {
    private val mutableUi = MutableStateFlow(QuickMediaUiState())
    val uiState: StateFlow<QuickMediaUiState> = mutableUi.asStateFlow()
    internal var motionCoordinator: CanvasMotionCoordinator? = null

    fun openChooser(screen: WorkspaceScreen, onError: (String) -> Unit) {
        val scene = screen.scene
        val canvasId = scene?.canvas
        val blocked = screen.busy || screen.dirty || isSceneBlocked(screen)
        when {
            scene == null || canvasId == null -> onError("请先进入画布再创建媒体卡片")
            blocked -> onError("请先保存或放弃当前修改，再创建媒体卡片")
            else ->
                mutableUi.update {
                    it.copy(chooserSession = QuickCreationSession(scene.workspace, canvasId))
                }
        }
    }

    fun dismissChooser() {
        mutableUi.update { it.copy(chooserSession = null) }
    }

    fun updateVoiceAndRunning(
        voiceSession: QuickCreationSession? = mutableUi.value.voiceSession,
        runningLabel: String? = mutableUi.value.runningLabel,
    ) {
        mutableUi.update {
            it.copy(
                chooserSession = null,
                voiceSession = voiceSession,
                runningLabel = runningLabel,
            )
        }
    }

    fun cancelForBackground() {
        mutableUi.update { it.copy(chooserSession = null, voiceSession = null) }
    }

    fun recordPartialFailure(failure: QuickMediaPartialFailure?) {
        mutableUi.update { it.copy(runningLabel = null, partialFailure = failure) }
    }
}

internal fun validateQuickCreateSession(
    screen: WorkspaceScreen,
    session: QuickCreationSession,
    allowModuleDraftId: String? = null,
): Scene? {
    val scene = screen.scene ?: return null
    val sameLocation = scene.workspace == session.workspaceId && scene.canvas == session.canvasId
    val dirtyOk =
        !screen.dirty || (allowModuleDraftId != null && screen.editor?.module == allowModuleDraftId)
    val stateOk = !screen.busy && screen.error == null && screen.review == null
    val canSubmit = sameLocation && dirtyOk && stateOk
    return if (canSubmit && !screen.recycleOverlay) scene else null
}

internal fun buildQuickNodePlacement(
    controller: WorkspaceController,
    screen: WorkspaceScreen,
    scene: Scene,
): QuickNodePlacement {
    val style = screen.interaction.style
    val narrative = scene.canvases.find { it.id == scene.canvas }?.narrative
    val isTimeline = narrative == Narrative.TIMELINE
    val multitrack = (scene.graphSchema ?: 1) >= MULTITRACK_GRAPH_SCHEMA
    val event =
        if (isTimeline) style.event ?: EventFields(controller.currentDay().toString(), null)
        else null
    val track =
        if (isTimeline && multitrack) style.track ?: scene.tracks.firstOrNull()?.id else null
    val schedule = if (isTimeline && multitrack) style.schedule else null
    return QuickNodePlacement(event, track, schedule)
}

internal fun appendQuickMarkdown(existingBody: String, mediaLine: String): String =
    when {
        existingBody.isBlank() -> mediaLine
        existingBody.endsWith("\n") -> "$existingBody\n$mediaLine"
        else -> "$existingBody\n\n$mediaLine"
    }

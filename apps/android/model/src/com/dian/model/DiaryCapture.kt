package com.dian.model

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.update

class CaptureImage(val extension: String, val label: String, val bytes: ByteArray)

data class DiaryCapture(
    val target: DiaryTarget,
    val started: LocalDateTime,
    val text: String,
    val thought: String,
    val image: CaptureImage? = null,
    val parentId: String? = null,
)

fun WorkspaceController.captureDiary(input: DiaryCapture, onSaved: () -> Unit) = work {
    val screen = mutable.value
    if (
        !screen.canCapture(input.target) ||
            input.started.toLocalDate().toString() != input.target.day
    )
        throw WorkspaceFailure(FailureKind.STALE_SESSION, "工作区或记录位置已变化，请检查")
    if (input.text.isBlank() && input.thought.isBlank() && input.image == null)
        throw WorkspaceFailure(FailureKind.INPUT, "请先写下内容")
    drafts.requireEditable()
    val scene = diaryScene(input.target.canvas)
    val track =
        scene.tracks.singleOrNull { it.id == input.target.track }
            ?: throw WorkspaceFailure(FailureKind.STALE_SESSION, "请选择有效的日记轨道")
    val parent = resolveCaptureParent(input, scene, track) ?: return@work
    val title = input.started.format(DateTimeFormatter.ofPattern("HH:mm"))
    val spec =
        NodeDraftSpec(
            newIdentity(),
            input.target.canvas,
            parent,
            null,
            "0",
            schedule = ScheduleStatus.NORMAL,
        )
    val current = mutable.value.scene ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    planNodeEdits(current, spec).rejection?.let { throw WorkspaceFailure(FailureKind.INPUT, it) }
    val image = input.image?.let { publishCaptureImage(current, it) }
    val body =
        listOfNotNull(image, input.text, input.thought)
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
    if (createPlacedModule(title, track.color, body, spec)) {
        diarySelections[input.target] = parent
        mutable.update { it.copy(notice = "已记入 ${input.target.day} · ${track.name}") }
        onSaved()
    }
}

fun WorkspaceScreen.canCapture(target: DiaryTarget): Boolean =
    scene?.workspace == target.workspace &&
        editor == null &&
        !dirty &&
        !reconciliationBlocked &&
        !recycleOverlay &&
        review == null &&
        !reauthorizationNeeded

private suspend fun WorkspaceController.resolveCaptureParent(
    input: DiaryCapture,
    scene: Scene,
    track: TrackInfo,
): String? {
    val target = input.target
    val candidates = scene.diaryCandidates(target)
    val requested =
        input.parentId ?: diarySelections[target]?.takeIf { id -> candidates.any { it.id == id } }
    return when {
        requested != null ->
            candidates.singleOrNull { it.id == requested }?.id
                ?: throw WorkspaceFailure(FailureKind.STALE_SESSION, "原日记已变化，请重新选择")
        candidates.isEmpty() -> createDiaryRoot(target, track)
        else ->
            candidates.singleOrNull()?.id ?: throw WorkspaceFailure(FailureKind.INPUT, "请选择当日主节点")
    }
}

private suspend fun WorkspaceController.createDiaryRoot(
    target: DiaryTarget,
    track: TrackInfo,
): String? {
    val module = newIdentity()
    val spec =
        NodeDraftSpec(
            module,
            target.canvas,
            null,
            EventFields(target.day, null),
            "0",
            track.id,
            ScheduleStatus.NORMAL,
        )
    if (!createPlacedModule(target.day, track.color, "", spec)) return null
    return mutable.value.scene?.diaryCandidates(target)?.singleOrNull { it.module == module }?.id
        ?: throw WorkspaceFailure(FailureKind.STALE_SESSION, "未能定位已创建的日记")
}

private suspend fun WorkspaceController.publishCaptureImage(
    scene: Scene,
    image: CaptureImage,
): String {
    val media =
        repository as? WorkspaceMediaRepository
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "没有受控附件存储")
    return media
        .publishMedia(
            newIdentity(),
            MediaUploadRequest(
                scene.token,
                MediaKind.IMAGE,
                image.extension,
                image.label,
                image.bytes,
                scene.canvas,
            ),
        )
        .markdown
}

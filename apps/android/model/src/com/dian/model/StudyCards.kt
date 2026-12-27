package com.dian.model

import kotlin.math.ceil

sealed interface StudyCardInput {
    data class Link(val input: String) : StudyCardInput

    class Import(val name: String, val bytes: ByteArray) : StudyCardInput

    class Excerpt(
        val name: String,
        val paper: NoteLinkTarget.Pdf,
        val text: String,
        val image: ByteArray?,
        val region: PaperRegion,
        val imageAspectRatio: Double?,
    ) : StudyCardInput
}

sealed interface StudyCardParent {
    val occurrence: String

    data class Selected(override val occurrence: String) : StudyCardParent

    data class Video(override val occurrence: String, val module: String) : StudyCardParent

    data class Drop(override val occurrence: String) : StudyCardParent
}

data class StudyCardPlacement(
    val workspace: String,
    val canvas: String,
    val event: EventFields?,
    val track: String?,
    val schedule: ScheduleStatus?,
    val point: LayoutPoint?,
    val parent: StudyCardParent? = null,
)

fun WorkspaceController.createStudyCard(
    input: StudyCardInput,
    location: StudyCardPlacement,
    onImported: (NoteLinkTarget.Pdf) -> Unit = {},
) = work {
    val state = mutable.value
    val scene = state.scene ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    val spec = studyCardSpec(input, location, state, scene)
    planNodeEdits(scene, spec).rejection?.let { throw WorkspaceFailure(FailureKind.INPUT, it) }
    var imported: NoteLinkTarget.Pdf? = null
    val command =
        when (input) {
            is StudyCardInput.Link -> WorkspaceCommand.PrepareLinkCard(input.input)
            is StudyCardInput.Import -> {
                val path = publishCardAsset(scene, MediaKind.PDF, "pdf", input.name, input.bytes)
                imported = NoteLinkTarget.Pdf(path, 1)
                WorkspaceCommand.PreparePaperCard(path, 1, input.name, "", null)
            }
            is StudyCardInput.Excerpt -> {
                val image =
                    input.image?.let { publishCardAsset(scene, MediaKind.IMAGE, "png", "摘图", it) }
                WorkspaceCommand.PreparePaperCard(
                    input.paper.path,
                    input.paper.page,
                    input.name,
                    input.text,
                    image,
                    input.region,
                )
            }
        }
    val content =
        request(command) as? WorkspaceReply.CardContent
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "没有返回卡片正文")
    if (createPlacedModule(content.title, state.interaction.style.color, content.body, spec))
        imported?.let(onImported)
}

private fun studyCardSpec(
    input: StudyCardInput?,
    location: StudyCardPlacement,
    state: WorkspaceScreen,
    scene: Scene,
): NodeDraftSpec {
    val sameCanvas = scene.workspace == location.workspace && scene.canvas == location.canvas
    val blocked =
        state.dirty || state.reconciliationBlocked || state.recycleOverlay || state.review != null
    if (!sameCanvas || blocked) {
        throw WorkspaceFailure(FailureKind.STALE_SESSION, "画布已变化，请重新选择摘录位置")
    }
    location.parent?.let { validateExcerptParent(input, location, state, scene, it) }
    val parent = location.parent?.occurrence
    val freeChild = parent != null && (scene.graphSchema ?: 1) >= MULTITRACK_GRAPH_SCHEMA
    return NodeDraftSpec(
        newIdentity(),
        location.canvas,
        parent,
        location.event.takeUnless { freeChild },
        "0",
        location.track.takeUnless { parent != null },
        location.schedule,
        dropPoint = location.point,
        preferredGeometry = (input as? StudyCardInput.Excerpt)?.initialGeometry(),
    )
}

private fun validateExcerptParent(
    input: StudyCardInput?,
    location: StudyCardPlacement,
    state: WorkspaceScreen,
    scene: Scene,
    parent: StudyCardParent,
) {
    val video = parent as? StudyCardParent.Video
    if ((input !is StudyCardInput.Excerpt && video == null) || location.point != null)
        throw WorkspaceFailure(FailureKind.INPUT, "子节点摘录不能同时指定画布落点")
    val selectionChanged =
        parent is StudyCardParent.Selected && state.selectedNode != parent.occurrence
    val node = scene.nodes.find { it.id == parent.occurrence }
    val sourceChanged = video != null && node?.module != video.module
    if (selectionChanged || node == null || sourceChanged)
        throw WorkspaceFailure(FailureKind.STALE_SESSION, "摘录的父节点已变化，请重新选择")
}

private fun StudyCardInput.Excerpt.initialGeometry(): NodeGeometry {
    val imageRatio = imageAspectRatio
    if (imageRatio != null) {
        val width = (256 * imageRatio).coerceIn(176.0, 420.0)
        val height = (width / imageRatio + 44).coerceIn(112.0, 480.0)
        return NodeGeometry(NodeShape.ROUNDED_RECTANGLE, width, height)
    }
    val lineWidths =
        text
            .lineSequence()
            .map { line ->
                line.fold(0) { width, character -> width + if (character.code >= 0x2E80) 2 else 1 }
            }
            .toList()
    val width = ((lineWidths.maxOrNull() ?: 0) * 7.0 + 32).coerceIn(216.0, 420.0)
    val columns = (width - 32) / 7
    val lines = lineWidths.sumOf { ceil(it / columns).coerceAtLeast(1.0) }
    val height = (lines * 19 + 64).coerceIn(112.0, 480.0)
    return NodeGeometry(NodeShape.ROUNDED_RECTANGLE, width, height)
}

private suspend fun WorkspaceController.publishCardAsset(
    scene: Scene,
    kind: MediaKind,
    extension: String,
    label: String,
    bytes: ByteArray,
): String {
    val media =
        repository as? WorkspaceMediaRepository
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "没有受控附件存储")
    return media
        .publishMedia(
            newIdentity(),
            MediaUploadRequest(scene.token, kind, extension, label, bytes, scene.canvas),
        )
        .assetPath
}

fun WorkspaceController.addTextExcerpt(name: String, text: String, target: StudyCardPlacement) =
    work {
        val screen = mutable.value
        val scene = screen.scene ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
        if (text.isBlank() || screen.editor != null)
            throw WorkspaceFailure(FailureKind.INPUT, "请先选中文字并结束编辑")
        val spec = studyCardSpec(null, target, screen, scene)
        createPlacedModule(name, screen.interaction.style.color, text, spec)
    }

fun WorkspaceController.addVideoNote(
    note: WorkspaceCommand.PrepareVideoNote,
    target: StudyCardPlacement,
    onSaved: () -> Unit,
) = work {
    val screen = mutable.value
    val scene = screen.scene ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    if (screen.editor != null) throw WorkspaceFailure(FailureKind.INPUT, "请先结束编辑")
    drafts.requireEditable()
    if (target.track != null && scene.tracks.none { it.id == target.track })
        throw WorkspaceFailure(FailureKind.STALE_SESSION, "视频笔记轨道已变化，请重新选择")
    val spec = studyCardSpec(null, target, screen, scene)
    val content =
        request(note) as? WorkspaceReply.CardContent
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "没有返回视频笔记")
    if (createPlacedModule(content.title, screen.interaction.style.color, content.body, spec))
        onSaved()
}

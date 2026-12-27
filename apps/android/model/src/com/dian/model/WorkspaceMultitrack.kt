package com.dian.model

import kotlinx.coroutines.flow.update

private const val SCHEMA_GEOMETRY = 2
private const val DEFAULT_TRACK_COLOR = "#3B6E8C"

data class ModuleContentInput(val title: String, val color: String, val body: String)

fun WorkspaceController.upgradeMultitrack(
    direction: TimelineDirection = TimelineDirection.VERTICAL,
    trackColor: String = DEFAULT_TRACK_COLOR,
) = work {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或处理草稿")
    val scene = mutable.value.scene ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    if (scene.graphSchema != SCHEMA_GEOMETRY) {
        throw WorkspaceFailure(FailureKind.INPUT, "仅版本 2 图谱可升级到多轨时间线")
    }
    val timelineCanvases = scene.canvases.filter { it.narrative == Narrative.TIMELINE }
    val trackByCanvas = LinkedHashMap<String, String>()
    val canvasSpecs = timelineCanvases.associate { canvas ->
        val trackId = newIdentity()
        trackByCanvas[canvas.id] = trackId
        val spec = TrackSpec(trackId, canvas.title.ifBlank { "主轨道" }, trackColor, 0.0)
        canvas.id to TimelineCanvasUpgradeSpec(direction, listOf(spec))
    }
    val occurrenceTracks =
        scene.timelineOccurrenceCanvas.mapValues { (_, canvasId) ->
            trackByCanvas.getValue(canvasId)
        }
    if (committed(request(WorkspaceCommand.UpgradeMultitrack(canvasSpecs, occurrenceTracks)))) {
        load(scene.canvas)
    }
}

fun WorkspaceController.createTrackWithModule(
    content: ModuleContentInput,
    spec: TrackSpec,
    event: EventFields,
    schedule: ScheduleStatus = ScheduleStatus.NORMAL,
) = work {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或处理草稿")
    drafts.clear()
    val scene = mutable.value.scene ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    val canvas = scene.canvas ?: throw WorkspaceFailure(FailureKind.INPUT, "请先进入画布")
    val module = newIdentity()
    val draftSpec =
        NodeDraftSpec(
            module = module,
            canvas = canvas,
            parent = null,
            event = event,
            order = "0",
            track = spec.id,
            schedule = schedule,
            newTrack = spec,
        )
    val preflight = planNodeEdits(scene, draftSpec)
    if (preflight.rejection != null) throw WorkspaceFailure(FailureKind.INPUT, preflight.rejection)
    if (
        committed(
            request(
                WorkspaceCommand.CreateModule(module, content.title, content.color, content.body)
            )
        )
    ) {
        try {
            load(canvas, rebind = true)
            val currentScene = mutable.value.scene ?: scene
            val placement = planNodeEdits(currentScene, draftSpec)
            if (placement.rejection != null) {
                throw WorkspaceFailure(FailureKind.INPUT, placement.rejection)
            }
            if (committed(request(WorkspaceCommand.Graph(false, placement.edits)))) {
                load(canvas)
                mutable.update {
                    it.copy(notice = "新轨道与首事件已保存", editor = null, draft = null, occurrence = null)
                }
            }
        } catch (failure: WorkspaceFailure) {
            mutable.update {
                it.copy(notice = "模块已保存，但轨道与画布关联未完成；可在画布「引用已有」或检索页重新引用。")
            }
            throw failure
        }
    }
}

fun WorkspaceController.createTrackReferencingModule(
    module: String,
    spec: TrackSpec,
    event: EventFields,
    schedule: ScheduleStatus = ScheduleStatus.NORMAL,
) = work {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或处理草稿")
    drafts.clear()
    val scene = mutable.value.scene ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    val canvas = scene.canvas ?: throw WorkspaceFailure(FailureKind.INPUT, "请先进入画布")
    val placement =
        planNodeEdits(
            scene,
            NodeDraftSpec(module, canvas, null, event, "0", spec.id, schedule, spec),
        )
    if (placement.rejection != null) {
        mutable.update { it.copy(notice = placement.rejection) }
        return@work
    }
    if (committed(request(WorkspaceCommand.Graph(false, placement.edits)))) load(canvas)
}

fun WorkspaceController.changeTimelineDirection(direction: TimelineDirection) {
    val scene = mutable.value.scene ?: return
    val canvas = scene.canvas ?: return
    graph(listOf(GraphAction.ChangeTimelineDirection(canvas, direction)))
}

fun WorkspaceController.setTrackPosition(trackId: String, position: Double) {
    graph(listOf(GraphAction.SetTrackPosition(trackId, position)))
}

fun WorkspaceController.dragTrack(trackId: String, targetPosition: Double) = work {
    val scene = mutable.value.scene ?: return@work
    val direction = scene.canvases.find { it.id == scene.canvas }?.direction ?: return@work
    when (
        val outcome =
            TimelineLayout.resolveTrackDrag(
                nodes = scene.nodes,
                tracks = scene.tracks,
                trackId = trackId,
                targetPosition = targetPosition,
                direction = direction,
                hiddenNodes = scene.hiddenNodes,
                today = todayProvider(),
            )
    ) {
        TrackDragOutcome.Unchanged -> Unit
        is TrackDragOutcome.Rejected -> mutable.update { it.copy(notice = outcome.reason) }
        is TrackDragOutcome.Moved -> {
            val edits = outcome.tracks.map { (id, pos) -> GraphAction.SetTrackPosition(id, pos) }
            if (committed(request(WorkspaceCommand.Graph(false, edits)))) {
                load(scene.canvas)
            }
        }
    }
}

fun WorkspaceController.setOccurrenceSchedule(occurrenceId: String, schedule: ScheduleStatus) {
    graph(listOf(GraphAction.SetSchedule(occurrenceId, schedule)))
}

fun WorkspaceController.setFreeChildDate(occurrenceId: String, event: EventFields?) {
    graph(listOf(GraphAction.SetFreeChildDate(occurrenceId, event)))
}

fun WorkspaceController.previewRestorationWithChoices(
    entry: String,
    placements: List<RestoreDestination>,
    contentPath: String?,
    choices: RestoreExtraChoices,
) = work {
    requireRecycleReady()
    val listing = mutable.value.trash ?: throw WorkspaceFailure(FailureKind.INPUT, "请先打开回收站")
    val preview =
        requestRecyclePreview(
            RecycleAction.PreviewRestoration(
                listing.token,
                entry,
                placements,
                contentPath,
                choices.geometry,
                choices.tracks,
                choices.canvasTracks,
            )
        )
    mutable.update { it.copy(recycleAction = preview) }
}

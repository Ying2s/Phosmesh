package com.dian.model

import java.time.LocalDate
import kotlinx.coroutines.flow.update

private const val DEFAULT_TODAY_COLOR = "#3B6E8C"
private const val SCHEMA_GEOMETRY = 2
private const val SCHEMA_MULTITRACK = 3
private const val TODAY_NODE_SIZE = 160.0

sealed interface TodayEntryPlan {
    val day: String

    data class DirectCreate(
        val canvasId: String,
        val trackId: String?,
        override val day: String,
        val legacySchema: Boolean,
    ) : TodayEntryPlan

    data class ChooseTarget(
        val canvases: List<CanvasInfo>,
        val selectedCanvasId: String,
        val tracksByCanvas: Map<String, List<TrackInfo>>,
        override val day: String,
        val graphSchema: Int,
    ) : TodayEntryPlan

    data class GuideCreateFirstTrack(
        val existingCanvasId: String?,
        override val day: String,
        val needNewCanvas: Boolean,
    ) : TodayEntryPlan
}

object TodayEntryPlanner {
    fun plan(scene: Scene, today: LocalDate): TodayEntryPlan {
        val day = today.toString()
        val schema = scene.graphSchema ?: 1
        val current = scene.canvases.find { it.id == scene.canvas }
        if (current?.narrative == Narrative.TIMELINE) {
            return planForSingleCanvas(current, scene.tracks, day, schema)
        }
        val timelines = scene.canvases.filter { it.narrative == Narrative.TIMELINE }
        return when (timelines.size) {
            0 -> TodayEntryPlan.GuideCreateFirstTrack(null, day, needNewCanvas = true)
            1 -> {
                val single = timelines.single()
                val tracks = tracksForCanvas(scene, single.id)
                planForSingleCanvas(single, tracks, day, schema)
            }
            else -> {
                val byCanvas = timelines.associate { it.id to tracksForCanvas(scene, it.id) }
                TodayEntryPlan.ChooseTarget(timelines, timelines.first().id, byCanvas, day, schema)
            }
        }
    }

    private fun planForSingleCanvas(
        canvas: CanvasInfo,
        tracks: List<TrackInfo>,
        day: String,
        schema: Int,
    ): TodayEntryPlan =
        when {
            schema < SCHEMA_MULTITRACK ->
                TodayEntryPlan.DirectCreate(canvas.id, null, day, legacySchema = true)
            tracks.isEmpty() ->
                TodayEntryPlan.GuideCreateFirstTrack(canvas.id, day, needNewCanvas = false)
            tracks.size == 1 ->
                TodayEntryPlan.DirectCreate(
                    canvas.id,
                    tracks.single().id,
                    day,
                    legacySchema = false,
                )
            else ->
                TodayEntryPlan.ChooseTarget(
                    listOf(canvas),
                    canvas.id,
                    mapOf(canvas.id to tracks),
                    day,
                    schema,
                )
        }

    internal fun tracksForCanvas(scene: Scene, canvasId: String): List<TrackInfo> {
        val source = if (scene.canvas == canvasId) scene.tracks else scene.allTracks
        return source.filter { it.canvas == canvasId }.sortedWith(trackPositionOrder)
    }

    internal fun trackColorFor(scene: Scene, multitrack: Boolean, trackId: String?): String =
        if (multitrack) {
            (scene.allTracks.find { it.id == trackId } ?: scene.tracks.find { it.id == trackId })
                ?.color ?: DEFAULT_TODAY_COLOR
        } else {
            DEFAULT_TODAY_COLOR
        }

    internal fun firstTrackSpec(
        scene: Scene,
        canvasId: String,
        existingCanvasId: String?,
        cleanTitle: String,
        cleanTrack: String,
        color: String,
        createMultitrack: Boolean,
    ): Pair<GraphAction.CreateCanvas?, TrackSpec?> {
        val error =
            when {
                existingCanvasId == null && cleanTitle.isEmpty() -> "请输入时间线画布名称"
                createMultitrack && cleanTrack.isEmpty() -> "请输入首条轨道名称"
                !scene.graphPresent && existingCanvasId != null -> "请先创建画布"
                else -> null
            }
        if (error != null) throw WorkspaceFailure(FailureKind.INPUT, error)
        val createCanvas =
            if (existingCanvasId == null) {
                GraphAction.CreateCanvas(
                    id = canvasId,
                    title = cleanTitle,
                    narrative = Narrative.TIMELINE,
                    owner = null,
                    direction = if (createMultitrack) TimelineDirection.VERTICAL else null,
                )
            } else null
        val trackSpec =
            if (createMultitrack) TrackSpec(newIdentity(), cleanTrack, color, 0.0) else null
        return createCanvas to trackSpec
    }
}

internal fun WorkspaceController.nextFocusRequestId(): Long {
    focusRequestSeq += 1L
    return focusRequestSeq
}

fun WorkspaceController.currentDay(): LocalDate = todayProvider()

internal fun resolveLoadedTimelineFocus(
    screen: WorkspaceScreen,
    scene: Scene,
    changed: Boolean,
    today: LocalDate,
    nextRequestId: () -> Long,
): TimelineFocusState? {
    val canvas = scene.canvases.find { it.id == scene.canvas }
    val isTimeline = canvas?.narrative == Narrative.TIMELINE
    return if (canvas == null || !isTimeline) {
        null
    } else {
        val prev = screen.timelineFocus?.takeIf { it.canvasId == canvas.id }
        val slots = TimelineRulerModel.buildSlots(scene)
        val nodeIds = scene.nodes.mapTo(HashSet()) { it.id }
        when {
            scene.temporaryFocus != null ->
                TimelineFocusState(
                    canvasId = canvas.id,
                    requestId = prev?.requestId ?: 0L,
                    targetOccurrenceId = null,
                    activeOccurrenceId = scene.temporaryFocus,
                    explicit = false,
                    entryConsumed = true,
                )
            changed && screen.editor == null -> {
                val nearestId =
                    TimelineRulerModel.nearestSlotIndex(slots, today)?.let {
                        slots[it].occurrenceId
                    }
                TimelineFocusState(
                    canvasId = canvas.id,
                    requestId = nextRequestId(),
                    targetOccurrenceId = nearestId,
                    activeOccurrenceId = nearestId,
                    explicit = false,
                    entryConsumed = false,
                )
            }
            changed ->
                TimelineFocusState(
                    canvasId = canvas.id,
                    requestId = 0L,
                    targetOccurrenceId = null,
                    activeOccurrenceId = null,
                    explicit = false,
                    entryConsumed = true,
                )
            else -> {
                val preservedActive = prev?.activeOccurrenceId?.takeIf { it in nodeIds }
                TimelineFocusState(
                    canvasId = canvas.id,
                    requestId = prev?.requestId ?: 0L,
                    targetOccurrenceId = null,
                    activeOccurrenceId = preservedActive ?: slots.firstOrNull()?.occurrenceId,
                    explicit = false,
                    entryConsumed = prev?.entryConsumed ?: true,
                )
            }
        }
    }
}

fun WorkspaceController.planTodayEntry(): TodayEntryPlan? =
    mutable.value.scene?.let { TodayEntryPlanner.plan(it, todayProvider()) }

fun WorkspaceController.consumeTimelineEntryFocus(requestId: Long) {
    mutable.update { screen ->
        val focus = screen.timelineFocus
        if (focus != null && focus.requestId == requestId && !focus.entryConsumed) {
            screen.copy(timelineFocus = focus.copy(entryConsumed = true, targetOccurrenceId = null))
        } else {
            screen
        }
    }
}

fun WorkspaceController.focusTimelineOccurrence(occurrenceId: String, explicit: Boolean = true) {
    val canvasId = mutable.value.scene?.canvas ?: return
    mutable.update { screen ->
        screen.copy(
            timelineFocus =
                TimelineFocusState(
                    canvasId = canvasId,
                    requestId = nextFocusRequestId(),
                    targetOccurrenceId = occurrenceId,
                    activeOccurrenceId = occurrenceId,
                    explicit = explicit,
                    entryConsumed = true,
                )
        )
    }
}

fun WorkspaceController.recordToday(canvasId: String, trackId: String?) = work {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或明确放弃草稿")
    val day = todayProvider().toString()
    val scene = diaryScene(canvasId)
    if (openExistingDiary(scene, DiaryTarget(scene.workspace, canvasId, trackId, day))) return@work
    drafts.clear()
    val multitrack = (scene.graphSchema ?: 1) >= SCHEMA_MULTITRACK
    val module = newIdentity()
    val occurrenceId = newIdentity()
    val color = TodayEntryPlanner.trackColorFor(scene, multitrack, trackId)
    val spec =
        NodeDraftSpec(
            module = module,
            canvas = canvasId,
            parent = null,
            event = EventFields(day, null),
            order = "0",
            track = if (multitrack) trackId else null,
            schedule = if (multitrack) ScheduleStatus.NORMAL else null,
        )
    val preflight = planNodeEdits(scene, spec, occurrenceId)
    if (preflight.rejection != null) throw WorkspaceFailure(FailureKind.INPUT, preflight.rejection)
    if (committed(request(WorkspaceCommand.CreateModule(module, "", color, "")))) {
        commitTodayGraph(canvasId, spec, occurrenceId, createCanvasAction = null)
    }
}

fun WorkspaceController.recordTodayWithFirstTrack(
    existingCanvasId: String?,
    canvasTitle: String,
    trackName: String,
    trackColor: String = DEFAULT_TODAY_COLOR,
) = work {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或明确放弃草稿")
    drafts.clear()
    val scene = mutable.value.scene ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    val canvasId = existingCanvasId ?: newIdentity()
    val color = trackColor.trim().ifEmpty { DEFAULT_TODAY_COLOR }
    val createMultitrack = !scene.graphPresent || (scene.graphSchema ?: 1) >= SCHEMA_MULTITRACK
    val (createAction, trackSpec) =
        TodayEntryPlanner.firstTrackSpec(
            scene,
            canvasId,
            existingCanvasId,
            canvasTitle.trim(),
            trackName.trim(),
            color,
            createMultitrack,
        )
    val module = newIdentity()
    val occurrenceId = newIdentity()
    val spec =
        NodeDraftSpec(
            module = module,
            canvas = canvasId,
            parent = null,
            event = EventFields(todayProvider().toString(), null),
            order = "0",
            track = trackSpec?.id,
            schedule = if (createMultitrack) ScheduleStatus.NORMAL else null,
            newTrack = trackSpec,
        )
    if (committed(request(WorkspaceCommand.CreateModule(module, "", color, "")))) {
        commitTodayGraph(canvasId, spec, occurrenceId, createAction)
    }
}

private suspend fun WorkspaceController.commitTodayGraph(
    canvasId: String,
    spec: NodeDraftSpec,
    occurrenceId: String,
    createCanvasAction: GraphAction.CreateCanvas?,
) {
    val creatingGraph = !(mutable.value.scene?.graphPresent ?: true)
    try {
        val loadTarget = if (createCanvasAction != null) null else canvasId
        load(loadTarget, rebind = true)
        val currentScene = requireNotNull(mutable.value.scene)
        val nodeEdits =
            buildTodayEdits(currentScene, spec, occurrenceId, createCanvasAction != null)
        val edits = listOfNotNull(createCanvasAction) + nodeEdits
        val cmd =
            WorkspaceCommand.Graph(
                create = creatingGraph,
                edits = edits,
                geometryGraph = false,
                multitrackGraph = creatingGraph,
            )
        if (committed(request(cmd))) {
            load(canvasId)
            val (started, hint) = beginTodayQuickEdit(spec.module)
            mutable.update { screen ->
                screen.copy(
                    selectedNode = occurrenceId,
                    activeTool = null,
                    editor = started,
                    draft = started,
                    quickOccurrenceEdits = null,
                    quickDocumentRefreshPending = false,
                    occurrence = if (started != null) occurrenceId else null,
                    editorPresentation =
                        if (started != null) EditorPresentation.QUICK_SHEET
                        else EditorPresentation.FULL_SCREEN,
                    locatedParagraph = null,
                    timelineFocus =
                        TimelineFocusState(
                            canvasId = canvasId,
                            requestId = nextFocusRequestId(),
                            targetOccurrenceId = occurrenceId,
                            activeOccurrenceId = occurrenceId,
                            explicit = true,
                            entryConsumed = true,
                        ),
                    notice = hint,
                )
            }
        }
    } catch (failure: WorkspaceFailure) {
        mutable.update {
            it.copy(notice = "模块已保存，但画布关联未完成；可在画布「引用已有」或检索页重新引用。")
        }
        throw failure
    }
}

private fun buildTodayEdits(
    scene: Scene,
    spec: NodeDraftSpec,
    occurrenceId: String,
    forNewCanvas: Boolean,
): List<GraphAction> {
    if (!forNewCanvas) {
        val placement = planNodeEdits(scene, spec, occurrenceId)
        if (placement.rejection != null)
            throw WorkspaceFailure(FailureKind.INPUT, placement.rejection)
        return placement.edits
    }
    val createMultitrack = !scene.graphPresent || (scene.graphSchema ?: 1) >= SCHEMA_MULTITRACK
    val geometry =
        if (createMultitrack || (scene.graphSchema ?: 1) >= SCHEMA_GEOMETRY) {
            NodeGeometry(NodeShape.CIRCLE, TODAY_NODE_SIZE, TODAY_NODE_SIZE)
        } else null
    val trackSpec = spec.newTrack
    return if (createMultitrack && trackSpec != null) {
        listOf(
            GraphAction.CreateTrackWithEvent(
                TrackInfo(trackSpec.id, spec.canvas, trackSpec.name, trackSpec.color, 0.0),
                buildAddNode(
                    spec,
                    LayoutPoint(0.0, 0.0),
                    geometry,
                    trackSpec.id,
                    spec.schedule ?: ScheduleStatus.NORMAL,
                    occurrenceId,
                ),
            )
        )
    } else {
        listOf(buildAddNode(spec, LayoutPoint(0.0, 0.0), geometry, null, null, occurrenceId))
    }
}

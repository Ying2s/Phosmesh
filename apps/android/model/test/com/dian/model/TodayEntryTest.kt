package com.dian.model

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class TodayEntryTest {
    private val fixedToday = LocalDate.of(2026, 11, 24)

    private class FakeTodayRepository(initialScene: Scene) :
        WorkspaceRepository, WorkspaceDraftRepository {
        var scene: Scene = initialScene
        var storedNodes: List<NodeInfo> = initialScene.nodes
        var failGraph = false
        val commands = mutableListOf<WorkspaceCommand>()

        override suspend fun attach(treeUri: String, create: Boolean) = Unit

        override fun close() = Unit

        override suspend fun execute(
            operation: String,
            view: String?,
            command: WorkspaceCommand,
        ): WorkspaceReply {
            commands.add(command)
            return when (command) {
                WorkspaceCommand.Recover -> WorkspaceReply.NoPending
                is WorkspaceCommand.Load,
                is WorkspaceCommand.Navigate,
                is WorkspaceCommand.RebindDocuments -> {
                    val requestedCanvas =
                        when (command) {
                            is WorkspaceCommand.Load -> command.canvas
                            is WorkspaceCommand.Navigate -> command.canvas
                            is WorkspaceCommand.RebindDocuments -> command.canvas
                        }
                    val targetCanvas = requestedCanvas ?: scene.canvas
                    val visibleTracks = scene.allTracks.filter { it.canvas == targetCanvas }
                    val visibleNodes = storedNodes.filter { it.id != "hidden" }
                    scene =
                        scene.copy(
                            token = operation,
                            canvas = targetCanvas,
                            breadcrumbs = listOfNotNull(targetCanvas),
                            tracks = visibleTracks,
                            nodes = if (targetCanvas == null) emptyList() else visibleNodes,
                        )
                    WorkspaceReply.Loaded(scene)
                }
                is WorkspaceCommand.CreateModule -> {
                    scene =
                        scene.copy(
                            modules =
                                scene.modules +
                                    (command.id to
                                        ModuleInfo(command.id, command.title, command.color))
                        )
                    WorkspaceReply.Committed(operation, "document", false)
                }
                is WorkspaceCommand.Graph -> {
                    if (failGraph)
                        throw WorkspaceFailure(FailureKind.INPUT, "simulated graph failure")
                    applyFakeGraph(command.edits)
                    WorkspaceReply.Committed(operation, "graph", false)
                }
                is WorkspaceCommand.BeginEdit -> {
                    val mod = scene.modules[command.module]
                    WorkspaceReply.Editing(
                        Editor(
                            token = "edit-$operation",
                            module = command.module,
                            title = mod?.title.orEmpty(),
                            color = mod?.color ?: "#3B6E8C",
                            body = "",
                        )
                    )
                }
                else -> error("Unexpected command: $command")
            }
        }

        private fun applyFakeGraph(edits: List<GraphAction>) {
            var nextCanvases = scene.canvases
            var nextTracks = scene.allTracks
            var nextNodes = storedNodes
            edits.forEach { edit ->
                when (edit) {
                    is GraphAction.CreateCanvas ->
                        nextCanvases =
                            nextCanvases +
                                CanvasInfo(
                                    edit.id,
                                    edit.title,
                                    edit.narrative,
                                    edit.owner,
                                    edit.direction,
                                )
                    is GraphAction.CreateTrackWithEvent -> {
                        nextTracks = nextTracks + edit.track
                        nextNodes = nextNodes + toNode(edit.event)
                    }
                    is GraphAction.AddFreeChild -> nextNodes = nextNodes + toNode(edit.node)
                    is GraphAction.AddNode -> nextNodes = nextNodes + toNode(edit)
                    else -> Unit
                }
            }
            storedNodes = nextNodes
            scene =
                scene.copy(
                    graphPresent = true,
                    graphSchema = scene.graphSchema ?: 3,
                    canvases = nextCanvases,
                    allTracks = nextTracks,
                    tracks = nextTracks.filter { it.canvas == scene.canvas },
                    nodes = if (scene.canvas == null) emptyList() else nextNodes,
                )
        }

        private fun toNode(action: GraphAction.AddNode): NodeInfo =
            NodeInfo(
                id = action.id,
                module = action.module,
                parent = action.parent,
                point = action.point,
                pinned = false,
                collapsed = false,
                hiddenEntrance = false,
                event = action.event,
                segment = "seg-today",
                order = action.order,
                hiddenDescendants = 0,
                subcanvas = null,
                geometry = action.geometry,
                track = action.track,
                derivedTrack = action.track,
                schedule = action.schedule,
            )

        override suspend fun draftCandidates(): List<RecoverableDraft> = emptyList()

        override suspend fun persistDraft(operation: String, draft: Editor) = Unit

        override suspend fun clearDraft() = Unit

        override suspend fun previewDraft(candidate: RecoverableDraft.Ready): DraftPreview =
            error("unused")

        override suspend fun restoreDraft(candidate: RecoverableDraft.Ready): RecoveredDraft =
            RecoveredDraft(
                Editor("ed-1", "m1", "标题", "#3B6E8C", "正文"),
                Editor("ed-1", "m1", "标题", "#3B6E8C", "草稿"),
            )

        override suspend fun discardDraft(candidate: RecoverableDraft) = Unit
    }

    private fun baseScene(
        canvases: List<CanvasInfo> = emptyList(),
        tracks: List<TrackInfo> = emptyList(),
        nodes: List<NodeInfo> = emptyList(),
        schema: Int? = 3,
        canvas: String? = null,
    ): Scene =
        Scene(
            token = "init",
            workspace = "ws",
            graphPresent = canvases.isNotEmpty(),
            canvases = canvases,
            modules = emptyMap(),
            canvas = canvas,
            breadcrumbs = listOfNotNull(canvas),
            nodes = nodes,
            parents = emptyList(),
            relations = emptyList(),
            timechain = emptyList(),
            missingModules = emptySet(),
            unreferenced = emptySet(),
            graphSchema = schema,
            tracks = tracks.filter { it.canvas == canvas },
            allTracks = tracks,
        )

    @Test
    fun plannerCoversEmptyTrackGuideSingleDirectChoiceMultiAndLegacy() {
        val noTimeline = baseScene(listOf(CanvasInfo("m", "导图", Narrative.MINDMAP, null)))
        assertIs<TodayEntryPlan.GuideCreateFirstTrack>(
                TodayEntryPlanner.plan(noTimeline, fixedToday)
            )
            .also { assertTrue(it.needNewCanvas) }

        val tl1 = CanvasInfo("t1", "日记", Narrative.TIMELINE, null, TimelineDirection.VERTICAL)
        val zeroTrack = baseScene(listOf(tl1), emptyList())
        assertIs<TodayEntryPlan.GuideCreateFirstTrack>(
                TodayEntryPlanner.plan(zeroTrack, fixedToday)
            )
            .also {
                assertFalse(it.needNewCanvas)
                assertEquals("t1", it.existingCanvasId)
            }

        val track1 = TrackInfo("tr1", "t1", "主轨", "#3B6E8C", 0.0)
        val singleTrack = baseScene(listOf(tl1), listOf(track1))
        assertIs<TodayEntryPlan.DirectCreate>(TodayEntryPlanner.plan(singleTrack, fixedToday))
            .also {
                assertEquals("t1", it.canvasId)
                assertEquals("tr1", it.trackId)
                assertEquals("2026-11-24", it.day)
            }

        val track2 = TrackInfo("tr2", "t1", "工作", "#7A5AF8", 240.0)
        val multiTrack = baseScene(listOf(tl1), listOf(track1, track2))
        assertIs<TodayEntryPlan.ChooseTarget>(TodayEntryPlanner.plan(multiTrack, fixedToday)).also {
            assertEquals(listOf("tr1", "tr2"), it.tracksByCanvas["t1"]?.map { t -> t.id })
        }

        val legacy =
            baseScene(listOf(CanvasInfo("old", "旧线", Narrative.TIMELINE, null)), schema = 1)
        assertIs<TodayEntryPlan.DirectCreate>(TodayEntryPlanner.plan(legacy, fixedToday)).also {
            assertTrue(it.legacySchema)
            assertNull(it.trackId)
        }
    }

    @Test
    fun recordTodayCreatesEventFocusesAndOpensQuickDetailsAndGuidesFirstTrack() = runTest {
        var day = fixedToday
        val repo = FakeTodayRepository(baseScene(emptyList(), emptyList(), schema = null))
        val controller =
            WorkspaceController(
                repo,
                this,
                StandardTestDispatcher(testScheduler),
                todayProvider = { day },
            )
        controller.attach("ws", false)
        advanceUntilIdle()

        // First guide on empty workspace creates timeline canvas + first track + today event.
        controller.recordTodayWithFirstTrack(null, "日记本", "日常", "#3B6E8C")
        advanceUntilIdle()
        val state1 = controller.state.value
        assertNotNull(state1.selectedNode)
        assertNull(state1.activeTool)
        assertEquals("日记本", state1.scene?.canvases?.single()?.title)
        assertEquals("日常", state1.scene?.tracks?.single()?.name)
        val created1 = state1.scene!!.nodes.single { it.id == state1.selectedNode }
        assertEquals("2026-11-24", created1.event?.day)
        assertEquals(created1.id, state1.timelineFocus?.activeOccurrenceId)
        assertEquals(EditorPresentation.QUICK_SHEET, state1.editorPresentation)
        assertEquals(created1.module, state1.editor?.module)
        assertEquals(created1.id, state1.occurrence)

        controller.closeQuickEdit()
        advanceUntilIdle()

        val before = repo.commands.size
        val trackId = state1.scene.tracks.single().id
        val canvasId = requireNotNull(state1.scene.canvas)
        controller.recordToday(canvasId, trackId)
        advanceUntilIdle()
        assertEquals(created1.id, controller.state.value.occurrence)
        assertTrue(
            repo.commands.drop(before).none {
                it is WorkspaceCommand.Graph || it is WorkspaceCommand.CreateModule
            }
        )
        controller.closeQuickEdit()
        advanceUntilIdle()

        // A new day still exercises the recovery boundary after module creation.
        repo.failGraph = true
        day = day.plusDays(1)
        controller.recordToday(canvasId, trackId)
        advanceUntilIdle()
        val failNotice = controller.state.value.notice.orEmpty()
        assertTrue(failNotice.contains("画布关联未完成") && failNotice.contains("引用已有"))
    }

    @Test
    fun existingDiarySelectionExcludesOtherTracksChildrenAndAppointments() = runTest {
        val canvas = CanvasInfo("tl", "日记", Narrative.TIMELINE, null)
        val track = TrackInfo("tr", canvas.id, "主线", "#3B6E8C", 0.0)
        val root = timelineNode("one", "first", fixedToday.toString())
        val nodes =
            listOf(
                root,
                root.copy(id = "two", module = "second"),
                root.copy(id = "child", parent = root.id),
                root.copy(id = "other", track = "other"),
                root.copy(id = "todo", schedule = ScheduleStatus.TODO_INCOMPLETE),
                root.copy(id = "appointment", schedule = ScheduleStatus.APPOINTMENT_COMPLETE),
            )
        val repo = FakeTodayRepository(baseScene(listOf(canvas), listOf(track), nodes))
        val controller =
            WorkspaceController(
                repo,
                this,
                StandardTestDispatcher(testScheduler),
                todayProvider = { fixedToday },
            )
        controller.attach("ws", false)
        advanceUntilIdle()
        controller.recordToday(canvas.id, track.id)
        advanceUntilIdle()
        val target = assertNotNull(controller.state.value.diaryChoice)
        assertEquals(listOf("one", "two"), controller.diaryChoices(target).map { it.id })
        controller.chooseDiary(target, "two")
        advanceUntilIdle()
        assertEquals("second", controller.state.value.editor?.module)
        controller.closeQuickEdit()
        advanceUntilIdle()
        controller.recordToday(canvas.id, track.id)
        advanceUntilIdle()
        assertEquals("two", controller.state.value.occurrence)
        assertNull(controller.state.value.diaryChoice)
        assertTrue(
            repo.commands.none {
                it is WorkspaceCommand.CreateModule || it is WorkspaceCommand.Graph
            }
        )
    }

    @Test
    fun capturesUseStartDayAndCreateOnlyOneDiaryParent() = runTest {
        val track = TrackInfo("tr", "tl", "日记", "#3B6E8C", 0.0)
        val canvas = CanvasInfo("tl", "生活", Narrative.TIMELINE, null, TimelineDirection.VERTICAL)
        val repo = FakeTodayRepository(baseScene(listOf(canvas), listOf(track)))
        val controller =
            WorkspaceController(
                repo,
                this,
                StandardTestDispatcher(testScheduler),
                todayProvider = { fixedToday.plusDays(1) },
            )
        controller.attach("ws", false)
        advanceUntilIdle()
        val target = DiaryTarget("ws", "tl", "tr", fixedToday.toString())
        var receipts = 0
        repeat(2) { i ->
            controller.captureDiary(
                DiaryCapture(target, fixedToday.atTime(23, 58 + i), "文字$i", "想法")
            ) {
                receipts++
            }
            advanceUntilIdle()
            assertNull(controller.state.value.error)
        }
        assertEquals(2, receipts)
        val root = repo.storedNodes.single { it.parent == null }
        assertEquals(target.day, root.event?.day)
        assertEquals(2, repo.storedNodes.count { it.parent == root.id })
        assertEquals(
            listOf("23:58", "23:59"),
            repo.commands.filterIsInstance<WorkspaceCommand.CreateModule>().drop(1).map {
                it.title
            },
        )
    }

    @Test
    fun captureRejectsStaleParentAndPreservesActiveDraft() = runTest {
        val canvas = CanvasInfo("tl", "日记", Narrative.TIMELINE, null)
        val track = TrackInfo("tr", "tl", "主线", "#3B6E8C", 0.0)
        val root = timelineNode("one", "first", fixedToday.toString())
        val repo = FakeTodayRepository(baseScene(listOf(canvas), listOf(track), listOf(root)))
        val controller =
            WorkspaceController(
                repo,
                this,
                StandardTestDispatcher(testScheduler),
                todayProvider = { fixedToday },
            )
        controller.attach("ws", false)
        advanceUntilIdle()
        val target = DiaryTarget("ws", "tl", "tr", fixedToday.toString())
        val input = DiaryCapture(target, fixedToday.atStartOfDay(), "摘录", "想法")
        controller.captureDiary(input.copy(parentId = "removed")) { error("stale parent accepted") }
        advanceUntilIdle()
        assertNotNull(controller.state.value.error)
        controller.recordToday(canvas.id, track.id)
        advanceUntilIdle()
        val baseline = assertNotNull(controller.state.value.editor)
        controller.draft("标题", track.color, "尚未提交")
        controller.captureDiary(input) { error("active editor replaced") }
        advanceUntilIdle()
        assertNotNull(controller.state.value.error)
        assertEquals(baseline, controller.state.value.editor)
        assertEquals("尚未提交", controller.state.value.draft?.body)
        assertTrue(
            repo.commands.none {
                it is WorkspaceCommand.CreateModule || it is WorkspaceCommand.Graph
            }
        )
    }

    private fun timelineNode(id: String, module: String, day: String): NodeInfo =
        NodeInfo(
            id = id,
            module = module,
            parent = null,
            point = LayoutPoint(0.0, 0.0),
            pinned = false,
            collapsed = false,
            hiddenEntrance = false,
            event = EventFields(day, null),
            segment = "s",
            order = "0",
            hiddenDescendants = 0,
            subcanvas = null,
            geometry = NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0),
            track = "tr",
            derivedTrack = "tr",
            schedule = ScheduleStatus.NORMAL,
        )

    @Test
    fun entryFocusTriggersOnceAndRefreshExplicitOrDraftRestoreDoesNotPullBack() = runTest {
        val tl = CanvasInfo("tl", "时间线", Narrative.TIMELINE, null, TimelineDirection.VERTICAL)
        val tr = TrackInfo("tr", "tl", "主线", "#3B6E8C", 0.0)
        val oldNode = timelineNode("n-old", "m-old", "2026-11-20")
        val nearNode = timelineNode("n-near", "m-near", "2026-11-24")
        val repo = FakeTodayRepository(baseScene(listOf(tl), listOf(tr), listOf(oldNode, nearNode)))
        val controller =
            WorkspaceController(
                repo,
                this,
                StandardTestDispatcher(testScheduler),
                todayProvider = { fixedToday },
            )
        controller.attach("ws", false)
        advanceUntilIdle()
        controller.navigate("tl")
        advanceUntilIdle()

        val initialFocus = controller.state.value.timelineFocus!!
        assertEquals("n-near", initialFocus.targetOccurrenceId)
        assertFalse(initialFocus.entryConsumed)
        val reqId = initialFocus.requestId

        controller.consumeTimelineEntryFocus(reqId)
        assertTrue(controller.state.value.timelineFocus!!.entryConsumed)
        assertNull(controller.state.value.timelineFocus!!.targetOccurrenceId)

        controller.refresh()
        advanceUntilIdle()
        val afterRefresh = controller.state.value.timelineFocus!!
        assertEquals(reqId, afterRefresh.requestId)
        assertTrue(afterRefresh.entryConsumed)
        assertNull(afterRefresh.targetOccurrenceId)

        controller.focusTimelineOccurrence("n-near", explicit = true)
        val explicitRecenter = controller.state.value.timelineFocus!!
        assertTrue(explicitRecenter.requestId > reqId)
        assertEquals("n-near", explicitRecenter.targetOccurrenceId)
        assertTrue(explicitRecenter.explicit)

        val candidate = RecoverableDraft.Ready("ws", DraftCopy.SAVED, "g-1", "ws")
        controller.restoreDraft(DraftPreview(candidate, "m1", "原文", "标题", "#3B6E8C", "草稿", 0))
        advanceUntilIdle()
        assertNull(controller.state.value.timelineFocus)
    }
}

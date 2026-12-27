package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceMultitrackTest {
    private class MultitrackRepository : WorkspaceRepository {
        data class Call(val view: String?, val command: WorkspaceCommand)

        val calls = mutableListOf<Call>()
        var scene =
            Scene(
                token = "initial",
                workspace = "workspace",
                graphPresent = true,
                canvases =
                    listOf(
                        CanvasInfo(
                            "canvas",
                            "时间线",
                            Narrative.TIMELINE,
                            null,
                            TimelineDirection.VERTICAL,
                        )
                    ),
                modules = mapOf("module" to ModuleInfo("module", "共享内容", "#8bb8a8")),
                canvas = "canvas",
                breadcrumbs = listOf("canvas"),
                nodes = emptyList(),
                parents = emptyList(),
                relations = emptyList(),
                timechain = emptyList(),
                missingModules = emptySet(),
                unreferenced = emptySet(),
                graphSchema = 3,
            )
        private var preparedCounter = 0

        override suspend fun attach(treeUri: String, create: Boolean) = Unit

        override fun close() = Unit

        override suspend fun execute(
            operation: String,
            view: String?,
            command: WorkspaceCommand,
        ): WorkspaceReply {
            calls.add(Call(view, command))
            return when (command) {
                WorkspaceCommand.Recover -> WorkspaceReply.NoPending
                is WorkspaceCommand.Load,
                is WorkspaceCommand.RebindDocuments -> {
                    scene = scene.copy(token = operation)
                    WorkspaceReply.Loaded(scene)
                }
                is WorkspaceCommand.UpgradeMultitrack,
                is WorkspaceCommand.Graph -> WorkspaceReply.Committed(operation, "graph", false)
                is WorkspaceCommand.CreateModule ->
                    WorkspaceReply.Committed(operation, "document", false)
                is WorkspaceCommand.Points -> pointReply(operation, command.action)
                is WorkspaceCommand.Recycle -> recycleReply(operation, command.action)
                else -> error("Unexpected command: $command")
            }
        }

        private fun pointReply(operation: String, action: PointAction): WorkspaceReply =
            when (action) {
                is PointAction.Prepare -> {
                    preparedCounter++
                    WorkspaceReply.PointPrepared(
                        PreparedPoint(
                            "prep-$preparedCounter",
                            "m-$preparedCounter",
                            "occ-$preparedCounter",
                            "#8bb8a8",
                        )
                    )
                }
                else -> WorkspaceReply.Committed(operation, "graph", false)
            }

        private fun recycleReply(operation: String, action: RecycleAction): WorkspaceReply {
            val impact =
                RecycleImpact(
                    false,
                    "node",
                    listOf(RecycleModule("module", "共享内容")),
                    listOf("node"),
                    emptyList(),
                    emptyList(),
                    emptyList(),
                    null,
                    emptyList(),
                )
            return when (action) {
                RecycleAction.ListEntries ->
                    WorkspaceReply.TrashLoaded(
                        TrashListing(
                            "trash-1",
                            listOf(
                                TrashEntry(
                                    "entry-1",
                                    false,
                                    impact,
                                    listOf(RestoreRoot("node", "canvas", null, Narrative.TIMELINE)),
                                    null,
                                )
                            ),
                        )
                    )
                is RecycleAction.PreviewRestoration ->
                    WorkspaceReply.RecyclePrepared(
                        RecycleActionPreview("action-1", true, impact, emptyList())
                    )
                else -> WorkspaceReply.Committed(operation, "recycle", false)
            }
        }
    }

    @Test
    fun upgradeMultitrackMapsSchema2TimelinesToVerticalTracks() = runTest {
        val repository = MultitrackRepository()
        val circle = NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0)
        repository.scene =
            repository.scene.copy(
                graphSchema = 2,
                canvases =
                    listOf(
                        CanvasInfo("canvas", "我的时间线", Narrative.TIMELINE, null),
                        CanvasInfo("mm", "导图", Narrative.MINDMAP, null),
                    ),
                nodes =
                    listOf(
                        NodeInfo(
                            "ev-1",
                            "module",
                            null,
                            LayoutPoint(0.0, 0.0),
                            false,
                            false,
                            false,
                            EventFields("2026-09-01", null),
                            null,
                            "0",
                            0,
                            null,
                            circle,
                        )
                    ),
                timelineOccurrenceCanvas = mapOf("ev-1" to "canvas"),
            )
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.upgradeMultitrack()
        advanceUntilIdle()
        val upgrade =
            repository.calls.single { it.command is WorkspaceCommand.UpgradeMultitrack }.command
                as WorkspaceCommand.UpgradeMultitrack
        assertEquals(setOf("canvas"), upgrade.canvases.keys)
        val spec = upgrade.canvases.getValue("canvas")
        assertEquals(TimelineDirection.VERTICAL, spec.direction)
        assertEquals("我的时间线", spec.tracks.single().name)
        assertEquals(spec.tracks.single().id, upgrade.occurrenceTracks.getValue("ev-1"))
    }

    @Test
    fun newToolCreatesTrackThenReusesTrackOnSecondTap() = runTest {
        val repository = MultitrackRepository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.activateTool(CanvasTool.NEW)
        controller.canvasTap(emptyList(), LayoutPoint(0.0, 0.0))
        assertNotNull(controller.state.value.interaction.datePoint)
        val newTrack = TrackSpec("track-1", "工作", "#3B6E8C", 0.0)
        controller.confirmCreationEvent(
            TimelineCreationChoice(
                event = EventFields("2026-10-01", "09:00"),
                newTrack = newTrack,
                schedule = ScheduleStatus.TODO_INCOMPLETE,
            )
        )
        advanceUntilIdle()
        repository.scene =
            repository.scene.copy(
                tracks = listOf(TrackInfo("track-1", "canvas", "工作", "#3B6E8C", 0.0))
            )
        controller.refresh()
        advanceUntilIdle()
        controller.canvasTap(emptyList(), LayoutPoint(0.0, 200.0))
        advanceUntilIdle()
        val prepares =
            repository.calls
                .map { it.command }
                .filterIsInstance<WorkspaceCommand.Points>()
                .map { it.action }
                .filterIsInstance<PointAction.Prepare>()
        assertEquals(newTrack, prepares.first().style.newTrack)
        assertNull(prepares.first().style.track)
        assertEquals(ScheduleStatus.TODO_INCOMPLETE, prepares.first().style.schedule)
        assertNull(prepares.last().style.newTrack)
        assertEquals("track-1", prepares.last().style.track)
    }

    @Test
    fun multitrackGraphCommandsPropagateToRepository() = runTest {
        val repository = MultitrackRepository()
        val track = TrackInfo("tr-1", "canvas", "主线", "#3B6E8C", 0.0)
        repository.scene = repository.scene.copy(tracks = listOf(track))
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()

        controller.createTrackWithModule(
            ModuleContentInput("首事件", "#446688", ""),
            TrackSpec("tr-2", "次线", "#446688", 240.0),
            EventFields("2026-10-02", null),
            ScheduleStatus.APPOINTMENT_INCOMPLETE,
        )
        controller.addModule(
            "自由子",
            "#446688",
            "",
            parent = "node",
            event = null,
            order = "0",
            schedule = ScheduleStatus.TODO_INCOMPLETE,
        )
        controller.changeTimelineDirection(TimelineDirection.HORIZONTAL)
        controller.setTrackPosition("tr-1", 120.0)
        controller.setOccurrenceSchedule("node", ScheduleStatus.APPOINTMENT_COMPLETE)
        controller.setFreeChildDate("free-1", null)
        advanceUntilIdle()

        val graphEdits =
            repository.calls
                .map { it.command }
                .filterIsInstance<WorkspaceCommand.Graph>()
                .flatMap { it.edits }
        assertTrue(graphEdits.any { it is GraphAction.CreateTrackWithEvent })
        assertTrue(graphEdits.any { it is GraphAction.AddFreeChild && it.node.event == null })
        assertTrue(graphEdits.any { it is GraphAction.ChangeTimelineDirection })
        assertTrue(graphEdits.any { it is GraphAction.SetTrackPosition })
        assertTrue(graphEdits.any { it is GraphAction.SetSchedule })
        assertTrue(graphEdits.any { it is GraphAction.SetFreeChildDate && it.event == null })
    }

    @Test
    fun multitrackRestoreChoicesPropagateToRepository() = runTest {
        val repository = MultitrackRepository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.openTrash()
        advanceUntilIdle()
        val spec = TrackSpec("tr-2", "次线", "#446688", 240.0)
        val choices =
            RestoreExtraChoices(
                geometry = mapOf("node" to NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0)),
                tracks = mapOf("node" to "tr-1"),
                canvasTracks =
                    mapOf(
                        "sub" to TimelineCanvasUpgradeSpec(TimelineDirection.VERTICAL, listOf(spec))
                    ),
            )
        controller.previewRestorationWithChoices("entry-1", emptyList(), null, choices)
        advanceUntilIdle()
        val restorePreview =
            repository.calls
                .map { it.command }
                .filterIsInstance<WorkspaceCommand.Recycle>()
                .map { it.action }
                .filterIsInstance<RecycleAction.PreviewRestoration>()
                .single()
        assertEquals(choices.geometry, restorePreview.geometry)
        assertEquals(choices.tracks, restorePreview.tracks)
        assertEquals(choices.canvasTracks, restorePreview.canvasTracks)
    }
}

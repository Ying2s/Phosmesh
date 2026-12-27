package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceRecycleNavigationTest {

    @Test
    fun firstAttachAndAttachTimePendingConflictResolutionStayOnCanvasList() = runTest {
        val repository = NavigationRepository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        assertNull(controller.state.value.scene!!.canvas)
        assertNull(controller.state.value.activeTool)

        repository.recycleConflict = true
        controller.attach("tree-2", false)
        advanceUntilIdle()
        assertTrue(controller.state.value.recyclePending)
        assertNotNull(controller.state.value.recycleReview)
        controller.resolveRecycle(true)
        advanceUntilIdle()
        assertFalse(controller.state.value.recyclePending)
        assertNull(controller.state.value.scene!!.canvas)
        assertNull(controller.state.value.activeTool)

        repository.recoverCommittedRecycle = true
        controller.attach("tree-3", false)
        advanceUntilIdle()
        assertNull(controller.state.value.scene!!.canvas)
        controller.close()
    }

    @Test
    fun recycleRemovalStaysOnCurrentCanvasWithoutTransitionalListAndClearsGestures() = runTest {
        val repository = NavigationRepository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.navigate("sub2")
        advanceUntilIdle()
        val emitted = mutableListOf<String?>()
        val collector =
            launch(UnconfinedTestDispatcher(testScheduler)) {
                controller.state.collect { emitted.add(it.scene?.canvas) }
            }
        controller.activateTool(CanvasTool.DELETE)
        controller.selectNode("b")
        controller.mutable.update {
            it.copy(
                interaction =
                    it.interaction.copy(
                        linkStart = "b",
                        deleting = "a",
                        feedback = "old",
                        candidates = listOf(CanvasHit(HitKind.NODE, "a", "a")),
                    )
            )
        }
        val epochBefore = controller.state.value.interaction.epoch
        repository.onCommitRecycle = {
            val sub2 = repository.canvasScenes.getValue("sub2")
            repository.canvasScenes["sub2"] =
                sub2.copy(nodes = sub2.nodes.filterNot { node -> node.id == "a" })
        }
        repository.invalidateNextLoad = true
        controller.previewRemoval("a", false)
        advanceUntilIdle()
        controller.commitRecycleAction()
        advanceUntilIdle()
        val (reload, navigate) = repository.calls.takeLast(2)
        assertEquals(WorkspaceCommand.Load(null), reload.command)
        assertEquals(WorkspaceCommand.Navigate("sub2"), navigate.command)
        assertEquals(reload.operation, navigate.view)
        assertFalse(emitted.contains(null))
        assertEquals("sub2", controller.state.value.scene!!.canvas)
        assertTrue(controller.state.value.scene!!.history.invalidated)
        assertEquals(CanvasTool.DELETE, controller.state.value.activeTool)
        assertEquals("b", controller.state.value.selectedNode)
        assertTrue(controller.state.value.interaction.epoch > epochBefore)
        assertNull(controller.state.value.interaction.deleting)
        assertNull(controller.state.value.interaction.linkStart)
        assertTrue(controller.state.value.interaction.candidates.isEmpty())
        collector.cancel()
        controller.close()
    }

    @Test
    fun trashRestorationAndRefreshStayOnCurrentCanvasAndClearInvalidSelection() = runTest {
        val repository = NavigationRepository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.navigate("sub2")
        advanceUntilIdle()
        val emitted = mutableListOf<String?>()
        val collector =
            launch(UnconfinedTestDispatcher(testScheduler)) {
                controller.state.collect { emitted.add(it.scene?.canvas) }
            }
        controller.activateTool(CanvasTool.DELETE)
        controller.openTrash()
        advanceUntilIdle()
        controller.previewRestoration(
            "entry-1",
            listOf(RestoreDestination("a", "root", null)),
            null,
        )
        advanceUntilIdle()
        controller.commitRecycleAction()
        advanceUntilIdle()
        assertFalse(emitted.contains(null))
        assertEquals("sub2", controller.state.value.scene!!.canvas)
        assertEquals(CanvasTool.DELETE, controller.state.value.activeTool)

        controller.selectNode("c")
        controller.mutable.update {
            it.copy(interaction = it.interaction.copy(deleting = "c", linkStart = "c"))
        }
        val epochBefore = controller.state.value.interaction.epoch
        repository.canvasScenes["sub2"] =
            repository.canvasScenes.getValue("sub2").copy(nodes = emptyList())
        controller.refresh()
        advanceUntilIdle()
        assertEquals("sub2", controller.state.value.scene!!.canvas)
        assertNull(controller.state.value.selectedNode)
        assertEquals(CanvasTool.DELETE, controller.state.value.activeTool)
        assertNull(controller.state.value.interaction.deleting)
        assertNull(controller.state.value.interaction.linkStart)
        assertTrue(controller.state.value.interaction.epoch > epochBefore)
        collector.cancel()
        controller.close()
    }

    @Test
    fun ordinarySameCanvasLoadAndRefreshPreserveNonStaleStyleExtraDateFeedbackAndEpoch() = runTest {
        val repository = NavigationRepository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.navigate("sub2")
        advanceUntilIdle()

        val customStyle =
            CreationStyle(
                color = "#123456",
                geometry = NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 240.0, 240.0),
                event = EventFields("2026-11-18", "09:00"),
            )
        val datePoint = LayoutPoint(120.0, 240.0)
        controller.activateTool(CanvasTool.REFERENCE)
        controller.creationStyle(customStyle)
        controller.selectNode("b")
        controller.mutable.update {
            it.copy(
                interaction =
                    it.interaction.copy(
                        linkStart = "a",
                        candidates = listOf(CanvasHit(HitKind.NODE, "a", "a")),
                        edge = CanvasHit(HitKind.RELATION, "a", "b", "r1"),
                        datePoint = datePoint,
                        extra = CanvasTool.REFERENCE,
                        feedback = "连线已保存",
                    )
            )
        }
        val epochBeforeLoad = controller.state.value.interaction.epoch

        controller.load("sub2")
        assertEquals("sub2", controller.state.value.scene!!.canvas)
        assertEquals(CanvasTool.REFERENCE, controller.state.value.activeTool)
        assertEquals("b", controller.state.value.selectedNode)
        assertEquals(epochBeforeLoad, controller.state.value.interaction.epoch)
        assertEquals(customStyle, controller.state.value.interaction.style)
        assertEquals(datePoint, controller.state.value.interaction.datePoint)
        assertEquals(CanvasTool.REFERENCE, controller.state.value.interaction.extra)
        assertEquals("连线已保存", controller.state.value.interaction.feedback)
        assertNull(controller.state.value.interaction.linkStart)
        assertTrue(controller.state.value.interaction.candidates.isEmpty())
        assertNull(controller.state.value.interaction.edge)

        controller.refresh()
        advanceUntilIdle()
        assertEquals("sub2", controller.state.value.scene!!.canvas)
        assertEquals(CanvasTool.REFERENCE, controller.state.value.activeTool)
        assertEquals("b", controller.state.value.selectedNode)
        assertEquals(customStyle, controller.state.value.interaction.style)
        assertTrue(controller.state.value.interaction.epoch > epochBeforeLoad)

        controller.close()
    }

    @Test
    fun deletedCanvasFallsBackToNearestSurvivingAncestorAndThenList() = runTest {
        val repository = NavigationRepository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        val allCanvases = repository.scene.canvases
        val emitted = mutableListOf<String?>()
        val collector =
            launch(UnconfinedTestDispatcher(testScheduler)) {
                controller.state.collect { emitted.add(it.scene?.canvas) }
            }

        suspend fun removeOnSub2AndExpect(survivingIds: Set<String>, expectedCanvas: String?) {
            repository.scene = repository.scene.copy(canvases = allCanvases)
            controller.navigate("sub2")
            advanceUntilIdle()
            emitted.clear()
            controller.activateTool(CanvasTool.DELETE)
            controller.selectNode("a")
            repository.onCommitRecycle = {
                repository.scene =
                    repository.scene.copy(canvases = allCanvases.filter { it.id in survivingIds })
            }
            controller.previewRemoval("a", false)
            advanceUntilIdle()
            controller.commitRecycleAction()
            advanceUntilIdle()
            if (expectedCanvas != null) assertFalse(emitted.contains(null))
            assertEquals(expectedCanvas, controller.state.value.scene!!.canvas)
            assertNull(controller.state.value.activeTool)
            assertNull(controller.state.value.selectedNode)
        }

        removeOnSub2AndExpect(setOf("root", "sub1"), "sub1")
        removeOnSub2AndExpect(setOf("root"), "root")
        removeOnSub2AndExpect(emptySet(), null)
        collector.cancel()
        controller.close()
    }

    @Test
    fun resolveRecycleLoadFailureKeepsPendingContextBlocksResubmitAndRecoversViaNoPending() =
        runTest {
            val repository = NavigationRepository()
            val controller =
                WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
            controller.attach("tree", false)
            advanceUntilIdle()
            controller.navigate("sub2")
            advanceUntilIdle()
            val emitted = mutableListOf<String?>()
            val collector =
                launch(UnconfinedTestDispatcher(testScheduler)) {
                    controller.state.collect { emitted.add(it.scene?.canvas) }
                }
            controller.activateTool(CanvasTool.DELETE)
            repository.recycleConflict = true
            controller.previewRemoval("a", false)
            advanceUntilIdle()
            controller.commitRecycleAction()
            advanceUntilIdle()
            assertTrue(controller.state.value.recyclePending)
            val reviewBefore = controller.state.value.recycleReview!!

            val sub2Scene = controller.state.value.scene!!
            repository.failLoadOnAttempt = 4
            controller.resolveRecycle(true)
            advanceUntilIdle()
            assertEquals(WorkspaceCommand.Navigate("sub2"), repository.calls.last().command)
            assertFalse(emitted.contains(null))
            assertEquals(sub2Scene, controller.state.value.scene)
            assertEquals(FailureKind.STORAGE, controller.state.value.error!!.kind)
            assertTrue(controller.state.value.recyclePending)
            assertEquals(reviewBefore, controller.state.value.recycleReview)
            assertBlockedRecycleConflictResubmission(controller, repository)

            controller.recover()
            advanceUntilIdle()
            assertFalse(emitted.contains(null))
            assertFalse(controller.state.value.recyclePending)
            assertNull(controller.state.value.recycleReview)
            assertEquals("sub2", controller.state.value.scene!!.canvas)
            assertEquals(CanvasTool.DELETE, controller.state.value.activeTool)
            collector.cancel()
            controller.close()
        }

    @Test
    fun commitAndDirectRecoverLoadFailuresPreserveContextAndRecoverToAncestorOrCanvas() = runTest {
        val repository = NavigationRepository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.navigate("sub2")
        advanceUntilIdle()
        controller.activateTool(CanvasTool.DELETE)
        val allCanvases = repository.scene.canvases
        repository.onCommitRecycle = {
            repository.scene =
                repository.scene.copy(canvases = allCanvases.filterNot { it.id == "sub2" })
        }
        controller.previewRemoval("a", false)
        advanceUntilIdle()
        repository.failLoadOnAttempt = 4
        controller.commitRecycleAction()
        advanceUntilIdle()
        assertEquals(WorkspaceCommand.Navigate("sub1"), repository.calls.last().command)
        assertTrue(controller.state.value.recyclePending)
        assertEquals("sub2", controller.state.value.scene!!.canvas)
        val commitsBefore =
            repository.calls.count {
                (it.command as? WorkspaceCommand.Recycle)?.action is RecycleAction.Commit
            }
        controller.commitRecycleAction()
        advanceUntilIdle()
        assertEquals(FailureKind.PENDING, controller.state.value.error!!.kind)
        assertEquals(
            commitsBefore,
            repository.calls.count {
                (it.command as? WorkspaceCommand.Recycle)?.action is RecycleAction.Commit
            },
        )
        controller.recover()
        advanceUntilIdle()
        assertFalse(controller.state.value.recyclePending)
        assertEquals("sub1", controller.state.value.scene!!.canvas)
        assertNull(controller.state.value.activeTool)

        controller.activateTool(CanvasTool.DELETE)
        repository.recoverCommittedRecycle = true
        repository.failLoad = true
        controller.recover()
        advanceUntilIdle()
        assertTrue(controller.state.value.recyclePending)
        assertEquals("sub1", controller.state.value.scene!!.canvas)
        repository.failLoad = false
        controller.recover()
        advanceUntilIdle()
        assertFalse(controller.state.value.recyclePending)
        assertEquals("sub1", controller.state.value.scene!!.canvas)
        assertEquals(CanvasTool.DELETE, controller.state.value.activeTool)
        controller.close()
    }

    @Test
    fun conflictResolutionFallsBackToSurvivingAncestorWhenCurrentCanvasWasDeleted() = runTest {
        val repository = NavigationRepository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.navigate("sub2")
        advanceUntilIdle()
        val emitted = mutableListOf<String?>()
        val collector =
            launch(UnconfinedTestDispatcher(testScheduler)) {
                controller.state.collect { emitted.add(it.scene?.canvas) }
            }
        controller.activateTool(CanvasTool.DELETE)
        repository.recycleConflict = true
        controller.previewRemoval("a", false)
        advanceUntilIdle()
        controller.commitRecycleAction()
        advanceUntilIdle()
        repository.onResolveRecycle = {
            repository.scene =
                repository.scene.copy(
                    canvases = repository.scene.canvases.filterNot { it.id == "sub2" }
                )
        }
        controller.resolveRecycle(true)
        advanceUntilIdle()
        assertFalse(emitted.contains(null))
        assertFalse(controller.state.value.recyclePending)
        assertNull(controller.state.value.recycleReview)
        assertEquals("sub1", controller.state.value.scene!!.canvas)
        assertNull(controller.state.value.activeTool)
        collector.cancel()
        controller.close()
    }

    private fun TestScope.assertBlockedRecycleConflictResubmission(
        controller: WorkspaceController,
        repository: NavigationRepository,
    ) {
        val resolvesBefore =
            repository.calls.count { it.command is WorkspaceCommand.ResolveRecycle }
        val reviewsBefore = repository.calls.count { it.command == WorkspaceCommand.ReviewRecycle }
        controller.resolveRecycle(true)
        advanceUntilIdle()
        assertEquals(FailureKind.PENDING, controller.state.value.error!!.kind)
        controller.resolveRecycle(false)
        advanceUntilIdle()
        assertEquals(FailureKind.PENDING, controller.state.value.error!!.kind)
        controller.reviewRecycleAgain()
        advanceUntilIdle()
        assertEquals(FailureKind.PENDING, controller.state.value.error!!.kind)
        assertEquals(
            resolvesBefore,
            repository.calls.count { it.command is WorkspaceCommand.ResolveRecycle },
        )
        assertEquals(
            reviewsBefore,
            repository.calls.count { it.command == WorkspaceCommand.ReviewRecycle },
        )
    }

    @Test
    fun batchPointRemovalPreviewAndCommitKeepCurrentCanvasAndDeleteTool() = runTest {
        val repository = NavigationRepository().apply { previewOwnedCanvases = listOf("sub-owned") }
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.navigate("sub2")
        advanceUntilIdle()
        controller.activateTool(CanvasTool.DELETE)
        assertEquals(CanvasTool.DELETE, controller.state.value.activeTool)

        controller.previewBatchRemoval(listOf("b", "a"))
        advanceUntilIdle()
        val previewCommand =
            (repository.calls.last().command as WorkspaceCommand.Recycle).action
                as RecycleAction.PreviewBatchRemoval
        assertEquals(listOf("b", "a"), previewCommand.ids)
        val reviewed = assertNotNull(controller.state.value.recycleAction).impact
        assertEquals(2, reviewed.selectedCount)
        assertTrue(reviewed.batch)
        assertEquals(listOf("sub-owned"), reviewed.canvases)

        repository.onCommitRecycle = {
            val current = repository.canvasScenes["sub2"]!!
            repository.canvasScenes["sub2"] =
                current.copy(nodes = current.nodes.filter { it.id == "c" })
        }
        controller.commitRecycleAction()
        advanceUntilIdle()
        assertFalse(controller.state.value.recyclePending)
        assertNull(controller.state.value.recycleAction)
        assertEquals("sub2", controller.state.value.scene!!.canvas)
        assertEquals(CanvasTool.DELETE, controller.state.value.activeTool)
        assertEquals(listOf("c"), controller.state.value.scene!!.nodes.map { it.id })
        assertEquals("已移入回收站", controller.state.value.notice)
        controller.close()
    }

    @Test
    fun boxSelectionUsesRenderedCentersAndSubmitsOneReviewedBatch() = runTest {
        val repository = NavigationRepository().apply { previewOwnedCanvases = listOf("sub-owned") }
        val controller = openBoxController(repository)
        val screen = controller.state.value
        val scene = assertNotNull(screen.scene)
        val binding = CanvasGestureBinding(scene, screen.interaction.epoch, screen.activeTool)
        val positions =
            mapOf(
                "a" to LayoutPoint(0.0, 0.0),
                "b" to LayoutPoint(20.0, 20.0),
                "c" to LayoutPoint(500.0, 500.0),
            )
        val first = LayoutPoint(90.0, 58.0)
        val last = LayoutPoint(70.0, 38.0)
        assertEquals(
            setOf("b"),
            scene.copy(unsupportedCoordinates = setOf("a")).nodesInBox(positions, first, last),
        )
        controller.selectInBox(binding, positions, first, last)
        assertEquals(setOf("a", "b"), controller.state.value.interaction.boxSelection)
        controller.canvasTap(listOf(CanvasHit(HitKind.PARENT, "a", "b")), first)
        assertEquals(setOf("a", "b"), controller.state.value.interaction.boxSelection)
        controller.chooseCanvasHit(CanvasHit(HitKind.NODE, "a", "a"))
        assertEquals(setOf("b"), controller.state.value.interaction.boxSelection)
        controller.previewSelectedRemoval()
        controller.previewSelectedRemoval()
        advanceUntilIdle()
        val previews =
            repository.calls.filter {
                (it.command as? WorkspaceCommand.Recycle)?.action is
                    RecycleAction.PreviewBatchRemoval
            }
        val preview = previews.single()
        assertEquals(scene.token, preview.view)
        assertEquals(
            WorkspaceCommand.Recycle(RecycleAction.PreviewBatchRemoval(listOf("b"))),
            preview.command,
        )
        assertTrue(assertNotNull(controller.state.value.recycleAction).impact.batch)
        controller.closeRecycleAction()
        assertEquals(setOf("b"), controller.state.value.interaction.boxSelection)
        controller.previewSelectedRemoval()
        advanceUntilIdle()
        controller.commitRecycleAction()
        controller.commitRecycleAction()
        advanceUntilIdle()
        assertEquals(1, countCommitCalls(repository))
        assertEquals("sub2", controller.state.value.scene?.canvas)
        assertEquals(emptySet(), controller.state.value.interaction.boxSelection)

        repository.previewOwnedCanvases = emptyList()
        controller.chooseCanvasHit(CanvasHit(HitKind.NODE, "c", "c"))
        controller.previewSelectedRemoval()
        advanceUntilIdle()
        assertNull(controller.state.value.recycleAction)
        assertEquals(2, countCommitCalls(repository))
        controller.close()
    }

    private fun countCommitCalls(repository: NavigationRepository): Int =
        repository.calls.count {
            (it.command as? WorkspaceCommand.Recycle)?.action is RecycleAction.Commit
        }

    @Test
    fun backgroundCancellationDropsInFlightBoxPreviewAndRejectsOldGesture() = runTest {
        val repository = NavigationRepository()
        val controller = openBoxController(repository)
        controller.chooseCanvasHit(CanvasHit(HitKind.NODE, "a", "a"))
        val old = controller.state.value
        val binding =
            CanvasGestureBinding(assertNotNull(old.scene), old.interaction.epoch, old.activeTool)
        val release = CompletableDeferred<Unit>()
        repository.beforeRemovalPreview = { release.await() }
        controller.previewSelectedRemoval()
        runCurrent()
        assertTrue(controller.state.value.busy)
        controller.foreground(false)
        release.complete(Unit)
        advanceUntilIdle()
        assertNull(controller.state.value.recycleAction)
        assertNull(controller.state.value.interaction.boxSelection)
        controller.useBoxSelection(true)
        controller.selectInBox(
            binding,
            mapOf("a" to LayoutPoint(0.0, 0.0)),
            LayoutPoint(0.0, 0.0),
            LayoutPoint(100.0, 100.0),
        )
        assertEquals(emptySet(), controller.state.value.interaction.boxSelection)
        assertFalse(
            repository.calls.any {
                (it.command as? WorkspaceCommand.Recycle)?.action is RecycleAction.Commit
            }
        )
        controller.close()
    }

    @Test
    fun pointPreviewHonorsForegroundCancellationAndExternalGraphBlock() = runTest {
        val repository = NavigationRepository()
        val controller = openBoxController(repository)
        controller.useBoxSelection(false)
        val release = CompletableDeferred<Unit>()
        repository.beforeRemovalPreview = { release.await() }
        controller.previewRemoval("a", global = false, pointOnly = true)
        runCurrent()
        assertTrue(controller.state.value.busy)
        controller.foreground(false)
        release.complete(Unit)
        advanceUntilIdle()
        assertNull(controller.state.value.recycleAction)
        val callsBefore = repository.calls.size
        controller.mutable.update { it.copy(reconciliationBlocked = true) }
        controller.previewRemoval("a", global = false, pointOnly = true)
        advanceUntilIdle()
        assertEquals(callsBefore, repository.calls.size)
        assertEquals(FailureKind.INPUT, controller.state.value.error?.kind)
        controller.close()
    }

    private fun TestScope.openBoxController(repository: NavigationRepository): WorkspaceController {
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.navigate("sub2")
        advanceUntilIdle()
        controller.activateTool(CanvasTool.DELETE)
        controller.useBoxSelection(true)
        return controller
    }
}

private fun baseHierarchyScene(): Scene =
    Scene(
        "initial",
        "workspace",
        true,
        listOf(
            CanvasInfo("root", "根画布", Narrative.MINDMAP, null),
            CanvasInfo("sub1", "子画布一", Narrative.MINDMAP, "n-root"),
            CanvasInfo("sub2", "子画布二", Narrative.MINDMAP, "n-sub1"),
        ),
        mapOf("module" to ModuleInfo("module", "共享内容", "#8bb8a8")),
        null,
        emptyList(),
        emptyList(),
        emptyList(),
        emptyList(),
        emptyList(),
        emptySet(),
        emptySet(),
    )

private class NavigationRepository : WorkspaceRepository {
    data class Call(val view: String?, val command: WorkspaceCommand, val operation: String)

    val calls = mutableListOf<Call>()
    val canvasScenes = mutableMapOf<String, Scene>()
    var scene = baseHierarchyScene()
    var failLoad = false
    var failLoadOnAttempt: Int? = null
    var recycleConflict = false
    var recoverCommittedRecycle = false
    var staleRecycle = false
    var invalidateNextLoad = false
    var onCommitRecycle: (() -> Unit)? = null
    var previewOwnedCanvases: List<String> = emptyList()
    var beforeRemovalPreview: suspend () -> Unit = {}
    var onResolveRecycle: (() -> Unit)? = null
    private var loadAttempts = 0
    private var actionReviews = 0
    private var recycleReviews = 0

    init {
        val baseNode =
            NodeInfo(
                "node",
                "module",
                null,
                LayoutPoint(10.0, 20.0),
                false,
                false,
                false,
                null,
                null,
                "0",
                0,
                null,
            )
        canvasScenes["root"] =
            scene.copy(
                canvas = "root",
                breadcrumbs = listOf("root"),
                nodes = listOf(baseNode.copy(id = "n-root", subcanvas = "sub1")),
            )
        canvasScenes["sub1"] =
            scene.copy(
                canvas = "sub1",
                breadcrumbs = listOf("root", "sub1"),
                nodes = listOf(baseNode.copy(id = "n-sub1", subcanvas = "sub2")),
            )
        canvasScenes["sub2"] =
            scene.copy(
                canvas = "sub2",
                breadcrumbs = listOf("root", "sub1", "sub2"),
                nodes =
                    listOf(
                        baseNode.copy(id = "a"),
                        baseNode.copy(id = "b"),
                        baseNode.copy(id = "c"),
                    ),
            )
    }

    override suspend fun attach(treeUri: String, create: Boolean) = Unit

    override fun close() = Unit

    override suspend fun execute(
        operation: String,
        view: String?,
        command: WorkspaceCommand,
    ): WorkspaceReply {
        calls.add(Call(view, command, operation))
        return when (command) {
            is WorkspaceCommand.Load -> loadReply(operation, command.canvas)
            is WorkspaceCommand.Navigate -> loadReply(operation, command.canvas)
            is WorkspaceCommand.RebindDocuments -> loadReply(operation, command.canvas)
            is WorkspaceCommand.Recycle -> recycleReply(operation, command.action)
            WorkspaceCommand.Recover -> recoveryReply()
            WorkspaceCommand.ReviewRecycle -> reviewReply()
            is WorkspaceCommand.ResolveRecycle -> resolveReply(operation)
            else -> error("Unexpected request: $command")
        }
    }

    private fun loadReply(operation: String, canvas: String?): WorkspaceReply.Loaded {
        val inv = invalidateNextLoad
        invalidateNextLoad = false
        loadAttempts += 1
        if (failLoad || failLoadOnAttempt == loadAttempts) {
            if (failLoadOnAttempt == loadAttempts) failLoadOnAttempt = null
            throw WorkspaceFailure(FailureKind.STORAGE, "读取失败")
        }
        val loaded =
            if (canvas == null) {
                scene.copy(
                    token = operation,
                    canvas = null,
                    breadcrumbs = emptyList(),
                    nodes = emptyList(),
                    parents = emptyList(),
                    relations = emptyList(),
                    timechain = emptyList(),
                    history = scene.history.copy(invalidated = inv),
                )
            } else {
                if (!scene.graphPresent || scene.canvases.none { it.id == canvas }) {
                    throw WorkspaceFailure(FailureKind.PROTOCOL, "missing $canvas")
                }
                (canvasScenes[canvas] ?: scene).copy(
                    token = operation,
                    workspace = scene.workspace,
                    graphPresent = scene.graphPresent,
                    canvases = scene.canvases,
                    modules = scene.modules,
                    canvas = canvas,
                    history = scene.history.copy(invalidated = inv),
                )
            }
        scene = loaded
        return WorkspaceReply.Loaded(loaded)
    }

    private suspend fun recycleReply(operation: String, action: RecycleAction): WorkspaceReply {
        val impact =
            RecycleImpact(
                false,
                "a",
                listOf(RecycleModule("module", "共享内容")),
                listOf("a"),
                previewOwnedCanvases,
                emptyList(),
                listOf("module"),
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
                                listOf(RestoreRoot("a", "root", null, Narrative.MINDMAP)),
                                null,
                            )
                        ),
                    )
                )
            is RecycleAction.Commit ->
                if (recycleConflict) WorkspaceReply.PendingConflict("recycle")
                else {
                    onCommitRecycle?.invoke()
                    WorkspaceReply.Committed(operation, "recycle", false)
                }
            else -> previewReply(action, impact)
        }
    }

    private suspend fun previewReply(
        action: RecycleAction,
        impact: RecycleImpact,
    ): WorkspaceReply.RecyclePrepared {
        if (action is RecycleAction.PreviewRemoval || action is RecycleAction.PreviewBatchRemoval) {
            beforeRemovalPreview()
        }
        val previewImpact =
            when (action) {
                is RecycleAction.PreviewBatchRemoval ->
                    impact.copy(
                        pointOnly = true,
                        batch = true,
                        selectedTargets = action.ids,
                        selectedCount = action.ids.size,
                    )
                is RecycleAction.PreviewRemoval ->
                    impact.copy(
                        pointOnly = action.pointOnly,
                        global = action.global,
                        target = action.id,
                    )
                else -> impact
            }
        actionReviews += 1
        return WorkspaceReply.RecyclePrepared(
            RecycleActionPreview(
                "action-$actionReviews",
                action is RecycleAction.PreviewRestoration,
                previewImpact,
                emptyList(),
            )
        )
    }

    private fun recoveryReply(): WorkspaceReply =
        when {
            recycleConflict -> WorkspaceReply.PendingConflict("recycle")
            recoverCommittedRecycle -> {
                recoverCommittedRecycle = false
                WorkspaceReply.Committed("recover-recycle", "recycle", false)
            }
            else -> WorkspaceReply.NoPending
        }

    private fun reviewReply(): WorkspaceReply {
        recycleReviews += 1
        return WorkspaceReply.RecycleReviewed(
            RecycleReview(
                "recycle-$recycleReviews",
                false,
                listOf(RecycleResourceReview("note.md", "before", null, "ext-$recycleReviews")),
                null,
                null,
            )
        )
    }

    private fun resolveReply(operation: String): WorkspaceReply =
        if (staleRecycle) {
            staleRecycle = false
            WorkspaceReply.PendingConflict("recycle")
        } else {
            recycleConflict = false
            onResolveRecycle?.invoke()
            WorkspaceReply.Committed(operation, "recycle", false)
        }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ConsecutiveRemovalTest {
    @Test
    fun consecutiveDeletionsKeepDeleteToolAndClearDeletedSelection() = runTest {
        val repository = NavigationRepository()
        val original = repository.canvasScenes.getValue("sub2")
        repository.scene =
            repository.scene.copy(
                modules =
                    original.nodes.associate {
                        "doc-" + it.id to ModuleInfo("doc-" + it.id, it.id, "#112233")
                    }
            )
        repository.canvasScenes["sub2"] =
            original.copy(
                nodes = original.nodes.map { it.copy(module = "doc-" + it.id) },
                modules =
                    original.nodes.associate {
                        "doc-" + it.id to ModuleInfo("doc-" + it.id, it.id, "#112233")
                    },
            )
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.navigate("sub2")
        advanceUntilIdle()
        controller.activateTool(CanvasTool.DELETE)

        listOf("a", "b").forEach { targetId ->
            repository.onCommitRecycle = {
                val sub2 = repository.canvasScenes.getValue("sub2")
                repository.canvasScenes["sub2"] =
                    sub2.copy(nodes = sub2.nodes.filterNot { it.id == targetId })
            }
            controller.chooseCanvasHit(CanvasHit(HitKind.NODE, targetId, targetId))
            advanceUntilIdle()
            val preview = assertNotNull(controller.state.value.recycleAction)
            assertTrue(preview.impact.global)
            assertEquals("doc-" + targetId, preview.impact.target)
            assertTrue(controller.state.value.scene!!.nodes.any { it.id == targetId })
            controller.commitRecycleAction()
            advanceUntilIdle()
            assertEquals("sub2", controller.state.value.scene!!.canvas)
            assertEquals(CanvasTool.DELETE, controller.state.value.activeTool)
            assertNull(controller.state.value.selectedNode)
            assertNull(controller.state.value.interaction.deleting)
            assertNull(controller.state.value.recycleAction)
        }
        assertEquals(listOf("c"), controller.state.value.scene!!.nodes.map { it.id })

        // Tapping a parent node opens DeleteScope instead of committing immediately.
        val sub2 = repository.canvasScenes.getValue("sub2")
        val parent = sub2.nodes.single().copy(collapsed = true)
        repository.canvasScenes["sub2"] = sub2.copy(nodes = listOf(parent))
        controller.refresh()
        advanceUntilIdle()
        controller.chooseCanvasHit(CanvasHit(HitKind.NODE, "c", "c"))
        assertEquals("c", controller.state.value.interaction.deleting)
        controller.cancelCanvasAction()
        controller.close()
    }
}

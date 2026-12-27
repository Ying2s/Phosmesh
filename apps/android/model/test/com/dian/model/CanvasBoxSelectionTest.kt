package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class CanvasBoxSelectionTest {
    private class BoxRepository : WorkspaceRepository {
        val calls = mutableListOf<WorkspaceCommand>()
        var scene = boxTestScene()
        var beforePreview: suspend () -> Unit = {}
        var mismatchPreviewTargets = false
        var recycleConflict = false
        var dropCurrentCanvasOnResolve = false
        var ownedSubcanvases: List<String> = emptyList()
        private var reviews = 0

        override suspend fun attach(treeUri: String, create: Boolean) = Unit

        override fun close() = Unit

        override suspend fun execute(
            operation: String,
            view: String?,
            command: WorkspaceCommand,
        ): WorkspaceReply {
            calls.add(command)
            return when (command) {
                is WorkspaceCommand.Graph -> WorkspaceReply.Committed(operation, "graph", false)
                is WorkspaceCommand.Load -> loadReply(operation, command.canvas)
                is WorkspaceCommand.Navigate -> loadReply(operation, command.canvas)
                WorkspaceCommand.Recover -> WorkspaceReply.NoPending
                is WorkspaceCommand.History ->
                    WorkspaceReply.HistoryResult(
                        WorkspaceReply.Committed(operation, "graph", false),
                        scene.canvas,
                    )
                is WorkspaceCommand.Recycle -> recycleReply(operation, command.action)
                WorkspaceCommand.ReviewRecycle ->
                    WorkspaceReply.RecycleReviewed(
                        RecycleReview(
                            "recycle-review-${++reviews}",
                            false,
                            listOf(RecycleResourceReview("note.md", "before", null, "ext")),
                            null,
                            null,
                        )
                    )
                is WorkspaceCommand.ResolveRecycle -> {
                    recycleConflict = false
                    if (dropCurrentCanvasOnResolve) {
                        scene = scene.copy(canvases = scene.canvases.filterNot { it.id == "sub" })
                    }
                    WorkspaceReply.Committed(operation, "recycle", false)
                }
                else -> error("Unexpected command: $command")
            }
        }

        private fun loadReply(operation: String, canvas: String?): WorkspaceReply.Loaded {
            val loaded =
                if (canvas == null) {
                    scene.copy(
                        token = operation,
                        canvas = null,
                        breadcrumbs = emptyList(),
                        nodes = emptyList(),
                    )
                } else {
                    val nodes =
                        if (canvas == "sub") boxSubNodes()
                        else listOf(boxNode("root-node", 0.0, 0.0))
                    val crumbs = if (canvas == "sub") listOf("root", "sub") else listOf("root")
                    scene.copy(
                        token = operation,
                        canvas = canvas,
                        breadcrumbs = crumbs,
                        nodes = nodes,
                    )
                }
            scene = loaded
            return WorkspaceReply.Loaded(loaded)
        }

        private suspend fun recycleReply(operation: String, action: RecycleAction): WorkspaceReply =
            when (action) {
                is RecycleAction.PreviewBatchRemoval -> {
                    beforePreview()
                    val targets = if (mismatchPreviewTargets) action.ids.dropLast(1) else action.ids
                    WorkspaceReply.RecyclePrepared(
                        RecycleActionPreview(
                            "batch-${++reviews}",
                            false,
                            RecycleImpact(
                                global = false,
                                target = action.ids.first(),
                                modules = listOf(RecycleModule("m", "节点")),
                                occurrences = targets,
                                canvases = ownedSubcanvases,
                                relationships = emptyList(),
                                sharedModules = listOf("m"),
                                contentTarget = null,
                                missingModules = emptyList(),
                                pointOnly = true,
                                selectedTargets = targets,
                                batch = true,
                                selectedCount = targets.size,
                            ),
                            emptyList(),
                        )
                    )
                }
                is RecycleAction.Commit ->
                    if (recycleConflict) WorkspaceReply.PendingConflict("recycle")
                    else WorkspaceReply.Committed(operation, "recycle", false)
                else -> error("Unexpected recycle action: $action")
            }
    }

    @Test
    fun historyUndoClearsBoxSelectionAndRestoresNormalCanvasInteraction() = runTest {
        val repository = BoxRepository()
        val controller = openBoxSelection(repository)
        controller.chooseCanvasHit(CanvasHit(HitKind.NODE, "a", "a"))
        controller.previewSelectedRemoval()
        advanceUntilIdle()
        assertNull(controller.state.value.recycleAction)
        assertEquals("已移入回收站", controller.state.value.notice)
        assertEquals(CanvasTool.DELETE, controller.state.value.activeTool)
        assertEquals(emptySet(), controller.state.value.interaction.boxSelection)
        val epochBeforeUndo = controller.state.value.interaction.epoch

        controller.canvasHistory(false)
        advanceUntilIdle()
        assertNull(controller.state.value.activeTool)
        assertNull(controller.state.value.interaction.boxSelection)
        assertTrue(controller.state.value.interaction.epoch > epochBeforeUndo)

        controller.canvasTap(listOf(CanvasHit(HitKind.NODE, "a", "a")), LayoutPoint(70.0, 38.0))
        assertEquals("a", controller.state.value.selectedNode)
        controller.close()
    }

    @Test
    fun nodesInBoxCoversAllFourDragDirectionsBoundaryEmptyAndNonFiniteRejection() = runTest {
        val repository = BoxRepository()
        val controller = openBoxSelection(repository)
        val screen = controller.state.value
        val scene = assertNotNull(screen.scene)
        val binding = CanvasGestureBinding(scene, screen.interaction.epoch, screen.activeTool)
        val positions =
            mapOf(
                "a" to LayoutPoint(0.0, 0.0),
                "b" to LayoutPoint(200.0, 0.0),
                "c" to LayoutPoint(0.0, 200.0),
            )
        // Center of "a" is (70, 38), center of "b" is (270, 38), center of "c" is (70, 238).
        val corners =
            listOf(
                LayoutPoint(70.0, 38.0) to LayoutPoint(270.0, 38.0),
                LayoutPoint(270.0, 38.0) to LayoutPoint(70.0, 38.0),
                LayoutPoint(270.0, 10.0) to LayoutPoint(70.0, 80.0),
                LayoutPoint(70.0, 80.0) to LayoutPoint(270.0, 10.0),
            )
        corners.forEach { (first, last) ->
            assertEquals(setOf("a", "b"), scene.nodesInBox(positions, first, last))
        }
        controller.selectInBox(
            binding,
            positions,
            LayoutPoint(500.0, 500.0),
            LayoutPoint(600.0, 600.0),
        )
        assertEquals(emptySet(), controller.state.value.interaction.boxSelection)

        controller.selectInBox(
            binding,
            positions,
            LayoutPoint(Double.NaN, 0.0),
            LayoutPoint(100.0, 100.0),
        )
        assertEquals(FailureKind.INPUT, controller.state.value.error?.kind)
        assertNull(controller.state.value.interaction.boxSelection)
        controller.close()
    }

    @Test
    fun boxModeOverlappingNodeCandidatesPreserveSelectionOnDismissAndToggleOnChoice() = runTest {
        val repository = BoxRepository()
        val controller = openBoxSelection(repository)
        controller.chooseCanvasHit(CanvasHit(HitKind.NODE, "a", "a"))
        assertEquals(setOf("a"), controller.state.value.interaction.boxSelection)

        val hits =
            listOf(
                CanvasHit(HitKind.NODE, "a", "a"),
                CanvasHit(HitKind.NODE, "b", "b"),
                CanvasHit(HitKind.PARENT, "a", "b"),
            )
        controller.canvasTap(hits, LayoutPoint(70.0, 38.0))
        assertEquals(2, controller.state.value.interaction.candidates.size)
        controller.dismissCanvasCandidates()
        assertTrue(controller.state.value.interaction.candidates.isEmpty())
        assertEquals(setOf("a"), controller.state.value.interaction.boxSelection)

        controller.canvasTap(hits, LayoutPoint(70.0, 38.0))
        controller.chooseCanvasHit(CanvasHit(HitKind.NODE, "b", "b"))
        assertTrue(controller.state.value.interaction.candidates.isEmpty())
        assertEquals(setOf("a", "b"), controller.state.value.interaction.boxSelection)
        controller.close()
    }

    @Test
    fun toolSwitchClearAndProtocolMismatchDropOrRejectBatchPreview() = runTest {
        val repository = BoxRepository()
        val controller = openBoxSelection(repository)
        controller.chooseCanvasHit(CanvasHit(HitKind.NODE, "a", "a"))
        val release = CompletableDeferred<Unit>()
        repository.beforePreview = { release.await() }
        controller.previewSelectedRemoval()
        runCurrent()
        controller.clearBoxSelection()
        release.complete(Unit)
        advanceUntilIdle()
        assertNull(controller.state.value.recycleAction)
        assertEquals(emptySet(), controller.state.value.interaction.boxSelection)

        controller.chooseCanvasHit(CanvasHit(HitKind.NODE, "a", "a"))
        val releaseTool = CompletableDeferred<Unit>()
        repository.beforePreview = { releaseTool.await() }
        controller.previewSelectedRemoval()
        runCurrent()
        controller.activateTool(CanvasTool.LINK)
        releaseTool.complete(Unit)
        advanceUntilIdle()
        assertNull(controller.state.value.recycleAction)
        assertNull(controller.state.value.interaction.boxSelection)

        controller.activateTool(CanvasTool.DELETE)
        controller.useBoxSelection(true)
        controller.chooseCanvasHit(CanvasHit(HitKind.NODE, "a", "a"))
        controller.chooseCanvasHit(CanvasHit(HitKind.NODE, "b", "b"))
        repository.beforePreview = {}
        repository.mismatchPreviewTargets = true
        controller.previewSelectedRemoval()
        advanceUntilIdle()
        assertNull(controller.state.value.recycleAction)
        assertEquals(FailureKind.PROTOCOL, controller.state.value.error?.kind)
        controller.close()
    }

    @Test
    fun batchCommitConflictResolutionKeepsBoxModeOrFallsBackToSurvivingAncestor() = runTest {
        val repository = BoxRepository().apply { ownedSubcanvases = listOf("owned-sub") }
        val controller = openBoxSelection(repository)
        controller.chooseCanvasHit(CanvasHit(HitKind.NODE, "a", "a"))
        controller.previewSelectedRemoval()
        advanceUntilIdle()
        repository.recycleConflict = true
        controller.commitRecycleAction()
        advanceUntilIdle()
        assertTrue(controller.state.value.recyclePending)
        assertNotNull(controller.state.value.recycleReview)

        controller.resolveRecycle(true)
        advanceUntilIdle()
        assertEquals("sub", controller.state.value.scene?.canvas)
        assertEquals(CanvasTool.DELETE, controller.state.value.activeTool)
        assertEquals(emptySet(), controller.state.value.interaction.boxSelection)

        controller.chooseCanvasHit(CanvasHit(HitKind.NODE, "b", "b"))
        controller.previewSelectedRemoval()
        advanceUntilIdle()
        repository.recycleConflict = true
        repository.dropCurrentCanvasOnResolve = true
        controller.commitRecycleAction()
        advanceUntilIdle()
        controller.resolveRecycle(true)
        advanceUntilIdle()
        assertEquals("root", controller.state.value.scene?.canvas)
        assertNull(controller.state.value.activeTool)
        assertNull(controller.state.value.interaction.boxSelection)
        controller.close()
    }

    @Test
    fun viewingIsPerCanvasRejectsStructureAndRestoresAfterNavigation() = runTest {
        val repository = BoxRepository()
        val controller = openBoxSelection(repository)
        controller.toggleViewing { false }
        assertTrue(!controller.state.value.viewing)
        var saved = emptySet<String>()
        controller.toggleViewing {
            saved = it
            true
        }
        val current = controller.state.value
        assertTrue(current.viewing)
        assertNull(current.activeTool)
        assertNull(current.interaction.boxSelection)
        val before = repository.calls.size
        controller.activateTool(CanvasTool.NEW)
        controller.canvasHistory(false)
        controller.canvasHistory(true)
        controller.graph(listOf(GraphAction.Collapse("a", true)))
        controller.drag("a", LayoutPoint(400.0, 400.0))
        advanceUntilIdle()
        assertNull(controller.state.value.activeTool)
        assertEquals(before, repository.calls.size)
        current.checkViewAccess(WorkspaceCommand.BeginEdit("m"))
        controller.navigate("root")
        advanceUntilIdle()
        assertTrue(!controller.state.value.viewing)
        controller.navigate("sub")
        advanceUntilIdle()
        assertTrue(controller.state.value.viewing)
        controller.toggleViewing { true }
        assertTrue(!controller.state.value.viewing)
        val reopened = WorkspaceController(repository, this)
        reopened.restoreViewing(saved)
        reopened.attach("tree", false)
        advanceUntilIdle()
        reopened.navigate("sub")
        advanceUntilIdle()
        assertTrue(reopened.state.value.viewing)
        controller.close()
        reopened.close()
    }

    @Test
    fun independentSelectionMovesOnceAndStopsAtPinnedDescendant() = runTest {
        val repository = BoxRepository()
        val controller = openBoxSelection(repository)
        controller.activateTool(null)
        controller.useBoxSelection(true)
        val hit = CanvasHit(HitKind.NODE, "a", "a")
        controller.chooseCanvasHit(hit)
        assertEquals(setOf("a"), controller.state.value.interaction.boxSelection)
        controller.chooseCanvasHit(hit)
        assertTrue(controller.state.value.interaction.boxSelection!!.isEmpty())
        val nodes = boxSubNodes()
        val child = boxNode("d", 100.0, 500.0).copy(parent = "a")
        val pinned = child.copy(id = "fixed", pinned = true)
        val grandchild = child.copy(id = "e", parent = "fixed")
        val scene =
            boxTestScene()
                .copy(
                    canvas = "sub",
                    nodes = listOf(nodes.first().copy(collapsed = true)) + nodes.drop(1),
                    hiddenNodes = listOf(child, pinned, grandchild),
                )
        val ids = setOf("a", "b")
        val result = scene.groupMove(ids, LayoutPoint(500.0, 100.0)) as CollisionOutcome.Settled
        assertEquals(listOf("a", "b", "d"), result.moved.map { it.id })
        assertEquals(LayoutPoint(600.0, 600.0), result.moved.last().point)
        assertTrue(scene.groupMove(ids, LayoutPoint(0.0, 200.0)) is CollisionOutcome.Rejected)
        assertTrue(scene.groupMove(ids, LayoutPoint(Double.NaN, 0.0)) is CollisionOutcome.Rejected)
        assertEquals(
            2,
            (scene.copy(nodes = nodes).groupMove(ids, LayoutPoint(500.0, 100.0))
                    as CollisionOutcome.Settled)
                .moved
                .size,
        )
        controller.close()
    }

    @Test
    fun previewIsReversibleAndConfirmationSendsOneBoundLayout() = runTest {
        val repository = BoxRepository()
        val controller = openBoxSelection(repository)
        controller.activateTool(null)
        controller.useBoxSelection(true)
        for (id in listOf("a", "b")) controller.chooseCanvasHit(CanvasHit(HitKind.NODE, id, id))
        val before = repository.calls.size
        controller.prepareGroupMove()
        controller.canvasTap(emptyList(), LayoutPoint(670.0, 138.0))
        val placement = assertNotNull(controller.state.value.interaction.placement)
        val delta = assertNotNull(placement.delta)
        assertEquals(LayoutPoint(500.0, 100.0), delta)
        controller.cancelGroupMove()
        assertNull(controller.state.value.interaction.placement)
        controller.moveSelected(delta, "stale")
        advanceUntilIdle()
        assertEquals(before, repository.calls.size)
        controller.prepareGroupMove()
        controller.canvasTap(emptyList(), LayoutPoint(670.0, 138.0))
        controller.moveSelected(delta, placement.token)
        advanceUntilIdle()
        val command = repository.calls.filterIsInstance<WorkspaceCommand.Graph>().single()
        val layout = command.edits.single() as GraphAction.Layout
        assertEquals(
            listOf(LayoutPoint(500.0, 100.0), LayoutPoint(700.0, 100.0)),
            layout.nodes.map { it.point },
        )
        assertNull(controller.state.value.interaction.placement)
        controller.close()
    }

    @Test
    fun referencesKeepOriginalsAsObstaclesAndShareModulesInOneCommand() = runTest {
        val repository = BoxRepository()
        val controller = openBoxSelection(repository)
        controller.activateTool(null)
        controller.useBoxSelection(true)
        for (id in listOf("a", "b")) controller.chooseCanvasHit(CanvasHit(HitKind.NODE, id, id))
        val before = repository.calls.size
        controller.prepareGroupReference()
        controller.canvasTap(emptyList(), LayoutPoint(170.0, 38.0))
        assertNull(assertNotNull(controller.state.value.interaction.placement).delta)
        assertNotNull(controller.state.value.interaction.placement?.rejection)
        controller.canvasTap(emptyList(), LayoutPoint(670.0, 138.0))
        val canceled = assertNotNull(controller.state.value.interaction.placement)
        assertNull(canceled.rejection)
        controller.cancelGroupMove()
        controller.prepareGroupReference()
        controller.canvasTap(emptyList(), LayoutPoint(670.0, 138.0))
        controller.confirmGroupReference(canceled)
        advanceUntilIdle()
        assertEquals(before, repository.calls.size)
        controller.confirmGroupReference(
            assertNotNull(controller.state.value.interaction.placement)
        )
        advanceUntilIdle()
        val command = repository.calls.filterIsInstance<WorkspaceCommand.Graph>().single()
        val adds = command.edits.map { it as GraphAction.AddNode }
        assertEquals(
            listOf(LayoutPoint(500.0, 100.0), LayoutPoint(700.0, 100.0)),
            adds.map { it.point },
        )
        assertEquals(2, adds.map { it.id }.distinct().size)
        assertTrue(adds.all { it.module == "m" && it.canvas == "sub" && it.id !in setOf("a", "b") })
        assertNull(controller.state.value.interaction.placement)
        controller.close()
    }

    @Test
    fun batchPinsRejectStaleSelectionAndPreserveCoordinatesInOneLayout() = runTest {
        val repository = BoxRepository()
        val controller = openBoxSelection(repository)
        controller.activateTool(null)
        controller.useBoxSelection(true)
        val first = CanvasHit(HitKind.NODE, "a", "a")
        controller.chooseCanvasHit(first)
        val stale = assertNotNull(controller.state.value.selectionPins())
        controller.chooseCanvasHit(CanvasHit(HitKind.NODE, "b", "b"))
        val current = controller.state.value
        val plan = assertNotNull(current.selectionPins())
        assertEquals(2, plan.pinCount)
        assertEquals(0, plan.releaseCount)
        assertNull(current.copy(activeTool = CanvasTool.DELETE).selectionPins())
        val scene = assertNotNull(current.scene)
        val mixed = scene.nodes.map { it.copy(pinned = it.id == "a") }
        val choice = assertNotNull(current.copy(scene = scene.copy(nodes = mixed)).selectionPins())
        assertEquals(1, choice.pinCount)
        assertEquals(listOf(LayoutNode("a", LayoutPoint(0.0, 0.0), false)), choice.changes(false))
        controller.setSelectedPinned(stale, true)
        advanceUntilIdle()
        controller.setSelectedPinned(plan, false)
        advanceUntilIdle()
        assertTrue(repository.calls.none { it is WorkspaceCommand.Graph })
        controller.setSelectedPinned(plan, true)
        advanceUntilIdle()
        val command = repository.calls.filterIsInstance<WorkspaceCommand.Graph>().single()
        val layout = command.edits.single() as GraphAction.Layout
        assertEquals(
            listOf(
                LayoutNode("a", LayoutPoint(0.0, 0.0), true),
                LayoutNode("b", LayoutPoint(200.0, 0.0), true),
            ),
            layout.nodes,
        )
        controller.close()
    }

    @Test
    fun alignmentUsesScreenDistanceSpeedAndRawPositionWithoutAccumulatingCorrections() {
        val scene = boxTestScene().copy(canvas = "sub", nodes = boxSubNodes().take(2))
        val session = assertNotNull(DragAlignment.begin(scene, setOf("a")))
        val raw = LayoutPoint(1.0, 4.0)
        val slow = session.resolve(raw, 1.0, 40.0)
        assertEquals(LayoutPoint(1.0, 0.0), slow.delta)
        assertEquals(38.0, slow.guides.single().from.y)
        assertEquals(38.0, slow.guides.single().to.y)
        assertEquals(raw, session.resolve(raw, 2.0, 40.0).delta)
        assertEquals(raw, session.resolve(raw, 1.0, 900.0).delta)
        val released = LayoutPoint(1.0, 6.0)
        assertEquals(released, session.resolve(released, 1.0, 10.0).delta)
        assertTrue(session.resolve(LayoutPoint(-500.0, 3.0), 1.0, 0.0).guides.isEmpty())
        assertTrue(session.resolve(LayoutPoint(60.0, 3.0), 1.0, 0.0).guides.isEmpty())
    }

    @Test
    fun alignmentUsesWholeSelectionCenterAndEdgesAndExcludesLockedOrTimelineMoves() {
        val target = boxNode("target", 100.0, 180.0).copy(pinned = true)
        val scene = boxTestScene().copy(canvas = "sub", nodes = boxSubNodes().take(2) + target)
        val session = assertNotNull(DragAlignment.begin(scene, setOf("a", "b")))
        assertEquals(0.0, session.resolve(LayoutPoint(3.0, 0.0), 1.0, 0.0).delta.x)
        assertEquals(100.0, session.resolve(LayoutPoint(97.0, 0.0), 1.0, 0.0).delta.x)
        assertEquals(-100.0, session.resolve(LayoutPoint(-97.0, 0.0), 1.0, 0.0).delta.x)
        assertNull(DragAlignment.begin(scene, setOf("target")))
        val timeline =
            scene.copy(canvases = scene.canvases.map { it.copy(narrative = Narrative.TIMELINE) })
        assertNull(DragAlignment.begin(timeline, setOf("a")))
    }

    private fun TestScope.openBoxSelection(repository: BoxRepository): WorkspaceController {
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.navigate("sub")
        advanceUntilIdle()
        controller.activateTool(CanvasTool.DELETE)
        controller.useBoxSelection(true)
        return controller
    }
}

private fun boxTestScene(): Scene =
    Scene(
        "initial",
        "workspace",
        true,
        listOf(
            CanvasInfo("root", "根画布", Narrative.MINDMAP, null),
            CanvasInfo("sub", "子画布", Narrative.MINDMAP, "root-node"),
        ),
        mapOf("m" to ModuleInfo("m", "节点", "#8bb8a8")),
        null,
        emptyList(),
        emptyList(),
        emptyList(),
        emptyList(),
        emptyList(),
        emptySet(),
        emptySet(),
    )

private fun boxSubNodes(): List<NodeInfo> =
    listOf(boxNode("a", 0.0, 0.0), boxNode("b", 200.0, 0.0), boxNode("c", 0.0, 200.0))

private fun boxNode(id: String, x: Double, y: Double): NodeInfo =
    NodeInfo(id, "m", null, LayoutPoint(x, y), false, false, false, null, null, "0", 0, null)

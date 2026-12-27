package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class CanvasInteractionTest {
    private class Repository : WorkspaceRepository {
        data class Call(val operation: String, val command: WorkspaceCommand)

        val calls = mutableListOf<Call>()
        var scene = interactionScene()
        var failPlace = false
        var existingLink = false
        private var counter = 0
        private val proposals = mutableMapOf<String, Pair<PointAction.Prepare, PreparedPoint>>()

        override suspend fun attach(treeUri: String, create: Boolean) = Unit

        override fun close() = Unit

        override suspend fun execute(
            operation: String,
            view: String?,
            command: WorkspaceCommand,
        ): WorkspaceReply {
            calls.add(Call(operation, command))
            return when (command) {
                is WorkspaceCommand.Points -> pointReply(operation, command.action)
                is WorkspaceCommand.CreateModule -> {
                    delay(100)
                    scene =
                        scene.copy(
                            modules =
                                scene.modules +
                                    (command.id to
                                        ModuleInfo(command.id, command.title, command.color))
                        )
                    WorkspaceReply.Committed(operation, "document", false)
                }
                is WorkspaceCommand.Load,
                is WorkspaceCommand.Navigate,
                is WorkspaceCommand.RebindDocuments -> {
                    scene = scene.copy(token = operation)
                    WorkspaceReply.Loaded(scene)
                }
                is WorkspaceCommand.Graph -> WorkspaceReply.Committed(operation, "graph", false)
                WorkspaceCommand.Recover -> WorkspaceReply.NoPending
                else -> error("Unexpected $command")
            }
        }

        private suspend fun pointReply(operation: String, action: PointAction): WorkspaceReply =
            when (action) {
                is PointAction.Prepare -> {
                    counter++
                    val point =
                        PreparedPoint(
                            "plan$counter",
                            "module$counter",
                            "node$counter",
                            action.style.color,
                        )
                    proposals[point.token] = action to point
                    WorkspaceReply.PointPrepared(point)
                }
                is PointAction.Place -> {
                    delay(100)
                    if (failPlace) throw WorkspaceFailure(FailureKind.STORAGE, "关联失败")
                    val (intent, point) = proposals.getValue(action.prepared)
                    if (scene.nodes.none { it.id == point.occurrence }) {
                        val node =
                            testNode(
                                    point.occurrence,
                                    point.module,
                                    intent.center.x - 80,
                                    intent.center.y - 80,
                                )
                                .copy(parent = intent.parent)
                        scene = scene.copy(nodes = scene.nodes + node)
                    }
                    WorkspaceReply.Committed(operation, "graph", false)
                }
                is PointAction.Link ->
                    WorkspaceReply.Linked(
                        "edge",
                        if (existingLink) null
                        else WorkspaceReply.Committed(operation, "graph", false),
                    )
                is PointAction.Disconnect -> WorkspaceReply.Committed(operation, "graph", false)
            }
    }

    @Test
    fun slopIsStickyAndSecondPointerOrConsumptionPreventsSingleFingerCompletion() {
        val tap = CanvasGesture(8f)
        assertEquals(GesturePhase.TAP, tap.update(8f, 1, false))
        assertEquals(GesturePhase.DRAG, tap.update(8.01f, 1, false))
        assertEquals(GesturePhase.DRAG, tap.update(0f, 0, false))
        assertEquals(GesturePhase.TRANSFORM, tap.update(0f, 2, false))
        assertEquals(GesturePhase.TRANSFORM, tap.update(0f, 1, false))
        assertEquals(GesturePhase.TRANSFORM, tap.update(0f, 0, false))
        assertEquals(GesturePhase.CANCELLED, tap.update(0f, 1, true))
        assertEquals(GesturePhase.CANCELLED, tap.update(100f, 2, false))
        assertEquals(GesturePhase.TAP, CanvasGesture(8f).update(0f, 0, false))
    }

    @Test
    fun endAdmissionUsesCurrentEpochAndViewBeforeUiRecompositionAndKeepsContinuousTaps() {
        val scene = interactionScene()
        val screen = WorkspaceScreen(scene = scene, activeTool = CanvasTool.DELETE)
        val binding =
            CanvasGestureBinding(
                scene,
                screen.interaction.epoch,
                screen.activeTool,
            )
        assertTrue(binding.accepts(screen, GesturePhase.TAP))
        assertTrue(binding.accepts(screen, GesturePhase.DRAG))
        assertFalse(
            binding.accepts(
                screen.copy(interaction = CanvasInteraction(epoch = 1)),
                GesturePhase.TAP,
            )
        )
        assertFalse(binding.accepts(screen.copy(activeTool = CanvasTool.LINK), GesturePhase.TAP))
        assertFalse(
            binding.accepts(
                screen.copy(scene = scene.copy(workspace = "other")),
                GesturePhase.TAP,
            )
        )
        val next = screen.copy(scene = scene.copy(token = "next"))
        assertFalse(binding.accepts(next, GesturePhase.TAP))
        val creation = CanvasGestureBinding(scene, 0, CanvasTool.NEW)
        assertTrue(creation.accepts(next.copy(activeTool = CanvasTool.NEW), GesturePhase.TAP))
        assertFalse(creation.accepts(next.copy(activeTool = CanvasTool.NEW), GesturePhase.DRAG))
        assertFalse(
            creation.accepts(next.copy(activeTool = CanvasTool.NEW), GesturePhase.TRANSFORM)
        )
    }

    @Test
    fun realShapeAnchorsAndScreenToleranceExposeAllOverlappingCandidates() {
        val scene =
            interactionScene().copy(relations = listOf(NamedLink("line", LayoutEdge("a", "b"))))
        val points = scene.nodes.associate { it.id to it.point }
        assertTrue(scene.canvasHits(LayoutPoint(0.0, 0.0), points, 0.0).isEmpty())
        assertEquals(
            listOf(HitKind.NODE),
            scene.canvasHits(LayoutPoint(80.0, 80.0), points, 0.0).map { it.kind },
        )
        assertEquals(
            listOf(HitKind.NODE, HitKind.RELATION),
            scene.canvasHits(LayoutPoint(160.0, 80.0), points, 1.0).map { it.kind },
        )
        assertEquals(
            HitKind.RELATION,
            scene.canvasHits(LayoutPoint(250.0, 85.0), points, 6.0).single().kind,
        )
        assertTrue(scene.canvasHits(LayoutPoint(250.0, 85.0), points, 4.0).isEmpty())
        assertEquals(
            5.0,
            segmentDistance(LayoutPoint(3.0, 4.0), LayoutPoint(0.0, 0.0), LayoutPoint(0.0, 0.0)),
        )
    }

    @Test
    fun mindmapParentHitFollowsTheCurveWhileOtherEdgesUseTheirStraightPath() {
        val edge = LayoutEdge("a", "b")
        val fixture = interactionScene()
        val scene =
            fixture.copy(
                nodes =
                    listOf(
                        fixture.nodes.first(),
                        fixture.nodes.last().copy(point = LayoutPoint(500.0, 250.0)),
                    ),
                parents = listOf(edge),
                relations = listOf(NamedLink("line", edge)),
            )
        val points = scene.nodes.associate { it.id to it.point }
        val shapes = scene.nodes.map { ShapeGeometry(it.point, it.displayGeometry) }
        val path = mindmapBranchPath(shapes.first(), shapes.last())
        assertEquals(LayoutPoint(160.0, 80.0), path.first())
        assertEquals(LayoutPoint(500.0, 330.0), path.last())
        val curvedPoint = path[4]
        val chordPoint = LayoutPoint(250.0, 165.0)
        assertEquals(
            listOf(HitKind.PARENT),
            scene.canvasHits(curvedPoint, points, 2.0).map { it.kind },
        )
        assertEquals(
            listOf(HitKind.RELATION),
            scene.canvasHits(chordPoint, points, 2.0).map { it.kind },
        )
        val timeline =
            scene.copy(canvases = scene.canvases.map { it.copy(narrative = Narrative.TIMELINE) })
        assertTrue(timeline.canvasHits(curvedPoint, points, 2.0).isEmpty())
        assertEquals(
            setOf(HitKind.PARENT, HitKind.RELATION),
            timeline.canvasHits(chordPoint, points, 2.0).map { it.kind }.toSet(),
        )
    }

    @Test
    fun curvedAssociationPicksTheRenderedStrokeAwayFromItsOriginalChord() {
        val scene =
            interactionScene()
                .copy(
                    relations =
                        listOf(
                            NamedLink(
                                "line",
                                LayoutEdge("a", "b"),
                                listOf(AssociationCurvePoint(0.25, 100.0)),
                            )
                        )
                )
        val points = scene.nodes.associate { it.id to it.point }
        val hit = scene.canvasHits(LayoutPoint(180.0, 180.0), points, 1.0).single()
        assertEquals(CanvasHit(HitKind.RELATION, "a", "b", "line"), hit)
        assertTrue(scene.canvasHits(LayoutPoint(180.0, 80.0), points, 2.0).isEmpty())
    }

    @Test
    fun continuousTapsStayOrderedDuringSavesAndUseRustAllocatedIdentities() = runTest {
        val repo = Repository()
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.mutable.value = WorkspaceScreen(attached = true, scene = repo.scene)
        controller.activateTool(CanvasTool.NEW)
        controller.canvasTap(emptyList(), LayoutPoint(600.0, 200.0))
        runCurrent()
        assertTrue(controller.state.value.busy)
        assertEquals(1, controller.state.value.creatingPoint?.let { 1 })
        controller.canvasTap(emptyList(), LayoutPoint(800.0, 200.0))
        controller.canvasTap(emptyList(), LayoutPoint(1000.0, 200.0))
        assertEquals(2, controller.state.value.pendingPoints.size)
        advanceUntilIdle()
        val created = repo.calls.mapNotNull { (it.command as? WorkspaceCommand.CreateModule)?.id }
        assertEquals(listOf("module1", "module2", "module3"), created)
        assertEquals(
            listOf("a", "b", "node1", "node2", "node3"),
            controller.state.value.scene?.nodes?.map { it.id },
        )
        assertEquals(CanvasTool.NEW, controller.state.value.activeTool)
        assertEquals("node3", controller.state.value.selectedNode)
        assertNull(controller.state.value.creationFailure)
        controller.close()
    }

    @Test
    fun failedAttachmentCancelsUnstartedTapsAndRetryReusesFileAndOperationIdentities() = runTest {
        val repo = Repository().apply { failPlace = true }
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.mutable.value = WorkspaceScreen(attached = true, scene = repo.scene)
        controller.activateTool(CanvasTool.NEW)
        controller.canvasTap(emptyList(), LayoutPoint(600.0, 200.0))
        controller.canvasTap(emptyList(), LayoutPoint(800.0, 200.0))
        advanceUntilIdle()
        assertEquals("module1", controller.state.value.creationFailure)
        assertTrue(controller.state.value.pendingPoints.isEmpty())
        assertTrue(repo.scene.modules.containsKey("module1"))
        repo.failPlace = false
        controller.retryPointCreation()
        advanceUntilIdle()
        val documents = repo.calls.filter { it.command is WorkspaceCommand.CreateModule }
        assertEquals(2, documents.size)
        assertEquals(documents[0].operation, documents[1].operation)
        assertEquals(documents[0].command, documents[1].command)
        assertEquals(
            1,
            repo.calls.count {
                (it.command as? WorkspaceCommand.Points)?.action is PointAction.Prepare
            },
        )
        assertEquals(3, repo.scene.nodes.size)
        assertNull(controller.state.value.creationFailure)
        controller.close()
    }

    @Test
    fun toolOrBackgroundCancellationKeepsActiveTransactionAndCancelsQueuedTaps() = runTest {
        val repo = Repository()
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.mutable.value = WorkspaceScreen(attached = true, scene = repo.scene)
        controller.activateTool(CanvasTool.NEW)
        controller.canvasTap(emptyList(), LayoutPoint(600.0, 200.0))
        runCurrent()
        controller.canvasTap(emptyList(), LayoutPoint(800.0, 200.0))
        controller.foreground(false)
        advanceUntilIdle()
        assertEquals(1, repo.calls.count { it.command is WorkspaceCommand.CreateModule })
        assertEquals(3, repo.scene.nodes.size)
        controller.activateTool(CanvasTool.LINK)
        controller.chooseCanvasHit(CanvasHit(HitKind.NODE, "a", "a"))
        assertEquals("a", controller.state.value.interaction.linkStart)
        controller.activateTool(CanvasTool.DELETE)
        assertNull(controller.state.value.interaction.linkStart)
        assertEquals(CanvasTool.DELETE, controller.state.value.activeTool)
        controller.activateTool(CanvasTool.DELETE)
        assertNull(controller.state.value.activeTool)
        controller.close()
    }

    @Test
    fun linkingCancelsSelfTapSelectsExistingAndClearsStartAfterEachPair() = runTest {
        val repo = Repository().apply { existingLink = true }
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.mutable.value = WorkspaceScreen(attached = true, scene = repo.scene)
        controller.activateTool(CanvasTool.LINK)
        val a = CanvasHit(HitKind.NODE, "a", "a")
        val b = CanvasHit(HitKind.NODE, "b", "b")
        controller.chooseCanvasHit(a)
        controller.chooseCanvasHit(a)
        assertNull(controller.state.value.interaction.linkStart)
        assertTrue(repo.calls.isEmpty())
        controller.chooseCanvasHit(a)
        controller.chooseCanvasHit(b)
        advanceUntilIdle()
        assertEquals("edge", controller.state.value.interaction.edge?.relation)
        assertNull(controller.state.value.interaction.linkStart)
        assertEquals(CanvasTool.LINK, controller.state.value.activeTool)
        assertTrue(controller.state.value.interaction.feedback.orEmpty().contains("已有"))
        controller.close()
    }

    @Test
    fun repeatedChildTapsReserveVacantSlotsAndNavigationCancelsUnstartedRequests() = runTest {
        val repo = Repository()
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.mutable.value = WorkspaceScreen(attached = true, scene = repo.scene)
        controller.activateTool(CanvasTool.CHILD)
        val parent = CanvasHit(HitKind.NODE, "a", "a")
        controller.chooseCanvasHit(parent)
        runCurrent()
        controller.chooseCanvasHit(parent)
        controller.chooseCanvasHit(parent)
        val centers = controller.state.value.pendingPoints.map { it.center }
        assertEquals(2, centers.distinct().size)
        controller.navigate(null)
        advanceUntilIdle()
        assertEquals(1, repo.calls.count { it.command is WorkspaceCommand.CreateModule })
        val intent =
            repo.calls
                .mapNotNull {
                    (it.command as? WorkspaceCommand.Points)?.action as? PointAction.Prepare
                }
                .single()
        assertEquals("a", intent.parent)
        controller.close()
    }

    @Test
    fun cancellingARetryBeforeItEntersTransactionsDoesNotPublishAnything() = runTest {
        val repo = Repository().apply { failPlace = true }
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.mutable.value = WorkspaceScreen(attached = true, scene = repo.scene)
        controller.activateTool(CanvasTool.NEW)
        controller.canvasTap(emptyList(), LayoutPoint(600.0, 200.0))
        advanceUntilIdle()
        val count = repo.calls.size
        controller.retryPointCreation()
        controller.keepUnreferencedPoint()
        advanceUntilIdle()
        assertEquals(count, repo.calls.size)
        assertNull(controller.state.value.creationFailure)
        controller.close()
    }

    @Test
    fun failedPointIsBoundToOriginalCanvasAndExplicitAbandonAllowsNewCreation() = runTest {
        val repo = Repository().apply { failPlace = true }
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.mutable.value = WorkspaceScreen(attached = true, scene = repo.scene)
        controller.activateTool(CanvasTool.NEW)
        controller.canvasTap(emptyList(), LayoutPoint(600.0, 200.0))
        advanceUntilIdle()
        val before = repo.calls.size
        controller.mutable.value =
            controller.state.value.copy(scene = repo.scene.copy(workspace = "other"))
        controller.retryPointCreation()
        controller.canvasTap(emptyList(), LayoutPoint(800.0, 200.0))
        advanceUntilIdle()
        assertEquals(before, repo.calls.size)
        assertTrue(controller.state.value.notice.orEmpty().isNotEmpty())
        controller.keepUnreferencedPoint()
        assertNull(controller.state.value.creationFailure)
        assertTrue(repo.scene.modules.containsKey("module1"))
        controller.close()
    }

    @Test
    fun selectedConnectionsDisconnectWithoutNodesAndBlockedInteractionsDoNotSubmit() = runTest {
        val repo = Repository()
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.mutable.value = WorkspaceScreen(attached = true, scene = repo.scene)
        val edge = CanvasHit(HitKind.PARENT, "a", "b")
        controller.chooseCanvasHit(edge)
        assertEquals(edge, controller.state.value.interaction.edge)
        assertTrue(repo.calls.isEmpty())
        controller.activateTool(CanvasTool.DELETE)
        controller.chooseCanvasHit(edge)
        advanceUntilIdle()
        assertTrue(
            repo.calls.any {
                (it.command as? WorkspaceCommand.Points)?.action == PointAction.Disconnect(edge)
            }
        )
        assertNull(controller.state.value.interaction.edge)
        val count = repo.calls.size
        controller.mutable.value = controller.state.value.copy(reconciliationBlocked = true)
        controller.canvasTap(emptyList(), LayoutPoint(600.0, 200.0))
        controller.chooseCanvasHit(edge)
        advanceUntilIdle()
        assertEquals(count, repo.calls.size)
        controller.lockedNodeNotice()
        assertTrue(controller.state.value.notice.orEmpty().contains("解除固定"))
        controller.rejectCanvasGesture()
        assertEquals(FailureKind.INPUT, controller.state.value.error?.kind)
        assertNull(controller.state.value.interaction.edge)
        assertEquals(count, repo.calls.size)
        controller.close()
    }

    @Test
    fun optionalToolsExposeCheckedExistingFlowsAndLegacyHitSizesStayReadable() = runTest {
        val repo = Repository()
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.mutable.value = WorkspaceScreen(attached = true, scene = repo.scene)
        val node = CanvasHit(HitKind.NODE, "a", "a")
        controller.activateTool(CanvasTool.REFERENCE)
        controller.chooseCanvasHit(node)
        assertEquals(CanvasTool.REFERENCE, controller.state.value.interaction.extra)
        controller.activateTool(CanvasTool.SUBCANVAS)
        controller.chooseCanvasHit(node)
        assertEquals(CanvasTool.SUBCANVAS, controller.state.value.interaction.extra)
        controller.activateTool(CanvasTool.COLLAPSE)
        controller.chooseCanvasHit(node)
        advanceUntilIdle()
        assertTrue(
            repo.calls.any {
                (it.command as? WorkspaceCommand.Graph)?.edits ==
                    listOf(GraphAction.Collapse("a", true))
            }
        )
        assertEquals(140.0, repo.scene.nodes.first().copy(geometry = null).displayGeometry.width)
        controller.close()
    }

    @Test
    fun ambiguousDeletionAndScopeCancellationNeverWriteAndTimelineDateIsExplicit() = runTest {
        val repo = Repository()
        repo.scene =
            repo.scene.copy(
                nodes = listOf(repo.scene.nodes[0], repo.scene.nodes[1].copy(parent = "a"))
            )
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.mutable.value = WorkspaceScreen(attached = true, scene = repo.scene)
        controller.activateTool(CanvasTool.DELETE)
        val hits =
            listOf(CanvasHit(HitKind.NODE, "a", "a"), CanvasHit(HitKind.RELATION, "a", "b", "line"))
        controller.canvasTap(hits, LayoutPoint(160.0, 80.0))
        assertEquals(hits, controller.state.value.interaction.candidates)
        assertNull(controller.state.value.interaction.deleting)
        controller.chooseCanvasHit(hits.first())
        assertEquals("a", controller.state.value.interaction.deleting)
        controller.cancelCanvasAction()
        advanceUntilIdle()
        assertTrue(repo.calls.isEmpty())
        repo.scene =
            repo.scene.copy(
                canvases = listOf(CanvasInfo("canvas", "时间线", Narrative.TIMELINE, null))
            )
        controller.mutable.value = controller.state.value.copy(scene = repo.scene)
        controller.activateTool(CanvasTool.NEW)
        controller.canvasTap(emptyList(), LayoutPoint(600.0, 200.0))
        assertTrue(repo.calls.isEmpty())
        assertEquals(LayoutPoint(600.0, 200.0), controller.state.value.interaction.datePoint)
        controller.confirmCreationDate(EventFields("2026-11-15", null))
        advanceUntilIdle()
        val prepare =
            repo.calls
                .mapNotNull {
                    (it.command as? WorkspaceCommand.Points)?.action as? PointAction.Prepare
                }
                .single()
        assertEquals(EventFields("2026-11-15", null), prepare.style.event)
        controller.close()
    }

    @Test
    fun doubleTapTrackerDetectsRapidSameNodeTapsAndResetsAfterTrigger() {
        val tracker = CanvasDoubleTapTracker()
        assertFalse(tracker.registerTap(TapRecord("a", 10f, 10f, 100L, 120L), 300L, 48f))
        // Exceeding timeout rejects double tap and treats second tap as new baseline.
        assertFalse(tracker.registerTap(TapRecord("a", 12f, 12f, 500L, 520L), 300L, 48f))
        // Different node rejects double tap.
        assertFalse(tracker.registerTap(TapRecord("b", 12f, 12f, 600L, 620L), 300L, 48f))
        // Distance beyond threshold rejects double tap.
        assertFalse(tracker.registerTap(TapRecord("b", 120f, 12f, 700L, 720L), 300L, 48f))
        // Matching node, timeout, and distance triggers and resets so third tap does not bounce.
        assertTrue(tracker.registerTap(TapRecord("b", 130f, 20f, 820L, 840L), 300L, 48f))
        assertFalse(tracker.registerTap(TapRecord("b", 130f, 20f, 900L, 920L), 300L, 48f))
        tracker.reset()
        assertFalse(tracker.registerTap(TapRecord("b", 130f, 20f, 950L, 970L), 300L, 48f))
    }

    @Test
    fun expansionOnlyMovesNewBranchAndConfirmsTheExactPreviewOnce() = runTest {
        val repo = Repository()
        val root = repo.scene.nodes.first().copy(collapsed = true, hiddenDescendants = 3)
        val obstacle = repo.scene.nodes.last()
        val child = obstacle.copy(id = "child", parent = root.id)
        val nested =
            child.copy(
                id = "nested",
                parent = child.id,
                collapsed = true,
                point = LayoutPoint(650.0, 0.0),
            )
        val hidden = nested.copy(id = "hidden", parent = nested.id)
        repo.scene =
            repo.scene.copy(
                nodes = listOf(root, obstacle),
                hiddenNodes = listOf(child, nested, hidden),
            )
        val controller = WorkspaceController(repo, this)
        controller.mutable.value = WorkspaceScreen(scene = repo.scene)
        controller.canvasDoubleTapNode(root.id)
        advanceUntilIdle()
        val preview = checkNotNull(controller.state.value.interaction.branch)
        assertEquals(listOf("child", "nested"), preview.moved.map { it.id })
        assertEquals(250.0, preview.moved.last().point.x - preview.moved.first().point.x)
        assertTrue(preview.revealed.last().collapsed)
        controller.canvasTap(emptyList(), LayoutPoint(0.0, 0.0))
        assertNull(controller.state.value.interaction.branch)
        assertTrue(repo.calls.isEmpty())
        controller.canvasDoubleTapNode(root.id)
        controller.canvasDoubleTapNode(root.id)
        advanceUntilIdle()
        val command = repo.calls.mapNotNull { it.command as? WorkspaceCommand.Graph }.single()
        assertEquals(
            listOf(GraphAction.Collapse(root.id, false), GraphAction.Layout(preview.moved)),
            command.edits,
        )
        assertNull(controller.state.value.interaction.branch)
        controller.close()
    }

    @Test
    fun expansionRejectsPinnedCollisionAndDiscardsOffscreenPreviewOnReload() = runTest {
        val repo = Repository()
        val root = repo.scene.nodes.first().copy(collapsed = true, hiddenDescendants = 1)
        val child = root.copy(id = "child", parent = root.id, collapsed = false, pinned = true)
        val blocked = repo.scene.copy(nodes = listOf(root), hiddenNodes = listOf(child))
        assertNull(blocked.planExpansion(root))
        assertNull(blocked.copy(hiddenNodes = emptyList()).planExpansion(root))
        repo.scene = blocked.copy(hiddenNodes = listOf(child.copy(point = LayoutPoint(500.0, 0.0))))
        val controller = WorkspaceController(repo, this)
        controller.mutable.value = WorkspaceScreen(scene = repo.scene)
        controller.canvasDoubleTapNode(root.id) { false }
        assertTrue(controller.state.value.interaction.branch?.moved?.isEmpty() == true)
        controller.applyLoadedScene(repo.scene.copy(token = "new"))
        assertNull(controller.state.value.interaction.branch)
        controller.canvasDoubleTapNode(root.id) { false }
        controller.activateTool(CanvasTool.NEW)
        assertNull(controller.state.value.interaction.branch)
        advanceUntilIdle()
        assertTrue(repo.calls.isEmpty())
        controller.close()
    }

    @Test
    fun canvasDoubleTapNodeCollapsesParentExpandsCollapsedAndGuidesLeaf() = runTest {
        val repo = Repository()
        val child = testNode("child", "original", 0.0, 220.0).copy(parent = "a")
        repo.scene = repo.scene.copy(nodes = repo.scene.nodes + child)
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.mutable.value = WorkspaceScreen(attached = true, scene = repo.scene)

        // Leaf node without children gives guidance notice and skips graph mutation.
        controller.canvasDoubleTapNode("b")
        advanceUntilIdle()
        assertEquals("该模块暂无子节点可折叠", controller.state.value.notice)
        assertTrue(repo.calls.isEmpty())

        // Parent node collapses via GraphAction.Collapse("a", true) and clears selectedNode.
        controller.selectNode("a")
        controller.canvasDoubleTapNode("a")
        advanceUntilIdle()
        assertNull(controller.state.value.selectedNode)
        val collapse =
            repo.calls
                .mapNotNull { (it.command as? WorkspaceCommand.Graph)?.edits?.singleOrNull() }
                .filterIsInstance<GraphAction.Collapse>()
                .single()
        assertEquals(GraphAction.Collapse("a", true), collapse)

        // Collapsed node expands back via GraphAction.Collapse("a", false).
        val collapsedParent = repo.scene.nodes.first { it.id == "a" }.copy(collapsed = true)
        repo.scene = repo.scene.copy(nodes = listOf(collapsedParent, repo.scene.nodes[1]))
        controller.mutable.value = controller.state.value.copy(scene = repo.scene)
        controller.canvasDoubleTapNode("a")
        advanceUntilIdle()
        val expand =
            repo.calls
                .mapNotNull { (it.command as? WorkspaceCommand.Graph)?.edits?.singleOrNull() }
                .filterIsInstance<GraphAction.Collapse>()
                .last()
        assertEquals(GraphAction.Collapse("a", false), expand)
        controller.close()
    }
}

private fun testNode(id: String, module: String, x: Double, y: Double) =
    NodeInfo(
        id,
        module,
        null,
        LayoutPoint(x, y),
        false,
        false,
        false,
        null,
        null,
        "0",
        0,
        null,
        NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0),
    )

internal fun interactionScene() =
    Scene(
        "view",
        "workspace",
        true,
        listOf(CanvasInfo("canvas", "导图", Narrative.MINDMAP, null)),
        mapOf("original" to ModuleInfo("original", "原点", "#123456")),
        "canvas",
        listOf("canvas"),
        listOf(testNode("a", "original", 0.0, 0.0), testNode("b", "original", 400.0, 0.0)),
        emptyList(),
        emptyList(),
        emptyList(),
        emptySet(),
        emptySet(),
        graphSchema = 2,
    )

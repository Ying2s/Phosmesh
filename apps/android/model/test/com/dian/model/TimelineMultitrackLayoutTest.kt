package com.dian.model

import kotlin.math.abs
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
class TimelineMultitrackLayoutTest {
    private fun mainNode(
        id: String,
        track: String,
        day: String,
        time: String? = null,
        order: String = "0",
        segment: String = "seg-$track",
        geometry: NodeGeometry = NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0),
        collapsed: Boolean = false,
        pinned: Boolean = false,
    ) =
        NodeInfo(
            id = id,
            module = "m-$id",
            parent = null,
            point = LayoutPoint(0.0, 0.0),
            pinned = pinned,
            collapsed = collapsed,
            hiddenEntrance = false,
            event = EventFields(day, time),
            segment = segment,
            order = order,
            hiddenDescendants = 0,
            subcanvas = null,
            geometry = geometry,
            track = track,
            derivedTrack = track,
            schedule = ScheduleStatus.NORMAL,
        )

    private fun freeChild(
        id: String,
        parent: String,
        track: String,
        rel: LayoutPoint,
        geometry: NodeGeometry = NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 140.0, 96.0),
        pinned: Boolean = false,
        collapsed: Boolean = false,
    ) =
        NodeInfo(
            id = id,
            module = "m-$id",
            parent = parent,
            point = rel,
            pinned = pinned,
            collapsed = collapsed,
            hiddenEntrance = false,
            event = null,
            segment = null,
            order = "0",
            hiddenDescendants = 0,
            subcanvas = null,
            geometry = geometry,
            track = null,
            derivedTrack = track,
            schedule = ScheduleStatus.TODO_INCOMPLETE,
        )

    private fun pairwiseVectors(
        ids: List<String>,
        points: Map<String, LayoutPoint>,
    ): List<LayoutPoint> {
        val vectors = ArrayList<LayoutPoint>()
        for (i in ids.indices) {
            for (j in i + 1 until ids.size) {
                val a = points.getValue(ids[i])
                val b = points.getValue(ids[j])
                vectors.add(LayoutPoint(b.x - a.x, b.y - a.y))
            }
        }
        return vectors
    }

    @Test
    fun clusterVectorsStayInvariantAcrossInsertReorderTrackMoveAndDirectionToggles() {
        val tracks =
            listOf(
                TrackInfo("t1", "c", "主线", "#3B6E8C", 0.0),
                TrackInfo("t2", "c", "支线", "#7A5AF8", 480.0),
            )
        val m1 = mainNode("m1", "t1", "2026-03-02", "09:00", "0")
        val m2 = mainNode("m2", "t1", "2026-03-02", "09:00", "1", segment = "seg-cut")
        val t2m1 =
            mainNode(
                "t2m1",
                "t2",
                "2026-03-01",
                geometry = NodeGeometry(NodeShape.CAPSULE, 240.0, 96.0),
            )
        val cTopLeft = freeChild("c1", "m1", "t1", LayoutPoint(-180.0, -140.0))
        val cRight = freeChild("c2", "m1", "t1", LayoutPoint(190.0, 20.0))
        val cDiagChild =
            freeChild(
                "c3",
                "c2",
                "t1",
                LayoutPoint(210.0, 170.0),
                geometry = NodeGeometry(NodeShape.CIRCLE, 96.0, 96.0),
            )
        val clusterIds = listOf("m1", "c1", "c2", "c3")
        val baseNodes = listOf(m1, m2, t2m1, cTopLeft, cRight, cDiagChild)

        val v1 = TimelineLayout.timelinePoints(baseNodes, null, tracks, TimelineDirection.VERTICAL)
        val baseVectors = pairwiseVectors(clusterIds, v1)
        assertEquals(
            160.0 + TimelineLayout.VERTICAL_GAP + TimelineLayout.SEGMENT_EXTRA_GAP,
            v1.getValue("m2").y,
        )

        val h1 =
            TimelineLayout.timelinePoints(baseNodes, null, tracks, TimelineDirection.HORIZONTAL)
        assertEquals(baseVectors, pairwiseVectors(clusterIds, h1))
        assertTrue(h1.getValue("m2").x >= h1.getValue("c2").x + 140.0 + TimelineLayout.VERTICAL_GAP)

        // Toggle back to vertical -> exact round-trip coordinates.
        val v2 = TimelineLayout.timelinePoints(baseNodes, null, tracks, TimelineDirection.VERTICAL)
        assertEquals(v1, v2)

        // Insert earlier date on t1 and move track t1 -> cluster relative vectors remain identical.
        val earlier = mainNode("m0", "t1", "2026-03-01", "08:00", "0")
        val shiftedTracks =
            listOf(
                TrackInfo("t1", "c", "主线", "#3B6E8C", -90.0),
                TrackInfo("t2", "c", "支线", "#7A5AF8", 480.0),
            )
        val afterInsert =
            TimelineLayout.timelinePoints(
                listOf(earlier) + baseNodes,
                null,
                shiftedTracks,
                TimelineDirection.VERTICAL,
            )
        assertEquals(baseVectors, pairwiseVectors(clusterIds, afterInsert))
    }

    @Test
    fun collapsedDescendantsReserveDateSpacingOnlyInsideTheBelt() {
        val tracks = listOf(TrackInfo("t1", "c", "轨道一", "#3B6E8C", 0.0))
        val m1Collapsed = mainNode("m1", "t1", "2026-04-01", collapsed = true)
        val m2 = mainNode("m2", "t1", "2026-04-03")
        val hiddenChild =
            freeChild(
                "h1",
                "m1",
                "t1",
                LayoutPoint(220.0, 210.0),
                geometry = NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 180.0, 140.0),
            )

        val collapsedPoints =
            TimelineLayout.timelinePoints(
                nodes = listOf(m1Collapsed, m2),
                tracks = tracks,
                direction = TimelineDirection.VERTICAL,
                hiddenNodes = listOf(hiddenChild),
            )
        val expandedPoints =
            TimelineLayout.timelinePoints(
                nodes = listOf(m1Collapsed.copy(collapsed = false), m2, hiddenChild),
                tracks = tracks,
                direction = TimelineDirection.VERTICAL,
            )
        assertEquals(collapsedPoints.getValue("m1"), expandedPoints.getValue("m1"))
        assertEquals(collapsedPoints.getValue("m2"), expandedPoints.getValue("m2"))
        assertEquals(160.0 + TimelineLayout.VERTICAL_GAP, expandedPoints.getValue("m2").y)

        val inBelt = hiddenChild.copy(point = hiddenChild.point.copy(x = 120.0))
        val reservedPoints =
            TimelineLayout.timelinePoints(
                nodes = listOf(m1Collapsed, m2),
                tracks = tracks,
                direction = TimelineDirection.VERTICAL,
                hiddenNodes = listOf(inBelt),
            )
        assertEquals(
            inBelt.point.y + inBelt.displayGeometry.height + TimelineLayout.VERTICAL_GAP,
            reservedPoints.getValue("m2").y,
        )

        val belts =
            TimelineLayout.trackSafeBelts(
                listOf(m1Collapsed, m2),
                tracks,
                TimelineDirection.VERTICAL,
                hiddenNodes = listOf(hiddenChild),
            )
        // m1 half width = 80, hidden child right edge = 220 + 180 = 400 -> offset from track = 320.
        assertEquals(-80.0 to 320.0, belts.getValue("t1"))
    }

    @Test
    fun trackDragCollisionPushesAdjacentTracksAndRejectsOutOfBounds() {
        val tracks =
            listOf(
                TrackInfo("t1", "c", "一", "#3B6E8C", 0.0),
                TrackInfo("t2", "c", "二", "#7A5AF8", 240.0),
                TrackInfo("t3", "c", "三", "#2E90FA", 440.0),
            )
        val m1 = mainNode("m1", "t1", "2026-05-01")
        val m2 = mainNode("m2", "t2", "2026-05-01")
        val m3 = mainNode("m3", "t3", "2026-05-01")
        val cRight = freeChild("c1", "m1", "t1", LayoutPoint(180.0, 0.0)) // t1 right belt = +240
        val nodes = listOf(m1, m2, m3, cRight)

        val outcome =
            assertIs<TrackDragOutcome.Moved>(
                TimelineLayout.resolveTrackDrag(
                    nodes,
                    tracks,
                    "t1",
                    120.0,
                    TimelineDirection.VERTICAL,
                )
            )
        val moved = outcome.tracks.toMap()
        assertEquals(120.0, moved.getValue("t1"))
        // t1 right edge = 120 + 240 = 360; t2 left belt = -80 -> t2 >= 360 + 16 + 80 = 456
        assertEquals(456.0, moved.getValue("t2"))
        // t2 right edge = 456 + 80 = 536; t3 left belt = -80 -> t3 >= 536 + 16 + 80 = 632
        assertEquals(632.0, moved.getValue("t3"))

        assertIs<TrackDragOutcome.Rejected>(
            TimelineLayout.resolveTrackDrag(
                nodes,
                tracks,
                "t1",
                LocalCollisionSolver.MAX_COORDINATE,
                TimelineDirection.VERTICAL,
            )
        )
    }

    @Test
    fun freeChildDragAvoidsMainAndSiblingNodesAndKeepsPinnedChildrenLocked() {
        val tracks = listOf(TrackInfo("t1", "c", "主线", "#3B6E8C", 0.0))
        val m1 = mainNode("m1", "t1", "2026-06-01")
        val cUnlocked = freeChild("c1", "m1", "t1", LayoutPoint(200.0, 0.0))
        val cSibling = freeChild("c2", "m1", "t1", LayoutPoint(380.0, 0.0))
        val cPinned = freeChild("c3", "m1", "t1", LayoutPoint(-220.0, 0.0), pinned = true)
        val nodes = listOf(m1, cUnlocked, cSibling, cPinned)
        val pts = TimelineLayout.timelinePoints(nodes, null, tracks, TimelineDirection.VERTICAL)

        assertIs<TimelineDragOutcome.Blocked>(
            TimelineLayout.resolveDrag(
                nodes,
                "c3",
                LayoutPoint(-300.0, 0.0),
                tracks,
                TimelineDirection.VERTICAL,
            )
        )

        // Drag c1 onto c2's spot -> c2 gets pushed and returned offsets are relative to m1.
        val movedOutcome =
            assertIs<TimelineDragOutcome.MoveFreeChildren>(
                TimelineLayout.resolveDrag(
                    nodes,
                    "c1",
                    pts.getValue("c2"),
                    tracks,
                    TimelineDirection.VERTICAL,
                )
            )
        val byId = movedOutcome.moved.associateBy { it.id }
        assertTrue("c1" in byId && "c2" in byId)
        assertNull(byId["m1"])
        assertNull(byId["c3"])
        // Relative offset preserves m1 origin subtraction.
        assertEquals(pts.getValue("c2").x - pts.getValue("m1").x, byId.getValue("c1").point.x)
    }

    private fun setupControllerFixture(
        scope: kotlinx.coroutines.test.TestScope,
        calls: MutableList<WorkspaceCommand>,
    ): Pair<WorkspaceController, List<NodeInfo>> {
        val tracks =
            listOf(
                TrackInfo("t1", "canvas", "主线", "#3B6E8C", 0.0),
                TrackInfo("t2", "canvas", "次线", "#7A5AF8", 240.0),
            )
        val m1 = mainNode("m1", "t1", "2026-07-01")
        val c1 = freeChild("c1", "m1", "t1", LayoutPoint(176.0, 0.0))
        val cPinned = freeChild("c2", "m1", "t1", LayoutPoint(-240.0, 0.0), pinned = true)
        val m2 = mainNode("m2", "t2", "2026-07-01")
        val nodes = listOf(m1, c1, cPinned, m2)
        var prepared = 0
        val baseScene =
            Scene(
                token = "tok-1",
                workspace = "ws",
                graphPresent = true,
                canvases =
                    listOf(
                        CanvasInfo(
                            "canvas",
                            "多轨",
                            Narrative.TIMELINE,
                            null,
                            TimelineDirection.VERTICAL,
                        )
                    ),
                modules = nodes.associate { it.module to ModuleInfo(it.module, it.id, "#3B6E8C") },
                canvas = "canvas",
                breadcrumbs = listOf("canvas"),
                nodes = nodes,
                parents = listOf(LayoutEdge("m1", "c1"), LayoutEdge("m1", "c2")),
                relations = emptyList(),
                timechain = emptyList(),
                missingModules = emptySet(),
                unreferenced = emptySet(),
                graphSchema = 3,
                tracks = tracks,
            )
        val repo =
            object : WorkspaceRepository {
                override suspend fun attach(treeUri: String, create: Boolean) = Unit

                override fun close() = Unit

                override suspend fun execute(
                    operation: String,
                    view: String?,
                    command: WorkspaceCommand,
                ): WorkspaceReply {
                    calls.add(command)
                    return when (command) {
                        WorkspaceCommand.Recover -> WorkspaceReply.NoPending
                        is WorkspaceCommand.Load,
                        is WorkspaceCommand.RebindDocuments ->
                            WorkspaceReply.Loaded(baseScene.copy(token = operation))
                        is WorkspaceCommand.Points ->
                            when (command.action) {
                                is PointAction.Prepare -> {
                                    prepared++
                                    WorkspaceReply.PointPrepared(
                                        PreparedPoint(
                                            "p-$prepared",
                                            "mod-$prepared",
                                            "occ-$prepared",
                                            "#3B6E8C",
                                        )
                                    )
                                }
                                else -> WorkspaceReply.Committed(operation, "graph", false)
                            }
                        else -> WorkspaceReply.Committed(operation, "graph", false)
                    }
                }
            }
        val controller =
            WorkspaceController(
                repo,
                scope,
                StandardTestDispatcher(scope.testScheduler),
            )
        return controller to nodes
    }

    @Test
    fun controllerResizeAndTrackDragCommitRelativeAndBatchEdits() = runTest {
        val calls = mutableListOf<WorkspaceCommand>()
        val (controller, nodes) = setupControllerFixture(this, calls)
        controller.attach("tree", false)
        advanceUntilIdle()

        val tracks = checkNotNull(controller.state.value.scene).tracks
        val geometry = NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 240.0, 200.0)
        controller.resizeNode("m1", geometry)
        advanceUntilIdle()
        val resizeCmd =
            calls.filterIsInstance<WorkspaceCommand.Graph>().last {
                it.edits.any { e -> e is GraphAction.Resize }
            }
        assertEquals(2, resizeCmd.edits.size)
        val layoutEdit = assertIs<GraphAction.Layout>(resizeCmd.edits[1])
        assertEquals("c1", layoutEdit.nodes.single().id)
        assertTrue(layoutEdit.nodes.single().point.x > 176.0)
        val resized =
            applyRelativeEdits(nodes, layoutEdit.nodes).map { node ->
                if (node.id == "m1") node.copy(geometry = geometry) else node
            }
        val points =
            TimelineLayout.timelinePoints(
                resized,
                tracks = tracks,
                direction = TimelineDirection.VERTICAL,
            )
        val shapes = resized.associate { node ->
            node.id to ShapeGeometry(points.getValue(node.id), node.displayGeometry)
        }
        val childShape = shapes.getValue("c1")
        for (id in listOf("m1", "m2", "c2")) {
            assertFalse(childShape.overlaps(shapes.getValue(id), LocalCollisionSolver.DEFAULT_GAP))
        }

        val beforeReject = calls.size
        controller.resizeNode("c2", NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 480.0, 480.0))
        advanceUntilIdle()
        assertEquals(beforeReject, calls.size)
        assertNotNull(controller.state.value.notice)

        controller.dragTrack("t1", 100.0)
        advanceUntilIdle()
        val trackCmd =
            calls.filterIsInstance<WorkspaceCommand.Graph>().last {
                it.edits.all { e -> e is GraphAction.SetTrackPosition }
            }
        assertEquals(2, trackCmd.edits.size)
    }

    @Test
    fun controllerBlankTapAndChildToolUseRelativeCoordinates() = runTest {
        val calls = mutableListOf<WorkspaceCommand>()
        val (controller, nodes) = setupControllerFixture(this, calls)
        controller.attach("tree", false)
        advanceUntilIdle()

        controller.activateTool(CanvasTool.NEW)
        controller.creationStyle(
            controller.state.value.interaction.style.copy(
                event = EventFields("2026-07-01", null),
                track = "t1",
            )
        )
        controller.canvasTap(emptyList(), LayoutPoint(600.0, 100.0))
        assertTrue(controller.state.value.interaction.dateNewTrack)
        assertEquals(600.0, controller.state.value.interaction.dateTrackPosition)

        controller.activateTool(CanvasTool.CHILD)
        controller.chooseCanvasHit(CanvasHit(HitKind.NODE, "m1", "m1"))
        advanceUntilIdle()
        val prep =
            calls
                .filterIsInstance<WorkspaceCommand.Points>()
                .map { it.action }
                .filterIsInstance<PointAction.Prepare>()
                .single()
        assertEquals("m1", prep.parent)
        assertNull(prep.style.track)
        assertNull(prep.style.newTrack)
        assertNull(prep.style.event)
        val tracks = controller.state.value.scene!!.tracks
        val m1Origin =
            TimelineLayout.timelinePoints(nodes, null, tracks, TimelineDirection.VERTICAL)
                .getValue("m1")
        assertTrue(abs(prep.center.x - (160.0 + 40.0 + 80.0)) < 150.0)
        assertTrue(prep.center.x > 0.0 && m1Origin.x == -80.0)
    }

    @Test
    fun freeChildCreationFallsBackAroundBlockedAdjacentTrack() {
        val t1Event = mainNode("m1", "t1", "2026-08-01")
        val t2Blocker = mainNode("m2", "t2", "2026-08-01")
        val tracks =
            listOf(
                TrackInfo("t1", "c", "Track 1", "#3B6E8C", 0.0),
                TrackInfo("t2", "c", "Track 2", "#7A5AF8", 240.0),
            )
        val nodes = listOf(t1Event, t2Blocker)
        val scene =
            Scene(
                token = "tok",
                workspace = "w",
                graphPresent = true,
                canvases =
                    listOf(
                        CanvasInfo(
                            "c",
                            "C",
                            Narrative.TIMELINE,
                            null,
                            TimelineDirection.VERTICAL,
                        )
                    ),
                modules = nodes.associate { it.module to ModuleInfo(it.module, it.id, "#3B6E8C") },
                canvas = "c",
                breadcrumbs = listOf("c"),
                nodes = nodes,
                parents = emptyList(),
                relations = emptyList(),
                timechain = emptyList(),
                missingModules = emptySet(),
                unreferenced = emptySet(),
                graphSchema = 3,
                tracks = tracks,
            )
        val plan =
            planTimelineFreeChildEdits(
                scene,
                NodeDraftSpec(
                    module = "child",
                    canvas = "c",
                    parent = "m1",
                    event = null,
                    order = "0",
                    track = null,
                ),
                NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0),
                null,
            )
        assertNull(plan.rejection)
        val add = assertIs<GraphAction.AddFreeChild>(plan.edits.first())
        val placedWorldX = add.node.point.x + (-80.0)
        assertTrue(placedWorldX + 160.0 <= -80.0)
    }
}

package com.dian.model

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class TimelineReviewRegressionTest {
    private val fixedToday: LocalDate = LocalDate.of(2026, 11, 28)

    private fun mainNode(
        id: String,
        track: String,
        day: String,
        geometry: NodeGeometry = NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 160.0, 160.0),
    ) =
        NodeInfo(
            id = id,
            module = "mod-$id",
            parent = null,
            point = LayoutPoint(0.0, 0.0),
            pinned = false,
            collapsed = false,
            hiddenEntrance = false,
            event = EventFields(day, null),
            segment = "seg-$track",
            order = "0",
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
        geometry: NodeGeometry = NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 140.0, 76.0),
    ) =
        NodeInfo(
            id = id,
            module = "mod-$id",
            parent = parent,
            point = rel,
            pinned = false,
            collapsed = false,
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

    @Test
    fun freeChildDragToNegativeOffsetPreventsPostCommitCrossTrackOverlap() {
        val tracks =
            listOf(
                TrackInfo("t1", "c", "一", "#3B6E8C", 0.0),
                TrackInfo("t2", "c", "二", "#7A5AF8", 240.0),
            )
        val m1 = mainNode("m1", "t1", "2026-11-28")
        val c1 = freeChild("c1", "m1", "t1", LayoutPoint(320.0, 200.0))
        val m2 = mainNode("m2", "t2", "2026-11-28")
        val nodes = listOf(m1, c1, m2)

        val outcome =
            TimelineLayout.resolveDrag(
                nodes = nodes,
                nodeId = "c1",
                targetOrigin = LayoutPoint(240.0, -200.0),
                tracks = tracks,
                direction = TimelineDirection.VERTICAL,
                today = fixedToday,
            )

        when (outcome) {
            is TimelineDragOutcome.Rejected -> assertTrue(outcome.reason.isNotBlank())
            is TimelineDragOutcome.MoveFreeChildren -> {
                val editsById = outcome.moved.associateBy { it.id }
                val updated = nodes.map { node ->
                    editsById[node.id]?.let { node.copy(point = it.point) } ?: node
                }
                val after =
                    TimelineLayout.timelinePoints(
                        nodes = updated,
                        tracks = tracks,
                        direction = TimelineDirection.VERTICAL,
                        today = fixedToday,
                    )
                for (i in updated.indices) {
                    for (j in i + 1 until updated.size) {
                        val boxA =
                            ShapeGeometry(after.getValue(updated[i].id), updated[i].displayGeometry)
                        val boxB =
                            ShapeGeometry(after.getValue(updated[j].id), updated[j].displayGeometry)
                        assertTrue(
                            !boxA.overlaps(boxB, LocalCollisionSolver.DEFAULT_GAP),
                            "Post-commit overlap between ${updated[i].id} and ${updated[j].id}",
                        )
                    }
                }
            }
            else -> error("Unexpected drag outcome: $outcome")
        }
    }

    @Test
    fun nonIntersectingOuterChildDoesNotPushOtherTrackDuringSmallDrag() {
        val tracks =
            listOf(
                TrackInfo("t1", "c", "一", "#3B6E8C", 0.0),
                TrackInfo("t2", "c", "二", "#7A5AF8", 300.0),
            )
        val m1 = mainNode("m1", "t1", "2026-11-28")
        // m1 is at [-80..80]; c1 rel=(540, 0) puts c1 at world [460..600], cleanly outside t2
        // [220..380].
        val c1 = freeChild("c1", "m1", "t1", LayoutPoint(540.0, 0.0))
        val m2 = mainNode("m2", "t2", "2026-11-28")
        val nodes = listOf(m1, c1, m2)

        val smallMove =
            assertIs<TrackDragOutcome.Moved>(
                TimelineLayout.resolveTrackDrag(
                    nodes = nodes,
                    tracks = tracks,
                    trackId = "t2",
                    targetPosition = 340.0,
                    direction = TimelineDirection.VERTICAL,
                    today = fixedToday,
                )
            )
        assertEquals(listOf("t2" to 340.0), smallMove.tracks)

        // Dragging t2 to 390 puts m2 at [310..470], colliding with c1 [460..600]; t1 nudges
        // minimally to 26.
        val pushMove =
            assertIs<TrackDragOutcome.Moved>(
                TimelineLayout.resolveTrackDrag(
                    nodes = nodes,
                    tracks = tracks,
                    trackId = "t2",
                    targetPosition = 390.0,
                    direction = TimelineDirection.VERTICAL,
                    today = fixedToday,
                )
            )
        val posByTrack = pushMove.tracks.toMap()
        assertEquals(390.0, posByTrack["t2"])
        assertEquals(26.0, posByTrack["t1"])
    }

    @Test
    fun tightMinimum176DpSpacingHitsTrackTwoAxisReliably() {
        val tracks =
            listOf(
                TrackInfo("t1", "c", "一", "#3B6E8C", 0.0),
                TrackInfo("t2", "c", "二", "#7A5AF8", 176.0),
            )
        val nodes = listOf(mainNode("m1", "t1", "2026-11-28"), mainNode("m2", "t2", "2026-11-28"))

        assertEquals(
            "t2",
            TimelineLayout.trackAtPoint(
                    LayoutPoint(90.0, 40.0),
                    nodes,
                    tracks,
                    TimelineDirection.VERTICAL,
                )
                ?.id,
        )
        assertEquals(
            "t2",
            TimelineLayout.trackAtPoint(
                    LayoutPoint(88.0, 40.0),
                    nodes,
                    tracks,
                    TimelineDirection.VERTICAL,
                )
                ?.id,
        )
        assertEquals(
            "t1",
            TimelineLayout.trackAtPoint(
                    LayoutPoint(70.0, 40.0),
                    nodes,
                    tracks,
                    TimelineDirection.VERTICAL,
                )
                ?.id,
        )
    }

    @Test
    fun cumulativeCoordinateBudgetKeepsValidStoredNodesInsideEditableRange() {
        val tracks = listOf(TrackInfo("t1", "c", "长链", "#3B6E8C", 0.0))
        val m1 = mainNode("m1", "t1", "2026-11-28")
        val c1 = freeChild("c1", "m1", "t1", LayoutPoint(200.0, 400_000.0))
        val m2 = mainNode("m2", "t1", "2026-11-29")
        val c2 = freeChild("c2", "m2", "t1", LayoutPoint(200.0, 400_000.0))
        val m3 = mainNode("m3", "t1", "2026-11-30")
        val c3 = freeChild("c3", "m3", "t1", LayoutPoint(200.0, 400_000.0))
        val nodes = listOf(m1, c1, m2, c2, m3, c3)

        val proj =
            TimelineTrackAxis.project(
                nodes = nodes,
                tracks = tracks,
                direction = TimelineDirection.VERTICAL,
                today = fixedToday,
            )
        nodes.forEach { node ->
            assertTrue(
                LocalCollisionSolver.validPoint(
                    proj.points.getValue(node.id),
                    node.displayGeometry,
                ),
                "Node ${node.id} exceeded editable range: ${proj.points[node.id]}",
            )
        }

        val currentC3 = proj.points.getValue("c3")
        val dragOutcome =
            TimelineLayout.resolveDrag(
                nodes = nodes,
                nodeId = "c3",
                targetOrigin = LayoutPoint(currentC3.x + 20.0, currentC3.y),
                tracks = tracks,
                direction = TimelineDirection.VERTICAL,
                today = fixedToday,
            )
        assertIs<TimelineDragOutcome.MoveFreeChildren>(dragOutcome)
    }

    @Test
    fun fittingAnExteriorCardKeepsTheDateAxisAndItsStoredOffset() {
        val tracks = listOf(TrackInfo("t1", "c", "主轨", "#3B6E8C", 0.0))
        val first = mainNode("first", "t1", "2026-12-01")
        val next = mainNode("next", "t1", "2026-12-02")
        val child =
            freeChild(
                "child",
                next.id,
                "t1",
                LayoutPoint(200.0, LocalCollisionSolver.MAX_COORDINATE),
            )
        val direction = TimelineDirection.VERTICAL
        val mainOnly =
            TimelineTrackAxis.project(listOf(first, next), tracks, direction, today = fixedToday)
        val withChild =
            TimelineTrackAxis.project(
                nodes = listOf(first, next, child),
                tracks = tracks,
                direction = direction,
                today = fixedToday,
            )
        val origin = withChild.points.getValue(child.id)
        assertTrue(LocalCollisionSolver.validPoint(origin, child.displayGeometry))
        assertEquals(mainOnly.tracks, withChild.tracks)
        assertEquals(child.point, withChild.relativePoint(next.id, origin))
    }

    @Test
    fun longTracksCompressEmptySpaceAndKeepProjectedDragsRelativeToTheirDate() {
        val tracks = listOf(TrackInfo("t1", "c", "长链", "#3B6E8C", 0.0))
        for (direction in TimelineDirection.entries) {
            val horizontal = direction == TimelineDirection.HORIZONTAL
            val offset =
                if (horizontal) LayoutPoint(900_000.0, 0.0) else LayoutPoint(0.0, 900_000.0)
            val nodes =
                (0L..7L).flatMap { index ->
                    val root = mainNode("m$index", "t1", fixedToday.plusDays(index).toString())
                    if (index >= 4L) listOf(root)
                    else listOf(root, freeChild("c$index", root.id, "t1", offset))
                }
            val projection = TimelineTrackAxis.project(nodes, tracks, direction, today = fixedToday)
            val shapes = nodes.map {
                ShapeGeometry(projection.points.getValue(it.id), it.displayGeometry)
            }
            for (index in shapes.indices) {
                assertTrue(
                    LocalCollisionSolver.validPoint(
                        shapes[index].origin,
                        nodes[index].displayGeometry,
                    )
                )
                for (other in shapes.subList(index + 1, shapes.size)) {
                    assertTrue(!shapes[index].overlaps(other, LocalCollisionSolver.DEFAULT_GAP))
                }
            }
            val before = projection.points.getValue("c2")
            val target =
                if (horizontal) before.copy(y = before.y + 24.0)
                else before.copy(x = before.x + 24.0)
            val drag =
                assertIs<TimelineDragOutcome.MoveFreeChildren>(
                    TimelineLayout.resolveDrag(
                        nodes,
                        "c2",
                        target,
                        tracks,
                        direction,
                        today = fixedToday,
                    )
                )
            val point = drag.moved.single().point
            assertEquals(900_000.0, if (horizontal) point.x else point.y, absoluteTolerance = 1e-6)
            assertEquals(24.0, if (horizontal) point.y else point.x, absoluteTolerance = 1e-6)
        }
    }
}

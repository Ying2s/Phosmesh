package com.dian.model

import java.time.LocalDate
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TimelineTrackAxisTest {
    private val fixedToday: LocalDate = LocalDate.of(2026, 11, 28)

    private fun mainNode(
        id: String,
        track: String,
        day: String,
        time: String? = null,
        order: String = "0",
        geometry: NodeGeometry = NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0),
        collapsed: Boolean = false,
    ) =
        NodeInfo(
            id = id,
            module = "mod-$id",
            parent = null,
            point = LayoutPoint(0.0, 0.0),
            pinned = false,
            collapsed = collapsed,
            hiddenEntrance = false,
            event = EventFields(day, time),
            segment = "seg-$track",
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
    fun futureEventsReserve56DpPerEmptyDayAndPastGapsStayCompact() {
        val tracks = listOf(TrackInfo("t1", "c", "规划", "#3B6E8C", 0.0))
        val pastA = mainNode("pastA", "t1", "2026-01-01")
        val pastB = mainNode("pastB", "t1", "2026-05-01")
        val newYearsPlan = mainNode("nye", "t1", "2026-12-31")
        val proj =
            TimelineTrackAxis.project(
                nodes = listOf(pastA, pastB, newYearsPlan),
                tracks = tracks,
                direction = TimelineDirection.VERTICAL,
                today = fixedToday,
            )
        val axis = proj.tracks.getValue("t1")

        // Historical gap stays compact: pastB starts immediately after pastA + VERTICAL_GAP (28.0).
        assertEquals(0.0, proj.points.getValue("pastA").y)
        assertEquals(160.0 + TimelineLayout.VERTICAL_GAP, proj.points.getValue("pastB").y)

        // Between 2026-11-28 (today) and 2026-12-31 lie 32 empty future days spaced at 56.0/day.
        val futureTicks = axis.items.filterIsInstance<TimelineAxisItem.FutureDayTick>()
        assertEquals(32, futureTicks.size)
        assertEquals(LocalDate.of(2026, 11, 29), futureTicks.first().day)
        assertEquals(LocalDate.of(2026, 12, 30), futureTicks.last().day)
        for (i in 1 until futureTicks.size) {
            assertEquals(
                TimelineTrackAxis.FUTURE_DAY_STEP,
                futureTicks[i].center - futureTicks[i - 1].center,
                1e-6,
            )
        }
        val todayAnchor =
            assertIs<TimelineAxisItem.TodayAnchor>(
                axis.items.single { it is TimelineAxisItem.TodayAnchor }
            )
        assertEquals(fixedToday, todayAnchor.day)
        val nyeGroup =
            axis.items.filterIsInstance<TimelineAxisItem.DateGroup>().single {
                it.day == "2026-12-31"
            }
        assertEquals(proj.points.getValue("nye").y + 80.0, nyeGroup.anchor, 1e-6)
        assertTrue(proj.points.getValue("nye").y > futureTicks.last().end)
    }

    @Test
    fun futureGapCollapsesStrictlyAbove60DaysAndStaysWithinBudget() {
        val tracks = listOf(TrackInfo("t1", "c", "规划", "#3B6E8C", 0.0))
        val day60Future = fixedToday.plusDays(61) // 60 empty intermediate days -> expands
        val day61Future = fixedToday.plusDays(62) // 61 empty intermediate days -> collapses
        val farFuture = LocalDate.of(2099, 12, 31)

        val expandedProj =
            TimelineTrackAxis.project(
                nodes = listOf(mainNode("n60", "t1", day60Future.toString())),
                tracks = tracks,
                direction = TimelineDirection.HORIZONTAL,
                today = fixedToday,
            )
        val expandedItems = expandedProj.tracks.getValue("t1").items
        assertEquals(60, expandedItems.filterIsInstance<TimelineAxisItem.FutureDayTick>().size)
        assertEquals(0, expandedItems.filterIsInstance<TimelineAxisItem.CollapsedFutureGap>().size)

        val collapsedProj =
            TimelineTrackAxis.project(
                nodes = listOf(mainNode("n61", "t1", day61Future.toString())),
                tracks = tracks,
                direction = TimelineDirection.VERTICAL,
                today = fixedToday,
            )
        val gap61 =
            collapsedProj.tracks
                .getValue("t1")
                .items
                .filterIsInstance<TimelineAxisItem.CollapsedFutureGap>()
                .single()
        assertEquals(61L, gap61.emptyDays)
        assertEquals(TimelineTrackAxis.COLLAPSED_GAP_EXTENT, gap61.end - gap61.start, 1e-6)

        val extremeProj =
            TimelineTrackAxis.project(
                nodes = listOf(mainNode("far", "t1", farFuture.toString())),
                tracks = tracks,
                direction = TimelineDirection.HORIZONTAL,
                today = fixedToday,
            )
        assertTrue(extremeProj.tracks.getValue("t1").axialEnd < LocalCollisionSolver.MAX_COORDINATE)
    }

    @Test
    fun emptyTracksHaveBoundedTodayAnchorAndIndependentPerTrackProjection() {
        val tracks =
            listOf(
                TrackInfo("t-empty", "c", "空轨", "#3B6E8C", 0.0),
                TrackInfo("t-busy", "c", "主轨", "#7A5AF8", 320.0),
            )
        val busyToday = mainNode("m-today", "t-busy", fixedToday.toString())
        val busyChild = freeChild("c1", "m-today", "t-busy", LayoutPoint(260.0, 40.0))
        val proj =
            TimelineTrackAxis.project(
                nodes = listOf(busyToday, busyChild),
                tracks = tracks,
                direction = TimelineDirection.VERTICAL,
                today = fixedToday,
            )
        val emptyAxis = proj.tracks.getValue("t-empty")
        assertEquals(TrackMainBelt(-80.0, 80.0), emptyAxis.mainBelt)
        assertEquals(TimelineTrackAxis.TODAY_ANCHOR_EXTENT, emptyAxis.axialEnd)
        assertEquals(LayoutPoint(0.0, 24.0), emptyAxis.todayCenter)
        assertIs<TimelineAxisItem.TodayAnchor>(emptyAxis.items.single())

        val busyAxis = proj.tracks.getValue("t-busy")
        // Out-of-lane freeChild (+260 right) must NOT widen track mainBelt!
        assertEquals(TrackMainBelt(-80.0, 80.0), busyAxis.mainBelt)
        assertEquals(LayoutPoint(320.0, 80.0), busyAxis.todayCenter)
    }

    @Test
    fun onlyChildrenOverlappingTheTrackBeltReserveDateSpacing() {
        val tracks = listOf(TrackInfo("t1", "c", "主轨", "#3B6E8C", 320.0))
        val first = mainNode("first", "t1", "2026-11-25")
        val next = mainNode("next", "t1", "2026-11-27")
        val geometry = NodeGeometry(NodeShape.CIRCLE, 96.0, 96.0)
        for (direction in TimelineDirection.entries) {
            val horizontal = direction == TimelineDirection.HORIZONTAL
            fun point(axial: Double, perpendicular: Double): LayoutPoint =
                if (horizontal) LayoutPoint(axial, perpendicular)
                else LayoutPoint(perpendicular, axial)

            val before = freeChild("before", first.id, "t1", point(-350.0, -140.0), geometry)
            val after = freeChild("after", first.id, "t1", point(390.0, 160.0), geometry)
            val baseline =
                TimelineTrackAxis.project(
                    listOf(first, next),
                    tracks,
                    direction,
                    today = fixedToday,
                )
            val outside =
                TimelineTrackAxis.project(
                    listOf(first, next, before, after),
                    tracks,
                    direction,
                    today = fixedToday,
                )

            assertEquals(baseline.tracks, outside.tracks)
            assertEquals(baseline.points.getValue(first.id), outside.points.getValue(first.id))
            assertEquals(baseline.points.getValue(next.id), outside.points.getValue(next.id))
            assertEquals(
                after.point,
                outside.relativePoint(first.id, outside.points.getValue(after.id)),
            )

            val inside = after.copy(point = point(390.0, 159.0))
            val overlapping =
                TimelineTrackAxis.project(
                    listOf(first, next, inside),
                    tracks,
                    direction,
                    today = fixedToday,
                )
            val nextOrigin = overlapping.points.getValue(next.id)
            assertEquals(
                390.0 + 96.0 + TimelineLayout.VERTICAL_GAP,
                if (horizontal) nextOrigin.x else nextOrigin.y,
            )

            val resized =
                TimelineTrackAxis.project(
                    listOf(first, next, after),
                    tracks,
                    direction,
                    resizing = after.id to NodeGeometry(NodeShape.CIRCLE, 120.0, 120.0),
                    today = fixedToday,
                )
            val resizedOrigin = resized.points.getValue(next.id)
            assertEquals(
                390.0 + 108.0 + TimelineLayout.VERTICAL_GAP,
                if (horizontal) resizedOrigin.x else resizedOrigin.y,
            )
        }
    }

    @Test
    fun trackHitTestExcludesOutOfLaneFreeChildrenAndIncludesAxisStrip() {
        val tracks = listOf(TrackInfo("t1", "c", "主线", "#3B6E8C", 0.0))
        val m1 = mainNode("m1", "t1", "2026-11-28")
        val farOutChild = freeChild("c-out", "m1", "t1", LayoutPoint(300.0, 0.0))
        val nodes = listOf(m1, farOutChild)

        // Tapping left axis strip hits t1
        assertEquals(
            "t1",
            TimelineLayout.trackAtPoint(
                    LayoutPoint(-120.0, 40.0),
                    nodes,
                    tracks,
                    TimelineDirection.VERTICAL,
                )
                ?.id,
        )
        // Tapping on protruding free child's right lane (outside main belt) hits blank canvas!
        assertNull(
            TimelineLayout.trackAtPoint(
                LayoutPoint(280.0, 40.0),
                nodes,
                tracks,
                TimelineDirection.VERTICAL,
            )
        )
    }

    @Test
    fun staggeredTracksMoveCloserWithoutFalseBeltPush() {
        val tracks =
            listOf(
                TrackInfo("t1", "c", "一", "#3B6E8C", 0.0),
                TrackInfo("t2", "c", "二", "#7A5AF8", 400.0),
            )
        // t1 has an event in 2026-05-01 with a child protruding far right (+320 -> right edge 380).
        // t2 only has an event in 2026-12-31, far below along Y -> no 2D axial overlap!
        val t1Root = mainNode("m1", "t1", "2026-05-01")
        val t1Protruding = freeChild("c1", "m1", "t1", LayoutPoint(320.0, 0.0))
        val t2Staggered = mainNode("m2", "t2", "2026-12-31")
        val staggeredOutcome =
            assertIs<TrackDragOutcome.Moved>(
                TimelineLayout.resolveTrackDrag(
                    nodes = listOf(t1Root, t1Protruding, t2Staggered),
                    tracks = tracks,
                    trackId = "t2",
                    targetPosition = 176.0,
                    direction = TimelineDirection.VERTICAL,
                    today = fixedToday,
                )
            )
        // Allowed to approach to 176.0 despite old 1D safe belt requiring 380 + 16 + 80 = 476.0!
        assertEquals(listOf("t2" to 176.0), staggeredOutcome.tracks)
    }

    @Test
    fun sameDateHiddenAndNonAdjacent2dCardCollisionPushesSafely() {
        val tracks =
            listOf(
                TrackInfo("t1", "c", "一", "#3B6E8C", 0.0),
                TrackInfo("t2", "c", "二", "#7A5AF8", 400.0),
            )
        val t1Root = mainNode("m1", "t1", "2026-05-01", collapsed = true)
        val t1Protruding = freeChild("c1", "m1", "t1", LayoutPoint(320.0, 0.0))
        val t2SameDay = mainNode("m2s", "t2", "2026-05-01")
        val pushLeftOutcome =
            assertIs<TrackDragOutcome.Moved>(
                TimelineLayout.resolveTrackDrag(
                    nodes = listOf(t1Root, t2SameDay),
                    tracks = tracks,
                    trackId = "t2",
                    targetPosition = 200.0,
                    direction = TimelineDirection.VERTICAL,
                    hiddenNodes = listOf(t1Protruding),
                    today = fixedToday,
                )
            )
        val pushedLeft = pushLeftOutcome.tracks.toMap()
        assertEquals(200.0, pushedLeft.getValue("t2"), 1e-6)
        assertEquals(-276.0, pushedLeft.getValue("t1"), 1e-6)

        val pushRightOutcome =
            assertIs<TrackDragOutcome.Moved>(
                TimelineLayout.resolveTrackDrag(
                    nodes = listOf(t1Root, t2SameDay),
                    tracks = tracks,
                    trackId = "t1",
                    targetPosition = 100.0,
                    direction = TimelineDirection.VERTICAL,
                    hiddenNodes = listOf(t1Protruding),
                    today = fixedToday,
                )
            )
        assertEquals(576.0, pushRightOutcome.tracks.toMap().getValue("t2"), 1e-6)
    }

    @Test
    fun nonAdjacent2dCardCollisionPushesThroughStaggeredMiddleTrack() {
        val t1Root = mainNode("m1", "t1", "2026-05-01", collapsed = true)
        val t1Protruding = freeChild("c1", "m1", "t1", LayoutPoint(320.0, 0.0))
        val threeTracks =
            listOf(
                TrackInfo("t1", "c", "一", "#3B6E8C", 0.0),
                TrackInfo("t2", "c", "二", "#7A5AF8", 220.0),
                TrackInfo("t3", "c", "三", "#2E90FA", 420.0),
            )
        val t2Staggered = mainNode("m2", "t2", "2026-12-31")
        val m3 = mainNode("m3", "t3", "2026-05-01")
        val nonAdjacentMoved =
            assertIs<TrackDragOutcome.Moved>(
                    TimelineLayout.resolveTrackDrag(
                        nodes = listOf(t1Root, t2Staggered, m3),
                        tracks = threeTracks,
                        trackId = "t1",
                        targetPosition = 80.0,
                        direction = TimelineDirection.VERTICAL,
                        hiddenNodes = listOf(t1Protruding),
                        today = fixedToday,
                    )
                )
                .tracks
                .toMap()
        assertEquals(256.0, nonAdjacentMoved.getValue("t2"), 1e-6)
        assertEquals(556.0, nonAdjacentMoved.getValue("t3"), 1e-6)
    }

    @Test
    fun todayFocusPriorityAndMidnightPanCorrectionPreserveVisualAnchor() {
        val tracks =
            listOf(
                TrackInfo("t1", "c", "一", "#3B6E8C", 0.0),
                TrackInfo("t2", "c", "二", "#7A5AF8", 280.0),
            )
        val n1 = mainNode("n1", "t1", "2026-12-31")
        val nodes = listOf(n1)
        val day1 = LocalDate.of(2026, 11, 28)
        val day2 = LocalDate.of(2026, 11, 29)
        val proj1 =
            TimelineTrackAxis.project(nodes, tracks, TimelineDirection.VERTICAL, today = day1)
        val proj2 =
            TimelineTrackAxis.project(nodes, tracks, TimelineDirection.VERTICAL, today = day2)

        assertEquals(
            proj1.tracks.getValue("t1").todayCenter,
            TimelineTrackAxis.resolveTodayFocusPoint(proj1, "n1", "t2", tracks, nodes),
        )
        assertEquals(
            proj1.tracks.getValue("t2").todayCenter,
            TimelineTrackAxis.resolveTodayFocusPoint(proj1, null, "t2", tracks, nodes),
        )
        assertEquals(
            proj1.tracks.getValue("t1").todayCenter,
            TimelineTrackAxis.resolveTodayFocusPoint(proj1, null, null, tracks, nodes),
        )

        // Viewer looking at n1 (2026-12-31): across midnight 11-28 -> 11-29, n1 shifts by -56.0
        val centerOnN1 = ShapeGeometry(proj1.points.getValue("n1"), n1.displayGeometry).center
        val correction =
            TimelineTrackAxis.computeMidnightPanCorrection(
                before = proj1,
                after = proj2,
                viewportCenterWorld = centerOnN1,
                visibleNodeIds = setOf("n1"),
            )
        assertNotNull(correction)
        assertEquals(0.0, correction.x, 1e-6)
        assertEquals(-TimelineTrackAxis.FUTURE_DAY_STEP, correction.y, 1e-6)
        assertTrue(
            abs(proj1.points.getValue("n1").y + correction.y - proj2.points.getValue("n1").y) < 1e-6
        )
    }
}

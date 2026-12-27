package com.dian.model

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TimelineRulerTest {
    private fun timelineScene(
        nodes: List<NodeInfo>,
        tracks: List<TrackInfo> =
            listOf(
                TrackInfo("t-b", "c", "Beta", "#7A5AF8", 240.0),
                TrackInfo("t-a", "c", "Alpha", "#3B6E8C", 0.0),
            ),
        titles: Map<String, String> = nodes.associate { it.module to "Title-${it.id}" },
    ): Scene =
        Scene(
            token = "tok",
            workspace = "ws",
            graphPresent = true,
            canvases =
                listOf(
                    CanvasInfo(
                        "c",
                        "Timeline",
                        Narrative.TIMELINE,
                        null,
                        TimelineDirection.VERTICAL,
                    )
                ),
            modules = titles.mapValues { (m, t) -> ModuleInfo(m, t, "#3B6E8C") },
            canvas = "c",
            breadcrumbs = listOf("c"),
            nodes = nodes,
            parents =
                nodes.mapNotNull { node ->
                    node.parent?.let { p -> LayoutEdge(p, node.id) }
                },
            relations = emptyList(),
            timechain = emptyList(),
            missingModules = emptySet(),
            unreferenced = emptySet(),
            graphSchema = 3,
            tracks = tracks,
            allTracks = tracks,
        )

    private fun mainEvent(
        id: String,
        track: String?,
        day: String,
        time: String? = null,
        order: String = "0",
        schedule: ScheduleStatus? = ScheduleStatus.NORMAL,
    ): NodeInfo =
        NodeInfo(
            id = id,
            module = "mod-$id",
            parent = null,
            point = LayoutPoint(0.0, 0.0),
            pinned = false,
            collapsed = false,
            hiddenEntrance = false,
            event = EventFields(day, time),
            segment = "seg-1",
            order = order,
            hiddenDescendants = 0,
            subcanvas = null,
            geometry = NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0),
            track = track,
            derivedTrack = track,
            schedule = schedule,
        )

    private fun freeChild(
        id: String,
        parent: String,
        track: String,
        day: String? = null,
        schedule: ScheduleStatus = ScheduleStatus.TODO_INCOMPLETE,
    ): NodeInfo =
        NodeInfo(
            id = id,
            module = "mod-$id",
            parent = parent,
            point = LayoutPoint(200.0, 0.0),
            pinned = false,
            collapsed = false,
            hiddenEntrance = false,
            event = day?.let { EventFields(it, null) },
            segment = null,
            order = "0",
            hiddenDescendants = 0,
            subcanvas = null,
            geometry = NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 140.0, 96.0),
            track = null,
            derivedTrack = track,
            schedule = schedule,
        )

    @Test
    fun buildSlotsSortsAllDayTimedTrackRankU64MaxAndKeepsIndependentSameDaySlots() {
        val farMaxOrder = "18446744073709551615"
        val bigOrder = "18446744073709551614"
        val freeWithDate = freeChild("child", "a-all", "t-a", day = "2026-01-01")
        val nodes =
            listOf(
                mainEvent("b-timed", "t-b", "2026-05-10", "09:00", "0"),
                mainEvent("a-max", "t-a", "2026-05-10", "09:00", farMaxOrder),
                mainEvent("a-big", "t-a", "2026-05-10", "09:00", bigOrder),
                mainEvent("a-all", "t-a", "2026-05-10", null, "99"),
                mainEvent("b-all", "t-b", "2026-05-10", null, "0"),
                mainEvent("z-future", "t-b", "2099-12-31", "23:59", "0"),
                freeWithDate,
            )
        // Include an empty track with no occurrences to verify empty-track safety.
        val tracks =
            listOf(
                TrackInfo("t-b", "c", "Beta", "#7A5AF8", 240.0),
                TrackInfo("t-empty", "c", "Empty", "#2E90FA", 480.0),
                TrackInfo("t-a", "c", "Alpha", "#3B6E8C", 0.0),
            )
        val scene = timelineScene(nodes, tracks)
        val slots = TimelineRulerModel.buildSlots(scene)

        // All-day comes before timed; t-a (pos=0) comes before t-b (pos=240); u64 order compares
        // lossless.
        assertEquals(
            listOf("a-all", "b-all", "a-big", "a-max", "b-timed", "z-future"),
            slots.map { it.occurrenceId },
        )
        assertEquals(6, slots.size)
        assertEquals(6 * 56.0, TimelineRulerModel.tapeLengthDp(slots.size))
        assertEquals("2026-05-10 · Alpha", TimelineRulerModel.formatReadout(slots[0]))
        assertEquals("2026-05-10 · 09:00 · Beta", TimelineRulerModel.formatReadout(slots[4]))
    }

    @Test
    fun nearestSlotIndexPrefersTodayPastTiesAndFarFutureWithoutOverflow() {
        val slots =
            TimelineRulerModel.buildSlots(
                timelineScene(
                    listOf(
                        mainEvent("past", "t-a", "2026-11-20", null, "0"),
                        mainEvent("eq-b", "t-b", "2026-11-24", null, "0"),
                        mainEvent("eq-a", "t-a", "2026-11-24", null, "0"),
                        mainEvent("future", "t-a", "2026-11-28", null, "0"),
                        mainEvent("far", "t-a", "2099-01-01", null, "0"),
                    )
                )
            )
        // Before midnight -> today matches first same-day slot on t-a; past vs future tie (Nov 22
        // -> Nov 20 vs Nov 24? Let's test Nov 22 -> equidistant Nov 20 and Nov 24 is past).
        assertEquals(1, TimelineRulerModel.nearestSlotIndex(slots, LocalDate.of(2026, 11, 24)))
        assertEquals(
            "eq-a",
            slots[TimelineRulerModel.nearestSlotIndex(slots, LocalDate.of(2026, 11, 24))!!]
                .occurrenceId,
        )

        val onlyPastAndFuture =
            TimelineRulerModel.buildSlots(
                timelineScene(
                    listOf(
                        mainEvent("past-eq", "t-a", "2026-11-20"),
                        mainEvent("future-eq", "t-a", "2026-11-24"),
                        mainEvent("far-2099", "t-a", "2099-05-01"),
                    )
                )
            )
        // Equidistant (+/- 2 days from 2026-11-22) prefers past.
        assertEquals(
            "past-eq",
            onlyPastAndFuture[
                    TimelineRulerModel.nearestSlotIndex(
                        onlyPastAndFuture,
                        LocalDate.of(2026, 11, 22),
                    )!!]
                .occurrenceId,
        )
        // Across midnight to Nov 23 -> closer to future Nov 24.
        assertEquals(
            "future-eq",
            onlyPastAndFuture[
                    TimelineRulerModel.nearestSlotIndex(
                        onlyPastAndFuture,
                        LocalDate.of(2026, 11, 23),
                    )!!]
                .occurrenceId,
        )
        // Far future date handles 2099 cleanly.
        assertEquals(
            "far-2099",
            onlyPastAndFuture[
                    TimelineRulerModel.nearestSlotIndex(
                        onlyPastAndFuture,
                        LocalDate.of(2090, 1, 1),
                    )!!]
                .occurrenceId,
        )
        assertNull(TimelineRulerModel.nearestSlotIndex(emptyList(), LocalDate.of(2026, 11, 24)))
    }

    @Test
    fun dampingIsStrictlyMonotonicPeriodicSlowNearCenterAndHysteresisStopsJitter() {
        var prev = -1.0
        for (i in 0..400) {
            val x = i * 0.01
            val y = TimelineRulerPhysics.dampedPosition(x)
            assertTrue(y > prev, "damped mapping must be strictly increasing at x=$x")
            prev = y
        }
        // Integer fixed points and slowing near slot center vs midpoint speed.
        for (k in 0..4) {
            assertEquals(k.toDouble(), TimelineRulerPhysics.dampedPosition(k.toDouble()), 1e-9)
        }
        val centerStep =
            TimelineRulerPhysics.dampedPosition(1.05) - TimelineRulerPhysics.dampedPosition(0.95)
        val boundaryStep =
            TimelineRulerPhysics.dampedPosition(1.55) - TimelineRulerPhysics.dampedPosition(1.45)
        assertTrue(centerStep < 0.1)
        assertTrue(boundaryStep > centerStep)

        val tracker = RulerDragTracker(slotCount = 4, initialIndex = 0)
        // Slow move across slot boundary: requires > 0.62 (0.5 + 0.12), not 0.52.
        assertEquals(emptyList(), tracker.dragBy(0.55).crossedSlots)
        assertEquals(0, tracker.activeIndex)
        assertEquals(listOf(1), tracker.dragBy(0.10).crossedSlots) // 0.65 -> crosses to 1
        // Jitter slightly backward past 0.50 (at 0.45): hysteresis keeps index = 1 (reverse
        // threshold is 0.38).
        assertEquals(emptyList(), tracker.dragBy(-0.20).crossedSlots)
        assertEquals(1, tracker.activeIndex)
        // Reverse past 0.38 drops cleanly back to 0 once.
        assertEquals(listOf(0), tracker.dragBy(-0.12).crossedSlots)
        assertEquals(0, tracker.activeIndex)
        // Fast reversal and clamping at ends + repeated call emits zero duplicate crossed events.
        val jump = tracker.dragBy(10.0)
        assertEquals(3.0, jump.rawPosition)
        assertEquals(listOf(1, 2, 3), jump.crossedSlots)
        assertEquals(emptyList(), tracker.dragBy(2.0).crossedSlots)
        assertEquals(emptyList(), tracker.snapTo(3).crossedSlots)
        assertEquals(listOf(2), tracker.stepBy(-1).crossedSlots)
        assertEquals(listOf(1, 0), tracker.dragBy(-9.0).crossedSlots)
        assertEquals(emptyList(), tracker.stepBy(-1).crossedSlots)
    }

    @Test
    fun incompleteTargetsCoverTodosAndAppointmentsAcrossRootsAndChildren() {
        val m1 = mainEvent("m1", "t-a", "2026-01-01", schedule = ScheduleStatus.TODO_COMPLETE)
        val c1 = freeChild("c1", "m1", "t-a", schedule = ScheduleStatus.TODO_INCOMPLETE)
        val m2 =
            mainEvent("m2", "t-b", "2026-01-02", schedule = ScheduleStatus.APPOINTMENT_INCOMPLETE)
        val scene = timelineScene(listOf(m1, c1, m2))
        val slots = TimelineRulerModel.buildSlots(scene)
        val targets = TimelineRulerModel.incompleteTargets(scene, slots)
        assertEquals(listOf("c1", "m2"), targets.map { it.occurrenceId })
        assertEquals(0, targets[0].slotIndex)
        assertEquals(1, targets[1].slotIndex)
        assertNotNull(TimelineRulerModel.nextIncompleteTarget(targets, null))
        assertEquals("m2", TimelineRulerModel.nextIncompleteTarget(targets, "c1")?.occurrenceId)
        assertEquals("c1", TimelineRulerModel.nextIncompleteTarget(targets, "m2")?.occurrenceId)
        assertEquals(0, TimelineRulerModel.slotIndexFor(scene, slots, "c1"))
        assertEquals(1, TimelineRulerModel.slotIndexFor(scene, slots, "m2"))
    }
}

package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class TimelineLayoutTest {
    private fun node(
        id: String,
        day: String,
        time: String? = null,
        order: String = "0",
        pinned: Boolean = false,
        geometry: NodeGeometry = NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0),
        segment: String? = null,
    ) =
        NodeInfo(
            id = id,
            module = "m-$id",
            parent = null,
            point = LayoutPoint(999.0, 999.0),
            pinned = pinned,
            collapsed = false,
            hiddenEntrance = false,
            event = EventFields(day, time),
            segment = segment,
            order = order,
            hiddenDescendants = 0,
            subcanvas = null,
            geometry = geometry,
        )

    @Test
    fun variableHeightProjectionFollowsSortedOrderRegardlessOfPinnedFlag() {
        val a =
            node(
                "a",
                "2026-01-01",
                pinned = true,
                geometry = NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0),
            )
        val b =
            node(
                "b",
                "2026-01-01",
                order = "1",
                geometry = NodeGeometry(NodeShape.CAPSULE, 240.0, 96.0),
            )
        val c =
            node(
                "c",
                "2026-01-02",
                segment = "s2",
                geometry = NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 140.0, 220.0),
            )
        val nodes = listOf(a, b, c)
        val points = TimelineLayout.timelinePoints(nodes)

        assertEquals(LayoutPoint(-80.0, 0.0), points.getValue("a"))
        assertEquals(LayoutPoint(-120.0, 160.0 + TimelineLayout.VERTICAL_GAP), points.getValue("b"))
        val expectedC =
            160.0 +
                TimelineLayout.VERTICAL_GAP +
                96.0 +
                TimelineLayout.VERTICAL_GAP +
                TimelineLayout.SEGMENT_EXTRA_GAP
        assertEquals(LayoutPoint(-70.0, expectedC), points.getValue("c"))

        val resizedPoints =
            TimelineLayout.timelinePoints(
                nodes,
                "a" to NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 140.0, 240.0),
            )
        assertTrue(resizedPoints.getValue("b").y > points.getValue("b").y)
        assertTrue(resizedPoints.getValue("c").y > points.getValue("c").y)
    }

    @Test
    fun dragReordersWithinSameDayAndTimeAndRejectsCrossGroupOrLockedMoves() {
        val e1 = node("e1", "2026-01-01", time = "09:00", order = "0")
        val e2 = node("e2", "2026-01-01", time = "09:00", order = "1")
        val e3 = node("e3", "2026-01-01", time = "10:00", order = "0")
        val e4 = node("e4", "2026-01-02", time = null, order = "0", pinned = true)
        val nodes = listOf(e1, e2, e3, e4)
        val pts = TimelineLayout.timelinePoints(nodes)

        assertIs<TimelineDragOutcome.Blocked>(
            TimelineLayout.resolveDrag(nodes, "e4", LayoutPoint(0.0, 0.0))
        )

        val sameGroup =
            assertIs<TimelineDragOutcome.Reorder>(
                TimelineLayout.resolveDrag(
                    nodes,
                    "e1",
                    LayoutPoint(0.0, pts.getValue("e2").y + 10.0),
                )
            )
        assertEquals(EventFields("2026-01-01", "09:00"), sameGroup.event)
        assertEquals(listOf("e2", "e1"), sameGroup.occurrences)

        assertIs<TimelineDragOutcome.Rejected>(
            TimelineLayout.resolveDrag(nodes, "e1", LayoutPoint(0.0, pts.getValue("e3").y + 40.0))
        )
        assertIs<TimelineDragOutcome.Rejected>(
            TimelineLayout.resolveDrag(nodes, "e1", LayoutPoint(0.0, pts.getValue("e4").y + 20.0))
        )
        assertEquals(
            TimelineDragOutcome.Unchanged,
            TimelineLayout.resolveDrag(nodes, "e1", pts.getValue("e1")),
        )
    }
}

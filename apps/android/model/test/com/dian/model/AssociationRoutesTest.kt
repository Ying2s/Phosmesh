package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AssociationRoutesTest {
    private val link = NamedLink("link", LayoutEdge("a", "b"))
    private val scene =
        interactionScene().let { original ->
            val obstacle = original.nodes.first().copy(id = "c", point = LayoutPoint(200.0, 0.0))
            original.copy(nodes = original.nodes + obstacle, relations = listOf(link))
        }
    private val points = scene.nodes.associate { it.id to it.point }
    private val shapes = scene.routeShapes(points)

    @Test
    fun parallelLanesKeepManualControlAndStableAutomaticOrder() {
        val manual = link.copy(curvePoints = listOf(AssociationCurvePoint(0.5, 10.0)))
        val first = NamedLink("a", LayoutEdge("a", "b"))
        val reverse = NamedLink("b", LayoutEdge("b", "a"))
        val last = NamedLink("c", first.edge)
        val other = NamedLink("d", LayoutEdge("a", "c"))
        val links = listOf(last, manual, reverse, first, other)
        val expected = mapOf("a" to -30.0, "b" to -30.0, "c" to -60.0)
        assertEquals(expected, parallelLanes(links))
        assertEquals(expected, parallelLanes(links.reversed()))
        assertEquals("c", links.first().id)
    }

    @Test
    fun parallelAndOppositeEdgesHaveDistinctStableHitsAndHandles() {
        val positions = points + ("c" to LayoutPoint(200.0, 300.0))
        for (edge in listOf(link.edge, LayoutEdge("b", "a"))) {
            val pair = listOf(link, NamedLink("second", edge))
            val board = scene.copy(relations = pair)
            val paths = AssociationRoutes(board.routeShapes(positions), pair)
            val reversed = AssociationRoutes(board.routeShapes(positions), pair.reversed())
            for (item in pair) {
                val path = checkNotNull(paths.path(item))
                assertEquals(path.vertices, reversed.path(item)?.vertices)
                val mid = checkNotNull(path.sample(0.5)).point
                val hit = board.canvasHits(mid, positions, 12.0).single()
                assertEquals(item.id, hit.relation)
                val screen =
                    WorkspaceScreen(scene = board, interaction = CanvasInteraction(edge = hit))
                assertEquals(path.vertices.first(), screen.associationEndpoints(positions)?.start)
                assertEquals(
                    listOf(hit),
                    board.linesInBox(
                        positions,
                        LayoutPoint(mid.x - 3, mid.y - 3),
                        LayoutPoint(mid.x + 3, mid.y + 3),
                    ),
                )
            }
            assertEquals(
                2,
                board
                    .linesInBox(positions, LayoutPoint(270.0, 30.0), LayoutPoint(290.0, 130.0))
                    .size,
            )
            assertTrue(pair.all { it.curvePoints.isEmpty() })
        }
    }

    @Test
    fun localBendIsPickedAndEditedAtItsRenderedPosition() {
        val path = checkNotNull(AssociationRoutes(shapes).path(link))
        assertTrue(path.vertices.size > 2)
        val obstacle = shapes.getValue("c")
        path.vertices.zipWithNext().forEach { (a, b) ->
            assertTrue(segmentDistance(obstacle.center, a, b) > 80.0)
        }
        val middle = path.vertices[path.vertices.size / 2]
        val hit = scene.canvasHits(middle, points, 1.0).single()
        assertEquals("link", hit.relation)
        assertEquals(
            listOf(HitKind.NODE),
            scene.canvasHits(obstacle.center, points, 1.0).map { it.kind },
        )
        val selection = WorkspaceScreen(scene = scene, interaction = CanvasInteraction(edge = hit))
        val handles = checkNotNull(selection.associationEndpoints(points))
        assertEquals(path.vertices.first(), handles.start)
        assertEquals(path.vertices.last(), handles.end)
        val tap = LineTap(scene.token, middle, points, 1.0)
        val controls = checkNotNull(scene.curveInsertion(link, tap)).first
        assertEquals(middle.y - obstacle.center.y, controls.single().perpendicularOffset, 0.001)
        assertTrue(link.curvePoints.isEmpty())
    }

    @Test
    fun manualControlsWinAndMovingTheObstacleRestoresDirectRouting() {
        val manual = link.copy(curvePoints = listOf(AssociationCurvePoint(0.5, 10.0)))
        val path = checkNotNull(AssociationRoutes(shapes).path(manual))
        assertTrue(LayoutPoint(280.0, 90.0) in path.vertices)
        val free = points + ("c" to LayoutPoint(200.0, 300.0))
        val straight = checkNotNull(AssociationRoutes(scene.routeShapes(free)).path(link))
        assertEquals(2, straight.vertices.size)
        assertTrue(
            scene.canvasHits(LayoutPoint(280.0, 80.0), free, 1.0).single().kind == HitKind.RELATION
        )
    }

    @Test
    fun reversedEdgesKeepTheSameRouteAndAnObstructedSideIsSkipped() {
        val lower =
            ShapeGeometry(LayoutPoint(200.0, 160.0), NodeGeometry(NodeShape.CAPSULE, 160.0, 120.0))
        val routes = AssociationRoutes(shapes + ("lower" to lower))
        val forward = checkNotNull(routes.path(link))
        val reverse = checkNotNull(routes.path(link.copy(edge = LayoutEdge("b", "a"))))
        assertTrue(forward.vertices.any { it.y < 0 })
        assertFalse(forward.vertices.any { lower.contains(it) })
        forward.vertices.zip(reverse.vertices.reversed()).forEach { (a, b) ->
            assertEquals(a.x, b.x, 0.0001)
            assertEquals(a.y, b.y, 0.0001)
        }
    }

    @Test
    fun blockedAndCrowdedAreasFallBackWithoutDeletingTheConnection() {
        val wall =
            ShapeGeometry(
                LayoutPoint(200.0, -160.0),
                NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 160.0, 480.0),
            )
        assertEquals(2, AssociationRoutes(shapes + ("c" to wall)).path(link)?.vertices?.size)
        val crowded = shapes + (1..32).associate { "extra$it" to shapes.getValue("c") }
        assertEquals(2, AssociationRoutes(crowded).path(link)?.vertices?.size)
    }
}

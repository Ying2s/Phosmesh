package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EdgeAnchorsTest {
    private val scene = interactionScene()
    private val positions = scene.nodes.associate { it.id to it.point }
    private val link = NamedLink("line", LayoutEdge("a", "b"))
    private val hit = CanvasHit(HitKind.RELATION, "a", "b", "line")

    @Test
    fun onlyAnUnambiguousDropOnTheOriginalOutlineChangesTheAngle() {
        val targets = ReconnectTargets(scene, positions, hit, LineEnd.START)
        assertEquals(270, targets.anchorAt(LayoutPoint(80.0, 2.0), 16.0)?.angle)
        assertEquals(0, targets.anchorAt(LayoutPoint(159.0, 80.0), 16.0)?.angle)
        assertNull(targets.anchorAt(LayoutPoint(80.0, 80.0), 16.0))
        assertNull(targets.anchorAt(LayoutPoint(80.0, -10.0), 16.0))
        assertNull(targets.anchorAt(LayoutPoint(480.0, 2.0), 16.0))
        val overlap =
            ReconnectTargets(
                scene,
                positions + ("b" to positions.getValue("a")),
                hit,
                LineEnd.START,
            )
        assertNull(overlap.anchorAt(LayoutPoint(80.0, 2.0), 16.0))
    }

    @Test
    fun handlesFollowDimensionsAndPickingUsesTheDisplayedAnchor() {
        val fixed = link.copy(anchors = EdgeAnchors(270, 180))
        val shapes = scene.routeShapes(positions)
        val routes = AssociationRoutes(shapes)
        assertTrue(checkNotNull(routes.path(link)).vertices.first().y == 80.0)
        val path = checkNotNull(routes.path(fixed))
        val start = path.vertices.first()
        assertEquals(80.0, start.x, 0.001)
        assertEquals(0.0, start.y, 0.001)
        val selected = scene.copy(relations = listOf(fixed))
        assertTrue(selected.canvasHits(start, positions, 1.0).any { it == hit })
        for (style in listOf(NodeShape.CAPSULE, NodeShape.ROUNDED_RECTANGLE)) {
            val resized = ShapeGeometry(LayoutPoint(10.0, 30.0), NodeGeometry(style, 300.0, 100.0))
            val updated = AssociationRoutes(shapes + ("a" to resized))
            val endpoint = checkNotNull(updated.path(fixed)).vertices.first()
            assertEquals(160.0, endpoint.x, 0.001)
            assertEquals(30.0, endpoint.y, 0.001)
        }
    }

    @Test
    fun backFacingAnchorLeadsAroundItsOwnCardAndKeepsManualControls() {
        val shapes = scene.routeShapes(positions)
        val curve =
            link.copy(
                anchors = EdgeAnchors(180, null),
                curvePoints = listOf(AssociationCurvePoint(0.5, 36.0)),
            )
        val path = checkNotNull(AssociationRoutes(shapes).path(curve))
        assertEquals(0.0, path.vertices.first().x, 0.001)
        assertTrue(LayoutPoint(280.0, 116.0) in path.vertices)
        assertTrue(path.vertices.drop(1).none { shapes.getValue("a").contains(it) })
        assertTrue(!EdgeAnchors(360, null).valid)
    }

    @Test
    fun reverseSwapsAnchorsAndReconnectClearsOnlyTheMovedEnd() {
        val fixed = link.copy(anchors = EdgeAnchors(15, 260))
        fun updated(from: String, to: String): EdgeAnchors {
            val change =
                fixed.endpointEdits("canvas", LayoutEdge(from, to)).last() as GraphAction.Line
            return (change.action as CanvasLineEdit.SetAnchors).anchors
        }
        assertEquals(EdgeAnchors(260, 15), updated("b", "a"))
        assertEquals(EdgeAnchors(null, 260), updated("c", "b"))
        assertEquals(EdgeAnchors(15, null), updated("a", "c"))
    }

    @Test
    fun previewMatchesSavedOutlineWithoutChangingTheSelection() {
        val original = scene.copy(relations = listOf(link))
        val screen = WorkspaceScreen(scene = original, interaction = CanvasInteraction(edge = hit))
        val selected = checkNotNull(screen.selectedAssociation())
        val preview = selected.anchorPreview("canvas", LineEnd.END, 90)
        val busy = screen.copy(busy = true)
        val pending = checkNotNull(busy.associationEndpoints(positions, preview))
        val saved = original.copy(relations = listOf(link.withAnchorPreview(preview)))
        val restored = checkNotNull(screen.copy(scene = saved).associationEndpoints(positions))
        assertEquals(restored.end, pending.end)
        assertEquals(160.0, pending.end.y, 0.001)
        assertEquals(80.0, checkNotNull(screen.associationEndpoints(positions)).end.y, 0.001)
        assertNull(busy.associationEndpoints(positions, preview.copy(edge = "other")))
    }
}

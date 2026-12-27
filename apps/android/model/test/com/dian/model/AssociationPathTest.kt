package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AssociationPathTest {
    @Test
    fun curveControlsFollowBothCentersAndKeepTheirPerpendicularDepth() {
        val controls = listOf(AssociationCurvePoint(0.25, 100.0))
        val parent = shape(0.0, 0.0)
        assertControl(parent, shape(400.0, 0.0), controls, LayoutPoint(180.0, 180.0))
        assertControl(shape(20.0, -40.0), shape(420.0, -40.0), controls, LayoutPoint(200.0, 140.0))
        assertControl(parent, shape(800.0, 0.0), controls, LayoutPoint(280.0, 180.0))
        assertControl(parent, shape(0.0, 400.0), controls, LayoutPoint(-20.0, 180.0))
        assertNull(associationPath(parent, parent, controls))
        assertControl(parent, shape(400.0, 0.0), controls, LayoutPoint(180.0, 180.0))
    }

    @Test
    fun revealAndArrowFollowTheSameDistanceAlongTheStroke() {
        val a = LayoutPoint(0.0, 0.0)
        val b = LayoutPoint(0.0, 40.0)
        val c = LayoutPoint(60.0, 40.0)
        val stroke = AssociationPath(listOf(a, b, c))
        val midpoint = LayoutPoint(10.0, 40.0)
        val halfway = requireNotNull(stroke.sample(0.5))
        assertEquals(100.0, stroke.length)
        assertEquals(AssociationSample(midpoint, LayoutPoint(1.0, 0.0)), halfway)
        assertEquals(listOf(a, b, midpoint), stroke.prefix(0.5))
        assertTrue(stroke.hits(midpoint, 0.0))
    }

    private fun shape(x: Double, y: Double): ShapeGeometry =
        ShapeGeometry(LayoutPoint(x, y), NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0))

    private fun assertControl(
        from: ShapeGeometry,
        to: ShapeGeometry,
        controls: List<AssociationCurvePoint>,
        expected: LayoutPoint,
    ) {
        val path = requireNotNull(associationPath(from, to, controls))
        assertTrue(expected in path.vertices)
        assertTrue(path.hits(expected, 0.0))
    }
}

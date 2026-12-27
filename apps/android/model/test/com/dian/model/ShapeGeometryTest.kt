package com.dian.model

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShapeGeometryTest {
    @Test
    fun deferredFallbackMatchesExplicitDirectionForAllPairGeometries() {
        val geometries =
            listOf(
                NodeGeometry(NodeShape.CIRCLE, 96.0, 96.0),
                NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 140.0, 76.0),
                NodeGeometry(NodeShape.CAPSULE, 160.0, 96.0),
            )
        val angle = 4.691
        val direction = LayoutPoint(cos(angle), sin(angle))
        for (geometry in geometries) {
            val first = ShapeGeometry(LayoutPoint(0.0, 0.0), geometry)
            for (offset in listOf(0.0, 20.0, 80.0, 240.0)) {
                val second = ShapeGeometry(LayoutPoint(offset, 0.0), geometry)
                assertEquals(
                    first.separationFrom(second, 12.0, direction),
                    first.separationFromAngle(second, 12.0, angle),
                )
            }
        }
    }

    @Test
    fun circleTransparentCornersDoNotHitAndToleranceUsesCanvasUnits() {
        val geometry =
            ShapeGeometry(LayoutPoint(10.0, -20.0), NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0))
        assertEquals(LayoutPoint(90.0, 60.0), geometry.center)
        assertTrue(geometry.contains(geometry.center))
        assertFalse(geometry.contains(LayoutPoint(10.0, -20.0)))
        assertTrue(geometry.contains(LayoutPoint(170.0, 60.0)))
        assertFalse(geometry.contains(LayoutPoint(173.0, 60.0)))
        assertTrue(geometry.contains(LayoutPoint(173.0, 60.0), 3.0))
        assertNull(geometry.boundaryToward(geometry.center))
    }

    @Test
    fun everyShapeBoundaryLiesOnTheRayAndOutsideTheTextArea() {
        for ((shape, width, height) in
            listOf(
                Triple(NodeShape.CIRCLE, 160.0, 160.0),
                Triple(NodeShape.CAPSULE, 240.0, 96.0),
                Triple(NodeShape.ROUNDED_RECTANGLE, 96.0, 240.0),
            )) {
            val geometry =
                ShapeGeometry(LayoutPoint(-32.0, 12.0), NodeGeometry(shape, width, height))
            for ((dx, dy) in listOf(1.0 to 0.0, 0.0 to -1.0, 1.0 to 1.0, -1.0 to 2.0)) {
                val hit =
                    geometry.boundaryToward(
                        LayoutPoint(geometry.center.x + dx, geometry.center.y + dy)
                    ) ?: error("boundary")
                assertTrue(geometry.contains(hit, 0.000001))
                val distance = hypot(hit.x - geometry.center.x, hit.y - geometry.center.y)
                assertTrue(distance >= minOf(width, height) / 2 - 0.000001)
                assertTrue(
                    kotlin.math.abs(
                        (hit.x - geometry.center.x) * dy - (hit.y - geometry.center.y) * dx
                    ) < 0.000001
                )
                assertFalse(geometry.contains(LayoutPoint(hit.x + dx * 0.001, hit.y + dy * 0.001)))
            }
        }
    }

    @Test
    fun capsuleCornersAreEmptyAndVerticalCapsulesAreSupported() {
        for ((width, height) in listOf(240.0 to 96.0, 96.0 to 240.0)) {
            val geometry =
                ShapeGeometry(LayoutPoint(0.0, 0.0), NodeGeometry(NodeShape.CAPSULE, width, height))
            assertFalse(geometry.contains(LayoutPoint(0.0, 0.0)))
            assertTrue(geometry.contains(geometry.center))
        }
    }

    @Test
    fun nonFiniteAndDistortedGeometryFailsExplicitly() {
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, 0.0, -1.0)) {
            assertFailsWith<IllegalArgumentException> {
                NodeGeometry(NodeShape.CAPSULE, bad, 160.0)
            }
        }
        assertFailsWith<IllegalArgumentException> { NodeGeometry(NodeShape.CIRCLE, 160.0, 161.0) }
        val geometry =
            ShapeGeometry(LayoutPoint(0.0, 0.0), NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0))
        assertFailsWith<IllegalArgumentException> {
            geometry.contains(LayoutPoint(Double.NaN, 0.0))
        }
        assertFailsWith<IllegalArgumentException> { geometry.contains(geometry.center, -1.0) }
    }

    @Test
    fun roundedBoxSeparationRespectsTransparentCornersAndSeparatesCoincidentShapes() {
        val rect =
            ShapeGeometry(
                LayoutPoint(0.0, 0.0),
                NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 140.0, 76.0),
            )
        // Corner of circle lies inside the rect's outer AABB near-miss margin, outside rounded
        // corner.
        val cornerCircle =
            ShapeGeometry(LayoutPoint(110.0, 56.0), NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0))
        assertFalse(rect.overlaps(cornerCircle))

        val overlappingCapsule =
            ShapeGeometry(LayoutPoint(90.0, 10.0), NodeGeometry(NodeShape.CAPSULE, 180.0, 96.0))
        val sep =
            overlappingCapsule.separationFrom(rect, gap = 12.0) ?: error("expected separation")
        val moved =
            ShapeGeometry(LayoutPoint(90.0 + sep.x, 10.0 + sep.y), overlappingCapsule.dimensions)
        assertFalse(moved.overlaps(rect, gap = 12.0))

        val c1 =
            ShapeGeometry(LayoutPoint(20.0, 30.0), NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0))
        val c2 =
            ShapeGeometry(LayoutPoint(20.0, 30.0), NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0))
        val coincidentSep =
            c1.separationFrom(c2, gap = 16.0, fallbackDirection = LayoutPoint(0.6, 0.8))
                ?: error("expected coincident separation")
        val separated =
            ShapeGeometry(
                LayoutPoint(20.0 + coincidentSep.x, 30.0 + coincidentSep.y),
                c1.dimensions,
            )
        assertFalse(separated.overlaps(c2, gap = 16.0))
    }
}

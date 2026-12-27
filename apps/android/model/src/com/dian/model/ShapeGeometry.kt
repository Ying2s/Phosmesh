package com.dian.model

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Rendering inputs and proposals. Rust remains the authority for durable size bounds. */
enum class NodeShape {
    CIRCLE,
    ROUNDED_RECTANGLE,
    CAPSULE,
}

data class NodeGeometry(val shape: NodeShape, val width: Double, val height: Double) {
    init {
        require(width.isFinite() && height.isFinite() && width > 0.0 && height > 0.0)
        require(shape != NodeShape.CIRCLE || width == height)
    }
}

/** All coordinates are canvas units; callers convert touch tolerance from screen units. */
class ShapeGeometry(val origin: LayoutPoint, val dimensions: NodeGeometry) {
    init {
        require(origin.x.isFinite() && origin.y.isFinite())
    }

    val center = LayoutPoint(origin.x + dimensions.width / 2, origin.y + dimensions.height / 2)
    val minX: Double
        get() = origin.x

    val maxX: Double
        get() = origin.x + dimensions.width

    val minY: Double
        get() = origin.y

    val maxY: Double
        get() = origin.y + dimensions.height

    init {
        require(center.x.isFinite() && center.y.isFinite())
        require(
            (origin.x + dimensions.width).isFinite() && (origin.y + dimensions.height).isFinite()
        )
    }

    fun contains(point: LayoutPoint, tolerance: Double = 0.0): Boolean {
        require(tolerance.isFinite() && tolerance >= 0.0)
        require(point.x.isFinite() && point.y.isFinite())
        return signedDistance(point) <= tolerance
    }

    fun boundaryToward(point: LayoutPoint): LayoutPoint? {
        require(point.x.isFinite() && point.y.isFinite())
        val dx = point.x - center.x
        val dy = point.y - center.y
        val length = hypot(dx, dy)
        if (length == 0.0) return null
        require(length.isFinite())
        val ux = dx / length
        val uy = dy / length
        var low = 0.0
        var high = hypot(dimensions.width / 2, dimensions.height / 2)
        repeat(BOUNDARY_STEPS) {
            val mid = (low + high) / 2
            if (signedDistance(LayoutPoint(center.x + ux * mid, center.y + uy * mid)) <= 0)
                low = mid
            else high = mid
        }
        return LayoutPoint(center.x + ux * low, center.y + uy * low)
    }

    /** Returns whether this shape comes closer than [gap] to [other]. */
    fun overlaps(other: ShapeGeometry, gap: Double = 0.0): Boolean =
        separationFrom(other, gap) != null

    /**
     * Exact Minkowski rounded-box separation vector translating this shape away from [other] so
     * signed distance reaches at least [gap], or null when already separated.
     */
    fun separationFrom(
        other: ShapeGeometry,
        gap: Double = 0.0,
        fallbackDirection: LayoutPoint = DEFAULT_DIRECTION,
    ): LayoutPoint? {
        require(fallbackDirection.x.isFinite() && fallbackDirection.y.isFinite())
        return separation(other, gap, fallbackDirection, 0.0)
    }

    /** Defer the angle-to-vector conversion until the pair overlaps at its rounded cores. */
    internal fun separationFromAngle(
        other: ShapeGeometry,
        gap: Double,
        fallbackAngle: Double,
    ): LayoutPoint? = separation(other, gap, null, fallbackAngle)

    private fun separation(
        other: ShapeGeometry,
        gap: Double,
        fallbackDirection: LayoutPoint?,
        fallbackAngle: Double,
    ): LayoutPoint? {
        require(gap.isFinite() && gap >= 0.0)
        val radiusA = cornerRadius()
        val radiusB = other.cornerRadius()
        val coreX = dimensions.width / 2 - radiusA + other.dimensions.width / 2 - radiusB
        val coreY = dimensions.height / 2 - radiusA + other.dimensions.height / 2 - radiusB
        val combinedRadius = radiusA + radiusB + gap
        val px = other.center.x - center.x
        val py = other.center.y - center.y
        val rx = px - px.coerceIn(-coreX, coreX)
        val ry = py - py.coerceIn(-coreY, coreY)
        val dist = hypot(rx, ry)
        if (dist > SEPARATION_EPSILON) {
            val penetration = combinedRadius - dist
            return if (penetration <= SEPARATION_EPSILON) null
            else LayoutPoint(-rx / dist * penetration, -ry / dist * penetration)
        }
        val direction = fallbackDirection ?: LayoutPoint(cos(fallbackAngle), sin(fallbackAngle))
        return coreOverlapSeparation(px, py, coreX, coreY, combinedRadius, direction)
    }

    private fun coreOverlapSeparation(
        px: Double,
        py: Double,
        coreX: Double,
        coreY: Double,
        combinedRadius: Double,
        fallbackDirection: LayoutPoint,
    ): LayoutPoint {
        val overlapX = coreX + combinedRadius - abs(px)
        val overlapY = coreY + combinedRadius - abs(py)
        val symmetric =
            abs(px) <= SEPARATION_EPSILON &&
                abs(py) <= SEPARATION_EPSILON &&
                abs(overlapX - overlapY) <= SEPARATION_EPSILON
        return if (symmetric && coreX <= SEPARATION_EPSILON && coreY <= SEPARATION_EPSILON) {
            val len = hypot(fallbackDirection.x, fallbackDirection.y)
            val ux = if (len > SEPARATION_EPSILON) fallbackDirection.x / len else 1.0
            val uy = if (len > SEPARATION_EPSILON) fallbackDirection.y / len else 0.0
            LayoutPoint(ux * combinedRadius, uy * combinedRadius)
        } else {
            val pushHorizontal =
                if (symmetric) abs(fallbackDirection.x) >= abs(fallbackDirection.y)
                else overlapX <= overlapY
            if (pushHorizontal) {
                LayoutPoint(axisSign(-px, fallbackDirection.x) * overlapX, 0.0)
            } else {
                LayoutPoint(0.0, axisSign(-py, fallbackDirection.y) * overlapY)
            }
        }
    }

    fun cornerRadius(): Double =
        when (dimensions.shape) {
            NodeShape.CIRCLE -> dimensions.width / 2
            NodeShape.CAPSULE -> min(dimensions.width / 2, dimensions.height / 2)
            NodeShape.ROUNDED_RECTANGLE ->
                min(CORNER_RADIUS, min(dimensions.width / 2, dimensions.height / 2))
        }

    private fun signedDistance(point: LayoutPoint): Double {
        val halfWidth = dimensions.width / 2
        val halfHeight = dimensions.height / 2
        val dx = abs(point.x - center.x)
        val dy = abs(point.y - center.y)
        if (dimensions.shape == NodeShape.CIRCLE) return hypot(dx, dy) - halfWidth
        val radius = cornerRadius()
        val qx = dx - halfWidth + radius
        val qy = dy - halfHeight + radius
        return hypot(max(qx, 0.0), max(qy, 0.0)) + min(max(qx, qy), 0.0) - radius
    }

    private companion object {
        const val BOUNDARY_STEPS = 48
        const val CORNER_RADIUS = 24.0
        const val SEPARATION_EPSILON = 1e-4
        val DEFAULT_DIRECTION = LayoutPoint(1.0, 0.0)

        fun axisSign(primary: Double, fallback: Double): Double =
            when {
                primary > SEPARATION_EPSILON -> 1.0
                primary < -SEPARATION_EPSILON -> -1.0
                fallback < 0.0 -> -1.0
                else -> 1.0
            }
    }
}

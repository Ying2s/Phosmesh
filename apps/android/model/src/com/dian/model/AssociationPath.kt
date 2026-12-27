package com.dian.model

import kotlin.math.hypot

private const val SAMPLES_PER_SPAN = 12

/** Presentation coordinates in the frame of the two occurrence centers. */
data class AssociationCurvePoint(val ratio: Double, val perpendicularOffset: Double)

data class AssociationSample(val point: LayoutPoint, val direction: LayoutPoint)

/** The sampled stroke used by both drawing and picking. Fractions measure distance along it. */
class AssociationPath internal constructor(val vertices: List<LayoutPoint>) {
    private val distances =
        DoubleArray(vertices.size).also { cumulative ->
            for (i in 1..vertices.lastIndex) {
                val a = vertices[i - 1]
                val b = vertices[i]
                cumulative[i] = cumulative[i - 1] + hypot(b.x - a.x, b.y - a.y)
            }
        }

    val length: Double
        get() = distances.last()

    fun prefix(progress: Double): List<LayoutPoint> {
        if (progress >= 1.0) return vertices
        return location(progress)?.let { (i, t) ->
            vertices.take(i) + interpolate(vertices[i - 1], vertices[i], t)
        } ?: vertices.take(1)
    }

    fun sample(progress: Double): AssociationSample? {
        val (i, t) = location(progress) ?: return null
        val a = vertices[i - 1]
        val b = vertices[i]
        val span = distances[i] - distances[i - 1]
        return AssociationSample(
            interpolate(a, b, t),
            LayoutPoint((b.x - a.x) / span, (b.y - a.y) / span),
        )
    }

    internal fun hits(point: LayoutPoint, tolerance: Double): Boolean =
        (1..vertices.lastIndex).any { i ->
            segmentDistance(point, vertices[i - 1], vertices[i]) <= tolerance
        }

    internal fun nearestPoint(point: LayoutPoint): LayoutPoint {
        val segment =
            (1..vertices.lastIndex).minBy { i ->
                segmentDistance(point, vertices[i - 1], vertices[i])
            }
        val start = vertices[segment - 1]
        val end = vertices[segment]
        return interpolate(start, end, segmentFraction(point, start, end))
    }

    private fun interpolate(a: LayoutPoint, b: LayoutPoint, t: Double): LayoutPoint =
        LayoutPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)

    private fun location(progress: Double): Pair<Int, Double>? {
        val target = length * progress.coerceIn(0.0, 1.0)
        val i =
            (1..vertices.lastIndex).firstOrNull {
                distances[it] > distances[it - 1] && target <= distances[it]
            } ?: return null
        return i to (target - distances[i - 1]) / (distances[i] - distances[i - 1])
    }
}

fun associationPath(
    from: ShapeGeometry,
    to: ShapeGeometry,
    controls: List<AssociationCurvePoint>,
    anchors: EdgeAnchors = EdgeAnchors(),
): AssociationPath? {
    if (from.center == to.center) return null
    val frame = AssociationFrame(from.center, to.center)
    val knots = controls.map(frame::project)
    val start = from.anchorLead(anchors.start, knots.firstOrNull() ?: to.center)
    val end = to.anchorLead(anchors.end, knots.lastOrNull() ?: from.center)
    return if (knots.isEmpty()) AssociationPath(start + end.asReversed())
    else {
        val middle = interpolateKnots(listOf(start.last()) + knots + end.last())
        AssociationPath(start.dropLast(1) + middle + end.dropLast(1).asReversed())
    }
}

/** Cubic interpolation visits every knot, using the neighboring knots for a shared tangent. */
private fun interpolateKnots(knots: List<LayoutPoint>): List<LayoutPoint> = buildList {
    add(knots.first())
    for (i in 0 until knots.lastIndex) {
        val before = knots[(i - 1).coerceAtLeast(0)]
        val start = knots[i]
        val end = knots[i + 1]
        val after = knots[(i + 2).coerceAtMost(knots.lastIndex)]
        for (step in 1 until SAMPLES_PER_SPAN) {
            val t = step.toDouble() / SAMPLES_PER_SPAN
            add(
                LayoutPoint(
                    cubicCoordinate(before.x, start.x, end.x, after.x, t),
                    cubicCoordinate(before.y, start.y, end.y, after.y, t),
                )
            )
        }
        add(end)
    }
}

private fun cubicCoordinate(
    before: Double,
    start: Double,
    end: Double,
    after: Double,
    t: Double,
): Double {
    val remaining = 1.0 - t
    val blend = t * remaining
    val smooth = t + blend * (2.0 * t - 1.0)
    val firstTangent = (end - before) / 2.0
    val lastTangent = (after - start) / 2.0
    return start + (end - start) * smooth + blend * (remaining * firstTangent - t * lastTangent)
}

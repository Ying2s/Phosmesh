package com.dian.model

private const val SOFT_SPAN = 1_800_000.0
private const val HARD_SPAN = 2.0 * LocalCollisionSolver.MAX_COORDINATE
private const val PADDING = LocalCollisionSolver.DEFAULT_GAP / 2.0

/** Invertible projection of one track's axial coordinates. Track card intervals keep their size. */
internal class TimelineAxialMapping(
    private val source: DoubleArray,
    private val projected: DoubleArray,
) {
    fun project(value: Double): Double = interpolate(value, source, projected)

    fun unproject(value: Double): Double = interpolate(value, projected, source)

    fun fitExteriorOrigins(low: Double, high: Double): TimelineAxialMapping {
        val limit = LocalCollisionSolver.MAX_COORDINATE
        val fitLow = project(low) < -limit && projected.first() > -limit
        val fitHigh = project(high) > limit && projected.last() < limit
        if (!fitLow && !fitHigh) return this
        val input = if (fitLow) doubleArrayOf(low) + source else source
        val output = if (fitLow) doubleArrayOf(-limit) + projected else projected
        return if (fitHigh) TimelineAxialMapping(input + high, output + limit)
        else TimelineAxialMapping(input, output)
    }

    private fun interpolate(value: Double, from: DoubleArray, to: DoubleArray): Double {
        val found = from.binarySearch(value)
        val next = (-found - 1).coerceIn(1, from.lastIndex)
        val previous = next - 1
        return when {
            found >= 0 -> to[found]
            value < from.first() -> to.first() + (value - from.first())
            value > from.last() -> to.last() + (value - from.last())
            else -> {
                val fraction = (value - from[previous]) / (from[next] - from[previous])
                to[previous] + fraction * (to[next] - to[previous])
            }
        }
    }
}

internal data class AxialCard(val node: NodeInfo, val origin: Double, val end: Double)

internal fun budgetTrackAxis(
    raw: TrackAxisProjection,
    direction: TimelineDirection,
    occupiedCards: List<AxialCard>,
    cards: List<AxialCard>,
): Pair<TrackAxisProjection, TimelineAxialMapping?> {
    val start = raw.axialStart
    val end = raw.axialEnd
    val trackMapping = createAxialMapping(start, end, occupiedCards)
    val low = cards.minOf { it.origin }
    val high = cards.maxOf { it.origin }
    // Fit outlying card origins without changing the mapping between date groups.
    val limit = LocalCollisionSolver.MAX_COORDINATE
    val mapping =
        trackMapping?.fitExteriorOrigins(low, high)
            ?: if (low < -limit || high > limit) {
                val range = doubleArrayOf(start, end)
                TimelineAxialMapping(range, range).fitExteriorOrigins(low, high)
            } else null
    val projection = trackMapping?.let { remapTrackAxis(raw, direction, it) } ?: raw
    return projection to mapping
}

private fun createAxialMapping(
    start: Double,
    end: Double,
    cards: List<AxialCard>,
): TimelineAxialMapping? {
    val span = end - start
    return when {
        start >= -SOFT_SPAN / 2.0 && end <= SOFT_SPAN / 2.0 -> null
        span <= SOFT_SPAN ->
            TimelineAxialMapping(doubleArrayOf(start, end), doubleArrayOf(-span / 2.0, span / 2.0))
        else -> compressAxialGaps(start, end, cards)
    }
}

private data class AxialInterval(val start: Double, val end: Double) {
    val width: Double
        get() = end - start
}

private fun compressAxialGaps(
    start: Double,
    end: Double,
    cards: List<AxialCard>,
): TimelineAxialMapping {
    val sorted = cards.sortedWith { left, right -> left.origin.compareTo(right.origin) }
    val padded = occupiedIntervals(sorted, start, end, PADDING)
    val intervals =
        if (padded.sumOf { it.width } < HARD_SPAN) padded
        else occupiedIntervals(sorted, start, end, 0.0)
    val occupied = intervals.sumOf { it.width }
    // With more cards than the edit solver supports, render all of them even if they fill the span.
    val span = end - start
    val projectedSpan = maxOf(SOFT_SPAN, minOf(HARD_SPAN, occupied + PADDING), occupied)
    val empty = span - occupied
    val gapScale =
        if (empty > 0.0 && projectedSpan < span) (projectedSpan - occupied) / empty else 1.0
    return buildAxialMapping(start, end, intervals, gapScale)
}

private fun occupiedIntervals(
    cards: List<AxialCard>,
    start: Double,
    end: Double,
    padding: Double,
): List<AxialInterval> = buildList {
    cards.forEach { card ->
        val low = maxOf(start, card.origin - padding)
        val high = minOf(end, card.end + padding)
        val previous = lastOrNull()
        if (previous != null && low <= previous.end) {
            this[lastIndex] = previous.copy(end = maxOf(previous.end, high))
        } else {
            add(AxialInterval(low, high))
        }
    }
}

private fun buildAxialMapping(
    start: Double,
    end: Double,
    occupied: List<AxialInterval>,
    gapScale: Double,
): TimelineAxialMapping {
    val source = ArrayList<Double>(occupied.size * 2 + 2).apply { add(start) }
    val positions = ArrayList<Double>(occupied.size * 2 + 2).apply { add(0.0) }
    fun addPoint(value: Double, scale: Double) {
        if (value > source.last()) {
            positions.add(positions.last() + (value - source.last()) * scale)
            source.add(value)
        }
    }
    occupied.forEach { interval ->
        addPoint(interval.start, gapScale)
        addPoint(interval.end, 1.0)
    }
    addPoint(end, gapScale)
    val center = positions.last() / 2.0
    return TimelineAxialMapping(
        source.toDoubleArray(),
        DoubleArray(positions.size) { index -> positions[index] - center },
    )
}

private fun remapTrackAxis(
    raw: TrackAxisProjection,
    direction: TimelineDirection,
    mapping: TimelineAxialMapping,
): TrackAxisProjection {
    val today = mapping.project(raw.todayAxial)
    return raw.copy(
        axialStart = mapping.project(raw.axialStart),
        axialEnd = mapping.project(raw.axialEnd),
        todayAxial = today,
        todayCenter =
            if (direction == TimelineDirection.HORIZONTAL) LayoutPoint(today, raw.position)
            else LayoutPoint(raw.position, today),
        items = raw.items.map { remapAxisItem(it, mapping) },
    )
}

private fun remapAxisItem(item: TimelineAxisItem, mapping: TimelineAxialMapping): TimelineAxisItem {
    val start = mapping.project(item.start)
    val end = mapping.project(item.end)
    return when (item) {
        is TimelineAxisItem.DateGroup ->
            item.copy(start = start, end = end, anchor = mapping.project(item.anchor))
        is TimelineAxisItem.TodayAnchor ->
            item.copy(start = start, end = end, center = mapping.project(item.center))
        is TimelineAxisItem.FutureDayTick ->
            item.copy(start = start, end = end, center = mapping.project(item.center))
        is TimelineAxisItem.CollapsedFutureGap ->
            item.copy(start = start, end = end, center = mapping.project(item.center))
    }
}

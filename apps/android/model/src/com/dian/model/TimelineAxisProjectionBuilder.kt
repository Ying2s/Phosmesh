package com.dian.model

import java.time.LocalDate
import java.time.temporal.ChronoUnit

private sealed interface TrackBucket {
    val parsedDay: LocalDate?

    data class Events(
        val day: String,
        override val parsedDay: LocalDate?,
        val roots: List<NodeInfo>,
    ) : TrackBucket

    data class TodayOnly(val day: LocalDate) : TrackBucket {
        override val parsedDay: LocalDate = day
    }
}

private class ProjectionContext(
    val nodes: List<NodeInfo>,
    val direction: TimelineDirection,
    val resizing: Pair<String, NodeGeometry>?,
    val today: LocalDate,
    val visibleIds: Set<String>,
    val childrenByRoot: Map<String, List<NodeInfo>>,
    val points: MutableMap<String, LayoutPoint>,
    val allPoints: MutableMap<String, LayoutPoint>,
    val axialMappings: MutableMap<String, TimelineAxialMapping> = HashMap(),
) {
    fun axialCard(node: NodeInfo): AxialCard {
        val origin = allPoints.getValue(node.id)
        val geom = resizing?.takeIf { it.first == node.id }?.second ?: node.displayGeometry
        return if (direction == TimelineDirection.HORIZONTAL) {
            AxialCard(node, origin.x, origin.x + geom.width)
        } else {
            AxialCard(node, origin.y, origin.y + geom.height)
        }
    }

    fun overlapsBelt(node: NodeInfo, rootSize: NodeGeometry, belt: TrackMainBelt): Boolean {
        val origin = resizedOrigin(node, node.point, resizing)
        val size = resizing?.takeIf { it.first == node.id }?.second ?: node.displayGeometry
        val horizontal = direction == TimelineDirection.HORIZONTAL
        val low =
            if (horizontal) origin.y - rootSize.height / 2.0 else origin.x - rootSize.width / 2.0
        val span = if (horizontal) size.height else size.width
        return low < belt.high && low + span > belt.low
    }

    fun applyAxialMapping(
        roots: List<NodeInfo>,
        cards: List<AxialCard>,
        mapping: TimelineAxialMapping,
    ) {
        roots.forEach { axialMappings[it.id] = mapping }
        cards.forEach { card ->
            val old = allPoints.getValue(card.node.id)
            val axial = mapping.project(card.origin)
            val origin =
                if (direction == TimelineDirection.HORIZONTAL) old.copy(x = axial)
                else old.copy(y = axial)
            allPoints[card.node.id] = origin
            if (card.node.id in visibleIds) points[card.node.id] = origin
        }
    }
}

internal fun buildMultitrackProjection(
    nodes: List<NodeInfo>,
    tracks: List<TrackInfo>,
    direction: TimelineDirection,
    hiddenNodes: List<NodeInfo>,
    resizing: Pair<String, NodeGeometry>?,
    trackPositions: Map<String, Double>,
    today: LocalDate,
): TimelineCanvasProjection {
    val allById = TimelineClusterHelper.buildAllNodes(nodes, hiddenNodes)
    val childrenByRoot = TimelineClusterHelper.groupByClusterRoot(allById)
    val visibleIds = nodes.mapTo(HashSet(nodes.size)) { it.id }
    val points = LinkedHashMap<String, LayoutPoint>(nodes.size)
    val allPoints = LinkedHashMap<String, LayoutPoint>(allById.size)
    val mainRootsByTrack =
        nodes.filter { it.parent == null }.groupBy { it.derivedTrack ?: it.track.orEmpty() }
    val mainBelts = computeMainBelts(nodes, tracks, direction, resizing)
    val ctx =
        ProjectionContext(
            nodes = nodes,
            direction = direction,
            resizing = resizing,
            today = today,
            visibleIds = visibleIds,
            childrenByRoot = childrenByRoot,
            points = points,
            allPoints = allPoints,
        )
    val projectedTracks = LinkedHashMap<String, TrackAxisProjection>()
    val orderedTrackIds = buildList {
        tracks.forEach { add(it.id) }
        mainRootsByTrack.keys.forEach { if (it !in this) add(it) }
    }
    val trackById = tracks.associateBy { it.id }
    orderedTrackIds.forEach { trackId ->
        val pos = trackPositions[trackId] ?: trackById[trackId]?.position ?: 0.0
        val belt =
            mainBelts[trackId]
                ?: TrackMainBelt(
                    -TimelineClusterHelper.DEFAULT_TRACK_HALF_BELT,
                    TimelineClusterHelper.DEFAULT_TRACK_HALF_BELT,
                )
        val roots = mainRootsByTrack[trackId].orEmpty()
        projectedTracks[trackId] = projectSingleTrackAxis(trackId, pos, belt, roots, ctx)
    }
    nodes
        .filter { it.parent != null && it.id !in points }
        .forEach { orphan ->
            val p = resizedOrigin(orphan, orphan.point, resizing)
            points[orphan.id] = p
            allPoints[orphan.id] = p
        }
    return TimelineCanvasProjection(
        direction = direction,
        today = today,
        points = points,
        allPoints = allPoints,
        tracks = projectedTracks,
        axialMappings = ctx.axialMappings,
    )
}

internal fun computeMainBelts(
    nodes: List<NodeInfo>,
    tracks: List<TrackInfo>,
    direction: TimelineDirection,
    resizing: Pair<String, NodeGeometry>?,
): Map<String, TrackMainBelt> {
    val extents = LinkedHashMap<String, Pair<Double, Double>>(tracks.size)
    tracks.forEach { track ->
        extents[track.id] = Double.POSITIVE_INFINITY to Double.NEGATIVE_INFINITY
    }
    nodes
        .filter { it.parent == null }
        .forEach { root ->
            val trackId = root.derivedTrack ?: root.track ?: return@forEach
            val size = if (resizing?.first == root.id) resizing.second else root.displayGeometry
            val span = if (direction == TimelineDirection.HORIZONTAL) size.height else size.width
            val half = span / 2.0
            val prev = extents[trackId] ?: (Double.POSITIVE_INFINITY to Double.NEGATIVE_INFINITY)
            extents[trackId] = minOf(prev.first, -half) to maxOf(prev.second, half)
        }
    return extents.mapValues { (_, pair) ->
        if (pair.first.isInfinite()) {
            TrackMainBelt(
                -TimelineClusterHelper.DEFAULT_TRACK_HALF_BELT,
                TimelineClusterHelper.DEFAULT_TRACK_HALF_BELT,
            )
        } else {
            TrackMainBelt(pair.first, pair.second)
        }
    }
}

private fun projectSingleTrackAxis(
    trackId: String,
    trackPos: Double,
    belt: TrackMainBelt,
    roots: List<NodeInfo>,
    ctx: ProjectionContext,
): TrackAxisProjection {
    if (roots.isEmpty()) {
        val mid = TimelineTrackAxis.TODAY_ANCHOR_EXTENT / 2.0
        return TrackAxisProjection(
            trackId = trackId,
            position = trackPos,
            mainBelt = belt,
            axialStart = 0.0,
            axialEnd = TimelineTrackAxis.TODAY_ANCHOR_EXTENT,
            todayAxial = mid,
            todayCenter = axialWorldPoint(trackPos, mid, ctx.direction),
            items =
                listOf(
                    TimelineAxisItem.TodayAnchor(
                        ctx.today,
                        0.0,
                        TimelineTrackAxis.TODAY_ANCHOR_EXTENT,
                        mid,
                    )
                ),
        )
    }
    val buckets = buildTrackBuckets(roots, ctx.today)
    val state = TrackCursorState(belt)
    buckets.forEachIndexed { idx, bucket ->
        if (idx > 0) advanceAcrossBucketGap(state, bucket, ctx.today)
        placeTrackBucket(trackPos, bucket, state, ctx)
    }
    val todayAxial = state.todayAxial ?: (state.cursor / 2.0)
    val rawProjection =
        TrackAxisProjection(
            trackId = trackId,
            position = trackPos,
            mainBelt = belt,
            axialStart = 0.0,
            axialEnd = state.cursor.coerceAtLeast(TimelineTrackAxis.TODAY_ANCHOR_EXTENT),
            todayAxial = todayAxial,
            todayCenter = axialWorldPoint(trackPos, todayAxial, ctx.direction),
            items = state.items,
        )
    val cards = roots.flatMap { root ->
        listOf(ctx.axialCard(root)) + ctx.childrenByRoot[root.id].orEmpty().map(ctx::axialCard)
    }
    val (projection, mapping) =
        budgetTrackAxis(rawProjection, ctx.direction, state.occupiedCards, cards)
    if (mapping != null) ctx.applyAxialMapping(roots, cards, mapping)
    return projection
}

private class TrackCursorState(val belt: TrackMainBelt) {
    var cursor: Double = 0.0
    var prevDay: LocalDate? = null
    var prevSegment: String? = null
    var todayAxial: Double? = null
    val items: MutableList<TimelineAxisItem> = ArrayList()
    val occupiedCards: MutableList<AxialCard> = ArrayList()
}

private fun buildTrackBuckets(roots: List<NodeInfo>, today: LocalDate): List<TrackBucket> {
    val grouped = ArrayList<TrackBucket.Events>()
    var idx = 0
    while (idx < roots.size) {
        val dayStr = roots[idx].event?.day.orEmpty()
        var end = idx + 1
        while (end < roots.size && roots[end].event?.day.orEmpty() == dayStr) end++
        grouped.add(TrackBucket.Events(dayStr, parseDay(dayStr), roots.subList(idx, end)))
        idx = end
    }
    if (grouped.any { it.parsedDay == today }) return grouped

    val result = ArrayList<TrackBucket>(grouped.size + 1)
    var inserted = false
    for (bucket in grouped) {
        val day = bucket.parsedDay
        if (!inserted && day != null && day.isAfter(today)) {
            result.add(TrackBucket.TodayOnly(today))
            inserted = true
        }
        result.add(bucket)
    }
    if (!inserted) result.add(TrackBucket.TodayOnly(today))
    return result
}

private fun advanceAcrossBucketGap(
    state: TrackCursorState,
    bucket: TrackBucket,
    today: LocalDate,
) {
    val prevDay = state.prevDay
    val nextDay = bucket.parsedDay
    if (prevDay != null && nextDay != null && nextDay.isAfter(today)) {
        advanceFutureDayGap(state, prevDay, nextDay)
    } else {
        val firstSeg = (bucket as? TrackBucket.Events)?.roots?.firstOrNull()?.segment
        val segBreak =
            if (firstSeg != null && state.prevSegment != null && firstSeg != state.prevSegment) {
                TimelineLayout.SEGMENT_EXTRA_GAP
            } else {
                0.0
            }
        state.cursor += TimelineLayout.VERTICAL_GAP + segBreak
    }
}

private fun advanceFutureDayGap(
    state: TrackCursorState,
    prevDay: LocalDate,
    nextDay: LocalDate,
) {
    val emptyDays = ChronoUnit.DAYS.between(prevDay, nextDay) - 1L
    if (emptyDays <= 0L) {
        state.cursor += TimelineLayout.VERTICAL_GAP
        return
    }
    val expandedEnd =
        state.cursor +
            TimelineTrackAxis.FUTURE_GAP_EDGE_PAD * 2.0 +
            emptyDays * TimelineTrackAxis.FUTURE_DAY_STEP
    val canExpand =
        emptyDays <= TimelineTrackAxis.FUTURE_COLLAPSE_THRESHOLD_DAYS &&
            expandedEnd <= TimelineTrackAxis.MAX_TRACK_AXIAL_SPAN
    state.cursor += TimelineTrackAxis.FUTURE_GAP_EDGE_PAD
    if (canExpand) {
        for (offset in 1L..emptyDays) {
            val tickDay = prevDay.plusDays(offset)
            val start = state.cursor
            val end = start + TimelineTrackAxis.FUTURE_DAY_STEP
            state.items.add(
                TimelineAxisItem.FutureDayTick(tickDay, start, end, (start + end) / 2.0)
            )
            state.cursor = end
        }
    } else {
        val start = state.cursor
        val end = start + TimelineTrackAxis.COLLAPSED_GAP_EXTENT
        state.items.add(
            TimelineAxisItem.CollapsedFutureGap(
                startDay = prevDay.plusDays(1L),
                endDay = nextDay.minusDays(1L),
                emptyDays = emptyDays,
                start = start,
                end = end,
                center = (start + end) / 2.0,
            )
        )
        state.cursor = end
    }
    state.cursor += TimelineTrackAxis.FUTURE_GAP_EDGE_PAD
}

private fun placeTrackBucket(
    trackPos: Double,
    bucket: TrackBucket,
    state: TrackCursorState,
    ctx: ProjectionContext,
) {
    when (bucket) {
        is TrackBucket.TodayOnly -> {
            val start = state.cursor
            val end = start + TimelineTrackAxis.TODAY_ANCHOR_EXTENT
            val center = (start + end) / 2.0
            state.items.add(TimelineAxisItem.TodayAnchor(bucket.day, start, end, center))
            state.todayAxial = center
            state.cursor = end
            state.prevDay = bucket.day
            state.prevSegment = null
        }
        is TrackBucket.Events -> {
            val groupStart = state.cursor
            var firstRootAxial = groupStart
            bucket.roots.forEachIndexed { j, root ->
                if (j > 0) {
                    val segBreak =
                        if (root.segment != null && root.segment != state.prevSegment) {
                            TimelineLayout.SEGMENT_EXTRA_GAP
                        } else {
                            0.0
                        }
                    state.cursor += TimelineLayout.VERTICAL_GAP + segBreak
                }
                val centerAxial = placeCluster(root, trackPos, state, ctx)
                if (j == 0) firstRootAxial = centerAxial
                state.prevSegment = root.segment
            }
            val isToday = bucket.parsedDay == ctx.today
            state.items.add(
                TimelineAxisItem.DateGroup(
                    day = bucket.day,
                    parsedDay = bucket.parsedDay,
                    start = groupStart,
                    end = state.cursor,
                    anchor = firstRootAxial,
                    isToday = isToday,
                    occurrenceIds = bucket.roots.map { it.id },
                )
            )
            if (isToday) state.todayAxial = firstRootAxial
            state.prevDay = bucket.parsedDay
        }
    }
}

private fun placeCluster(
    root: NodeInfo,
    trackPos: Double,
    state: TrackCursorState,
    ctx: ProjectionContext,
): Double {
    val rootSize = if (ctx.resizing?.first == root.id) ctx.resizing.second else root.displayGeometry
    val descendants = ctx.childrenByRoot[root.id].orEmpty()
    val inBelt = descendants.filter { ctx.overlapsBelt(it, rootSize, state.belt) }
    val bounds = TimelineClusterHelper.clusterBounds(root, inBelt, ctx.resizing)
    val horizontal = ctx.direction == TimelineDirection.HORIZONTAL
    val rootOrigin =
        if (horizontal) {
            LayoutPoint(state.cursor - bounds.minX, trackPos - rootSize.height / 2.0)
        } else {
            LayoutPoint(trackPos - rootSize.width / 2.0, state.cursor - bounds.minY)
        }
    ctx.allPoints[root.id] = rootOrigin
    ctx.points[root.id] = rootOrigin
    descendants.forEach { desc ->
        val base = LayoutPoint(rootOrigin.x + desc.point.x, rootOrigin.y + desc.point.y)
        val finalPos = resizedOrigin(desc, base, ctx.resizing)
        ctx.allPoints[desc.id] = finalPos
        if (desc.id in ctx.visibleIds) ctx.points[desc.id] = finalPos
    }
    state.occupiedCards.add(ctx.axialCard(root))
    inBelt.mapTo(state.occupiedCards, ctx::axialCard)
    state.cursor += if (horizontal) bounds.maxX - bounds.minX else bounds.maxY - bounds.minY
    return if (horizontal) {
        rootOrigin.x + rootSize.width / 2.0
    } else {
        rootOrigin.y + rootSize.height / 2.0
    }
}

internal fun resizedOrigin(
    node: NodeInfo,
    baseOrigin: LayoutPoint,
    resizing: Pair<String, NodeGeometry>?,
): LayoutPoint {
    val old = node.displayGeometry
    val size = if (resizing?.first == node.id) resizing.second else old
    return LayoutPoint(
        baseOrigin.x + (old.width - size.width) / 2.0,
        baseOrigin.y + (old.height - size.height) / 2.0,
    )
}

private fun axialWorldPoint(
    trackPos: Double,
    axial: Double,
    direction: TimelineDirection,
): LayoutPoint =
    if (direction == TimelineDirection.HORIZONTAL) LayoutPoint(axial, trackPos)
    else LayoutPoint(trackPos, axial)

private fun parseDay(raw: String): LocalDate? =
    if (raw.isBlank()) null else runCatching { LocalDate.parse(raw) }.getOrNull()

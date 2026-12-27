package com.dian.model

import kotlin.math.abs

private const val MAX_SPAN = 1800.0
private const val MAX_CACHED_ROUTES = 256
private const val MAX_NEIGHBORS = 32
private const val CLEARANCE = 8.0
private val OFFSETS = listOf(48.0, 96.0, 144.0, 192.0, 240.0)

/** Local presentation only. Neither automatic bends nor failed attempts change the graph. */
class AssociationRoutes(
    private val shapes: Map<String, ShapeGeometry>,
    links: List<NamedLink> = emptyList(),
) {
    private val lanes = parallelLanes(links)
    private val cached = HashMap<Pair<String, LayoutEdge>, AssociationPath>()
    private val nodes by lazy(LazyThreadSafetyMode.NONE) { shapes.entries.toList() }
    private val nearby = ArrayList<Int>()
    private val index by
        lazy(LazyThreadSafetyMode.NONE) {
            SpatialGrid(nodes.size).apply {
                nodes.forEachIndexed { i, entry -> insert(i, entry.value) }
            }
        }

    fun path(
        link: NamedLink,
        controls: List<AssociationCurvePoint> = link.curvePoints,
    ): AssociationPath? {
        val cacheable = controls.isEmpty() && !link.anchors.manual
        val saved = if (cacheable) cached[link.id to link.edge] else null
        return saved
            ?: resolve(link, controls)?.also {
                if (cacheable && cached.size < MAX_CACHED_ROUTES) cached[link.id to link.edge] = it
            }
    }

    private fun resolve(link: NamedLink, controls: List<AssociationCurvePoint>): AssociationPath? {
        val from = shapes[link.edge.from]
        val to = shapes[link.edge.to]
        if (from == null || to == null) return null
        val direct = associationPath(from, to, controls, link.anchors)
        return if (direct == null || controls.isNotEmpty()) direct
        else autoPath(link, from, to, direct)
    }

    private fun autoPath(
        link: NamedLink,
        from: ShapeGeometry,
        to: ShapeGeometry,
        direct: AssociationPath,
    ): AssociationPath {
        val offset = lanes[link.id]
        val routed =
            offset?.let {
                associationPath(from, to, listOf(AssociationCurvePoint(0.5, it)), link.anchors)
                    ?.takeIf { path -> path.clearsEndpoints(from, to) }
            } ?: direct
        return if (shapes.size <= 2 || routed.length > MAX_SPAN) routed
        else detour(link, from, to, routed)
    }

    private fun detour(
        link: NamedLink,
        from: ShapeGeometry,
        to: ShapeGeometry,
        direct: AssociationPath,
    ): AssociationPath {
        val edge = link.edge
        val region = searchRegion(from.center, to.center)
        index.query(region, nearby, MAX_NEIGHBORS + 1)
        if (nearby.size > MAX_NEIGHBORS) return direct
        val obstacles = nearby.mapNotNull { i ->
            val node = nodes[i]
            node.value.takeUnless { node.key == edge.from || node.key == edge.to }
        }
        return if (obstacles.none { it.blocks(direct) }) direct
        else findBend(link, from, to, obstacles) ?: direct
    }

    private fun findBend(
        link: NamedLink,
        from: ShapeGeometry,
        to: ShapeGeometry,
        obstacles: List<ShapeGeometry>,
    ): AssociationPath? {
        // Use the same physical side when the direction is reversed.
        val sign =
            lanes[link.id]?.let { kotlin.math.sign(it) }
                ?: if (link.edge.from < link.edge.to) 1.0 else -1.0
        val attempts =
            if (link.id in lanes) OFFSETS.map { sign * it } + OFFSETS.map { -sign * it }
            else OFFSETS.flatMap { listOf(sign * it, -sign * it) }
        for (offset in attempts) {
            val control = AssociationCurvePoint(0.5, offset)
            val path = associationPath(from, to, listOf(control), link.anchors) ?: continue
            if (obstacles.none { it.blocks(path) } && path.clearsEndpoints(from, to)) return path
        }
        return null
    }

    private fun searchRegion(a: LayoutPoint, b: LayoutPoint): ShapeGeometry {
        val pad = AssociationRoutes.MARGIN
        val origin = LayoutPoint(minOf(a.x, b.x) - pad, minOf(a.y, b.y) - pad)
        return ShapeGeometry(
            origin,
            NodeGeometry(
                NodeShape.ROUNDED_RECTANGLE,
                abs(a.x - b.x) + 2 * pad,
                abs(a.y - b.y) + 2 * pad,
            ),
        )
    }

    private fun AssociationPath.clearsEndpoints(from: ShapeGeometry, to: ShapeGeometry) =
        (1 until vertices.lastIndex).none {
            from.contains(vertices[it]) || to.contains(vertices[it])
        }

    private fun ShapeGeometry.blocks(path: AssociationPath) =
        (1..path.vertices.lastIndex).any { crosses(path.vertices[it - 1], path.vertices[it]) }

    // A rounded box is its rectangular core expanded by the corner radius. Check the whole
    // segment so a crossing between two sampled vertices cannot slip through.
    private fun ShapeGeometry.crosses(a: LayoutPoint, b: LayoutPoint): Boolean {
        val r = cornerRadius()
        val gap = r + CLEARANCE
        if (dimensions.shape == NodeShape.CIRCLE) return segmentDistance(center, a, b) <= gap
        val x = dimensions.width / 2 - r
        val y = dimensions.height / 2 - r
        val dx = b.x - a.x
        val dy = b.y - a.y
        val coreCrossing =
            abs((a.x + b.x) / 2 - center.x) <= x + abs(dx) / 2 &&
                abs((a.y + b.y) / 2 - center.y) <= y + abs(dy) / 2 &&
                abs(dx * (a.y - center.y) - dy * (a.x - center.x)) <= x * abs(dy) + y * abs(dx)
        return coreCrossing ||
            contains(a, CLEARANCE) ||
            contains(b, CLEARANCE) ||
            cornersNear(a, b, r, gap)
    }

    private fun ShapeGeometry.cornersNear(
        a: LayoutPoint,
        b: LayoutPoint,
        r: Double,
        gap: Double,
    ): Boolean {
        val left = minX + r
        val right = maxX - r
        val top = minY + r
        val bottom = maxY - r
        return segmentDistance(LayoutPoint(left, top), a, b) <= gap ||
            segmentDistance(LayoutPoint(left, bottom), a, b) <= gap ||
            segmentDistance(LayoutPoint(right, top), a, b) <= gap ||
            segmentDistance(LayoutPoint(right, bottom), a, b) <= gap
    }

    companion object {
        // Includes the maximum bend and the interpolation margin.
        const val MARGIN = 288.0
    }
}

internal fun Scene.routeShapes(points: Map<String, LayoutPoint>) = buildMap {
    for (node in nodes) {
        val at = points[node.id]
        if (at != null && node.id !in unsupportedCoordinates)
            put(node.id, ShapeGeometry(at, node.displayGeometry))
    }
}

private const val LANE_BEND = 30.0
private const val MAX_LANE_BEND = 210.0
private val laneOrder = Comparator<NamedLink> { a, b -> a.id.compareTo(b.id) }

/** Pair both directions in one physical frame. Manual knots always take priority. */
internal fun parallelLanes(links: List<NamedLink>): Map<String, Double> = buildMap {
    if (links.size < 2) return@buildMap
    val groups = links.groupBy { (_, edge) ->
        if (edge.from < edge.to) edge else LayoutEdge(edge.to, edge.from)
    }
    for (pair in groups.values) {
        if (pair.size < 2) continue
        val automatic = pair.filterTo(ArrayList(pair.size)) { it.curvePoints.isEmpty() }
        automatic.sortWith(laneOrder)
        val manual = pair.firstOrNull { it.curvePoints.isNotEmpty() }
        val firstSide =
            if (
                manual != null &&
                    manual.direction() * manual.curvePoints.first().perpendicularOffset > 0.0
            )
                -1.0
            else 1.0
        for ((index, link) in automatic.withIndex()) {
            val side = if (index % 2 == 0) firstSide else -firstSide
            val distance = (LANE_BEND * (1 + index / 2)).coerceAtMost(MAX_LANE_BEND)
            put(link.id, link.direction() * side * distance)
        }
    }
}

private fun NamedLink.direction() = if (edge.from < edge.to) 1.0 else -1.0

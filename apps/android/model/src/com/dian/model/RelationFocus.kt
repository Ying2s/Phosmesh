package com.dian.model

import kotlin.math.abs
import kotlin.math.hypot

enum class FocusSide(val label: String, val arrow: String) {
    LEFT("左侧", "←"),
    RIGHT("右侧", "→"),
    TOP("上方", "↑"),
    BOTTOM("下方", "↓"),
}

data class FocusTarget(val id: String, val title: String, val shape: ShapeGeometry)

data class FocusHint(val side: FocusSide, val targets: List<FocusTarget>)

/** Only real, currently projected occurrences can supply a bearing. */
class RelationFocus(
    scene: Scene,
    val center: String,
    rows: List<RelationNeighbor>,
    points: Map<String, LayoutPoint>,
) {
    private val neighbors = rows.filter {
        it.here && it.canLocate && it.other.canvas == scene.canvas
    }
    private val titles = neighbors.associate { it.other.occurrence to it.title }
    private val targets =
        scene.nodes.mapNotNull { node ->
            val title = titles[node.id]
            val point = points[node.id]
            if (title == null || point == null || node.id in scene.unsupportedCoordinates) null
            else FocusTarget(node.id, title, ShapeGeometry(point, node.displayGeometry))
        }

    val highlighted = targets.mapTo(mutableSetOf(center)) { it.id }.toSet()
    val links =
        neighbors
            .mapTo(hashSetOf()) { it.link.id }
            .let { ids ->
                scene.relations.filter {
                    it.id in ids && it.edge.from in highlighted && it.edge.to in highlighted
                }
            }

    fun hints(min: LayoutPoint, max: LayoutPoint, compact: Boolean): List<FocusHint> {
        val width = max.x - min.x
        val height = max.y - min.y
        if (width <= 0 || height <= 0) return emptyList()
        val middle = LayoutPoint((min.x + max.x) / 2, (min.y + max.y) / 2)
        fun distance(target: FocusTarget) =
            hypot(target.shape.center.x - middle.x, target.shape.center.y - middle.y)
        val groups = mutableMapOf<FocusSide, MutableList<FocusTarget>>()
        for (target in targets) {
            val side = target.shape.outside(min, max) ?: continue
            val group = groups.getOrPut(side) { mutableListOf() }
            // Only the representative needs distance ordering while the viewport moves.
            if (group.isNotEmpty() && distance(target) < distance(group.first())) {
                group.add(group.set(0, target))
            } else group.add(target)
        }
        return groups
            .map { (side, items) ->
                FocusHint(side, items.toList())
            }
            .sortedWith(compareBy({ distance(it.targets.first()) }, FocusHint::side))
            .take(if (compact) COMPACT_LIMIT else FocusSide.entries.size)
    }

    private fun ShapeGeometry.outside(min: LayoutPoint, max: LayoutPoint): FocusSide? {
        val horizontal =
            when {
                maxX < min.x -> FocusSide.LEFT
                minX > max.x -> FocusSide.RIGHT
                else -> null
            }
        val vertical =
            when {
                maxY < min.y -> FocusSide.TOP
                minY > max.y -> FocusSide.BOTTOM
                else -> null
            }
        val x = abs(center.x - (min.x + max.x) / 2) / (max.x - min.x)
        val y = abs(center.y - (min.y + max.y) / 2) / (max.y - min.y)
        return when {
            horizontal == null -> vertical
            vertical == null || x >= y -> horizontal
            else -> vertical
        }
    }
}

private const val COMPACT_LIMIT = 2

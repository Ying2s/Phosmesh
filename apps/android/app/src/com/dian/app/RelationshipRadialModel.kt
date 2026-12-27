package com.dian.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.core.graphics.toColorInt
import com.dian.model.LinkDirection
import com.dian.model.PresetKind
import com.dian.model.RelationCursor
import com.dian.model.RelationEnd
import com.dian.model.RelationNeighbor
import com.dian.model.Scene
import com.dian.model.SharedRelationInfo
import com.dian.model.availableRelations
import com.dian.model.displayTargets
import com.dian.model.supportsSharedRelations
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal const val SECTOR_COLLAPSED_LIMIT = 8
private const val INNER_SPOKE_FRACTION = 0.62f
private const val OUTER_SPOKE_FRACTION = 0.86f
private const val STAGGER_ALT_FRACTION = 0.74f
private const val BADGE_RING_FRACTION = 0.42f
private const val OPPOSED_BLEND = 0.68f
private const val WEAK_ALPHA = 0.68f
private const val SECTOR_GAP_RAD = 0.14
private const val START_ANGLE_RAD = -PI / 2.0
private const val FULL_CIRCLE_RAD = PI * 2.0
private const val MAX_SNIPPET_CHARS = 72

internal enum class SemanticCategory(val label: String, val presetKind: PresetKind?) {
    DIRECTED("指向", PresetKind.DIRECTED),
    BIDIRECTIONAL("双向关联", PresetKind.BIDIRECTIONAL),
    SUBORDINATE("从属", PresetKind.SUBORDINATE),
    OPPOSED("对立", PresetKind.OPPOSED),
    WEAK("弱关联", PresetKind.WEAK),
    CUSTOM("自定义", PresetKind.CUSTOM),
    ORDINARY("普通关联", null),
}

internal data class RadialRelationItem(
    val key: String,
    val title: String,
    val category: SemanticCategory,
    val relationLabel: String,
    val sourceLabel: String,
    val snippet: String?,
    val outgoing: Boolean,
    val here: Boolean,
    val implicit: Boolean,
    val moduleColor: Color?,
    val targetModuleColor: Color?,
    val neighbor: RelationNeighbor?,
    val shared: SharedRelationInfo?,
    val targetModuleId: String,
    val targetOccurrenceId: String?,
    val showTargetId: String?,
)

internal data class RadialSectorCount(val category: SemanticCategory, val count: Int)

internal data class RadialSpokeSlot(
    val item: RadialRelationItem,
    val unitOffset: Offset,
    val angleRad: Double,
)

internal data class RadialSectorBadge(
    val category: SemanticCategory,
    val shownCount: Int,
    val totalCount: Int,
    val expanded: Boolean,
    val unitOffset: Offset,
)

internal data class RadialMapLayout(
    val spokes: List<RadialSpokeSlot>,
    val badges: List<RadialSectorBadge>,
)

internal fun buildRadialRelationItems(
    scene: Scene,
    cursor: RelationCursor,
    neighbors: List<RelationNeighbor>,
): List<RadialRelationItem> {
    val displayed = neighbors.map { row -> neighborToRadialItem(scene, cursor.center, row) }
    val implicit =
        if (!scene.supportsSharedRelations || cursor.hereOnly) emptyList()
        else buildImplicitItems(scene, cursor)
    return displayed + implicit
}

private fun neighborToRadialItem(
    scene: Scene,
    center: RelationEnd,
    row: RelationNeighbor,
): RadialRelationItem {
    val shared = row.link.relation?.let { scene.sharedRelations[it] }
    val preset = shared?.preset
    val category = categoryForPreset(preset?.kind)
    val relName =
        shared?.name?.takeIf { it.isNotBlank() } ?: row.link.name?.takeIf { it.isNotBlank() }
    val label = relName ?: preset?.label ?: category.label
    val otherColor = parseHexColor(scene.modules[row.other.module]?.color)
    val centerColor = parseHexColor(scene.modules[center.module]?.color)
    val subordinatedColor = if (row.outgoing) otherColor else centerColor
    return RadialRelationItem(
        key = "edge:${row.link.id}",
        title = row.title,
        category = category,
        relationLabel = label,
        sourceLabel = row.source,
        snippet = cleanSnippet(scene.previews[row.other.module]?.text),
        outgoing = row.outgoing,
        here = row.here,
        implicit = false,
        moduleColor = otherColor,
        targetModuleColor = subordinatedColor,
        neighbor = row,
        shared = shared,
        targetModuleId = row.other.module,
        targetOccurrenceId = row.other.occurrence.takeIf { row.other.canvas == scene.canvas },
        showTargetId = null,
    )
}

private fun buildImplicitItems(scene: Scene, cursor: RelationCursor): List<RadialRelationItem> {
    val center = cursor.center
    return scene
        .availableRelations(center)
        .filter { it.displays.isEmpty() }
        .mapNotNull { rel ->
            val outgoing = rel.from == center.module
            val dir = if (outgoing) LinkDirection.OUT else LinkDirection.IN
            if (cursor.direction != LinkDirection.BOTH && cursor.direction != dir) null
            else implicitToRadialItem(scene, center, rel, outgoing)
        }
}

private fun implicitToRadialItem(
    scene: Scene,
    center: RelationEnd,
    rel: SharedRelationInfo,
    outgoing: Boolean,
): RadialRelationItem {
    val otherModule = if (outgoing) rel.to else rel.from
    val title = scene.modules[otherModule]?.title?.ifBlank { "未命名点" } ?: "缺失模块"
    val category = categoryForPreset(rel.preset?.kind)
    val label = rel.name?.takeIf { it.isNotBlank() } ?: rel.preset?.label ?: category.label
    val sourceCanvas = scene.canvases.find { it.id == rel.source }?.title ?: "未展示"
    val otherColor = parseHexColor(scene.modules[otherModule]?.color)
    val centerColor = parseHexColor(scene.modules[center.module]?.color)
    val showTarget = scene.displayTargets(center, rel).firstOrNull()?.id
    return RadialRelationItem(
        key = "implicit:${rel.id}",
        title = title,
        category = category,
        relationLabel = label,
        sourceLabel = "隐性未展示 · $sourceCanvas",
        snippet = cleanSnippet(scene.previews[otherModule]?.text),
        outgoing = outgoing,
        here = false,
        implicit = true,
        moduleColor = otherColor,
        targetModuleColor = if (outgoing) otherColor else centerColor,
        neighbor = null,
        shared = rel,
        targetModuleId = otherModule,
        targetOccurrenceId = null,
        showTargetId = showTarget,
    )
}

internal fun computeRadialMapLayout(
    items: List<RadialRelationItem>,
    expandedSectors: Set<SemanticCategory>,
): RadialMapLayout {
    if (items.isEmpty()) return RadialMapLayout(emptyList(), emptyList())
    val grouped =
        SemanticCategory.entries.mapNotNull { cat ->
            val list = items.filter { it.category == cat }
            if (list.isEmpty()) null else cat to list
        }
    val visibleGroups = grouped.map { (cat, list) ->
        val expanded = cat in expandedSectors
        val shown = if (expanded) list else list.take(SECTOR_COLLAPSED_LIMIT)
        Triple(cat, shown, list.size)
    }
    val totalShown = visibleGroups.sumOf { it.second.size }.coerceAtLeast(1)
    val gapTotal = if (visibleGroups.size > 1) SECTOR_GAP_RAD * visibleGroups.size else 0.0
    val usableArc = (FULL_CIRCLE_RAD - gapTotal).coerceAtLeast(PI)
    val spokes = ArrayList<RadialSpokeSlot>(totalShown)
    val badges = ArrayList<RadialSectorBadge>(visibleGroups.size)
    var cursorAngle = START_ANGLE_RAD
    for ((cat, shown, total) in visibleGroups) {
        val span = usableArc * (shown.size.toDouble() / totalShown.toDouble())
        val midAngle = cursorAngle + span / 2.0
        badges.add(
            RadialSectorBadge(
                category = cat,
                shownCount = shown.size,
                totalCount = total,
                expanded = cat in expandedSectors,
                unitOffset = polarUnit(midAngle, BADGE_RING_FRACTION),
            )
        )
        placeSectorSpokes(shown, cursorAngle, span, visibleGroups.size == 1, spokes)
        cursorAngle += span + if (visibleGroups.size > 1) SECTOR_GAP_RAD else 0.0
    }
    return RadialMapLayout(spokes, badges)
}

private fun placeSectorSpokes(
    shown: List<RadialRelationItem>,
    startAngle: Double,
    span: Double,
    fullCircle: Boolean,
    out: MutableList<RadialSpokeSlot>,
) {
    val count = shown.size
    for ((index, item) in shown.withIndex()) {
        val angle =
            when {
                count == 1 -> startAngle + span / 2.0
                fullCircle -> startAngle + span * (index.toDouble() / count.toDouble())
                else -> startAngle + span * ((index + 0.5) / count.toDouble())
            }
        val radius =
            when {
                count <= 3 -> STAGGER_ALT_FRACTION
                index % 2 == 0 -> OUTER_SPOKE_FRACTION
                else -> INNER_SPOKE_FRACTION
            }
        out.add(RadialSpokeSlot(item, polarUnit(angle, radius), angle))
    }
}

private fun polarUnit(angleRad: Double, radius: Float): Offset =
    Offset((cos(angleRad) * radius).toFloat(), (sin(angleRad) * radius).toFloat())

private const val CUSTOM_COLOR_BLEND = 0.5f

internal fun resolveRadialCategoryColor(
    category: SemanticCategory,
    item: RadialRelationItem?,
    primary: Color,
    tertiary: Color,
    error: Color,
    outline: Color,
): Color =
    when (category) {
        SemanticCategory.SUBORDINATE -> item?.targetModuleColor ?: item?.moduleColor ?: primary
        SemanticCategory.OPPOSED -> lerp(tertiary, error, OPPOSED_BLEND)
        SemanticCategory.WEAK -> outline.copy(alpha = WEAK_ALPHA)
        SemanticCategory.BIDIRECTIONAL -> primary
        SemanticCategory.DIRECTED -> tertiary
        SemanticCategory.CUSTOM -> lerp(primary, tertiary, CUSTOM_COLOR_BLEND)
        SemanticCategory.ORDINARY -> outline
    }

private fun categoryForPreset(kind: PresetKind?): SemanticCategory =
    SemanticCategory.entries.firstOrNull { it.presetKind == kind } ?: SemanticCategory.ORDINARY

private fun parseHexColor(hex: String?): Color? = hex?.let {
    runCatching { Color(it.toColorInt()) }.getOrNull()
}

private fun cleanSnippet(raw: String?): String? {
    val line =
        raw?.lineSequence()
            ?.map { it.trim() }
            ?.firstOrNull { it.isNotEmpty() && !it.startsWith("![") && !it.startsWith("<!--") }
            ?: return null
    return if (line.length <= MAX_SNIPPET_CHARS) line else line.take(MAX_SNIPPET_CHARS) + "…"
}

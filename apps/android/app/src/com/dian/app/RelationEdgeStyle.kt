package com.dian.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.core.graphics.toColorInt
import com.dian.model.AssociationDisplay
import com.dian.model.AssociationPath
import com.dian.model.CanvasHit
import com.dian.model.CanvasInteraction
import com.dian.model.HitKind
import com.dian.model.LayoutEdge
import com.dian.model.LayoutPoint
import com.dian.model.PresetKind
import com.dian.model.Scene
import com.dian.model.associationDisplays
import com.dian.model.associationGroups

private const val ORDINARY_DASH = 8f
private const val ORDINARY_GAP = 5f
private const val OPPOSED_DASH = 10f
private const val OPPOSED_GAP = 6f
private const val WEAK_DOT = 2.5f
private const val WEAK_GAP = 5.5f
private const val WEAK_ALPHA = 0.68f
private const val COLLAPSED_SECONDARY_ALPHA = 0.28f
private const val OPPOSED_ERROR_BLEND = 0.68f
private const val SUBORDINATE_RING_OFFSET = 0.14
private const val SUBORDINATE_RING_RADIUS = 3.6f
private const val BIDIR_FORWARD_POS = 0.68
private const val BIDIR_REVERSE_POS = 0.32
private const val SINGLE_ARROW_POS = 0.58
private const val OPPOSED_TICK_HALF = 4.8f
private const val OPPOSED_TICK_SPAN = 2.2f
private const val SELECTED_WIDTH_BOOST = 1.28f
private const val SUBORDINATE_WIDTH_SCALE = 0.92f
private const val MIN_ARROW_REVEAL = 0.6

internal class RelationSceneCache(
    val displays: Map<String, AssociationDisplay>,
    val groups: List<List<AssociationDisplay>>,
    val occurrenceColors: Map<String, Color>,
)

@Composable
internal fun rememberRelationSceneCache(scene: Scene): RelationSceneCache {
    val displays = remember(scene.relations, scene.sharedRelations) { scene.associationDisplays() }
    val groups = remember(scene.relations, scene.sharedRelations) { scene.associationGroups() }
    val occurrenceColors =
        remember(scene.nodes, scene.modules) {
            buildMap {
                for (node in scene.nodes) {
                    val hex = scene.modules[node.module]?.color ?: continue
                    runCatching { Color(hex.toColorInt()) }.getOrNull()?.let { put(node.id, it) }
                }
            }
        }
    return remember(displays, groups, occurrenceColors) {
        RelationSceneCache(displays, groups, occurrenceColors)
    }
}

internal data class RelationVisualSpec(
    val color: Color,
    val widthMultiplier: Float,
    val dash: PathEffect?,
    val presetKind: PresetKind?,
)

internal fun resolveRelationVisualSpec(
    display: AssociationDisplay?,
    edge: LayoutEdge,
    selected: Boolean,
    secondaryCollapsed: Boolean,
    scale: Float,
    baseColor: Color,
    errorColor: Color,
    occurrenceColors: Map<String, Color>,
): RelationVisualSpec {
    val kind = display?.shared?.preset?.kind
    val rawColor =
        resolvePresetStrokeColor(kind, edge, selected, baseColor, errorColor, occurrenceColors)
    val finalColor =
        if (!selected && secondaryCollapsed) {
            rawColor.copy(alpha = rawColor.alpha * COLLAPSED_SECONDARY_ALPHA)
        } else rawColor
    val widthMult =
        when {
            selected -> SELECTED_WIDTH_BOOST
            kind == PresetKind.SUBORDINATE -> SUBORDINATE_WIDTH_SCALE
            else -> 1f
        }
    return RelationVisualSpec(finalColor, widthMult, resolvePresetDash(kind, scale), kind)
}

private fun resolvePresetStrokeColor(
    kind: PresetKind?,
    edge: LayoutEdge,
    selected: Boolean,
    baseColor: Color,
    errorColor: Color,
    occurrenceColors: Map<String, Color>,
): Color =
    when {
        selected -> errorColor
        kind == PresetKind.SUBORDINATE ->
            occurrenceColors[edge.to] ?: occurrenceColors[edge.from] ?: baseColor
        kind == PresetKind.OPPOSED -> lerp(baseColor, errorColor, OPPOSED_ERROR_BLEND)
        kind == PresetKind.WEAK -> baseColor.copy(alpha = baseColor.alpha * WEAK_ALPHA)
        else -> baseColor
    }

private fun resolvePresetDash(kind: PresetKind?, scale: Float): PathEffect? =
    when (kind) {
        PresetKind.DIRECTED,
        PresetKind.BIDIRECTIONAL,
        PresetKind.SUBORDINATE,
        PresetKind.CUSTOM -> null
        PresetKind.OPPOSED ->
            PathEffect.dashPathEffect(floatArrayOf(OPPOSED_DASH * scale, OPPOSED_GAP * scale))
        PresetKind.WEAK ->
            PathEffect.dashPathEffect(floatArrayOf(WEAK_DOT * scale, WEAK_GAP * scale))
        null -> PathEffect.dashPathEffect(floatArrayOf(ORDINARY_DASH * scale, ORDINARY_GAP * scale))
    }

internal class MarkerDrawContext(
    val path: AssociationPath,
    val progress: Double,
    val scale: Float,
    val width: Float,
    val color: Color,
    val project: (LayoutPoint) -> Offset,
    val drawArrowHead: DrawScope.(Offset, Offset, Color, Float, Float) -> Unit,
)

internal fun DrawScope.drawSemanticMarkers(
    path: AssociationPath,
    progress: Double,
    scale: Float,
    width: Float,
    spec: RelationVisualSpec,
    project: (LayoutPoint) -> Offset,
    drawArrowHead: DrawScope.(Offset, Offset, Color, Float, Float) -> Unit,
) {
    if (progress <= MIN_ARROW_REVEAL || path.length * progress * scale <= 1.0) return
    val ctx = MarkerDrawContext(path, progress, scale, width, spec.color, project, drawArrowHead)
    when (spec.presetKind) {
        PresetKind.BIDIRECTIONAL -> {
            drawSampledArrow(ctx, progress * BIDIR_FORWARD_POS, reverse = false)
            drawSampledArrow(ctx, progress * BIDIR_REVERSE_POS, reverse = true)
        }
        PresetKind.SUBORDINATE -> {
            drawSubordinateOriginRing(ctx)
            drawSampledArrow(ctx, progress * SINGLE_ARROW_POS, reverse = false)
        }
        PresetKind.OPPOSED -> {
            drawOpposedMarker(ctx, progress * SINGLE_ARROW_POS)
            drawSampledArrow(ctx, progress * BIDIR_FORWARD_POS, reverse = false)
        }
        else -> drawSampledArrow(ctx, progress * SINGLE_ARROW_POS, reverse = false)
    }
}

private fun DrawScope.drawSubordinateOriginRing(ctx: MarkerDrawContext) {
    val sample = ctx.path.sample(ctx.progress * SUBORDINATE_RING_OFFSET) ?: return
    drawCircle(
        color = ctx.color,
        radius = SUBORDINATE_RING_RADIUS * ctx.scale,
        center = ctx.project(sample.point),
        style = Stroke(width = ctx.width),
    )
}

private fun DrawScope.drawSampledArrow(
    ctx: MarkerDrawContext,
    fraction: Double,
    reverse: Boolean,
) {
    val sample = ctx.path.sample(fraction) ?: return
    val dir =
        if (reverse) Offset(-sample.direction.x.toFloat(), -sample.direction.y.toFloat())
        else Offset(sample.direction.x.toFloat(), sample.direction.y.toFloat())
    val drawArrow = ctx.drawArrowHead
    drawArrow(ctx.project(sample.point), dir, ctx.color, ctx.width, ctx.scale)
}

private fun DrawScope.drawOpposedMarker(ctx: MarkerDrawContext, fraction: Double) {
    val sample = ctx.path.sample(fraction) ?: return
    val center = ctx.project(sample.point)
    val normal =
        Offset(-sample.direction.y.toFloat(), sample.direction.x.toFloat()) *
            (OPPOSED_TICK_HALF * ctx.scale)
    val tangent =
        Offset(sample.direction.x.toFloat(), sample.direction.y.toFloat()) *
            (OPPOSED_TICK_SPAN * ctx.scale)
    drawLine(
        ctx.color,
        center - tangent - normal,
        center - tangent + normal,
        ctx.width,
        cap = StrokeCap.Round,
    )
    drawLine(
        ctx.color,
        center + tangent - normal,
        center + tangent + normal,
        ctx.width,
        cap = StrokeCap.Round,
    )
}

internal fun isRelationHighlighted(
    interaction: CanvasInteraction,
    edge: LayoutEdge,
    edgeId: String,
): Boolean {
    val box = interaction.boxSelection
    val inBox = box != null && edge.from in box && edge.to in box
    return inBox ||
        matchesRelationHit(interaction.edge, edge, edgeId) ||
        interaction.candidates.any { matchesRelationHit(it, edge, edgeId) }
}

private fun matchesRelationHit(hit: CanvasHit?, edge: LayoutEdge, edgeId: String): Boolean {
    if (hit == null || hit.kind != HitKind.RELATION) return false
    return hit.from == edge.from && hit.to == edge.to && hit.relation == edgeId
}

package com.dian.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.dian.model.RelationEnd
import kotlin.math.min
import kotlin.math.roundToInt

private const val LABEL_START = 0.38f
private const val BADGE_START = 0.64f

private const val SELECT_MS = 180
private const val GLOW_MS = 420
private const val GLOW_ALPHA = 0.24f
private const val HUB_ALPHA = 0.12f
private const val GRID_STEP_DP = 24f
private const val GRID_DOT_ALPHA = 0.16f
private const val INNER_RING_FRACTION = 0.34f
private const val RING_ALPHA = 0.55f
private const val RING_DASH_DP = 5f
private const val DIMMED_SPOKE_ALPHA = 0.20f
private const val ACTIVE_SPOKE_ALPHA = 0.90f
private const val NORMAL_SPOKE_ALPHA = 0.65f
private const val DIMMED_NODE_ALPHA = 0.32f
private const val BADGE_NORMAL_ALPHA = 0.92f
private const val BADGE_DIM_ALPHA = 0.45f
private const val BADGE_BORDER_ALPHA = 0.45f
private const val ARROW_FRACTION = 0.54f
private const val BIDIR_FWD_FRACTION = 0.62f
private const val BIDIR_REV_FRACTION = 0.38f
private const val ARROW_HEAD_DP = 7f
private const val ARROW_HALF_DP = 3.6f
private const val MIN_SPOKE_ARROW_DP = 24f
private const val RADIUS_MARGIN_FACTOR = 0.44f
private const val FLOAT_CARD_Z = 4f
private const val ZOOM_PILL_Z = 3f
private const val SELECTED_NODE_Z = 2.6f
private const val CENTER_HUB_Z = 2f
private const val NORMAL_NODE_Z = 1.8f
private const val BADGE_Z = 1.2f
private val NODE_DOT_SIZE = 12.dp
private val SELECTED_DOT_SIZE = 15.dp
private val CENTER_HUB_CORNER = 16.dp
private val NODE_LABEL_MAX_W = 112.dp
private val CENTER_MAX_W = 156.dp

internal class RadialMapActions(
    val onToggleSector: (SemanticCategory) -> Unit,
    val onSwitchCenter: (RadialRelationItem) -> Unit,
    val onLocate: ((RadialRelationItem) -> Unit)?,
    val onShowImplicit: ((RadialRelationItem) -> Unit)?,
    val onOpenDocument: ((RadialRelationItem) -> Unit)?,
)

@Composable
internal fun RelationshipRadialMap(
    center: RelationEnd,
    centerTitle: String,
    centerCanvasTitle: String,
    centerColor: Color?,
    layout: RadialMapLayout,
    actions: RadialMapActions,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val reduced = remember(context) { isReducedMotionEnabled(context) }
    val scope = key(center) { rememberCoroutineScope() }
    val camera = remember(center, reduced) { StarCamera(reduced) }
    var selectedKey by remember(center, layout) { mutableStateOf<String?>(null) }
    val selectedItem =
        remember(selectedKey, layout) {
            layout.spokes.firstOrNull { it.item.key == selectedKey }?.item
        }
    BoxWithConstraints(
        modifier
            .clipToBounds()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .pointerInput(camera, layout) { detectTapGestures { selectedKey = null } }
            .pointerInput(camera, layout) {
                detectTransformGestures { centroid, panChange, zoomChange, _ ->
                    val midpoint = Offset(size.width / 2f, size.height / 2f)
                    camera.transform(centroid - midpoint, panChange, zoomChange)
                }
            }
    ) {
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        val target = Offset(wPx / 2f, hPx / 2f) + camera.pan
        val radius = min(wPx, hPx) * RADIUS_MARGIN_FACTOR * camera.zoom
        val flight = rememberStarFlight(center, layout, selectedKey, target, radius, reduced)
        val hub = flight.frame.hub
        RadialBackdropAndSpokes(flight, reduced)
        RadialSectorBadgesLayer(flight, actions.onToggleSector)
        RadialCenterHub(hub, centerTitle, centerCanvasTitle, centerColor) { selectedKey = null }
        RadialSpokeNodesLayer(
            flight = flight,
            onSelect = { item -> selectedKey = if (selectedKey == item.key) null else item.key },
            onDoubleTap = { item ->
                flight.frame.focusKey = item.key
                actions.onSwitchCenter(item)
            },
        )
        selectedItem?.let { item ->
            RadialInspectionCard(
                item = item,
                actions = actions,
                onDismiss = { selectedKey = null },
                modifier = Modifier.align(Alignment.TopEnd).padding(12.dp).zIndex(FLOAT_CARD_Z),
            )
        }
        RadialZoomPill(
            zoom = camera.zoom,
            onZoomOut = { camera.step(scope, 1f / RADIAL_ZOOM_STEP) },
            onZoomIn = { camera.step(scope, RADIAL_ZOOM_STEP) },
            onReset = { camera.step(scope) },
            modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp).zIndex(ZOOM_PILL_Z),
        )
    }
}

@Composable
private fun RadialBackdropAndSpokes(flight: StarFlight, reduced: Boolean) {
    val colors = MaterialTheme.colorScheme
    val frame = flight.frame
    val hub = frame.hub
    val baseRadius = frame.radius
    val selectedKey = frame.selected
    val pulse = remember(frame.center, selectedKey, reduced) { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(pulse) {
        if (selectedKey != null && !reduced) pulse.animateTo(1f, tween(GLOW_MS))
    }
    Canvas(Modifier.fillMaxSize()) {
        drawMinimalDotGrid(colors.outlineVariant.copy(alpha = GRID_DOT_ALPHA))
        drawPreviousStars(flight, colors.primary)
        drawSoftLight(hub, colors.primary, baseRadius * INNER_RING_FRACTION, HUB_ALPHA)
        val dashPx = RING_DASH_DP.dp.toPx()
        val ringDash = PathEffect.dashPathEffect(floatArrayOf(dashPx, dashPx))
        drawCircle(
            color = colors.outlineVariant.copy(alpha = RING_ALPHA),
            radius = baseRadius * INNER_RING_FRACTION,
            center = hub,
            style = Stroke(width = 1.dp.toPx(), pathEffect = ringDash),
        )
        for (slot in frame.layout.spokes) {
            val dest = hub + slot.unitOffset * baseRadius
            val isSelected = selectedKey == slot.item.key
            val alpha =
                when {
                    selectedKey == null -> NORMAL_SPOKE_ALPHA
                    isSelected -> ACTIVE_SPOKE_ALPHA
                    else -> DIMMED_SPOKE_ALPHA
                }
            val baseColor =
                resolveRadialCategoryColor(
                    slot.item.category,
                    slot.item,
                    colors.primary,
                    colors.tertiary,
                    colors.error,
                    colors.outline,
                )
            drawRadialSpoke(hub, dest, slot.item, baseColor.copy(alpha = alpha), isSelected)
            if (isSelected) drawSelectionLight(hub, dest, baseColor, pulse.value, slot.item)
        }
    }
}

private fun DrawScope.drawSoftLight(center: Offset, tint: Color, radius: Float, opacity: Float) {
    if (radius <= 0f) return
    val brush =
        Brush.radialGradient(
            listOf(tint.copy(alpha = opacity), tint.copy(alpha = 0f)),
            center,
            radius,
        )
    drawCircle(brush, radius, center)
}

private fun DrawScope.drawSelectionLight(
    hub: Offset,
    dest: Offset,
    color: Color,
    progress: Float,
    item: RadialRelationItem,
) {
    drawSoftLight(dest, color, 24.dp.toPx(), GLOW_ALPHA)
    if (progress < 1f) {
        val fraction = if (item.outgoing) progress else 1f - progress
        val spot = hub + (dest - hub) * fraction
        drawSoftLight(spot, color, 12.dp.toPx(), GLOW_ALPHA)
        drawCircle(color, 3.dp.toPx(), spot)
    }
}

private fun DrawScope.drawMinimalDotGrid(dotColor: Color) {
    val step = GRID_STEP_DP.dp.toPx()
    val r = 1.dp.toPx()
    var x = step / 2f
    while (x < size.width) {
        var y = step / 2f
        while (y < size.height) {
            drawCircle(dotColor, r, Offset(x, y))
            y += step
        }
        x += step
    }
}

private fun DrawScope.drawRadialSpoke(
    hub: Offset,
    dest: Offset,
    item: RadialRelationItem,
    color: Color,
    highlighted: Boolean,
) {
    val width = if (highlighted) 2.2.dp.toPx() else 1.4.dp.toPx()
    val dash =
        when {
            item.implicit -> PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 5.dp.toPx()))
            item.category == SemanticCategory.OPPOSED ->
                PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 5.dp.toPx()))
            item.category == SemanticCategory.WEAK ->
                PathEffect.dashPathEffect(floatArrayOf(2.5.dp.toPx(), 4.5.dp.toPx()))
            else -> null
        }
    drawLine(color, hub, dest, strokeWidth = width, cap = StrokeCap.Round, pathEffect = dash)
    val delta = dest - hub
    val dist = delta.getDistance()
    if (dist <= MIN_SPOKE_ARROW_DP.dp.toPx()) return
    val unit = delta / dist
    if (item.category == SemanticCategory.BIDIRECTIONAL) {
        drawSpokeChevron(hub + delta * BIDIR_FWD_FRACTION, unit, color, width)
        drawSpokeChevron(hub + delta * BIDIR_REV_FRACTION, -unit, color, width)
    } else {
        val dir = if (item.outgoing) unit else -unit
        drawSpokeChevron(hub + delta * ARROW_FRACTION, dir, color, width)
    }
}

private fun DrawScope.drawSpokeChevron(tip: Offset, dir: Offset, color: Color, width: Float) {
    val head = ARROW_HEAD_DP.dp.toPx()
    val half = ARROW_HALF_DP.dp.toPx()
    val normal = Offset(-dir.y, dir.x)
    val base = tip - dir * head
    drawLine(color, tip, base + normal * half, width, cap = StrokeCap.Round)
    drawLine(color, tip, base - normal * half, width, cap = StrokeCap.Round)
}

@Composable
private fun RadialCenterHub(
    hub: Offset,
    title: String,
    canvasTitle: String,
    moduleColor: Color?,
    onTap: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var measured by remember { mutableStateOf(IntSize.Zero) }
    val borderTint = moduleColor ?: colors.primary
    Surface(
        onClick = onTap,
        shape = RoundedCornerShape(CENTER_HUB_CORNER),
        color = colors.surface,
        border = BorderStroke(1.5.dp, borderTint),
        shadowElevation = 3.dp,
        modifier =
            Modifier.zIndex(CENTER_HUB_Z)
                .widthIn(max = CENTER_MAX_W)
                .onSizeChanged { measured = it }
                .offset {
                    IntOffset(
                        (hub.x - measured.width / 2f).roundToInt(),
                        (hub.y - measured.height / 2f).roundToInt(),
                    )
                }
                .semantics { contentDescription = "中心模块 · $title" },
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = canvasTitle,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun RadialSectorBadgesLayer(
    flight: StarFlight,
    onToggleSector: (SemanticCategory) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val opacity = flight.revealAfter(BADGE_START)
    for (badge in flight.frame.layout.badges) {
        val pos = flight.frame.hub + badge.unitOffset * flight.frame.radius
        var measured by remember(badge.category) { mutableStateOf(IntSize.Zero) }
        val accent =
            resolveRadialCategoryColor(
                badge.category,
                null,
                colors.primary,
                colors.tertiary,
                colors.error,
                colors.outline,
            )
        val hasMore = badge.totalCount > SECTOR_COLLAPSED_LIMIT
        val countText =
            if (hasMore && !badge.expanded) "${badge.shownCount}/${badge.totalCount} +"
            else "${badge.totalCount}"
        val bgAlpha = if (flight.frame.selected == null) BADGE_NORMAL_ALPHA else BADGE_DIM_ALPHA
        Surface(
            onClick = { if (hasMore) onToggleSector(badge.category) },
            enabled = hasMore && opacity > 0f,
            shape = CircleShape,
            color = colors.surface.copy(alpha = bgAlpha),
            border = BorderStroke(1.dp, accent.copy(alpha = BADGE_BORDER_ALPHA)),
            modifier =
                Modifier.zIndex(BADGE_Z)
                    .alpha(opacity)
                    .onSizeChanged { measured = it }
                    .offset {
                        IntOffset(
                            (pos.x - measured.width / 2f).roundToInt(),
                            (pos.y - measured.height / 2f).roundToInt(),
                        )
                    },
        ) {
            Text(
                text = "${badge.category.label} $countText",
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun RadialSpokeNodesLayer(
    flight: StarFlight,
    onSelect: (RadialRelationItem) -> Unit,
    onDoubleTap: (RadialRelationItem) -> Unit,
) {
    val frame = flight.frame
    val selectedKey = frame.selected
    for (slot in frame.layout.spokes) {
        key(slot.item.key) {
            RadialSpokeNodeItem(
                pos = frame.hub + slot.unitOffset * frame.radius,
                labelAlpha = flight.revealAfter(LABEL_START),
                item = slot.item,
                isSelected = selectedKey == slot.item.key,
                dimmed = selectedKey != null && selectedKey != slot.item.key,
                onSelect = onSelect,
                onDoubleTap = onDoubleTap,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RadialSpokeNodeItem(
    pos: Offset,
    labelAlpha: Float,
    item: RadialRelationItem,
    isSelected: Boolean,
    dimmed: Boolean,
    onSelect: (RadialRelationItem) -> Unit,
    onDoubleTap: (RadialRelationItem) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var measured by remember(item.key) { mutableStateOf(IntSize.Zero) }
    val alpha by
        animateFloatAsState(
            if (dimmed) DIMMED_NODE_ALPHA else 1f,
            tween(SELECT_MS),
            label = "star-focus",
        )
    val dotTint =
        item.moduleColor
            ?: resolveRadialCategoryColor(
                item.category,
                item,
                colors.primary,
                colors.tertiary,
                colors.error,
                colors.outline,
            )
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            Modifier.zIndex(if (isSelected) SELECTED_NODE_Z else NORMAL_NODE_Z)
                .widthIn(max = NODE_LABEL_MAX_W)
                .onSizeChanged { measured = it }
                .offset {
                    IntOffset(
                        (pos.x - measured.width / 2f).roundToInt(),
                        (pos.y - (if (isSelected) SELECTED_DOT_SIZE else NODE_DOT_SIZE).toPx() / 2f)
                            .roundToInt(),
                    )
                }
                .combinedClickable(
                    onClick = { onSelect(item) },
                    onDoubleClick = { if (!item.implicit) onDoubleTap(item) },
                ),
    ) {
        val dotSize = if (isSelected) SELECTED_DOT_SIZE else NODE_DOT_SIZE
        val dotMod =
            if (item.implicit) Modifier.border(1.8.dp, dotTint.copy(alpha = alpha), CircleShape)
            else Modifier.background(dotTint.copy(alpha = alpha), CircleShape)
        Box(Modifier.size(dotSize).then(dotMod))
        Text(
            text = item.title,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            color = colors.onSurface.copy(alpha = alpha * labelAlpha),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 3.dp),
        )
    }
}

package com.dian.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.dian.model.Scene
import com.dian.model.SelectedAssociation
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.displayGeometry
import com.dian.model.selectedAssociation
import kotlin.math.hypot
import kotlin.math.roundToInt

private val ACTION_BTN_SIZE = 36.dp
private val ACTION_ICON_SIZE = 18.dp
private const val DISABLED_ICON_ALPHA = 0.38f
private const val SWIRL_START_SCALE = 0.76f
private const val SWIRL_START_DEG = -10f
private const val SWIRL_OFFSET_DP = 14f
private const val SAFE_SIDE_MARGIN_DP = 12f
private const val SAFE_TOP_MARGIN_DP = 72f
private const val SAFE_BOTTOM_MARGIN_DP = 96f
private const val LINE_CAPSULE_OFFSET_DP = 52f
private const val BOX_CAPSULE_GAP_DP = 28f
private const val HALF_FACTOR = 0.5f

@Composable
internal fun ToolbarIconAction(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    val resolvedTint = if (enabled) tint else tint.copy(alpha = DISABLED_ICON_ALPHA)
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = Color.Transparent,
        modifier = Modifier.size(ACTION_BTN_SIZE).semantics { contentDescription = label },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = resolvedTint,
                modifier = Modifier.size(ACTION_ICON_SIZE),
            )
        }
    }
}

@Composable
internal fun BoxScope.ContextualFloatingCapsuleHost(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    viewport: BoardViewport,
) {
    val placement =
        LocalThemePaletteController.current?.contextPlacement
            ?: ContextToolbarPlacement.NEAR_SELECTION
    if (screen.activeTool != null || screen.viewing) return
    val association = screen.selectedAssociation()
    val hasBoxSelection = screen.interaction.boxSelection != null
    if (association == null && !hasBoxSelection) return
    val isPlacementActive = screen.interaction.placement != null
    when {
        placement == ContextToolbarPlacement.TOP -> Unit
        placement == ContextToolbarPlacement.BOTTOM || isPlacementActive ->
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .padding(bottom = SAFE_BOTTOM_MARGIN_DP.dp, start = 12.dp, end = 12.dp)
            ) {
                SwirlInCapsule(key = association?.hit?.relation ?: "box") {
                    if (association != null) AssociationToolbar(association, screen, controller)
                    else DeleteToolControls(screen, controller)
                }
            }
        else ->
            NearSelectionCapsule(
                screen = screen,
                controller = controller,
                viewport = viewport,
                association = association,
            )
    }
}

@Composable
private fun BoxScope.NearSelectionCapsule(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    viewport: BoardViewport,
    association: SelectedAssociation?,
) {
    val density = LocalDensity.current.density
    val anchor = resolveNearSelectionAnchor(screen, viewport, association, density)
    if (anchor == null) {
        Box(Modifier.align(Alignment.TopCenter).padding(top = SAFE_TOP_MARGIN_DP.dp)) {
            SwirlInCapsule(key = association?.hit?.relation ?: "box-empty") {
                if (association != null) AssociationToolbar(association, screen, controller)
                else DeleteToolControls(screen, controller)
            }
        }
        return
    }
    var capsuleSize by remember { mutableStateOf(IntSize.Zero) }
    val clamped = clampCapsulePosition(anchor, capsuleSize, viewport.size, density)
    Box(
        Modifier.align(Alignment.TopStart)
            .onSizeChanged { capsuleSize = it }
            .offset { IntOffset(clamped.x.roundToInt(), clamped.y.roundToInt()) }
    ) {
        SwirlInCapsule(key = association?.hit?.relation ?: "box-near") {
            if (association != null) AssociationToolbar(association, screen, controller)
            else DeleteToolControls(screen, controller)
        }
    }
}

@Composable
private fun SwirlInCapsule(key: String, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val reduced = remember(context) { isReducedMotionEnabled(context) }
    val progress = remember(key) { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(key, reduced) {
        if (!reduced) {
            progress.animateTo(
                targetValue = 1f,
                animationSpec =
                    spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
            )
        }
    }
    val p = progress.value
    val slidePx = with(LocalDensity.current) { SWIRL_OFFSET_DP.dp.toPx() } * (1f - p)
    Box(
        Modifier.graphicsLayer {
            val scale = SWIRL_START_SCALE + (1f - SWIRL_START_SCALE) * p
            scaleX = scale
            scaleY = scale
            alpha = p.coerceIn(0f, 1f)
            rotationZ = SWIRL_START_DEG * (1f - p)
            translationY = slidePx
        }
    ) {
        content()
    }
}

private fun resolveNearSelectionAnchor(
    screen: WorkspaceScreen,
    viewport: BoardViewport,
    association: SelectedAssociation?,
    density: Float,
): Offset? {
    val scene = screen.scene ?: return null
    return if (association != null) {
        resolveLineSelectionAnchor(scene, viewport, association, density)
    } else {
        resolveBoxSelectionAnchor(
            scene,
            screen.interaction.boxSelection.orEmpty(),
            viewport,
            density,
        )
    }
}

private fun resolveLineSelectionAnchor(
    scene: Scene,
    viewport: BoardViewport,
    association: SelectedAssociation,
    density: Float,
): Offset? {
    val fromNode = scene.nodes.find { it.id == association.hit.from }
    val toNode = scene.nodes.find { it.id == association.hit.to }
    if (fromNode == null || toNode == null) return null
    val fromGeom = fromNode.displayGeometry
    val toGeom = toNode.displayGeometry
    val p1 =
        viewport.project(
            com.dian.model.LayoutPoint(
                fromNode.point.x + fromGeom.width * HALF_FACTOR,
                fromNode.point.y + fromGeom.height * HALF_FACTOR,
            )
        )
    val p2 =
        viewport.project(
            com.dian.model.LayoutPoint(
                toNode.point.x + toGeom.width * HALF_FACTOR,
                toNode.point.y + toGeom.height * HALF_FACTOR,
            )
        )
    val mid = (p1 + p2) * HALF_FACTOR
    val dx = p2.x - p1.x
    val dy = p2.y - p1.y
    val len = hypot(dx, dy)
    val normal =
        if (len > 1f) {
            val upNormal = Offset(-dy / len, dx / len)
            if (upNormal.y <= 0f) upNormal else -upNormal
        } else Offset(0f, -1f)
    return mid + normal * (LINE_CAPSULE_OFFSET_DP * density)
}

private fun resolveBoxSelectionAnchor(
    scene: Scene,
    selected: Set<String>,
    viewport: BoardViewport,
    density: Float,
): Offset? {
    val gapPx = BOX_CAPSULE_GAP_DP * density
    val explicitEnd = viewport.selectionEndAnchor
    val nodes = if (selected.isEmpty()) emptyList() else scene.nodes.filter { it.id in selected }
    return when {
        selected.isEmpty() -> null
        explicitEnd != null -> Offset(explicitEnd.x, explicitEnd.y + gapPx)
        nodes.isEmpty() -> null
        else -> {
            val scale = viewport.density * viewport.zoom
            var minX = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            for (node in nodes) {
                val topLeft = viewport.project(node.point)
                val w = node.displayGeometry.width.toFloat() * scale
                val h = node.displayGeometry.height.toFloat() * scale
                minX = minOf(minX, topLeft.x)
                maxX = maxOf(maxX, topLeft.x + w)
                maxY = maxOf(maxY, topLeft.y + h)
            }
            Offset((minX + maxX) * HALF_FACTOR, maxY + gapPx)
        }
    }
}

private fun clampCapsulePosition(
    centerAnchor: Offset,
    capsuleSize: IntSize,
    boardSize: IntSize,
    density: Float,
): Offset {
    val sidePad = SAFE_SIDE_MARGIN_DP * density
    val topPad = SAFE_TOP_MARGIN_DP * density
    val bottomPad = SAFE_BOTTOM_MARGIN_DP * density
    val rawLeft = centerAnchor.x - capsuleSize.width * HALF_FACTOR
    val rawTop = centerAnchor.y - capsuleSize.height * HALF_FACTOR
    if (boardSize.width <= 0 || boardSize.height <= 0) {
        return Offset(rawLeft.coerceAtLeast(sidePad), rawTop.coerceAtLeast(topPad))
    }
    val maxLeft = (boardSize.width - capsuleSize.width - sidePad).coerceAtLeast(sidePad)
    val maxTop = (boardSize.height - capsuleSize.height - bottomPad).coerceAtLeast(topPad)
    return Offset(rawLeft.coerceIn(sidePad, maxLeft), rawTop.coerceIn(topPad, maxTop))
}

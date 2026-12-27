package com.dian.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableChipColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.core.graphics.toColorInt
import com.dian.model.CanvasTool
import com.dian.model.LayoutPoint
import com.dian.model.NodeGeometry
import com.dian.model.NodeShape
import com.dian.model.ShapeGeometry
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen

private const val PULSE_MAX_SPREAD_DP = 14f
private const val PULSE_STROKE_DP = 2.5f
private const val PULSE_MAX_ALPHA = 0.65f
private const val DEBRIS_RADIUS_DECAY = 0.4f
private const val SECONDS_PER_MILLI = 0.42f
private const val GHOST_END_SCALE = 0.25f
private const val GHOST_MAX_ALPHA = 0.72f
private const val CAPSULE_CORNER_PERCENT = 50
private val NODE_CARD_CORNER_DP = 24.dp
private const val QUICK_DRAWER_ENTER_MS = 180
private const val QUICK_DRAWER_EXIT_MS = 150
private const val QUICK_DRAWER_SLIDE_DIVISOR = 3

internal fun Modifier.jumpPulseEffect(accentColor: Color, motion: NodeMotionState): Modifier =
    if (motion.hasPulse)
        drawWithContent {
            drawContent()
            val p = motion.pulse?.coerceIn(0f, 1f) ?: return@drawWithContent
            val alpha = ((1f - p) * PULSE_MAX_ALPHA).coerceIn(0f, 1f)
            val spread = PULSE_MAX_SPREAD_DP * density * p
            val stroke = PULSE_STROKE_DP * density
            drawRoundRect(
                color = accentColor.copy(alpha = alpha),
                topLeft = Offset(-spread, -spread),
                size = Size(size.width + spread * 2f, size.height + spread * 2f),
                cornerRadius = CornerRadius(spread + stroke, spread + stroke),
                style = Stroke(width = stroke),
            )
        }
    else this

@Composable
internal fun CanvasDebrisOverlay(viewport: BoardViewport) {
    val extras = LocalCanvasMotion.current.extras
    val bursts = extras.debrisBursts
    val ghosts = extras.collapseGhosts
    val hasEffects by
        remember(extras) {
            derivedStateOf(structuralEqualityPolicy()) {
                bursts.isNotEmpty() || ghosts.isNotEmpty()
            }
        }
    if (!hasEffects) return
    Canvas(Modifier.fillMaxSize()) {
        val scale = viewport.density * viewport.zoom
        ghosts.forEach { ghost ->
            val shape = ghost.shape
            val w = shape.dimensions.width.toFloat() * scale
            val h = shape.dimensions.height.toFloat() * scale
            val corner = minOf(w, h) / 2f
            val radius =
                if (shape.dimensions.shape == NodeShape.ROUNDED_RECTANGLE)
                    minOf(corner, NODE_CARD_CORNER_DP.value * scale)
                else corner
            drawRoundRect(
                color = ghost.snap.color.copy(alpha = (1f - ghost.progress) * GHOST_MAX_ALPHA),
                topLeft = viewport.project(shape.origin),
                size = Size(w, h),
                cornerRadius = CornerRadius(radius),
            )
        }
        bursts.forEach { burst ->
            val p = burst.progress.coerceIn(0f, 1f)
            val alpha = (1f - p).coerceIn(0f, 1f)
            burst.particles.forEach { particle ->
                val wx = particle.startWorldX + particle.velocityWorldX * p * SECONDS_PER_MILLI
                val wy = particle.startWorldY + particle.velocityWorldY * p * SECONDS_PER_MILLI
                val center = viewport.project(LayoutPoint(wx.toDouble(), wy.toDouble()))
                drawCircle(
                    color = particle.color.copy(alpha = alpha),
                    radius = particle.radiusDp * scale * (1f - p * DEBRIS_RADIUS_DECAY),
                    center = center,
                )
            }
        }
    }
}

internal val CollapseGhost.shape: ShapeGeometry
    get() {
        val center =
            LayoutPoint(
                snap.center.x + (toCenter.x - snap.center.x) * progress,
                snap.center.y + (toCenter.y - snap.center.y) * progress,
            )
        return centeredNodeShape(
            center,
            snap.dimensions,
            lerp(1f, GHOST_END_SCALE, progress).toDouble(),
        )
    }

internal fun centeredNodeShape(
    center: LayoutPoint,
    dimensions: NodeGeometry,
    scale: Double,
): ShapeGeometry {
    val width = dimensions.width * scale
    val height = dimensions.height * scale
    return ShapeGeometry(
        LayoutPoint(center.x - width / 2.0, center.y - height / 2.0),
        dimensions.copy(width = width, height = height),
    )
}

internal fun armNodeToolMotion(
    motion: CanvasMotionCoordinator,
    screen: WorkspaceScreen,
    nodeId: String,
    snapFirst: Boolean = false,
) {
    if (snapFirst) {
        motion.cancelPopIn(nodeId)
        motion.extras.snapPositionMotions()
    }
    val scene = screen.scene ?: return
    when (screen.activeTool) {
        CanvasTool.CHILD -> motion.extras.armChildCreation(scene, nodeId)
        CanvasTool.COLLAPSE -> motion.extras.armToggleCollapse(scene, nodeId)
        CanvasTool.LINK ->
            if (screen.interaction.linkStart != null && screen.interaction.linkStart != nodeId) {
                motion.extras.armEdgeLink(scene)
            }
        CanvasTool.DELETE -> motion.extras.armRecycleDeletion(scene)
        else -> Unit
    }
}

internal fun resolveNodeAppearance(
    hex: String?,
    fallbackTint: Color,
    nodeShape: NodeShape,
): Pair<Color, Shape> {
    val tint =
        hex?.let { runCatching { Color(it.toColorInt()) }.getOrDefault(fallbackTint) }
            ?: fallbackTint
    val shape =
        when (nodeShape) {
            NodeShape.CIRCLE -> CircleShape
            NodeShape.CAPSULE -> RoundedCornerShape(CAPSULE_CORNER_PERCENT)
            NodeShape.ROUNDED_RECTANGLE -> RoundedCornerShape(NODE_CARD_CORNER_DP)
        }
    return tint to shape
}

@Composable
internal fun animatedToolChipColors(selected: Boolean): SelectableChipColors {
    val container by
        animateColorAsState(
            targetValue =
                if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
            label = "toolChipBg",
        )
    val content by
        animateColorAsState(
            targetValue =
                if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurfaceVariant,
            label = "toolChipFg",
        )
    return FilterChipDefaults.filterChipColors(
        containerColor = container,
        selectedContainerColor = container,
        labelColor = content,
        selectedLabelColor = content,
        iconColor = content,
        selectedLeadingIconColor = content,
    )
}

internal fun isSceneBlocked(screen: WorkspaceScreen): Boolean =
    screen.error != null ||
        screen.creationFailure != null ||
        screen.review != null ||
        screen.recycleOverlay

internal fun triggerCanvasToday(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    motion: CanvasMotionCoordinator,
    dialog: (DialogRequest) -> Unit,
) {
    triggerTodayEntry(
        controller = controller,
        onDirectCreate = { targetCanvas ->
            screen.scene
                ?.takeIf { it.canvas == targetCanvas }
                ?.let { motion.armStandaloneCreation(it, highlightCreated = true) }
        },
        dialog = dialog,
    )
}

internal fun boardMotionGestureHooks(
    motion: CanvasMotionCoordinator,
    latestScreen: () -> WorkspaceScreen,
    onNodeSelected: (String) -> Unit,
    onCancelFocus: () -> Unit,
): BoardGestureHooks =
    BoardGestureHooks(
        onNodeSelected = onNodeSelected,
        onCancelFocus = {
            onCancelFocus()
            motion.extras.snapPositionMotions()
        },
        onArmStandaloneCreation = {
            latestScreen().scene?.let { motion.armStandaloneCreation(it, fromPointQueue = true) }
        },
        onArmDoubleTapCollapse = { nodeId ->
            latestScreen().scene?.let { motion.extras.armToggleCollapse(it, nodeId) }
        },
        onArmNodeTool = { nodeId -> armNodeToolMotion(motion, latestScreen(), nodeId) },
    )

@Composable
internal fun BoxScope.CanvasQuickDetailsOverlay(
    showQuickDetails: Boolean,
    wide: Boolean,
    shortLandscape: Boolean,
    maxQuickHeight: Dp,
    tabletMaxWidth: Dp,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
    onBottomMeasured: (LayoutCoordinates) -> Unit,
    onRequestAppointmentToggle: (com.dian.model.NodeInfo, String) -> Unit,
) {
    var exitingScreen by remember { mutableStateOf<WorkspaceScreen?>(null) }
    val showQuick = showQuickDetails && screen.selectedNode != null
    if (showQuick) exitingScreen = screen
    val drawerTransition = remember { MutableTransitionState(showQuick) }
    drawerTransition.targetState = showQuick
    LaunchedEffect(drawerTransition.currentState, drawerTransition.isIdle) {
        if (!drawerTransition.currentState && drawerTransition.isIdle) exitingScreen = null
    }
    AnimatedVisibility(
        visibleState = drawerTransition,
        modifier =
            Modifier.align(if (wide) Alignment.BottomEnd else Alignment.BottomCenter)
                .then(if (!showQuick) Modifier.clearAndSetSemantics {} else Modifier),
        enter =
            slideInVertically(tween(QUICK_DRAWER_ENTER_MS)) { it / QUICK_DRAWER_SLIDE_DIVISOR } +
                fadeIn(tween(QUICK_DRAWER_ENTER_MS)),
        exit =
            slideOutVertically(tween(QUICK_DRAWER_EXIT_MS)) { it / QUICK_DRAWER_SLIDE_DIVISOR } +
                fadeOut(tween(QUICK_DRAWER_EXIT_MS)),
    ) {
        exitingScreen?.let { activeScreen ->
            Box(
                Modifier.onGloballyPositioned { if (showQuick) onBottomMeasured(it) }
                    .padding(if (shortLandscape) AppSpace.small else AppSpace.medium)
                    .then(
                        if (wide) Modifier.widthIn(max = tabletMaxWidth)
                        else Modifier.fillMaxWidth()
                    )
            ) {
                NodeQuickDetails(
                    activeScreen,
                    controller,
                    maxHeight = maxQuickHeight,
                    dialog = dialog,
                    onRequestAppointmentToggle = onRequestAppointmentToggle,
                )
            }
        }
    }
}

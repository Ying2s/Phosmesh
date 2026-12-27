package com.dian.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.IntSize
import com.dian.model.CanvasTool
import com.dian.model.LayoutPoint
import com.dian.model.ShapeGeometry
import com.dian.model.WorkspaceScreen
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope

private const val FOCUS_DEADZONE_FRACTION = 0.20f
private const val MIN_UNOBSTRUCTED_PX = 1f

internal val SELECTION_FOCUS_TOOLS: Set<CanvasTool?> =
    setOf(null, CanvasTool.BROWSE, CanvasTool.RESIZE)

internal data class BoardGestureHooks(
    val onNodeSelected: (String) -> Unit = {},
    val onCancelFocus: () -> Unit = {},
    val onArmStandaloneCreation: () -> Unit = {},
    val onArmDoubleTapCollapse: (String) -> Unit = {},
    val onArmNodeTool: (String) -> Unit = {},
    val onOpenPaperExcerpt: (WorkspaceScreen, String) -> Boolean = { _, _ -> false },
    val onOpenTrackDetail: (String) -> Unit = {},
)

internal class SelectionFocusRequest(
    val id: Long,
    val workspaceId: String,
    val canvasId: String,
    val nodeId: String,
)

internal class CanvasChromeBounds {
    var rootCoords: LayoutCoordinates? = null
    var boardSize: IntSize = IntSize.Zero
    var topChromeBottomPx: Float = 0f
    var bottomOverlayTopPx: Float = 0f
    var bottomOverlayLeftPx: Float = 0f
    var verticalRulerRightPx: Float = 0f
    var horizontalRulerTopPx: Float = 0f
    var rightEdgeReservePx: Float = 0f
    var wideInspector: Boolean = false
    var showQuickDetails: Boolean = false
    var rulerCollapsed: Boolean = false
    var horizontalRulerVisible: Boolean = false
    var verticalRulerVisible: Boolean = false

    fun measureLocalBounds(coords: LayoutCoordinates): Rect? {
        val root = rootCoords
        return if (root != null && root.isAttached && coords.isAttached) {
            val topLeft = root.localPositionOf(coords, Offset.Zero)
            Rect(
                topLeft.x,
                topLeft.y,
                topLeft.x + coords.size.width.toFloat(),
                topLeft.y + coords.size.height.toFloat(),
            )
        } else null
    }
}

internal fun canTriggerSelectionFocus(screen: WorkspaceScreen): Boolean =
    !screen.busy &&
        !screen.reconciliationBlocked &&
        !screen.recycleOverlay &&
        screen.review == null &&
        screen.editor == null &&
        screen.interaction.boxSelection == null &&
        screen.activeTool in SELECTION_FOCUS_TOOLS

internal fun computeUnobstructedRect(bounds: CanvasChromeBounds): Rect? {
    val width = bounds.boardSize.width.toFloat()
    val height = bounds.boardSize.height.toFloat()
    if (width <= 0f || height <= 0f) return null
    val left =
        if (bounds.verticalRulerVisible && !bounds.rulerCollapsed) {
            bounds.verticalRulerRightPx.coerceAtLeast(0f)
        } else 0f
    val top = bounds.topChromeBottomPx.coerceAtLeast(0f)
    val right = computeRightBound(bounds, width)
    val bottom = computeBottomBound(bounds, height)
    return Rect(left, top, right, bottom).takeIf {
        it.width > MIN_UNOBSTRUCTED_PX && it.height > MIN_UNOBSTRUCTED_PX
    }
}

private fun computeRightBound(bounds: CanvasChromeBounds, width: Float): Float {
    val inspectorStopsRight =
        bounds.wideInspector && bounds.showQuickDetails && bounds.bottomOverlayLeftPx > 0f
    return if (inspectorStopsRight) minOf(width, bounds.bottomOverlayLeftPx)
    else (width - bounds.rightEdgeReservePx).coerceAtLeast(0f)
}

private fun computeBottomBound(bounds: CanvasChromeBounds, height: Float): Float {
    var bottom = height
    val bottomOverlayApplies = !bounds.wideInspector || !bounds.showQuickDetails
    if (bounds.bottomOverlayTopPx > 0f && bottomOverlayApplies) {
        bottom = minOf(bottom, bounds.bottomOverlayTopPx)
    }
    val horizontalRulerActive = bounds.horizontalRulerVisible && !bounds.rulerCollapsed
    if (horizontalRulerActive && bounds.horizontalRulerTopPx > 0f) {
        bottom = minOf(bottom, bounds.horizontalRulerTopPx)
    }
    return bottom
}

internal fun shouldSkipSelectionFocus(nodeRect: Rect, unobstructed: Rect): Boolean {
    val nodeCenter = nodeRect.center
    val targetCenter = unobstructed.center
    val withinDeadzone =
        abs(nodeCenter.x - targetCenter.x) <= unobstructed.width * FOCUS_DEADZONE_FRACTION &&
            abs(nodeCenter.y - targetCenter.y) <= unobstructed.height * FOCUS_DEADZONE_FRACTION
    val fitsUnobstructed =
        nodeRect.width <= unobstructed.width && nodeRect.height <= unobstructed.height
    val notOccluded =
        if (fitsUnobstructed) {
            nodeRect.left >= unobstructed.left &&
                nodeRect.right <= unobstructed.right &&
                nodeRect.top >= unobstructed.top &&
                nodeRect.bottom <= unobstructed.bottom
        } else {
            unobstructed.contains(nodeCenter)
        }
    return withinDeadzone && notOccluded
}

internal class SelectionFocusHost(
    val viewport: BoardViewport,
    val chromeBounds: CanvasChromeBounds,
    val onClear: () -> Unit,
)

@Composable
internal fun SelectionFocusEffect(
    request: SelectionFocusRequest?,
    screen: WorkspaceScreen,
    points: Map<String, LayoutPoint>,
    host: SelectionFocusHost,
) {
    val scope = rememberCoroutineScope()
    val latestScreen by rememberUpdatedState(screen)
    val latestPoints by rememberUpdatedState(points)
    val scene = screen.scene
    // Stop motion on the outgoing board without cancelling a new cross-canvas location.
    DisposableEffect(host.viewport) {
        onDispose { host.viewport.cancelSmoothFocus() }
    }
    LaunchedEffect(scene?.workspace, scene?.canvas) {
        host.onClear()
    }
    LaunchedEffect(request?.id) {
        val target = request ?: return@LaunchedEffect
        withFrameNanos {}
        withFrameNanos {}
        applySelectionFocus(target, latestScreen, latestPoints, host, scope)
        host.onClear()
    }
}

private fun applySelectionFocus(
    target: SelectionFocusRequest,
    screen: WorkspaceScreen,
    points: Map<String, LayoutPoint>,
    host: SelectionFocusHost,
    scope: CoroutineScope,
) {
    val scene = screen.scene ?: return
    val validTarget =
        scene.workspace == target.workspaceId &&
            scene.canvas == target.canvasId &&
            screen.selectedNode == target.nodeId &&
            target.nodeId !in scene.unsupportedCoordinates &&
            canTriggerSelectionFocus(screen)
    val node = if (validTarget) scene.nodes.find { it.id == target.nodeId } else null
    val point = node?.let { points[it.id] }
    val unobstructed = if (point != null) computeUnobstructedRect(host.chromeBounds) else null
    if (node != null && point != null && unobstructed != null) {
        val topLeft = host.viewport.project(point)
        val widthPx = (node.dimensions.width * host.viewport.density * host.viewport.zoom).toFloat()
        val heightPx =
            (node.dimensions.height * host.viewport.density * host.viewport.zoom).toFloat()
        val nodeRect = Rect(topLeft.x, topLeft.y, topLeft.x + widthPx, topLeft.y + heightPx)
        if (!shouldSkipSelectionFocus(nodeRect, unobstructed)) {
            val center = ShapeGeometry(point, node.dimensions).center
            host.viewport.animateFocusTo(center, scope, unobstructed.center)
        }
    }
}

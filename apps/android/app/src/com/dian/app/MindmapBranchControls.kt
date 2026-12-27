package com.dian.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.dian.model.CanvasGestureBinding
import com.dian.model.CanvasTool
import com.dian.model.GesturePhase
import com.dian.model.LayoutPoint
import com.dian.model.NodeInfo
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.canvasDoubleTapNode
import com.dian.model.isMindmap
import kotlin.math.roundToInt

private val BRANCH_TOUCH_SIZE = 48.dp
private val BRANCH_EDGE_GAP = 15.dp
private val BRANCH_BADGE_SIZE = 24.dp
private val BRANCH_ICON_SIZE = 17.dp

@Composable
internal fun MindmapBranchControls(
    screen: WorkspaceScreen,
    viewport: BoardViewport,
    points: Map<String, LayoutPoint>,
    controller: WorkspaceController,
) {
    val scene = screen.scene ?: return
    val motion = LocalCanvasMotion.current
    val enabled = screen.branchToggleEnabled()
    screen.mindmapBranchNodes().forEach { node ->
        if ((motion.extras.activeNodeMotions[node.id]?.alpha ?: 1f) < 1f) return@forEach
        key(node.id) {
            val title = scene.modules[node.module]?.title ?: node.module
            val label = if (node.collapsed) "展开分支 · $title" else "收起分支 · $title"
            val bounds = viewport.branchControlBounds(node, points.getValue(node.id))
            MindmapBranchControl(bounds, label, node.collapsed, enabled) {
                toggleMindmapBranch(screen, controller, node.id, viewport) {
                    viewport.cancelSmoothFocus()
                    motion.extras.snapPositionMotions()
                    motion.extras.armToggleCollapse(scene, node.id, points)
                }
            }
        }
    }
}

@Composable
private fun MindmapBranchControl(
    bounds: Rect,
    label: String,
    collapsed: Boolean,
    enabled: Boolean,
    toggle: () -> Boolean,
) {
    val colors = MaterialTheme.colorScheme
    // Touch uses the board recognizer. The semantic action gives assistive tech the same command.
    Box(
        modifier =
            Modifier.zIndex(2f)
                .offset { IntOffset(bounds.left.roundToInt(), bounds.top.roundToInt()) }
                .size(BRANCH_TOUCH_SIZE)
                .semantics {
                    contentDescription = label
                    role = Role.Button
                    if (enabled) onClick(action = toggle) else disabled()
                },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier.size(BRANCH_BADGE_SIZE)
                    .background(colors.secondaryContainer, CircleShape)
                    .border(1.dp, colors.outlineVariant, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (collapsed) AppIcons.ChevronRight else AppIcons.ChevronDown,
                contentDescription = null,
                modifier = Modifier.size(BRANCH_ICON_SIZE),
                tint = colors.onSecondaryContainer,
            )
        }
    }
}

internal fun WorkspaceScreen.mindmapBranchNodes(): List<NodeInfo> {
    val browsing =
        (activeTool == null || activeTool == CanvasTool.BROWSE) && interaction.boxSelection == null
    val scene = scene?.takeIf { !viewing && browsing && it.isMindmap } ?: return emptyList()
    val parents = scene.nodes.mapNotNullTo(HashSet()) { it.parent }
    return scene.nodes.filter {
        it.id !in scene.unsupportedCoordinates && (it.id in parents || it.hiddenDescendants > 0)
    }
}

internal fun BoardViewport.branchControlBounds(node: NodeInfo, point: LayoutPoint): Rect {
    val half = BRANCH_TOUCH_SIZE.value * density / 2f
    val gap = BRANCH_EDGE_GAP.value * density
    val left = project(LayoutPoint(point.x, point.y + node.dimensions.height / 2))
    val right = left.x + (node.dimensions.width * density * zoom).toFloat()
    val x =
        when {
            right + gap + half <= size.width -> right + gap
            left.x - gap - half >= 0 -> left.x - gap
            else -> right - gap
        }
    return Rect(x - half, left.y - half, x + half, left.y + half)
}

internal fun BoardViewport.branchControlAt(
    screen: WorkspaceScreen,
    points: Map<String, LayoutPoint>,
    position: Offset,
    overCanvasTarget: Boolean,
): String? {
    val radius = BRANCH_BADGE_SIZE.value * density / 2f
    var nearest: String? = null
    var bestDistance = Float.POSITIVE_INFINITY
    for (node in screen.mindmapBranchNodes().asReversed()) {
        val bounds = branchControlBounds(node, points.getValue(node.id))
        if (!bounds.contains(position)) continue
        val distance = (position - bounds.center).getDistance()
        // The extra touch area can use blank space without hiding nearby canvas targets.
        if (distance < bestDistance && (!overCanvasTarget || distance <= radius)) {
            nearest = node.id
            bestDistance = distance
        }
    }
    return nearest
}

internal fun toggleMindmapBranch(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    nodeId: String,
    viewport: BoardViewport,
    arm: () -> Unit,
): Boolean {
    val scene = screen.scene ?: return false
    val current = controller.state.value
    val binding = CanvasGestureBinding(scene, screen.interaction.epoch, screen.activeTool)
    val accepted = binding.accepts(current, GesturePhase.TAP) && current.branchToggleEnabled()
    if (accepted) {
        controller.canvasDoubleTapNode(nodeId, viewport::revealedInView)
        if (
            controller.state.value.interaction.branch == null &&
                !controller.state.value.interaction.branchBlocked
        )
            arm()
    }
    return accepted
}

private fun WorkspaceScreen.branchToggleEnabled(): Boolean =
    !busy && !dirty && !reconciliationBlocked && !isSceneBlocked(this)

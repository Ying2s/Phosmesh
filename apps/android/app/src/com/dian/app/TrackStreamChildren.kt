package com.dian.app

import android.graphics.Color as AndroidColor
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import com.dian.model.NodeInfo
import com.dian.model.ScheduleStatus

internal const val MAX_CHILD_TREE_DEPTH = 3
private const val CHILD_COLLAPSED_LINES = 3
private const val CHILD_EXPANDED_LINES = 32
private const val BRANCH_LINE_ALPHA = 0.62f
private const val BRANCH_PILL_BG_ALPHA = 0.12f
private const val BRANCH_PILL_BORDER_ALPHA = 0.34f
private const val CHILD_CARD_BORDER_ALPHA = 0.56f
private val CHILD_ACCENT_DOT_SIZE = 7.dp
private const val BRANCH_STROKE_DP = 2f
private const val BRANCH_INDENT_DP = 18
private const val BRANCH_ELBOW_Y_DP = 20
private const val DEPTH_LEVEL_2 = 2
private val DEPTH2_ACCENT_LIGHT = Color(0xFFC88A2B)
private val DEPTH2_ACCENT_DARK = Color(0xFFE6B45B)
private val DEPTH3_ACCENT_LIGHT = Color(0xFF4F8A70)
private val DEPTH3_ACCENT_DARK = Color(0xFF7CCBA6)
private const val HSV_COMPONENT_COUNT = 3
private const val DARK_MIN_LUMINANCE = 0.24f
private const val DARK_MIN_VALUE = 0.84f
private const val DARK_MAX_SATURATION = 0.72f
private const val LIGHT_MAX_LUMINANCE = 0.56f
private const val LIGHT_MAX_VALUE = 0.58f
private const val LIGHT_MIN_SATURATION = 0.45f
private const val LIGHT_SAT_THRESHOLD = 0.08f

internal class TrackStreamCardCallbacks(
    val onToggleBodyExpand: (String) -> Unit,
    val onToggleChildrenExpand: (String) -> Unit,
    val onQuickEdit: (NodeInfo) -> Unit,
    val onOpenFullEditor: (NodeInfo) -> Unit,
    val onFocusInCanvas: (String) -> Unit,
    val onRequestAppointmentToggle: (NodeInfo, String) -> Unit,
)

internal class TrackTreeRenderContext(
    val scene: com.dian.model.Scene,
    val childrenByParent: Map<String, List<NodeInfo>>,
    val expandedBodies: Set<String>,
    val expandedBranches: Set<String>,
    val trackAccent: Color,
    val callbacks: TrackStreamCardCallbacks,
)

@Composable
internal fun TrackChildBranchTogglePill(
    childCount: Int,
    expanded: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    val label = if (expanded) "收起 $childCount 个子节点 ▴" else "↳ $childCount 个子节点 ▾"
    Surface(
        onClick = {
            feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
            onClick()
        },
        shape = CircleShape,
        color = accent.copy(alpha = BRANCH_PILL_BG_ALPHA),
        border = BorderStroke(1.dp, accent.copy(alpha = BRANCH_PILL_BORDER_ALPHA)),
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            color = accent,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
internal fun TrackChildTreeBranch(
    children: List<NodeInfo>,
    depth: Int,
    ctx: TrackTreeRenderContext,
    dark: Boolean,
) {
    val branchColor = branchDepthColor(depth, ctx.trackAccent, dark).copy(alpha = BRANCH_LINE_ALPHA)
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = AppSpace.tiny),
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        children.forEachIndexed { idx, child ->
            val isLast = idx == children.lastIndex
            TreeBranchNodeRow(child, depth, isLast, branchColor, ctx, dark)
        }
    }
}

@Composable
private fun TreeBranchNodeRow(
    child: NodeInfo,
    depth: Int,
    isLast: Boolean,
    branchColor: Color,
    ctx: TrackTreeRenderContext,
    dark: Boolean,
) {
    val nestedChildren = ctx.childrenByParent[child.id].orEmpty()
    val branchOpen = child.id in ctx.expandedBranches
    Box(
        modifier =
            Modifier.fillMaxWidth()
                .drawBehind {
                    val strokePx = BRANCH_STROKE_DP.dp.toPx()
                    val trunkX = (BRANCH_INDENT_DP / 2f).dp.toPx()
                    val elbowY = BRANCH_ELBOW_Y_DP.dp.toPx().coerceAtMost(size.height / 2f)
                    val endY = if (isLast) elbowY else size.height
                    drawLine(
                        color = branchColor,
                        start = Offset(trunkX, 0f),
                        end = Offset(trunkX, endY),
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = branchColor,
                        start = Offset(trunkX, elbowY),
                        end = Offset(BRANCH_INDENT_DP.dp.toPx(), elbowY),
                        strokeWidth = strokePx,
                        cap = StrokeCap.Round,
                    )
                }
                .padding(start = BRANCH_INDENT_DP.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().animateContentSize(),
            verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        ) {
            TrackChildEntryCard(child, nestedChildren, depth, branchOpen, branchColor, ctx)
            if (branchOpen && nestedChildren.isNotEmpty() && depth < MAX_CHILD_TREE_DEPTH) {
                TrackChildTreeBranch(nestedChildren, depth + 1, ctx, dark)
            }
        }
    }
}

@Composable
private fun TrackChildEntryCard(
    child: NodeInfo,
    nestedChildren: List<NodeInfo>,
    depth: Int,
    branchOpen: Boolean,
    branchColor: Color,
    ctx: TrackTreeRenderContext,
) {
    val module = ctx.scene.modules[child.module]
    val title = module?.title?.trim().orEmpty().ifBlank { "未命名子节点" }
    val preview = ctx.scene.previews[child.module]
    val bodyExpanded = child.id in ctx.expandedBodies
    val surfaceColor = MaterialTheme.colorScheme.surfaceContainerLow
    val childAccent =
        resolveReadableNodeAccent(
            module?.color,
            branchColor.copy(alpha = 1f),
            isSystemInDarkTheme(),
        )
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    Surface(
        modifier =
            Modifier.fillMaxWidth().clickable {
                feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
                ctx.callbacks.onToggleBodyExpand(child.id)
            },
        shape = MaterialTheme.shapes.medium,
        color = surfaceColor,
        border = BorderStroke(1.dp, childAccent.copy(alpha = CHILD_CARD_BORDER_ALPHA)),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ChildCardHeader(child, title, childAccent, ctx.callbacks)
            TrackEntryBodySection(
                spec =
                    TrackEntryBodySpec(
                        node = child,
                        title = title,
                        preview = preview,
                        expanded = bodyExpanded,
                        surfaceColor = surfaceColor,
                        collapsedLines = CHILD_COLLAPSED_LINES,
                        expandedLines = CHILD_EXPANDED_LINES,
                    ),
                onOpenFullEditor = { ctx.callbacks.onOpenFullEditor(child) },
            )
            ChildCardFooter(child, nestedChildren, depth, branchOpen, branchColor, ctx.callbacks)
        }
    }
}

@Composable
private fun ChildCardHeader(
    child: NodeInfo,
    title: String,
    accent: Color,
    callbacks: TrackStreamCardCallbacks,
) {
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(CHILD_ACCENT_DOT_SIZE).background(accent, CircleShape))
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        child.schedule
            ?.takeIf { it != ScheduleStatus.NORMAL }
            ?.let { status ->
                Surface(
                    onClick = { callbacks.onRequestAppointmentToggle(child, title) },
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = scheduleShortLabel(status),
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        Surface(
            onClick = {
                feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
                callbacks.onQuickEdit(child)
            },
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Text(
                text = "编辑",
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun ChildCardFooter(
    child: NodeInfo,
    nestedChildren: List<NodeInfo>,
    depth: Int,
    branchOpen: Boolean,
    branchColor: Color,
    callbacks: TrackStreamCardCallbacks,
) {
    if (nestedChildren.isEmpty()) return
    if (depth < MAX_CHILD_TREE_DEPTH) {
        TrackChildBranchTogglePill(
            childCount = nestedChildren.size,
            expanded = branchOpen,
            accent = branchColor.copy(alpha = 1f),
            onClick = { callbacks.onToggleChildrenExpand(child.id) },
        )
    } else {
        val feedback = LocalRulerFeedback.current
        val view = LocalView.current
        Surface(
            onClick = {
                feedback.pulseFeedback(view, HapticStyle.LIGHT_TICK)
                callbacks.onFocusInCanvas(child.id)
            },
            shape = CircleShape,
            color = MaterialTheme.colorScheme.secondaryContainer,
        ) {
            Text(
                text = "↳ 还有 ${nestedChildren.size} 个更深子节点 · 画布查看 ↗",
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

private fun branchDepthColor(depth: Int, trackAccent: Color, dark: Boolean): Color =
    when (depth) {
        1 -> trackAccent
        DEPTH_LEVEL_2 -> if (dark) DEPTH2_ACCENT_DARK else DEPTH2_ACCENT_LIGHT
        else -> if (dark) DEPTH3_ACCENT_DARK else DEPTH3_ACCENT_LIGHT
    }

internal fun scheduleShortLabel(status: ScheduleStatus): String =
    when (status) {
        ScheduleStatus.TODO_INCOMPLETE -> "待办"
        ScheduleStatus.TODO_COMPLETE -> "已完成"
        ScheduleStatus.APPOINTMENT_INCOMPLETE -> "约定"
        ScheduleStatus.APPOINTMENT_COMPLETE -> "已赴约"
        ScheduleStatus.NORMAL -> ""
    }

internal fun resolveReadableNodeAccent(rawHex: String?, fallback: Color, dark: Boolean): Color {
    val parsedArgb = rawHex?.let { runCatching { it.toColorInt() }.getOrNull() } ?: return fallback
    val rawColor = Color(parsedArgb)
    val lum = rawColor.luminance()
    val hsv = FloatArray(HSV_COMPONENT_COUNT)
    AndroidColor.colorToHSV(parsedArgb, hsv)
    return when {
        dark && lum < DARK_MIN_LUMINANCE -> {
            hsv[1] = hsv[1].coerceAtMost(DARK_MAX_SATURATION)
            hsv[2] = hsv[2].coerceAtLeast(DARK_MIN_VALUE)
            Color(AndroidColor.HSVToColor(hsv))
        }
        !dark && lum > LIGHT_MAX_LUMINANCE -> {
            if (hsv[1] > LIGHT_SAT_THRESHOLD) {
                hsv[1] = hsv[1].coerceAtLeast(LIGHT_MIN_SATURATION)
            }
            hsv[2] = hsv[2].coerceAtMost(LIGHT_MAX_VALUE)
            Color(AndroidColor.HSVToColor(hsv))
        }
        else -> rawColor
    }
}

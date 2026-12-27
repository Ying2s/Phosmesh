package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.dian.model.AssociationDisplay
import com.dian.model.CanvasTool
import com.dian.model.LayoutEdge
import com.dian.model.PresetKind
import kotlin.math.roundToInt

private const val LABEL_ZOOM_THRESHOLD = 0.75f
private const val OVERLAY_Z_INDEX = 1.6f
private const val EXPANDED_Z_INDEX = 2.8f
private const val PILL_ALPHA = 0.94f
private const val EXPANDED_SURFACE_ALPHA = 0.97f
private const val BORDER_ALPHA = 0.55f
private const val SELECTED_ROW_ALPHA = 0.55f
private const val ACCENT_OPPOSED_BLEND = 0.68f
private const val ACCENT_WEAK_ALPHA = 0.68f
private val PILL_MAX_WIDTH = 168.dp
private val SELECTED_PILL_MAX_WIDTH = 260.dp
private val STACK_LIST_HEIGHT = 184.dp
private val STACK_MAX_WIDTH = 220.dp
private val EXPANDED_CORNER = 12.dp
private val DOT_SIZE = 6.dp

@Composable
internal fun CollapsedRelationGroupPill(
    anchor: Offset,
    primary: AssociationDisplay,
    extraCount: Int,
    selected: Boolean,
    env: LabelOverlayEnv,
) {
    val showLabel = selected || env.viewport.zoom >= LABEL_ZOOM_THRESHOLD
    val labelText = primary.label?.takeIf { showLabel }
    if (labelText == null && extraCount <= 0) return
    val colors = MaterialTheme.colorScheme
    val accent = presetAccentColor(primary, env.cache, colors.tertiary, colors.error)
    var measured by remember { mutableStateOf(IntSize.Zero) }
    val edge = primary.link.edge
    Surface(
        modifier =
            Modifier.zIndex(if (selected) EXPANDED_Z_INDEX else OVERLAY_Z_INDEX)
                .onSizeChanged { measured = it }
                .offset { anchor.cardPosition(measured, env, edge) }
                .blockBoardTouch(),
        shape = CircleShape,
        color = colors.surface.copy(alpha = PILL_ALPHA),
        border =
            BorderStroke(
                if (selected) 1.5.dp else 1.dp,
                if (selected) colors.error else accent.copy(alpha = BORDER_ALPHA),
            ),
        shadowElevation = if (selected) 3.dp else 1.dp,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        ) {
            if (labelText != null) {
                CollapsedPrimaryLabel(
                    labelText = labelText,
                    accent = accent,
                    selected = selected,
                    onClick = { env.controller.selectRelationDisplay(primary) },
                    onLongClick = {
                        if (extraCount > 0) env.transientExpanded[edge] = true
                        else env.controller.selectRelationDisplay(primary)
                    },
                )
            }
            if (extraCount > 0) {
                val badge = if (labelText == null) "关联 +$extraCount" else "+$extraCount"
                CollapsedExtraBadge(badge, extraCount + 1) { env.transientExpanded[edge] = true }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CollapsedPrimaryLabel(
    labelText: String,
    accent: Color,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier =
            Modifier.widthIn(max = if (selected) SELECTED_PILL_MAX_WIDTH else PILL_MAX_WIDTH)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .semantics { contentDescription = "关联标签 · $labelText" },
    ) {
        Box(Modifier.size(DOT_SIZE).background(accent, CircleShape))
        Text(
            text = labelText,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = if (selected) 2 else 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CollapsedExtraBadge(badgeText: String, totalCount: Int, onExpand: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = colors.secondaryContainer,
        modifier =
            Modifier.combinedClickable(onClick = onExpand, onLongClick = onExpand).semantics {
                contentDescription = "展开多重关系 · 共 $totalCount 条"
            },
    ) {
        Text(
            text = badgeText,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
        )
    }
}

private val HANDLE_CLEARANCE = 16.dp
private val TOOL_CLEARANCE = 192.dp
private val HEADER_CLEARANCE = 72.dp

private fun Offset.cardPosition(
    measured: IntSize,
    env: LabelOverlayEnv,
    edge: LayoutEdge,
    expanded: Boolean = false,
): IntOffset {
    val board = env.viewport.size
    val left =
        (x - measured.width / 2f)
            .roundToInt()
            .coerceIn(0, (board.width - measured.width).coerceAtLeast(0))
    val free = (board.height - measured.height).coerceAtLeast(0)
    val padding = if (env.screen.activeTool == CanvasTool.LINK) TOOL_CLEARANCE else HEADER_CLEARANCE
    val inset =
        if (!expanded) 0
        else (padding.value * env.viewport.density).roundToInt().coerceAtMost(free / 2)
    val range = inset..(free - inset)
    val top = (y - measured.height / 2f).roundToInt().coerceIn(range)
    val gap = HANDLE_CLEARANCE.value * env.viewport.density
    val obstacles =
        env.avoidPoints + listOfNotNull(env.branchCenters[edge.from], env.branchCenters[edge.to])
    val nearby = obstacles.filter { it.x in (left - gap)..(left + measured.width + gap) }
    if (nearby.none { it.y in (top - gap)..(top + measured.height + gap) })
        return IntOffset(left, top)
    val above = (nearby.minOf { it.y } - gap - measured.height).roundToInt()
    val below = (nearby.maxOf { it.y } + gap).roundToInt()
    val target =
        listOf(above, below).filter { it in range }.minByOrNull { kotlin.math.abs(it - top) }
    return IntOffset(left, target ?: top)
}

@Composable
internal fun ExpandedRelationGroupCard(
    anchor: Offset,
    group: List<AssociationDisplay>,
    pinned: Boolean,
    env: LabelOverlayEnv,
) {
    val colors = MaterialTheme.colorScheme
    var measured by remember { mutableStateOf(IntSize.Zero) }
    val edge = group.first().link.edge
    val savedPrimary = env.prefs.savedPrimaryId(env.scene.workspace, env.canvasId, group)
    Surface(
        modifier =
            Modifier.zIndex(EXPANDED_Z_INDEX)
                .widthIn(max = STACK_MAX_WIDTH)
                .onSizeChanged { measured = it }
                .offset { anchor.cardPosition(measured, env, edge, expanded = true) }
                .blockBoardTouch(),
        shape = RoundedCornerShape(EXPANDED_CORNER),
        color = colors.surface.copy(alpha = EXPANDED_SURFACE_ALPHA),
        border = BorderStroke(1.dp, colors.outlineVariant),
        shadowElevation = 4.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ExpandedGroupHeader(
                count = group.size,
                pinned = pinned,
                onTogglePin = {
                    val nowPinned =
                        env.prefs.togglePinnedExpanded(env.scene.workspace, env.canvasId, edge)
                    if (!nowPinned) env.transientExpanded[edge] = true
                },
                onCollapse = {
                    if (pinned) {
                        env.prefs.togglePinnedExpanded(env.scene.workspace, env.canvasId, edge)
                    }
                    env.transientExpanded[edge] = false
                },
            )
            LazyColumn(
                Modifier.heightIn(max = STACK_LIST_HEIGHT),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                itemsIndexed(group, key = { _, item -> item.link.id }) { index, item ->
                    ExpandedGroupRow(
                        index = index,
                        item = item,
                        isPrimary = item.link.id == savedPrimary,
                        env = env,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ExpandedGroupHeader(
    count: Int,
    pinned: Boolean,
    onTogglePin: () -> Unit,
    onCollapse: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "$count 条关联",
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = if (pinned) "已固定" else "固定展开",
            style = MaterialTheme.typography.labelSmall,
            color = if (pinned) colors.primary else colors.onSurfaceVariant,
            modifier =
                Modifier.combinedClickable(onClick = onTogglePin)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
        )
        Text(
            text = "收起多重关系",
            style = MaterialTheme.typography.labelSmall,
            color = colors.primary,
            modifier =
                Modifier.combinedClickable(onClick = onCollapse)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ExpandedGroupRow(
    index: Int,
    item: AssociationDisplay,
    isPrimary: Boolean,
    env: LabelOverlayEnv,
) {
    val colors = MaterialTheme.colorScheme
    val edge = item.link.edge
    val isSelected = isRelationHighlighted(env.screen.interaction, edge, item.link.id)
    val accent = presetAccentColor(item, env.cache, colors.tertiary, colors.error)
    val title = item.label ?: "普通关联 ${index + 1}"
    val setPrimary = {
        env.prefs.setPrimary(env.scene.workspace, env.canvasId, edge, item.link.id)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier =
            Modifier.combinedClickable(
                    onClick = { env.controller.selectRelationDisplay(item) },
                    onLongClick = setPrimary,
                )
                .semantics {
                    contentDescription = "选择关联 · $title"
                    customActions =
                        listOf(
                            CustomAccessibilityAction("设为主线") {
                                setPrimary()
                                true
                            }
                        )
                }
                .background(
                    if (isSelected) colors.primaryContainer.copy(alpha = SELECTED_ROW_ALPHA)
                    else Color.Transparent,
                    RoundedCornerShape(6.dp),
                )
                .padding(horizontal = 6.dp, vertical = 4.dp),
    ) {
        Box(Modifier.size(DOT_SIZE).background(accent, CircleShape))
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = if (isPrimary) "主线" else "设主线",
            style = MaterialTheme.typography.labelSmall,
            color = if (isPrimary) colors.primary else colors.onSurfaceVariant,
            fontWeight = if (isPrimary) FontWeight.SemiBold else FontWeight.Normal,
            modifier =
                Modifier.combinedClickable(onClick = setPrimary)
                    .padding(horizontal = 4.dp, vertical = 1.dp),
        )
    }
}

private fun presetAccentColor(
    display: AssociationDisplay,
    cache: RelationSceneCache,
    baseColor: Color,
    errorColor: Color,
): Color =
    when (display.shared?.preset?.kind) {
        PresetKind.SUBORDINATE ->
            cache.occurrenceColors[display.link.edge.to]
                ?: cache.occurrenceColors[display.link.edge.from]
                ?: baseColor
        PresetKind.OPPOSED -> lerp(baseColor, errorColor, ACCENT_OPPOSED_BLEND)
        PresetKind.WEAK -> baseColor.copy(alpha = ACCENT_WEAK_ALPHA)
        else -> baseColor
    }

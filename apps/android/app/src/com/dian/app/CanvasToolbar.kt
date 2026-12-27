package com.dian.app

import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dian.model.CanvasTool
import com.dian.model.CanvasTools
import com.dian.model.LayoutStatus
import com.dian.model.Narrative
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.activateTool
import com.dian.model.arrangeCanvas
import com.dian.model.canvasHistory
import kotlin.math.abs

private const val TOOLBAR_ALPHA = 0.95f
private const val UNSELECTED_TOOL_ALPHA = 0.72f
private const val LIBRARY_ACTIVE_BORDER_ALPHA = 0.45f
private const val LIBRARY_BORDER_ALPHA = 0.55f
private val TOOLBAR_MIN_HEIGHT = 46.dp
private val TOOL_COLLAPSED_SIZE = 38.dp
private val TOOL_ICON_SIZE = 20.dp
private val SELECTED_BORDER_WIDTH = 1.5.dp
private val REORDER_DRAG_THRESHOLD = 48.dp

internal class ToolShelf(
    context: Context,
    val narrative: Narrative,
    val multitrack: Boolean,
) {
    private val preferences = context.getSharedPreferences("canvas_tools", 0)
    var failure by mutableStateOf<String?>(null)
    var config by mutableStateOf<CanvasTools?>(null)

    init {
        try {
            config =
                CanvasTools.decode(
                    preferences.getString("mindmap", null),
                    preferences.getString("timeline", null),
                    preferences.getString("timeline_multitrack", null),
                )
        } catch (failure: IllegalArgumentException) {
            this.failure = "工具配置无法解析：${failure.message}"
        }
    }

    var library by mutableStateOf(false)
    var expanded by mutableStateOf(false)
    val tools: List<CanvasTool>
        get() = config?.list(narrative, multitrack).orEmpty()

    fun save(tools: List<CanvasTool>) {
        val candidate = (config ?: return).replace(narrative, tools, multitrack)
        val key =
            if (narrative == Narrative.TIMELINE && multitrack) "timeline_multitrack"
            else narrative.name.lowercase()
        val saved = preferences.edit().putString(key, tools.joinToString(",") { it.name }).commit()
        if (saved) config = candidate else failure = "工具配置保存失败，请重试"
    }

    fun reset() {
        val editor = preferences.edit()
        editor.clear()
        if (editor.commit()) {
            config = CanvasTools()
            failure = null
        }
    }

    fun reorder(from: Int, direction: Int) {
        val reordered = tools.toMutableList()
        if (from !in reordered.indices) return
        val target = (from + direction).coerceIn(0, reordered.lastIndex)
        reordered.add(target, reordered.removeAt(from))
        save(reordered)
    }
}

@Composable
internal fun CanvasToolbar(
    screen: WorkspaceScreen,
    narrative: Narrative,
    controller: WorkspaceController,
) {
    val context = LocalContext.current
    val multitrack = (screen.scene?.graphSchema ?: 1) >= 3
    val shelf = remember(narrative, multitrack) { ToolShelf(context, narrative, multitrack) }
    val container = LocalWindowInfo.current.containerSize
    val portrait = container.width <= container.height
    val expanded = shelf.expanded && portrait
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            modifier = Modifier.blockBoardTouch(),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = TOOLBAR_ALPHA),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 6.dp,
        ) {
            Row(
                Modifier.heightIn(min = TOOLBAR_MIN_HEIGHT)
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 12.dp, top = 2.dp, end = 16.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
            ) {
                shelf.tools.forEach { tool ->
                    key(tool) { ToolChip(shelf, tool, screen, controller, false) }
                }
                VerticalDivider(Modifier.heightIn(max = 28.dp).padding(horizontal = 2.dp))
                ToolbarUtilityButtons(screen, controller, shelf, portrait, expanded)
                Spacer(Modifier.width(4.dp))
            }
        }
        ToolExpansion(shelf, screen, controller, expanded)
        if (screen.activeTool == CanvasTool.DELETE) DeleteToolControls(screen, controller)
        else ToolbarStatusHints(screen, shelf)
    }
    if (shelf.library) ToolLibrary(shelf)
}

@Composable
internal fun ToolbarStatusHints(screen: WorkspaceScreen, shelf: ToolShelf) {
    if (screen.scene?.history?.truncated == true) {
        val count = screen.scene?.history?.undo ?: 0
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Text(
                "仅保留最近可撤销范围（可撤 $count 步）",
                Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
    shelf.failure?.let { message ->
        Surface(
            modifier = Modifier.blockBoardTouch(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ) {
            Row(
                Modifier.padding(horizontal = AppSpace.medium, vertical = AppSpace.tiny),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(message, style = MaterialTheme.typography.labelMedium)
                TextButton(onClick = shelf::reset) { Text("重置本机工具栏配置") }
            }
        }
    }
}

@Composable
private fun ToolChip(
    shelf: ToolShelf,
    tool: CanvasTool,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    expanded: Boolean,
) {
    val creating = screen.creatingPoint != null || screen.pendingPoints.isNotEmpty()
    val isArrange = tool == CanvasTool.ARRANGE
    val selected =
        if (isArrange) screen.layoutStatus == LayoutStatus.RUNNING else screen.activeTool == tool
    val enabled =
        if (isArrange) !screen.busy && shelf.narrative == Narrative.MINDMAP
        else (!screen.busy || creating)
    val motion = LocalCanvasMotion.current
    val onSelect = {
        if (isArrange) {
            screen.scene?.let { motion.extras.armArrange(it) }
            controller.arrangeCanvas()
        } else {
            controller.activateTool(tool)
        }
    }
    val gestureModifier =
        Modifier.semantics { contentDescription = tool.label }.reorderToolOnDrag(shelf, tool)
    if (expanded) {
        FilterChip(
            selected = selected,
            onClick = onSelect,
            enabled = enabled,
            shape = CircleShape,
            colors = animatedToolChipColors(selected),
            label = { Text(tool.label) },
            leadingIcon = {
                Icon(toolIcon(tool), contentDescription = null, modifier = Modifier.size(18.dp))
            },
            modifier = gestureModifier,
        )
    } else {
        CollapsedToolButton(tool, selected, enabled, gestureModifier, onSelect)
    }
}

internal fun Modifier.reorderToolOnDrag(shelf: ToolShelf, tool: CanvasTool): Modifier =
    pointerInput(tool, shelf) {
        var drag = 0f
        val threshold = REORDER_DRAG_THRESHOLD.toPx()
        detectDragGesturesAfterLongPress(
            onDragEnd = { drag = 0f },
            onDragCancel = { drag = 0f },
        ) { change, delta ->
            change.consume()
            drag += delta.x
            if (abs(drag) > threshold) {
                shelf.reorder(shelf.tools.indexOf(tool), if (drag > 0) 1 else -1)
                drag = 0f
            }
        }
    }

@Composable
private fun CollapsedToolButton(
    tool: CanvasTool,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val containerColor by
        animateColorAsState(
            targetValue =
                if (selected) MaterialTheme.colorScheme.primaryContainer
                else
                    MaterialTheme.colorScheme.surfaceContainerHighest.copy(
                        alpha = UNSELECTED_TOOL_ALPHA
                    ),
            label = "collapsedToolBg",
        )
    val contentColor by
        animateColorAsState(
            targetValue =
                if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurfaceVariant,
            label = "collapsedToolFg",
        )
    Surface(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
        border =
            if (selected) BorderStroke(SELECTED_BORDER_WIDTH, MaterialTheme.colorScheme.primary)
            else null,
        modifier = modifier,
    ) {
        Box(Modifier.size(TOOL_COLLAPSED_SIZE), contentAlignment = Alignment.Center) {
            Icon(
                toolIcon(tool),
                contentDescription = null,
                modifier = Modifier.size(TOOL_ICON_SIZE),
            )
        }
    }
}

@Composable
private fun ToolbarUtilityButtons(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    shelf: ToolShelf,
    portrait: Boolean,
    expanded: Boolean,
) {
    val active = !screen.busy && !screen.reconciliationBlocked
    val motion = LocalCanvasMotion.current
    IconButton(
        onClick = {
            motion.disarmIntents()
            motion.armHistoryFeedback()
            controller.canvasHistory(false)
        },
        enabled = active && (screen.scene?.history?.undo ?: 0) > 0,
        modifier = Modifier.semantics { contentDescription = "撤销" },
    ) {
        Icon(CanvasIcons.Undo, contentDescription = null, modifier = Modifier.size(TOOL_ICON_SIZE))
    }
    IconButton(
        onClick = {
            motion.disarmIntents()
            motion.armHistoryFeedback()
            controller.canvasHistory(true)
        },
        enabled = active && (screen.scene?.history?.redo ?: 0) > 0,
        modifier = Modifier.semantics { contentDescription = "重做" },
    ) {
        Icon(CanvasIcons.Redo, contentDescription = null, modifier = Modifier.size(TOOL_ICON_SIZE))
    }
    IconButton(
        onClick = { shelf.library = true },
        modifier = Modifier.requiredSize(48.dp).semantics { contentDescription = "添加工具" },
    ) {
        Icon(CanvasIcons.Customize, null, Modifier.size(TOOL_ICON_SIZE))
    }
    if (portrait) {
        IconButton(
            onClick = { shelf.expanded = !shelf.expanded },
            modifier = Modifier.requiredSize(48.dp).semantics { contentDescription = "展开或收起工具栏" },
        ) {
            Icon(
                if (expanded) CanvasIcons.ExpandLess else CanvasIcons.ExpandMore,
                contentDescription = null,
                modifier = Modifier.size(TOOL_ICON_SIZE),
            )
        }
    }
}

@Composable
internal fun ToolLibrary(shelf: ToolShelf) {
    AlertDialog(
        onDismissRequest = { shelf.library = false },
        title = { Text("工具库 · 长按工具栏拖动排序") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpace.small),
            ) {
                CanvasTool.entries
                    .filter {
                        shelf.narrative != Narrative.TIMELINE ||
                            CanvasTools.allowedOnTimeline(it, shelf.multitrack)
                    }
                    .forEach { tool -> ToolLibraryRow(shelf, tool) }
            }
        },
        confirmButton = { TextButton(onClick = { shelf.library = false }) { Text("完成") } },
    )
}

@Composable
private fun ToolLibraryRow(shelf: ToolShelf, tool: CanvasTool) {
    val included = tool in shelf.tools
    val borderColor =
        if (included) MaterialTheme.colorScheme.primary.copy(alpha = LIBRARY_ACTIVE_BORDER_ALPHA)
        else MaterialTheme.colorScheme.outlineVariant.copy(alpha = LIBRARY_BORDER_ALPHA)
    Surface(
        shape = MaterialTheme.shapes.medium,
        color =
            if (included) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = AppSpace.medium, vertical = AppSpace.tiny),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
            ) {
                Icon(toolIcon(tool), contentDescription = null, modifier = Modifier.size(18.dp))
                Text(tool.label, style = MaterialTheme.typography.bodyMedium)
            }
            TextButton(
                onClick = { shelf.save(if (included) shelf.tools - tool else shelf.tools + tool) }
            ) {
                Text("${if (included) "移出" else "添加"} · ${tool.label}")
            }
        }
    }
}

@Composable
private fun ToolExpansion(
    shelf: ToolShelf,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    expanded: Boolean,
) {
    if (!expanded) return
    Surface(
        modifier = Modifier.blockBoardTouch(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = TOOLBAR_ALPHA),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 6.dp,
    ) {
        FlowRow(
            Modifier.padding(AppSpace.small),
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
            verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        ) {
            shelf.tools.forEach { tool ->
                key(tool) { ToolChip(shelf, tool, screen, controller, true) }
            }
        }
    }
}

package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dian.model.GraphAction
import com.dian.model.LayoutEdge
import com.dian.model.Narrative
import com.dian.model.Scene
import com.dian.model.TimelineCanvasProjection
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.activateTool
import com.dian.model.arrangeCanvas
import com.dian.model.cancelCanvasAction
import com.dian.model.graph
import com.dian.model.navigate
import com.dian.model.openBackup
import com.dian.model.openTagCloud
import com.dian.model.openTrash
import com.dian.model.recover
import com.dian.model.refresh
import java.time.LocalDate
import java.util.UUID
import kotlin.math.roundToInt

private const val PERCENT_SCALE = 100
private const val ZOOM_STEP_IN = 1.25f
private const val ZOOM_STEP_OUT = 0.8f
private const val OVERLAY_ALPHA = 0.94f
private val DOCK_MAX_WIDTH = 480.dp
private val HEADER_MAX_WIDTH = 720.dp
private val HUD_ICON_SIZE = 18.dp
private val HUD_BUTTON_SIZE = 38.dp
private val HEADER_ACTION_BUTTON_SIZE = 40.dp
private val DEFAULT_TAG_CLOUD_MAX_HEIGHT = 260.dp
private val BREADCRUMB_HEIGHT = 32.dp

internal class CanvasMenuCallbacks(
    val dialog: (DialogRequest) -> Unit,
    val compactHeader: Boolean = false,
    val shortLandscape: Boolean = false,
    val onOpenTimelineDetail: (() -> Unit)? = null,
)

@Composable
internal fun CanvasHeaderBar(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    showChains: Boolean,
    toggleChains: () -> Unit,
    menuActions: CanvasMenuCallbacks,
    content: (@Composable () -> Unit)? = null,
) {
    val scene = screen.scene ?: return
    val canvas = scene.canvases.single { it.id == scene.canvas }
    Surface(
        modifier = Modifier.widthIn(max = HEADER_MAX_WIDTH).fillMaxWidth().blockBoardTouch(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = OVERLAY_ALPHA),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 4.dp,
    ) {
        Row(
            Modifier.padding(
                horizontal = AppSpace.tiny,
                vertical = if (menuActions.shortLandscape) 0.dp else 2.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            IconButton(
                onClick = { navigateHeaderBack(screen, scene, controller) },
                modifier =
                    Modifier.size(HEADER_ACTION_BUTTON_SIZE).semantics {
                        contentDescription = "‹ 返回"
                    },
            ) {
                Icon(AppIcons.Back, contentDescription = null)
            }
            Column(Modifier.weight(1f).padding(end = 2.dp)) {
                Text(
                    canvas.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!menuActions.shortLandscape) {
                    CanvasHeaderSubtitle(
                        narrative = canvas.narrative,
                        nodeCount = scene.nodes.size,
                        showAllCanvasesLink = scene.breadcrumbs.size <= 1,
                        busy = screen.busy,
                        onAllCanvases = { controller.navigate(null) },
                    )
                }
            }
            CanvasHeaderActions(
                screen,
                canvas.narrative,
                controller,
                showChains,
                toggleChains,
                menuActions,
            )
            content?.invoke()
        }
    }
}

private fun navigateHeaderBack(
    screen: WorkspaceScreen,
    scene: Scene,
    controller: WorkspaceController,
) {
    when {
        screen.interaction.linkStart != null -> controller.cancelCanvasAction()
        screen.activeTool != null -> controller.activateTool(null)
        else -> controller.navigate(scene.breadcrumbs.dropLast(1).lastOrNull())
    }
}

@Composable
private fun CanvasHeaderSubtitle(
    narrative: Narrative,
    nodeCount: Int,
    showAllCanvasesLink: Boolean,
    busy: Boolean,
    onAllCanvases: () -> Unit,
) {
    val kind = if (narrative == Narrative.TIMELINE) "时间线" else "发散导图"
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (showAllCanvasesLink) {
            Text(
                "全部画布",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier =
                    Modifier.clip(CircleShape)
                        .clickable(enabled = !busy, onClick = onAllCanvases)
                        .padding(horizontal = 2.dp, vertical = 1.dp),
            )
            Text(
                "·",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            "$kind · $nodeCount 个可见位置",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CanvasHeaderActions(
    screen: WorkspaceScreen,
    narrative: Narrative,
    controller: WorkspaceController,
    showChains: Boolean,
    toggleChains: () -> Unit,
    menuActions: CanvasMenuCallbacks,
) {
    var more by remember { mutableStateOf(false) }
    if (narrative == Narrative.TIMELINE) {
        FilterChip(
            selected = showChains,
            onClick = toggleChains,
            enabled = !screen.busy,
            label = { Text("时间链", maxLines = 1) },
        )
    }
    IconButton(
        onClick = controller::openTagCloud,
        enabled = !screen.busy,
        modifier =
            Modifier.size(HEADER_ACTION_BUTTON_SIZE).semantics { contentDescription = "标签/词云" },
    ) {
        Icon(AppIcons.Tag, contentDescription = null, modifier = Modifier.size(18.dp))
    }
    IconButton(
        onClick = { more = true },
        modifier = Modifier.size(HEADER_ACTION_BUTTON_SIZE).semantics { contentDescription = "⋮" },
    ) {
        Icon(AppIcons.More, contentDescription = null)
    }
    CanvasOverflowMenu(more, { more = false }, screen, controller, menuActions)
}

@Composable
private fun CanvasOverflowMenu(
    expanded: Boolean,
    dismiss: () -> Unit,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    actions: CanvasMenuCallbacks,
) {
    val scene = screen.scene ?: return
    val canvas = scene.canvases.single { it.id == scene.canvas }
    val motion = LocalCanvasMotion.current
    DropdownMenu(expanded = expanded, onDismissRequest = dismiss) {
        val items = buildList {
            if (canvas.narrative == Narrative.MINDMAP) {
                add(
                    "自动整理" to
                        {
                            motion.extras.armArrange(scene)
                            controller.arrangeCanvas()
                        }
                )
            }
            if (scene.graphSchema == 2)
                add("升级多轨时间线" to { actions.dialog(DialogRequest.MultitrackUpgrade) })
            if ((scene.graphSchema ?: 1) >= 3 && canvas.narrative == Narrative.TIMELINE) {
                add("轨道与方向" to { actions.dialog(DialogRequest.MultitrackSettings) })
            }
            add("画布改名" to { actions.dialog(DialogRequest.Rename(canvas)) })
            add("引用已有" to { actions.dialog(DialogRequest.Module(null, true)) })
            add("刷新" to controller::refresh)
            add("备份/恢复" to controller::openBackup)
            add("回收站" to controller::openTrash)
            add("恢复检查" to { controller.recover() })
            add(
                (if (canvas.narrative == Narrative.TIMELINE) "触感与标尺音效" else "触感反馈") to
                    {
                        actions.dialog(DialogRequest.RulerFeedbackSettings)
                    }
            )
        }
        items.forEach { (name, action) ->
            DropdownMenuItem(
                text = { Text(name) },
                onClick = {
                    dismiss()
                    controller.cancelCanvasAction()
                    motion.disarmIntents()
                    action()
                },
                enabled = !screen.busy,
            )
        }
    }
}

@Composable
internal fun CanvasBreadcrumbsBar(scene: Scene, busy: Boolean, controller: WorkspaceController) {
    Surface(
        modifier = Modifier.blockBoardTouch(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = OVERLAY_ALPHA),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 2.dp,
    ) {
        Row(
            Modifier.heightIn(min = BREADCRUMB_HEIGHT)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Surface(
                onClick = { controller.navigate(null) },
                enabled = !busy,
                shape = CircleShape,
                color = androidx.compose.ui.graphics.Color.Transparent,
            ) {
                Text(
                    "全部画布",
                    Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            scene.breadcrumbs.forEach { id ->
                val active = id == scene.canvas
                Surface(
                    onClick = { controller.navigate(id) },
                    enabled = !busy && !active,
                    shape = CircleShape,
                    color =
                        if (active) MaterialTheme.colorScheme.primaryContainer
                        else androidx.compose.ui.graphics.Color.Transparent,
                ) {
                    Text(
                        "› ${scene.canvases.single { it.id == id }.title}",
                        Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color =
                            if (active) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
internal fun TimelineChainOverlay(
    scene: Scene,
    busy: Boolean,
    controller: WorkspaceController,
    maxHeight: androidx.compose.ui.unit.Dp = DEFAULT_TAG_CLOUD_MAX_HEIGHT,
    close: () -> Unit,
) {
    val nodes = scene.nodes.associateBy { it.id }
    Surface(
        modifier =
            Modifier.widthIn(max = DOCK_MAX_WIDTH)
                .heightIn(max = maxHeight)
                .fillMaxWidth()
                .blockBoardTouch(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = OVERLAY_ALPHA),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 6.dp,
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(AppSpace.medium),
            verticalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("时间链分段", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                TextButton(onClick = close) { Text("收起") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                scene.timechain.forEach { edge ->
                    TimelineEdgeChip(edge, scene, true, busy, controller)
                }
                scene.nodes
                    .zipWithNext()
                    .filter { (from, to) -> from.segment != to.segment }
                    .forEach { (from, to) ->
                        TimelineEdgeChip(
                            LayoutEdge(from.id, to.id),
                            scene,
                            false,
                            busy,
                            controller,
                        )
                    }
                if (nodes.size < 2) {
                    Text(
                        "添加至少两个事件后可调整时间链。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun TimelineEdgeChip(
    edge: LayoutEdge,
    scene: Scene,
    connected: Boolean,
    busy: Boolean,
    controller: WorkspaceController,
) {
    val nodes = scene.nodes.associateBy { it.id }
    val from = nodes.getValue(edge.from)
    val to = nodes.getValue(edge.to)
    OutlinedButton(
        onClick = {
            val edit =
                if (connected) GraphAction.SplitTime(from.id, to.id, UUID.randomUUID().toString())
                else GraphAction.JoinTime(from.id, to.id)
            controller.graph(listOf(edit))
        },
        enabled = !busy,
        modifier = Modifier.padding(end = AppSpace.small),
    ) {
        Text(
            "${if (connected) "断开" else "恢复连接"} " +
                "${scene.modules[from.module]?.title ?: from.module} → " +
                "${scene.modules[to.module]?.title ?: to.module}"
        )
    }
}

@Composable
internal fun FloatingTagCloudDock(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    maxHeight: androidx.compose.ui.unit.Dp = DEFAULT_TAG_CLOUD_MAX_HEIGHT,
) {
    if (!screen.cloudOpen) return
    Surface(
        modifier = Modifier.widthIn(max = DOCK_MAX_WIDTH).fillMaxWidth().blockBoardTouch(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = OVERLAY_ALPHA),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 6.dp,
    ) {
        Column(
            Modifier.heightIn(max = maxHeight)
                .verticalScroll(rememberScrollState())
                .padding(AppSpace.medium),
            verticalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            TagCloudDock(screen, controller)
        }
    }
}

@Composable
internal fun BoardZoomHud(
    viewport: BoardViewport,
    screen: WorkspaceScreen,
    narrative: Narrative,
    modifier: Modifier = Modifier,
    today: LocalDate = LocalDate.now(),
    axisProjection: TimelineCanvasProjection? = null,
) {
    val scene = screen.scene ?: return
    val anchor = {
        val points = boardPoints(screen, narrative, viewport, today, axisProjection?.points)
        boardAnchorPoint(scene, points, screen.selectedNode, axisProjection)
    }
    Surface(
        modifier = modifier.blockBoardTouch(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = OVERLAY_ALPHA),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 4.dp,
    ) {
        Row(
            Modifier.padding(horizontal = AppSpace.tiny),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { viewport.adjustZoom(ZOOM_STEP_OUT) },
                modifier = Modifier.size(HUD_BUTTON_SIZE).semantics { contentDescription = "缩小画布" },
            ) {
                Icon(CanvasIcons.ZoomOut, null, Modifier.size(HUD_ICON_SIZE))
            }
            TextButton(
                onClick = { viewport.resetAndFocus(anchor()) },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    "${(viewport.zoom * PERCENT_SCALE).roundToInt()}%",
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            IconButton(
                onClick = { viewport.adjustZoom(ZOOM_STEP_IN) },
                modifier = Modifier.size(HUD_BUTTON_SIZE).semantics { contentDescription = "放大画布" },
            ) {
                Icon(AppIcons.Add, null, Modifier.size(HUD_ICON_SIZE))
            }
            IconButton(
                onClick = { viewport.focus(anchor()) },
                modifier = Modifier.size(HUD_BUTTON_SIZE).semantics { contentDescription = "居中画布" },
            ) {
                Icon(CanvasIcons.CenterFocus, null, Modifier.size(HUD_ICON_SIZE))
            }
        }
    }
}

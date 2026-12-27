package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import com.dian.model.LayoutPoint
import com.dian.model.NodeInfo
import com.dian.model.RelationEnd
import com.dian.model.RelationFocus
import com.dian.model.RelationNeighbor
import com.dian.model.Scene
import com.dian.model.WorkspaceScreen
import java.time.LocalDate
import kotlin.math.roundToInt

private const val DIMMED = 0.2f
private const val DARK_THRESHOLD = 0.4f
private const val PERCENT = 100

@Composable
internal fun RelationFocusBoard(
    screen: WorkspaceScreen,
    center: RelationEnd,
    rows: List<RelationNeighbor>,
    today: LocalDate,
    list: () -> Unit,
    close: () -> Unit,
) {
    val scene = screen.scene ?: return
    val canvas = scene.canvases.single { it.id == center.canvas }
    val density = LocalDensity.current.density
    val store = LocalViewportStore.current
    // Never put exploratory pans or pinches in the editing viewport store.
    val original =
        remember(scene.token, center, density) {
            store.getOrCreate(scene.workspace, center.canvas, density).saved()
        }
    var viewport by remember(original) { mutableStateOf(BoardViewport(density, original)) }
    val projection =
        rememberMultitrackProjection(scene, canvas.narrative, canvas.direction, viewport, today)
    val points = rememberBoardPoints(screen, canvas.narrative, viewport, today, projection)
    val focus =
        remember(scene, points, center, rows) {
            RelationFocus(scene, center.occurrence, rows, points)
        }
    Dialog(
        onDismissRequest = list,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column {
                FocusToolbar(viewport, list, { viewport = BoardViewport(density, original) }, close)
                key(viewport) {
                    Box(
                        Modifier.fillMaxSize()
                            .clipToBounds()
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .onSizeChanged { viewport.initialize(it) }
                            .semantics { contentDescription = "关联聚焦画布" }
                            .pointerInput(viewport) {
                                detectTransformGestures { centroid, pan, zoom, _ ->
                                    viewport.transform(centroid, pan, zoom)
                                }
                            }
                    ) {
                        FocusContent(scene, points, viewport, focus)
                        RelationFocusHints(viewport, focus)
                    }
                }
            }
        }
    }
}

@Composable
private fun FocusToolbar(
    viewport: BoardViewport,
    list: () -> Unit,
    home: () -> Unit,
    close: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = AppSpace.small),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = list) { Text("关联列表") }
        Text(
            "${(viewport.zoom*PERCENT).roundToInt()}%",
            style = MaterialTheme.typography.labelMedium,
        )
        TextButton(onClick = home) { Text("回到原位") }
        TextButton(onClick = close) { Text("退出聚焦") }
    }
}

@Composable
private fun FocusContent(
    scene: Scene,
    points: Map<String, LayoutPoint>,
    viewport: BoardViewport,
    focus: RelationFocus,
) {
    BoardDotGrid(viewport)
    val foreground =
        remember(scene, focus) {
            scene.copy(
                parents = emptyList(),
                relations = focus.links,
                timechain = emptyList(),
                freeLines = emptyList(),
            )
        }
    Box(Modifier.fillMaxSize().alpha(DIMMED)) { GraphEdges(scene, points, viewport) }
    GraphEdges(foreground, points, viewport)
    val visible = visibleBoardNodes(scene, points, viewport, null)
    visible.forEach { node ->
        key(node.id) {
            FocusNode(node, scene, viewport, points.getValue(node.id), focus)
        }
    }
}

@Composable
private fun FocusNode(
    node: NodeInfo,
    scene: Scene,
    viewport: BoardViewport,
    point: LayoutPoint,
    focus: RelationFocus,
) {
    val module = scene.modules[node.module]
    val label = module?.title?.ifBlank { "未命名点" } ?: "缺失模块"
    val colors = MaterialTheme.colorScheme
    val (color, shape) =
        resolveNodeAppearance(module?.color, colors.errorContainer, node.dimensions.shape)
    val visible = node.id in focus.highlighted
    val center = node.id == focus.center
    val motion = LocalCanvasMotion.current
    val state = remember(motion, node.id) { NodeMotionState(motion, node.id) }
    Surface(
        modifier =
            Modifier.zIndex(if (visible) 1f else 0f)
                .projectNode(viewport, point, state)
                .wrapContentSize(Alignment.TopStart, unbounded = true)
                .size(node.dimensions.width.dp, node.dimensions.height.dp)
                .alpha(if (visible) 1f else DIMMED)
                .semantics {
                    contentDescription = if (center) "聚焦中心 · $label" else "画布模块 · $label"
                },
        shape = shape,
        color = color,
        contentColor = if (color.luminance() > DARK_THRESHOLD) Color.Black else Color.White,
        border =
            when {
                center -> BorderStroke(4.dp, colors.primary)
                visible -> BorderStroke(2.dp, colors.tertiary)
                else -> null
            },
    ) {
        Box(Modifier.fillMaxSize().padding(AppSpace.medium), contentAlignment = Alignment.Center) {
            Text(
                label,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

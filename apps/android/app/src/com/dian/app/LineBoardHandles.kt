package com.dian.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.dian.model.CanvasInteraction
import com.dian.model.CanvasLineEdit
import com.dian.model.CanvasTool
import com.dian.model.HitKind
import com.dian.model.LayoutPoint
import com.dian.model.LineEnd
import com.dian.model.LineHandle
import com.dian.model.Scene
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.editingCurve
import com.dian.model.lineHandlePositions
import com.dian.model.selectLineHandle
import com.dian.model.withPreview
import kotlin.math.hypot
import kotlin.math.roundToInt

private val LINE_HANDLE_SIZE = 22.dp
private val LINE_HANDLE_BORDER = 2.dp
private const val LINE_HANDLE_Z_INDEX = 3f

internal fun BoardViewport.linePreviewFor(sceneToken: String) = linePreview.takeIf {
    !lineCommitTracker.active || lineCommitTracker.baselineToken == sceneToken
}

internal fun WorkspaceScreen.lineHandleAt(
    point: LayoutPoint,
    points: Map<String, LayoutPoint>,
    tolerance: Double,
): Map.Entry<LineHandle, LayoutPoint>? {
    if (!canReachLineHandles()) return null
    return handlePositions(points)
        .entries
        .minByOrNull { (_, at) -> hypot(at.x - point.x, at.y - point.y) }
        ?.takeIf { (_, at) -> hypot(at.x - point.x, at.y - point.y) <= tolerance }
}

private fun WorkspaceScreen.canReachLineHandles(): Boolean {
    val overlay = recycleOverlay || review != null
    return !viewing && !busy && !reconciliationBlocked && !overlay
}

internal fun WorkspaceScreen.handlePositions(
    points: Map<String, LayoutPoint>,
    preview: CanvasLineEdit? = null,
): Map<LineHandle, LayoutPoint> {
    val edge = interaction.edge?.takeUnless { viewing } ?: return emptyMap()
    val handles = editingCurve || (edge.kind == HitKind.FREE && activeTool != CanvasTool.DELETE)
    return if (handles) scene?.lineHandlePositions(edge, points, preview).orEmpty() else emptyMap()
}

@Composable
internal fun LineBoardHandles(
    screen: WorkspaceScreen,
    viewport: BoardViewport,
    points: Map<String, LayoutPoint>,
    controller: WorkspaceController,
) {
    val colors = MaterialTheme.colorScheme
    val half = LINE_HANDLE_SIZE.value * viewport.density / 2f
    val preview = screen.scene?.let { viewport.linePreviewFor(it.token) }
    val handles = screen.handlePositions(points, preview)
    for ((handle, at) in handles) {
        val selected = screen.interaction.lines.control == handle
        Box(
            Modifier.zIndex(LINE_HANDLE_Z_INDEX)
                .offset {
                    val center = viewport.project(at)
                    IntOffset((center.x - half).roundToInt(), (center.y - half).roundToInt())
                }
                .size(LINE_HANDLE_SIZE)
                .background(if (selected) colors.primary else colors.surface, CircleShape)
                .border(
                    LINE_HANDLE_BORDER,
                    if (selected) colors.onPrimary else colors.primary,
                    CircleShape,
                )
                .semantics {
                    contentDescription = lineHandleLabel(handle)
                    if (handle is LineHandle.Curve && !screen.busy) {
                        onClick {
                            controller.selectLineHandle(handle)
                            true
                        }
                    }
                }
        )
    }
    screen.interaction.lines.freeStart?.let { start ->
        Box(
            Modifier.offset {
                    val center = viewport.project(start)
                    IntOffset((center.x - half).roundToInt(), (center.y - half).roundToInt())
                }
                .size(LINE_HANDLE_SIZE)
                .border(LINE_HANDLE_BORDER, colors.primary, CircleShape)
        )
    }
}

private fun lineHandleLabel(handle: LineHandle): String =
    when (handle) {
        is LineHandle.Curve -> "曲线控制点 ${handle.index + 1}"
        is LineHandle.Free -> if (handle.end == LineEnd.START) "自由线起点手柄" else "自由线终点手柄"
    }

internal fun DrawScope.drawFreeLines(
    scene: Scene,
    viewport: BoardViewport,
    interaction: CanvasInteraction,
    preview: CanvasLineEdit?,
    selectedColor: Color,
    normalColor: Color,
    width: Float,
) {
    for (line in scene.freeLines) {
        val shown = line.withPreview(preview)
        val start = viewport.project(shown.start)
        val end = viewport.project(shown.end)
        if (lineIntersectsBoard(start to end, width)) {
            val selection = interaction.edge
            val selected =
                (selection?.kind == HitKind.FREE && selection.relation == line.id) ||
                    interaction.candidates.any { it.kind == HitKind.FREE && it.relation == line.id }
            drawLine(
                if (selected) selectedColor else normalColor,
                start,
                end,
                width,
                StrokeCap.Round,
            )
        }
    }
}

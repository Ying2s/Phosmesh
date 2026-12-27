package com.dian.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dian.model.AnchorDrop
import com.dian.model.CanvasLineEdit
import com.dian.model.LayoutPoint
import com.dian.model.LineEnd
import com.dian.model.ReconnectTargets
import com.dian.model.SelectedAssociation
import com.dian.model.ShapeGeometry
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.anchorPreview
import com.dian.model.associationEndpoints
import com.dian.model.moveAssociationAnchor
import com.dian.model.reconnectAssociation
import kotlin.math.roundToInt

private const val HANDLE_RADIUS = 18.0
private const val HANDLE_LAYER = 4f
private val HANDLE_SIZE = 20.dp

internal data class ReconnectPreview(
    val end: LineEnd,
    val pointer: Offset,
    val target: Pair<String, ShapeGeometry>?,
    val anchor: AnchorDrop?,
)

internal class BoardReconnect(
    private val selection: SelectedAssociation,
    private val canvas: String,
    private val end: LineEnd,
    private val targets: ReconnectTargets,
) {
    fun move(viewport: BoardViewport, pointer: Offset) {
        val inside = viewport.clipToBoard(pointer) == pointer
        val at = viewport.unproject(pointer)
        val target = if (inside) targets.at(at) else null
        val anchor =
            if (inside && target == null) targets.anchorAt(at, HANDLE_RADIUS / viewport.zoom)
            else null
        viewport.linePreview = anchor?.let { selection.anchorPreview(canvas, end, it.angle) }
        viewport.reconnect =
            ReconnectPreview(
                end,
                anchor?.let { viewport.project(it.point) } ?: pointer,
                target,
                anchor,
            )
    }

    private fun commitAnchor(viewport: BoardViewport, controller: WorkspaceController) {
        val edit = viewport.linePreview as? CanvasLineEdit.SetAnchors ?: return
        val scene = controller.state.value.scene ?: return
        viewport.lineCommitTracker.begin(scene.token)
        controller.moveAssociationAnchor(selection, edit)
        val state = controller.state.value
        viewport.lineCommitTracker.onDispatchReturned(state.busy, state.scene?.token)
    }

    fun finish(viewport: BoardViewport, controller: WorkspaceController) {
        val preview = viewport.reconnect ?: return
        if (viewport.reconnectEnabled()) {
            when {
                preview.anchor != null -> commitAnchor(viewport, controller)
                preview.target != null ->
                    controller.reconnectAssociation(
                        selection,
                        end == LineEnd.START,
                        preview.target.first,
                    )
            }
        }
    }
}

internal fun BoardViewport.beginReconnect(
    screen: WorkspaceScreen,
    points: Map<String, LayoutPoint>,
    start: LayoutPoint,
): BoardReconnect? {
    val scene = screen.scene
    val canvas = scene?.canvas?.takeIf { reconnectEnabled() } ?: return null
    val handles = screen.associationEndpoints(points)
    return handles?.hit(start, HANDLE_RADIUS / zoom)?.let { end ->
        val targets = ReconnectTargets(scene, points, handles.selection.hit, end)
        BoardReconnect(handles.selection, canvas, end, targets)
    }
}

@Composable
internal fun AssociationHandles(
    screen: WorkspaceScreen,
    viewport: BoardViewport,
    points: Map<String, LayoutPoint>,
) {
    val settings by LocalRulerFeedback.current.settings.collectAsStateWithLifecycle()
    if (!settings.reconnectEnabled) return
    val pending =
        screen.scene?.let { viewport.linePreviewFor(it.token) } as? CanvasLineEdit.SetAnchors
    val handles = screen.associationEndpoints(points, pending) ?: return
    val colors = MaterialTheme.colorScheme
    val preview = viewport.reconnect
    val start = viewport.project(handles.start)
    val end = viewport.project(handles.end)
    if (preview != null && preview.anchor == null) {
        Canvas(Modifier.fillMaxSize().zIndex(HANDLE_LAYER)) {
            val fixed = if (preview.end == LineEnd.START) end else start
            val color = if (preview.target == null) colors.outline else colors.primary
            drawLine(color, fixed, preview.pointer, 2.dp.toPx())
            preview.target?.second?.let { shape ->
                val scale = viewport.density * viewport.zoom
                drawRoundRect(
                    color,
                    viewport.project(shape.origin),
                    Size(
                        (shape.dimensions.width * scale).toFloat(),
                        (shape.dimensions.height * scale).toFloat(),
                    ),
                    CornerRadius((shape.cornerRadius() * scale).toFloat()),
                    style = Stroke(3.dp.toPx()),
                )
            }
        }
    }
    EndpointHandle(if (preview?.end == LineEnd.START) preview.pointer else start, true)
    EndpointHandle(if (preview?.end == LineEnd.END) preview.pointer else end, false)
}

@Composable
private fun EndpointHandle(center: Offset, start: Boolean) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.zIndex(HANDLE_LAYER)
            .offset {
                val half = HANDLE_SIZE.toPx() / 2
                IntOffset((center.x - half).roundToInt(), (center.y - half).roundToInt())
            }
            .size(HANDLE_SIZE)
            .background(if (start) colors.surface else colors.primary, CircleShape)
            .border(2.dp, if (start) colors.primary else colors.onPrimary, CircleShape)
            .semantics { contentDescription = if (start) "关联起点手柄" else "关联终点手柄" }
    )
}

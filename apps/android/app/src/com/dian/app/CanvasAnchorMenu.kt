package com.dian.app

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.dian.model.CanvasInfo
import com.dian.model.TimelineCanvasProjection
import com.dian.model.TimelineDirection
import com.dian.model.WorkspaceScreen
import kotlin.math.abs

private val ANCHOR_MENU_SIZE = 38.dp
private val ANCHOR_ICON_SIZE = 18.dp
private const val CENTER_DIVISOR = 2f
private const val ICON_SPINE_X = 0.20f
private const val ICON_SPINE_TOP = 0.14f
private const val ICON_SPINE_BOTTOM = 0.86f
private const val ICON_TICK_LEFT = 0.12f
private const val ICON_TICK_RIGHT = 0.28f
private const val ICON_TICK_MID_Y = 0.50f
private const val ICON_TICK_TOP_Y = 0.28f
private const val ICON_TICK_BOT_Y = 0.72f
private const val ICON_CARD_LEFT = 0.39f
private const val ICON_CARD_TOP = 0.18f
private const val ICON_CARD_WIDTH = 0.52f
private const val ICON_CARD_HEIGHT = 0.64f
private const val ICON_CARD_CORNER = 0.14f
private const val ICON_CARD_FILL_ALPHA = 0.22f
private const val ICON_LINE_LEFT = 0.50f
private const val ICON_LINE_RIGHT_LONG = 0.80f
private const val ICON_LINE_RIGHT_SHORT = 0.71f
private const val ICON_LINE_Y1 = 0.42f
private const val ICON_LINE_Y2 = 0.60f
private const val ICON_STROKE_RATIO = 0.085f
private const val ICON_MIN_STROKE_PX = 1.5f
private const val ICON_THIN_STROKE_SCALE = 0.85f
private const val ICON_TEXT_LINE_ALPHA = 0.78f

@Composable
internal fun CanvasLeftAnchorMenu(
    screen: WorkspaceScreen,
    showChains: Boolean,
    onToggleChains: () -> Unit,
    menuActions: CanvasMenuCallbacks,
) {
    val scene = screen.scene ?: return
    val canvas = scene.canvases.single { it.id == scene.canvas }
    val drawer = LocalWorkspaceDrawerState.current
    Surface(
        onClick = {
            if (drawer != null) {
                drawer.canvasOverlay =
                    CanvasBlurDrawerPayload(
                        scene.workspace,
                        canvas.id,
                        showChains,
                        onToggleChains,
                        menuActions,
                    )
            }
        },
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier =
            Modifier.size(ANCHOR_MENU_SIZE).semantics {
                contentDescription = "画布菜单 · ${canvas.title}"
                stateDescription = "${scene.nodes.size} 个可见位置"
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                AppIcons.More,
                contentDescription = null,
                modifier = Modifier.size(ANCHOR_ICON_SIZE),
            )
        }
    }
}

@Composable
internal fun TimelineDetailIcon(modifier: Modifier = Modifier, alpha: Float = 1f) {
    val rulerColor = MaterialTheme.colorScheme.primary.copy(alpha = alpha)
    val cardColor = MaterialTheme.colorScheme.tertiary.copy(alpha = alpha)
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = (minOf(w, h) * ICON_STROKE_RATIO).coerceAtLeast(ICON_MIN_STROKE_PX)
        val thinStroke = stroke * ICON_THIN_STROKE_SCALE
        val spineX = w * ICON_SPINE_X
        drawLine(
            color = rulerColor,
            start = Offset(spineX, h * ICON_SPINE_TOP),
            end = Offset(spineX, h * ICON_SPINE_BOTTOM),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        listOf(ICON_TICK_TOP_Y, ICON_TICK_MID_Y, ICON_TICK_BOT_Y).forEach { ty ->
            drawLine(
                color = rulerColor,
                start = Offset(w * ICON_TICK_LEFT, h * ty),
                end = Offset(w * ICON_TICK_RIGHT, h * ty),
                strokeWidth = thinStroke,
                cap = StrokeCap.Round,
            )
        }
        val cardTopLeft = Offset(w * ICON_CARD_LEFT, h * ICON_CARD_TOP)
        val cardSize = Size(w * ICON_CARD_WIDTH, h * ICON_CARD_HEIGHT)
        val radius = CornerRadius(minOf(w, h) * ICON_CARD_CORNER)
        drawRoundRect(
            color = cardColor.copy(alpha = ICON_CARD_FILL_ALPHA * alpha),
            topLeft = cardTopLeft,
            size = cardSize,
            cornerRadius = radius,
        )
        drawRoundRect(
            color = cardColor,
            topLeft = cardTopLeft,
            size = cardSize,
            cornerRadius = radius,
            style = Stroke(width = stroke),
        )
        drawLine(
            color = cardColor.copy(alpha = ICON_TEXT_LINE_ALPHA * alpha),
            start = Offset(w * ICON_LINE_LEFT, h * ICON_LINE_Y1),
            end = Offset(w * ICON_LINE_RIGHT_LONG, h * ICON_LINE_Y1),
            strokeWidth = thinStroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = cardColor.copy(alpha = ICON_TEXT_LINE_ALPHA * alpha),
            start = Offset(w * ICON_LINE_LEFT, h * ICON_LINE_Y2),
            end = Offset(w * ICON_LINE_RIGHT_SHORT, h * ICON_LINE_Y2),
            strokeWidth = thinStroke,
            cap = StrokeCap.Round,
        )
    }
}

internal fun resolveViewportTimelineTrackId(
    screen: WorkspaceScreen,
    canvas: CanvasInfo,
    viewport: BoardViewport,
    axisProjection: TimelineCanvasProjection?,
    appContext: Context,
): String {
    val scene = screen.scene ?: return ""
    val tracks = scene.tracks.sortedWith(compareBy({ it.position }, { it.id }))
    val validIds = tracks.mapTo(HashSet()) { it.id }
    val selectedTrack =
        screen.selectedNode
            ?.let { id -> (scene.nodes + scene.hiddenNodes).firstOrNull { it.id == id } }
            ?.let { it.track ?: it.derivedTrack }
            ?.takeIf { it in validIds }
    val viewportTrack =
        if (selectedTrack == null && viewport.isInitialized && viewport.size != IntSize.Zero) {
            val center =
                viewport.unproject(
                    Offset(
                        viewport.size.width / CENTER_DIVISOR,
                        viewport.size.height / CENTER_DIVISOR,
                    )
                )
            val centerPerp =
                if (canvas.direction == TimelineDirection.HORIZONTAL) center.y else center.x
            tracks
                .minByOrNull { track ->
                    val pos =
                        axisProjection?.tracks?.get(track.id)?.position
                            ?: viewport.trackPositionsPreview[track.id]
                            ?: track.position
                    abs(pos - centerPerp)
                }
                ?.id
        } else {
            null
        }
    val remembered =
        TimelineViewModeStore.read(appContext, scene.workspace, canvas.id).lastTrackId?.takeIf {
            it in validIds
        }
    return selectedTrack ?: viewportTrack ?: remembered ?: tracks.firstOrNull()?.id.orEmpty()
}

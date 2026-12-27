package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import com.dian.model.LayoutPoint
import com.dian.model.Narrative
import com.dian.model.Scene
import com.dian.model.TimelineCanvasProjection
import com.dian.model.TimelineDirection
import com.dian.model.TimelineLayout
import com.dian.model.TrackAxisProjection
import com.dian.model.TrackInfo
import kotlin.math.roundToInt

private const val MULTITRACK_SCHEMA = 3
private const val TRACK_BELT_ALPHA = 0.08f
private const val TRACK_LINE_ALPHA = 0.24f
private const val TRACK_BORDER_ALPHA = 0.45f
private const val TRACK_HEADER_ALPHA = 0.94f
private const val TRACK_LINE_WIDTH = 2f
private const val TRACK_LANE_AXIAL_PAD = 24.0

@Composable
internal fun TimelineTrackRails(
    scene: Scene,
    projection: TimelineCanvasProjection?,
    viewport: BoardViewport,
) {
    val canvas = scene.canvases.find { it.id == scene.canvas }
    val validMultitrack =
        (scene.graphSchema ?: 1) >= MULTITRACK_SCHEMA && canvas?.narrative == Narrative.TIMELINE
    val activeProjection = projection?.takeIf { validMultitrack } ?: return
    val fallback = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxSize()) {
        val scale = viewport.density * viewport.zoom
        scene.tracks.forEach { track ->
            val trackProj = activeProjection.tracks[track.id] ?: return@forEach
            val tint = runCatching { Color(track.color.toColorInt()) }.getOrDefault(fallback)
            drawTrackLane(trackProj, tint, activeProjection.direction, scale, viewport)
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawTrackLane(
    trackProj: TrackAxisProjection,
    tint: Color,
    direction: TimelineDirection,
    scale: Float,
    viewport: BoardViewport,
) {
    val pos = trackProj.position
    val belt = trackProj.mainBelt
    val axStart = trackProj.axialStart - TRACK_LANE_AXIAL_PAD
    val axEnd = trackProj.axialEnd + TRACK_LANE_AXIAL_PAD
    if (direction == TimelineDirection.HORIZONTAL) {
        val topLeft = viewport.project(LayoutPoint(axStart, pos + belt.low))
        val bottomRight = viewport.project(LayoutPoint(axEnd, pos + belt.high))
        drawRect(
            color = tint.copy(alpha = TRACK_BELT_ALPHA),
            topLeft = topLeft,
            size =
                androidx.compose.ui.geometry.Size(
                    (bottomRight.x - topLeft.x).coerceAtLeast(1f),
                    (bottomRight.y - topLeft.y).coerceAtLeast(1f),
                ),
        )
        val lineStart = viewport.project(LayoutPoint(axStart, pos))
        val lineEnd = viewport.project(LayoutPoint(axEnd, pos))
        drawLine(
            color = tint.copy(alpha = TRACK_LINE_ALPHA),
            start = lineStart,
            end = lineEnd,
            strokeWidth = TRACK_LINE_WIDTH * scale,
        )
    } else {
        val topLeft = viewport.project(LayoutPoint(pos + belt.low, axStart))
        val bottomRight = viewport.project(LayoutPoint(pos + belt.high, axEnd))
        drawRect(
            color = tint.copy(alpha = TRACK_BELT_ALPHA),
            topLeft = topLeft,
            size =
                androidx.compose.ui.geometry.Size(
                    (bottomRight.x - topLeft.x).coerceAtLeast(1f),
                    (bottomRight.y - topLeft.y).coerceAtLeast(1f),
                ),
        )
        val lineStart = viewport.project(LayoutPoint(pos, axStart))
        val lineEnd = viewport.project(LayoutPoint(pos, axEnd))
        drawLine(
            color = tint.copy(alpha = TRACK_LINE_ALPHA),
            start = lineStart,
            end = lineEnd,
            strokeWidth = TRACK_LINE_WIDTH * scale,
        )
    }
}

@Composable
internal fun TimelineTrackHeaders(
    scene: Scene,
    viewport: BoardViewport,
    busy: Boolean,
    onOpenTrack: (String) -> Unit,
) {
    val canvas = scene.canvases.find { it.id == scene.canvas } ?: return
    if ((scene.graphSchema ?: 1) < MULTITRACK_SCHEMA || canvas.narrative != Narrative.TIMELINE)
        return
    val direction = canvas.direction ?: TimelineDirection.VERTICAL
    scene.tracks.forEach { track ->
        val pos = viewport.trackPositionsPreview[track.id] ?: track.position
        val origin = TimelineLayout.trackHeaderOrigin(pos, direction)
        val activeDrag = viewport.draggedTrack?.first == track.id
        TrackHeaderPill(track, origin, viewport, activeDrag, busy) { onOpenTrack(track.id) }
    }
}

@Composable
private fun TrackHeaderPill(
    track: TrackInfo,
    origin: LayoutPoint,
    viewport: BoardViewport,
    dragging: Boolean,
    busy: Boolean,
    onOpenTrack: () -> Unit,
) {
    val fallback = MaterialTheme.colorScheme.primary
    val tint = runCatching { Color(track.color.toColorInt()) }.getOrDefault(fallback)
    Box(
        Modifier.offset {
                val projected = viewport.project(origin)
                IntOffset(projected.x.roundToInt(), projected.y.roundToInt())
            }
            .graphicsLayer(
                scaleX = viewport.zoom,
                scaleY = viewport.zoom,
                transformOrigin = TransformOrigin(0f, 0f),
            )
            .size(
                TimelineLayout.TRACK_HEADER_WIDTH.dp,
                TimelineLayout.TRACK_HEADER_HEIGHT.dp,
            )
            .semantics {
                contentDescription = "轨道 · ${track.name}"
                if (!busy) {
                    onClick(label = "打开轨道详情") {
                        onOpenTrack()
                        true
                    }
                }
            }
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = TRACK_HEADER_ALPHA),
            border =
                BorderStroke(
                    if (dragging) 2.dp else 1.dp,
                    tint.copy(alpha = if (dragging) 1f else TRACK_BORDER_ALPHA),
                ),
            shadowElevation = if (dragging) 8.dp else 3.dp,
        ) {
            Row(
                Modifier.padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ColorSwatchDot(track.color, size = 10.dp)
                Text(
                    track.name,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "≡",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

internal fun hitTrackHeader(
    scene: Scene,
    point: LayoutPoint,
    viewport: BoardViewport,
): TrackInfo? {
    val canvas = scene.canvases.find { it.id == scene.canvas }
    val multitrack =
        (scene.graphSchema ?: 1) >= MULTITRACK_SCHEMA && canvas?.narrative == Narrative.TIMELINE
    val direction = canvas?.direction ?: TimelineDirection.VERTICAL
    return if (!multitrack) null
    else
        scene.tracks.firstOrNull { track ->
            val pos = viewport.trackPositionsPreview[track.id] ?: track.position
            val origin = TimelineLayout.trackHeaderOrigin(pos, direction)
            point.x in origin.x..(origin.x + TimelineLayout.TRACK_HEADER_WIDTH) &&
                point.y in origin.y..(origin.y + TimelineLayout.TRACK_HEADER_HEIGHT)
        }
}

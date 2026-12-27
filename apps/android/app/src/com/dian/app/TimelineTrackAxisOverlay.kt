package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.dian.model.CanvasInfo
import com.dian.model.Narrative
import com.dian.model.Scene
import com.dian.model.TimelineAxisItem
import com.dian.model.TimelineCanvasProjection
import com.dian.model.TimelineDirection
import com.dian.model.TimelineTrackAxis
import com.dian.model.TrackAxisProjection
import com.dian.model.TrackInfo
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.currentDay
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private const val TRACK_POS_EPSILON = 1e-3
private const val VERTICAL_OUTER_LABEL_CLEARANCE = 58.0
private const val HORIZONTAL_OUTER_LABEL_CLEARANCE = 24.0
private const val VIEWPORT_MARGIN_PX = 40f
private const val TICK_BOX_DP = 28
private const val SPINE_BOX_THICKNESS_DP = 24
private const val MAX_SEMANTIC_DATE_TICKS = 16
private const val MIDNIGHT_GRACE_MS = 1_000L
private const val MIDNIGHT_CHUNK_MS = 3_600_000L
private const val TWO_MULTIPLIER = 2f
private const val PILL_BORDER_DP = 1
private const val PILL_ELEVATION_DP = 2
private const val PILL_HPAD_DP = 8
private const val PILL_VPAD_DP = 3

/**
 * Exposes non-touch-blocking semantic anchors for each track's built-in date axis and renders crisp
 * pill badges on collapsed `> 60`-day future gaps. Zero pointer handlers are attached so all board
 * pan/zoom/tap gestures pass straight through.
 */
@Composable
internal fun TimelineTrackAxisSemantics(
    scene: Scene,
    projection: TimelineCanvasProjection?,
    viewport: BoardViewport,
) {
    if (projection == null || viewport.size == IntSize.Zero) return
    val tracksById = scene.tracks.associateBy { it.id }
    val boardW = viewport.size.width.toFloat()
    val boardH = viewport.size.height.toFloat()
    val horiz = projection.direction == TimelineDirection.HORIZONTAL
    val densityPx = LocalDensity.current.density
    val tickHalfPx = (TICK_BOX_DP * densityPx) / 2f

    val outerThreshold =
        if (horiz) HORIZONTAL_OUTER_LABEL_CLEARANCE else VERTICAL_OUTER_LABEL_CLEARANCE
    val trackList = projection.tracks.values.toList()
    Box(Modifier.fillMaxSize()) {
        trackList.forEach { trackProj ->
            val trackInfo = tracksById[trackProj.trackId] ?: return@forEach
            val spinePerp = trackProj.position + trackProj.mainBelt.low - AXIS_SPINE_OFFSET
            val prevHigh =
                trackList
                    .filter { it.position < trackProj.position - TRACK_POS_EPSILON }
                    .maxOfOrNull { it.position + it.mainBelt.high }
            val tightOuter = prevHigh != null && (spinePerp - prevHigh) < outerThreshold
            TrackSpineSemanticAnchor(
                track = trackInfo,
                trackProj = trackProj,
                spinePerp = spinePerp,
                direction = projection.direction,
                viewport = viewport,
                boardW = boardW,
                boardH = boardH,
                densityPx = densityPx,
            )
            TrackAxisItemSemantics(
                track = trackInfo,
                trackProj = trackProj,
                spinePerp = spinePerp,
                tightOuter = tightOuter,
                horiz = horiz,
                todayText = projection.today.toString(),
                viewport = viewport,
                boardW = boardW,
                boardH = boardH,
                tickHalfPx = tickHalfPx,
            )
        }
    }
}

@Composable
private fun TrackSpineSemanticAnchor(
    track: TrackInfo,
    trackProj: TrackAxisProjection,
    spinePerp: Double,
    direction: TimelineDirection,
    viewport: BoardViewport,
    boardW: Float,
    boardH: Float,
    densityPx: Float,
) {
    val startPt = viewport.project(axisPoint(spinePerp, trackProj.axialStart, direction))
    val endPt = viewport.project(axisPoint(spinePerp, trackProj.axialEnd, direction))
    val halfThick = (SPINE_BOX_THICKNESS_DP * densityPx) / 2f
    val bounds =
        Rect(
                minOf(startPt.x, endPt.x) - halfThick,
                minOf(startPt.y, endPt.y) - halfThick,
                maxOf(startPt.x, endPt.x) + halfThick,
                maxOf(startPt.y, endPt.y) + halfThick,
            )
            .intersect(Rect(0f, 0f, boardW, boardH))
    if (bounds.isEmpty) return
    val dateCount = trackProj.items.count { it is TimelineAxisItem.DateGroup }
    val dirLabel = if (direction == TimelineDirection.HORIZONTAL) "横向" else "竖向"
    Box(
        Modifier.offset { IntOffset(bounds.left.roundToInt(), bounds.top.roundToInt()) }
            .size((bounds.width / densityPx).dp, (bounds.height / densityPx).dp)
            .semantics {
                contentDescription = "轨道时间轴 · ${track.name}"
                stateDescription = "$dirLabel · ${dateCount}个日期"
            }
    )
}

@Composable
private fun TrackAxisItemSemantics(
    track: TrackInfo,
    trackProj: TrackAxisProjection,
    spinePerp: Double,
    tightOuter: Boolean,
    horiz: Boolean,
    todayText: String,
    viewport: BoardViewport,
    boardW: Float,
    boardH: Float,
    tickHalfPx: Float,
) {
    val dir = if (horiz) TimelineDirection.HORIZONTAL else TimelineDirection.VERTICAL
    val tickBoxPx = tickHalfPx * TWO_MULTIPLIER
    val todayPt = viewport.project(axisPoint(spinePerp, trackProj.todayAxial, dir))
    if (isPointNearViewport(todayPt, boardW, boardH)) {
        Box(
            Modifier.offset {
                    tickLabelSideOffset(todayPt, horiz, tightOuter, tickHalfPx, tickBoxPx)
                }
                .size(TICK_BOX_DP.dp)
                .semantics {
                    contentDescription = "今天刻度 · ${track.name}"
                    stateDescription = todayText
                }
        )
    }

    var emittedDateTicks = 0
    trackProj.items.forEach { item ->
        when (item) {
            is TimelineAxisItem.DateGroup -> {
                if (!item.isToday && emittedDateTicks < MAX_SEMANTIC_DATE_TICKS) {
                    val pt = viewport.project(axisPoint(spinePerp, item.anchor, dir))
                    if (isPointNearViewport(pt, boardW, boardH)) {
                        emittedDateTicks++
                        Box(
                            Modifier.offset {
                                    tickLabelSideOffset(
                                        pt,
                                        horiz,
                                        tightOuter,
                                        tickHalfPx,
                                        tickBoxPx,
                                    )
                                }
                                .size(TICK_BOX_DP.dp)
                                .semantics {
                                    contentDescription = "日期刻度 · ${track.name} · ${item.day}"
                                }
                        )
                    }
                }
            }
            is TimelineAxisItem.CollapsedFutureGap -> {
                val pt = viewport.project(axisPoint(spinePerp, item.center, dir))
                if (isPointNearViewport(pt, boardW, boardH)) {
                    CollapsedFutureGapPill(track.name, item.emptyDays, pt, tickHalfPx)
                }
            }
            else -> Unit
        }
    }
}

private fun tickLabelSideOffset(
    pt: Offset,
    horiz: Boolean,
    tightOuter: Boolean,
    tickHalfPx: Float,
    tickBoxPx: Float,
): IntOffset =
    when {
        tightOuter && horiz -> IntOffset((pt.x - tickHalfPx).roundToInt(), pt.y.roundToInt())
        tightOuter -> IntOffset(pt.x.roundToInt(), (pt.y - tickHalfPx).roundToInt())
        horiz -> IntOffset((pt.x - tickHalfPx).roundToInt(), (pt.y - tickBoxPx).roundToInt())
        else -> IntOffset((pt.x - tickBoxPx).roundToInt(), (pt.y - tickHalfPx).roundToInt())
    }

@Composable
private fun CollapsedFutureGapPill(
    trackName: String,
    emptyDays: Long,
    centerPt: Offset,
    halfOffsetPx: Float,
) {
    Surface(
        modifier =
            Modifier.offset {
                    IntOffset(
                        (centerPt.x - halfOffsetPx * TWO_MULTIPLIER).roundToInt(),
                        (centerPt.y - halfOffsetPx).roundToInt(),
                    )
                }
                .semantics {
                    contentDescription = "折叠空日 · $trackName · 间隔 $emptyDays 天"
                },
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        border = BorderStroke(PILL_BORDER_DP.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = PILL_ELEVATION_DP.dp,
    ) {
        Text(
            "间隔 $emptyDays 天",
            modifier = Modifier.padding(horizontal = PILL_HPAD_DP.dp, vertical = PILL_VPAD_DP.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            maxLines = 1,
        )
    }
}

@Composable
internal fun MidnightDayObserver(
    controller: WorkspaceController,
    canvas: CanvasInfo,
    screen: WorkspaceScreen,
    viewport: BoardViewport,
    currentDay: LocalDate,
    onDayChanged: (LocalDate) -> Unit,
) {
    val latestScreen by rememberUpdatedState(screen)
    val latestCanvas by rememberUpdatedState(canvas)
    val latestDay by rememberUpdatedState(currentDay)
    LaunchedEffect(controller) {
        while (true) {
            val nextMidnight =
                LocalDate.now()
                    .plusDays(1L)
                    .atStartOfDay()
                    .atZone(ZoneId.systemDefault())
                    .toInstant()
            val remainMs =
                (nextMidnight.toEpochMilli() - System.currentTimeMillis() + MIDNIGHT_GRACE_MS)
                    .coerceAtLeast(MIDNIGHT_GRACE_MS)
            delay(minOf(remainMs, MIDNIGHT_CHUNK_MS))
            val observedDay = controller.currentDay()
            if (observedDay != latestDay) {
                adjustViewportAcrossMidnight(
                    latestCanvas,
                    latestScreen,
                    viewport,
                    latestDay,
                    observedDay,
                )
                onDayChanged(observedDay)
            }
        }
    }
}

@Composable
internal fun rememberMultitrackProjection(
    scene: Scene?,
    narrative: Narrative,
    direction: TimelineDirection?,
    viewport: BoardViewport,
    today: LocalDate,
): TimelineCanvasProjection? {
    return if (scene != null && narrative == Narrative.TIMELINE && direction != null) {
        remember(
            scene.token,
            scene.nodes,
            scene.tracks,
            scene.hiddenNodes,
            viewport.resizing,
            viewport.trackPositionsPreview,
            direction,
            today,
        ) {
            TimelineTrackAxis.project(
                nodes = scene.nodes,
                tracks = scene.tracks,
                direction = direction,
                hiddenNodes = scene.hiddenNodes,
                resizing = viewport.resizing,
                trackPositions = viewport.trackPositionsPreview,
                today = today,
            )
        }
    } else {
        null
    }
}

private fun adjustViewportAcrossMidnight(
    canvas: CanvasInfo,
    screen: WorkspaceScreen,
    viewport: BoardViewport,
    oldDay: LocalDate,
    newDay: LocalDate,
) {
    val scene = screen.scene
    val direction = canvas.direction
    if (scene != null && direction != null && canvas.narrative == Narrative.TIMELINE) {
        if (viewport.size == IntSize.Zero) return
        val before =
            TimelineTrackAxis.project(
                nodes = scene.nodes,
                tracks = scene.tracks,
                direction = direction,
                hiddenNodes = scene.hiddenNodes,
                resizing = viewport.resizing,
                trackPositions = viewport.trackPositionsPreview,
                today = oldDay,
            )
        val after =
            TimelineTrackAxis.project(
                nodes = scene.nodes,
                tracks = scene.tracks,
                direction = direction,
                hiddenNodes = scene.hiddenNodes,
                resizing = viewport.resizing,
                trackPositions = viewport.trackPositionsPreview,
                today = newDay,
            )
        val centerWorld =
            viewport.unproject(
                Offset(viewport.size.width / TWO_MULTIPLIER, viewport.size.height / TWO_MULTIPLIER)
            )
        val visibleIds = scene.nodes.mapTo(HashSet()) { it.id }
        val delta =
            TimelineTrackAxis.computeMidnightPanCorrection(before, after, centerWorld, visibleIds)
        val scale = viewport.density * viewport.zoom
        viewport.transform(
            Offset.Zero,
            Offset((-delta.x * scale).toFloat(), (-delta.y * scale).toFloat()),
            1f,
        )
    }
}

private fun isPointNearViewport(pt: Offset, boardW: Float, boardH: Float): Boolean =
    pt.x in -VIEWPORT_MARGIN_PX..(boardW + VIEWPORT_MARGIN_PX) &&
        pt.y in -VIEWPORT_MARGIN_PX..(boardH + VIEWPORT_MARGIN_PX)

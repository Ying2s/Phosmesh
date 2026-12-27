package com.dian.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import androidx.core.graphics.toColorInt
import com.dian.model.LayoutPoint
import com.dian.model.TimelineAxisItem
import com.dian.model.TimelineCanvasProjection
import com.dian.model.TimelineDirection
import com.dian.model.TrackAxisProjection
import java.time.LocalDate
import kotlin.math.max
import kotlin.math.min

internal const val AXIS_SPINE_OFFSET = 6.0
private const val SPINE_PAD = 18.0
private const val CULL_PAD = 160.0
private const val TRACK_POS_EPSILON = 1e-3
private const val VERTICAL_OUTER_LABEL_CLEARANCE = 58.0
private const val HORIZONTAL_OUTER_LABEL_CLEARANCE = 24.0
private const val TICK_INSET_DP = 5f
private const val TICK_OUTER_DP = 6f
private const val MINOR_TICK_DP = 3.5f
private const val GROUP_DOT_RADIUS_DP = 4f
private const val TODAY_DOT_RADIUS_DP = 5.5f
private const val FUTURE_FULL_ZOOM = 0.72f
private const val FUTURE_HALF_ZOOM = 0.45f
private const val FUTURE_HALF_STEP = 2
private const val FUTURE_SPARSE_STEP = 5
private const val SPINE_ALPHA = 0.7f
private const val GUIDE_ALPHA = 0.28f
private const val FUTURE_ALPHA = 0.55f
private const val HALF_FACTOR = 0.5f
private const val SPINE_STROKE_DP = 2f
private const val LINE_STROKE_DP = 1.5f
private const val SLASH_STROKE_DP = 1.8f
private const val SLASH_HALF_DP = 5f
private const val SLASH_SHIFT_DP = 3f
private val AXIS_TEXT_SP = 10.sp
private val AXIS_LINE_HEIGHT_SP = 12.sp

internal class AxisDrawTheme(
    val measurer: TextMeasurer,
    val labelStyle: TextStyle,
    val todayStyle: TextStyle,
    val futureColor: Color,
    val primaryColor: Color,
    val fallbackTrackColor: Color,
    val surfaceColor: Color,
    val dashEffect: PathEffect,
)

@Composable
internal fun TimelineTrackAxisCanvas(
    scene: com.dian.model.Scene,
    projection: TimelineCanvasProjection?,
    viewport: BoardViewport,
) {
    if (projection == null) return
    val measurer = rememberTextMeasurer()
    val baseStyle =
        MaterialTheme.typography.labelSmall.copy(
            fontSize = AXIS_TEXT_SP,
            lineHeight = AXIS_LINE_HEIGHT_SP,
        )
    val theme =
        AxisDrawTheme(
            measurer = measurer,
            labelStyle = baseStyle,
            todayStyle = baseStyle.copy(fontWeight = FontWeight.Bold),
            futureColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = FUTURE_ALPHA),
            primaryColor = MaterialTheme.colorScheme.primary,
            fallbackTrackColor = MaterialTheme.colorScheme.primary,
            surfaceColor = MaterialTheme.colorScheme.surface,
            dashEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f),
        )
    val tracksById = scene.tracks.associateBy { it.id }
    val trackList = projection.tracks.values.toList()
    Canvas(Modifier.fillMaxSize()) {
        val topLeftWorld = viewport.unproject(Offset.Zero)
        val bottomRightWorld = viewport.unproject(Offset(size.width, size.height))
        val horiz = projection.direction == TimelineDirection.HORIZONTAL
        val visMin =
            if (horiz) min(topLeftWorld.x, bottomRightWorld.x) - CULL_PAD
            else min(topLeftWorld.y, bottomRightWorld.y) - CULL_PAD
        val visMax =
            if (horiz) max(topLeftWorld.x, bottomRightWorld.x) + CULL_PAD
            else max(topLeftWorld.y, bottomRightWorld.y) + CULL_PAD
        val outerThreshold =
            if (horiz) HORIZONTAL_OUTER_LABEL_CLEARANCE else VERTICAL_OUTER_LABEL_CLEARANCE
        trackList.forEach { trackProj ->
            val info = tracksById[trackProj.trackId]
            val tint = runCatching {
                Color((info?.color ?: "#3B6E8C").toColorInt())
            }
                .getOrDefault(theme.fallbackTrackColor)
            val spinePerp = trackProj.position + trackProj.mainBelt.low - AXIS_SPINE_OFFSET
            val prevHigh =
                trackList
                    .filter { it.position < trackProj.position - TRACK_POS_EPSILON }
                    .maxOfOrNull { it.position + it.mainBelt.high }
            val tightOuter = prevHigh != null && (spinePerp - prevHigh) < outerThreshold
            drawTrackAxis(
                track = trackProj,
                tightOuter = tightOuter,
                projection = projection,
                tint = tint,
                visMin = visMin,
                visMax = visMax,
                viewport = viewport,
                theme = theme,
            )
        }
    }
}

private fun DrawScope.drawTrackAxis(
    track: TrackAxisProjection,
    tightOuter: Boolean,
    projection: TimelineCanvasProjection,
    tint: Color,
    visMin: Double,
    visMax: Double,
    viewport: BoardViewport,
    theme: AxisDrawTheme,
) {
    val dir = projection.direction
    val spinePerp = track.position + track.mainBelt.low - AXIS_SPINE_OFFSET
    val startPt = viewport.project(axisPoint(spinePerp, track.axialStart - SPINE_PAD, dir))
    val endPt = viewport.project(axisPoint(spinePerp, track.axialEnd + SPINE_PAD, dir))
    drawLine(
        color = tint.copy(alpha = SPINE_ALPHA),
        start = startPt,
        end = endPt,
        strokeWidth = SPINE_STROKE_DP * density,
    )
    val labelStep =
        when {
            viewport.zoom >= FUTURE_FULL_ZOOM -> 1
            viewport.zoom >= FUTURE_HALF_ZOOM -> FUTURE_HALF_STEP
            else -> FUTURE_SPARSE_STEP
        }
    var futureIdx = 0
    track.items.forEach { item ->
        val axialPos = itemAnchorAxial(item)
        val inView = item.end >= visMin && item.start <= visMax
        if (item is TimelineAxisItem.FutureDayTick) {
            if (inView) {
                val showText = futureIdx % labelStep == 0
                drawFutureTick(
                    item,
                    spinePerp,
                    tightOuter,
                    dir,
                    showText,
                    projection.today,
                    viewport,
                    theme,
                )
            }
            futureIdx++
        } else if (inView) {
            drawMajorAxisItem(
                item,
                axialPos,
                spinePerp,
                tightOuter,
                track,
                projection.today,
                dir,
                tint,
                viewport,
                theme,
            )
        }
    }
}

private fun DrawScope.drawMajorAxisItem(
    item: TimelineAxisItem,
    axialPos: Double,
    spinePerp: Double,
    tightOuter: Boolean,
    track: TrackAxisProjection,
    today: LocalDate,
    dir: TimelineDirection,
    tint: Color,
    viewport: BoardViewport,
    theme: AxisDrawTheme,
) {
    val anchorScreen = viewport.project(axisPoint(spinePerp, axialPos, dir))
    when (item) {
        is TimelineAxisItem.DateGroup -> {
            val tickColor = if (item.isToday) theme.primaryColor else tint
            drawTickMark(
                anchorScreen,
                TICK_OUTER_DP * density,
                TICK_INSET_DP * density,
                dir,
                tickColor,
            )
            drawCircle(tickColor, radius = GROUP_DOT_RADIUS_DP * density, center = anchorScreen)
            val label = formatGroupLabel(item, today)
            val groupStartScreen = viewport.project(axisPoint(spinePerp, item.start, dir))
            drawAxisLabel(
                anchorScreen,
                label,
                dir,
                tightOuter,
                groupStartScreen,
                tickColor,
                theme.labelStyle,
                theme,
            )
        }
        is TimelineAxisItem.TodayAnchor -> {
            drawTodayAnchorItem(
                anchorScreen = anchorScreen,
                axialPos = axialPos,
                track = track,
                day = item.day,
                tightOuter = tightOuter,
                dir = dir,
                viewport = viewport,
                theme = theme,
            )
        }
        is TimelineAxisItem.CollapsedFutureGap -> {
            drawCollapsedSlash(anchorScreen, tint, dir)
        }
        is TimelineAxisItem.FutureDayTick -> Unit
    }
}

private fun DrawScope.drawTodayAnchorItem(
    anchorScreen: Offset,
    axialPos: Double,
    track: TrackAxisProjection,
    day: LocalDate,
    tightOuter: Boolean,
    dir: TimelineDirection,
    viewport: BoardViewport,
    theme: AxisDrawTheme,
) {
    val laneLow = viewport.project(axisPoint(track.position + track.mainBelt.low, axialPos, dir))
    val laneHigh = viewport.project(axisPoint(track.position + track.mainBelt.high, axialPos, dir))
    drawLine(
        color = theme.primaryColor.copy(alpha = GUIDE_ALPHA),
        start = laneLow,
        end = laneHigh,
        strokeWidth = LINE_STROKE_DP * density,
        pathEffect = theme.dashEffect,
    )
    drawTickMark(
        anchorScreen,
        TICK_OUTER_DP * density,
        TICK_INSET_DP * density,
        dir,
        theme.primaryColor,
    )
    drawCircle(theme.primaryColor, radius = TODAY_DOT_RADIUS_DP * density, center = anchorScreen)
    val label = "今天 ${formatMonthDay(day)}"
    drawAxisLabel(
        anchorScreen,
        label,
        dir,
        tightOuter,
        null,
        theme.primaryColor,
        theme.todayStyle,
        theme,
    )
}

private fun DrawScope.drawFutureTick(
    item: TimelineAxisItem.FutureDayTick,
    spinePerp: Double,
    tightOuter: Boolean,
    dir: TimelineDirection,
    showText: Boolean,
    today: LocalDate,
    viewport: BoardViewport,
    theme: AxisDrawTheme,
) {
    val pt = viewport.project(axisPoint(spinePerp, item.center, dir))
    val len = MINOR_TICK_DP * density
    drawTickMark(pt, len, len * HALF_FACTOR, dir, theme.futureColor)
    if (showText) {
        val label =
            if (
                item.day.year != today.year && item.day.dayOfMonth == 1 && item.day.monthValue == 1
            ) {
                "${item.day.year}/01"
            } else {
                formatMonthDay(item.day)
            }
        drawAxisLabel(pt, label, dir, tightOuter, null, theme.futureColor, theme.labelStyle, theme)
    }
}

private fun DrawScope.drawTickMark(
    anchor: Offset,
    outerPx: Float,
    innerPx: Float,
    dir: TimelineDirection,
    color: Color,
) {
    val start =
        if (dir == TimelineDirection.HORIZONTAL) Offset(anchor.x, anchor.y - outerPx)
        else Offset(anchor.x - outerPx, anchor.y)
    val end =
        if (dir == TimelineDirection.HORIZONTAL) Offset(anchor.x, anchor.y + innerPx)
        else Offset(anchor.x + innerPx, anchor.y)
    drawLine(color = color, start = start, end = end, strokeWidth = LINE_STROKE_DP * density)
}

private fun DrawScope.drawCollapsedSlash(
    center: Offset,
    tint: Color,
    dir: TimelineDirection,
) {
    val half = SLASH_HALF_DP * density
    val shift = SLASH_SHIFT_DP * density
    for (s in listOf(-shift, shift)) {
        val start =
            if (dir == TimelineDirection.HORIZONTAL) {
                Offset(center.x + s - half * HALF_FACTOR, center.y + half)
            } else {
                Offset(center.x - half, center.y + s - half * HALF_FACTOR)
            }
        val end =
            if (dir == TimelineDirection.HORIZONTAL) {
                Offset(center.x + s + half * HALF_FACTOR, center.y - half)
            } else {
                Offset(center.x + half, center.y + s + half * HALF_FACTOR)
            }
        drawLine(
            tint.copy(alpha = SPINE_ALPHA),
            start,
            end,
            strokeWidth = SLASH_STROKE_DP * density,
        )
    }
}

internal fun axisPoint(perp: Double, axial: Double, dir: TimelineDirection): LayoutPoint =
    if (dir == TimelineDirection.HORIZONTAL) LayoutPoint(axial, perp) else LayoutPoint(perp, axial)

internal fun itemAnchorAxial(item: TimelineAxisItem): Double =
    when (item) {
        is TimelineAxisItem.DateGroup -> item.anchor
        is TimelineAxisItem.TodayAnchor -> item.center
        is TimelineAxisItem.FutureDayTick -> item.center
        is TimelineAxisItem.CollapsedFutureGap -> item.center
    }

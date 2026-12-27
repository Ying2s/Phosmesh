package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import com.dian.model.Scene
import com.dian.model.ScheduleStatus
import com.dian.model.TimelineLayout
import com.dian.model.TimelineRulerSlot
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

private const val APPT_OPEN_LIGHT = 0xFF6B3FD9
private const val TODO_OPEN_LIGHT = 0xFFC46A00
private const val DONE_LIGHT = 0xFF1F7A53
private const val APPT_OPEN_DARK = 0xFFC4A7FF
private const val TODO_OPEN_DARK = 0xFFFFBE5C
private const val DONE_DARK = 0xFF6DD6A5

private const val BADGE_BG_ALPHA = 0.14f
private const val BADGE_BORDER_ALPHA = 0.34f
private const val SUB_TICKS_BETWEEN_SLOTS = 3
private const val SUB_STEP_DIVISOR = 4f
private const val CENTER_SUB_INDEX = 2
private const val CENTER_SLOT_WINDOW = 1.5
private const val SNAP_VISUAL_EPSILON = 0.001f

private const val PERSPECTIVE_FALLOFF = 0.65f
private const val MIN_PERSPECTIVE = 0.35f
private const val EDGE_PAD_PX = 6f
private const val MARKER_CLEARANCE_PX = 15f
private const val MARKER_PAD_PX = 7f

private const val MAJOR_MIN_SCALE = 0.56f
private const val MAJOR_SCALE_GAIN = 0.44f
private const val MAJOR_MIN_ALPHA = 0.44f
private const val MAJOR_ALPHA_GAIN = 0.56f
private const val SELECTED_STROKE_PX = 4.5f
private const val NORMAL_STROKE_PX = 2.4f
private const val MIN_MAJOR_STROKE_PX = 1.4f

private const val SUB_MID_SCALE = 0.56f
private const val SUB_QUARTER_SCALE = 0.38f
private const val SUB_MIN_ALPHA = 0.22f
private const val SUB_ALPHA_GAIN = 0.52f
private const val SUB_MIN_STROKE_PX = 1.0f
private const val SUB_STROKE_GAIN_PX = 0.65f

private const val SELECTED_MARKER_RADIUS = 5.2f
private const val NORMAL_MARKER_RADIUS = 4.0f
private const val MIN_MARKER_RADIUS = 2.6f
private const val NORMAL_DOT_SCALE = 0.85f
private const val DIAMOND_SCALE = 1.15f
private const val RING_STROKE_PX = 1.8f
private const val RANK_APPOINTMENT_INCOMPLETE = 3

internal enum class RulerSlotPriority(val rank: Int, val symbol: String, val label: String) {
    NORMAL(0, "", "普通"),
    COMPLETED_SCHEDULE(1, "✓", "已完成日程"),
    TODO_INCOMPLETE(2, "●", "含未完成待办"),
    APPOINTMENT_INCOMPLETE(RANK_APPOINTMENT_INCOMPLETE, "◆", "含未完成约定"),
}

internal data class RulerPalette(
    val appointmentIncomplete: Color,
    val todoIncomplete: Color,
    val completed: Color,
    val normal: Color,
    val subTick: Color,
    val activePointer: Color,
)

internal class RulerTickDrawSpec(
    val slots: List<TimelineRulerSlot>,
    val priorities: List<RulerSlotPriority>,
    val displayPos: Float,
    val activeIndex: Int,
    val horizontal: Boolean,
    val pitchPx: Float,
    val palette: RulerPalette,
)

private class TickCanvasGeometry(val extentPx: Float, val baseSpan: Float)

private class TickSpan(val start: Float, val length: Float, val stroke: Float)

internal fun schedulePriority(status: ScheduleStatus?): RulerSlotPriority =
    when (status) {
        ScheduleStatus.APPOINTMENT_INCOMPLETE -> RulerSlotPriority.APPOINTMENT_INCOMPLETE
        ScheduleStatus.TODO_INCOMPLETE -> RulerSlotPriority.TODO_INCOMPLETE
        ScheduleStatus.APPOINTMENT_COMPLETE,
        ScheduleStatus.TODO_COMPLETE -> RulerSlotPriority.COMPLETED_SCHEDULE
        ScheduleStatus.NORMAL,
        null -> RulerSlotPriority.NORMAL
    }

internal fun aggregateSlotPriorities(
    scene: Scene,
    slots: List<TimelineRulerSlot>,
): List<RulerSlotPriority> {
    if (slots.isEmpty()) return emptyList()
    val slotIndexByRoot = slots.associate { it.occurrenceId to it.index }
    val priorities = MutableList(slots.size) { schedulePriority(slots[it].schedule) }
    scene.nodes.forEach { node ->
        val candidate = schedulePriority(node.schedule)
        if (candidate.rank > 0 && node.id !in scene.unsupportedCoordinates) {
            val rootId =
                if (node.parent == null) node.id
                else TimelineLayout.clusterRootId(node.id, scene.nodes, scene.hiddenNodes)
            val idx = rootId?.let(slotIndexByRoot::get)
            if (idx != null && candidate.rank > priorities[idx].rank) {
                priorities[idx] = candidate
            }
        }
    }
    return priorities
}

@Composable
internal fun rememberRulerPalette(): RulerPalette {
    val dark = isSystemInDarkTheme()
    val scheme = MaterialTheme.colorScheme
    return RulerPalette(
        appointmentIncomplete = Color(if (dark) APPT_OPEN_DARK else APPT_OPEN_LIGHT),
        todoIncomplete = Color(if (dark) TODO_OPEN_DARK else TODO_OPEN_LIGHT),
        completed = Color(if (dark) DONE_DARK else DONE_LIGHT),
        normal = scheme.outline,
        subTick = scheme.outlineVariant,
        activePointer = scheme.primary,
    )
}

@Composable
internal fun SchedulePriorityBadge(priority: RulerSlotPriority, palette: RulerPalette) {
    if (priority == RulerSlotPriority.NORMAL) return
    val accent = priorityTint(priority, palette)
    val icon =
        when (priority) {
            RulerSlotPriority.APPOINTMENT_INCOMPLETE -> AppIcons.AppointmentOpen
            RulerSlotPriority.TODO_INCOMPLETE -> AppIcons.TodoOpen
            RulerSlotPriority.COMPLETED_SCHEDULE -> AppIcons.TodoDone
            RulerSlotPriority.NORMAL -> AppIcons.Timeline
        }
    Surface(
        shape = CircleShape,
        color = accent.copy(alpha = BADGE_BG_ALPHA),
        contentColor = accent,
        border = BorderStroke(1.dp, accent.copy(alpha = BADGE_BORDER_ALPHA)),
    ) {
        Row(
            Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(12.dp))
            Text(
                priority.label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun DrawScope.drawVisibleRulerTicks(spec: RulerTickDrawSpec) {
    if (spec.slots.isEmpty() || spec.pitchPx <= SNAP_VISUAL_EPSILON) return
    val extentPx = if (spec.horizontal) size.width else size.height
    val crossPx = if (spec.horizontal) size.height else size.width
    val baseSpan = (crossPx - EDGE_PAD_PX - MARKER_CLEARANCE_PX).coerceAtLeast(EDGE_PAD_PX)
    val geometry = TickCanvasGeometry(extentPx, baseSpan)
    val centerCoord = extentPx / 2f
    val halfWindow = (extentPx / spec.pitchPx / 2.0) + CENTER_SLOT_WINDOW
    val first = floor(spec.displayPos - halfWindow).toInt().coerceIn(0, spec.slots.lastIndex)
    val last = ceil(spec.displayPos + halfWindow).toInt().coerceIn(0, spec.slots.lastIndex)
    for (i in first until last) {
        drawSubTicksForSlot(spec, i, geometry)
    }
    for (i in first..last) {
        val coord = centerCoord + (i - spec.displayPos) * spec.pitchPx
        val halfExtent = (extentPx / 2f).coerceAtLeast(1f)
        val normDist = (abs(coord - centerCoord) / halfExtent).coerceIn(0f, 1f)
        val perspective =
            (1f - normDist * normDist * PERSPECTIVE_FALLOFF).coerceIn(MIN_PERSPECTIVE, 1f)
        drawMajorSlotTick(spec, i, coord, geometry, perspective)
    }
}

private fun DrawScope.drawSubTicksForSlot(
    spec: RulerTickDrawSpec,
    slotIndex: Int,
    geometry: TickCanvasGeometry,
) {
    val centerCoord = geometry.extentPx / 2f
    val halfExtent = centerCoord.coerceAtLeast(1f)
    val basePad = if (spec.horizontal) EDGE_PAD_PX else MARKER_CLEARANCE_PX
    for (step in 1..SUB_TICKS_BETWEEN_SLOTS) {
        val frac = step / SUB_STEP_DIVISOR
        val coord = centerCoord + (slotIndex + frac - spec.displayPos) * spec.pitchPx
        if (coord in 0f..geometry.extentPx) {
            val normDist = (abs(coord - centerCoord) / halfExtent).coerceIn(0f, 1f)
            val perspective =
                (1f - normDist * normDist * PERSPECTIVE_FALLOFF).coerceIn(MIN_PERSPECTIVE, 1f)
            val baseRatio = if (step == CENTER_SUB_INDEX) SUB_MID_SCALE else SUB_QUARTER_SCALE
            val length = geometry.baseSpan * baseRatio * perspective
            val startCross = basePad + (geometry.baseSpan - length) / 2f
            val alpha = (SUB_MIN_ALPHA + SUB_ALPHA_GAIN * perspective).coerceIn(0f, 1f)
            val stroke = SUB_MIN_STROKE_PX + SUB_STROKE_GAIN_PX * perspective
            drawOrientedTick(
                spec.horizontal,
                spec.palette.subTick.copy(alpha),
                coord,
                TickSpan(startCross, length, stroke),
            )
        }
    }
}

private fun DrawScope.drawMajorSlotTick(
    spec: RulerTickDrawSpec,
    index: Int,
    coord: Float,
    geometry: TickCanvasGeometry,
    perspective: Float,
) {
    val priority = spec.priorities.getOrElse(index) { RulerSlotPriority.NORMAL }
    val isSelected = index == spec.activeIndex
    val scale = if (isSelected) 1f else MAJOR_MIN_SCALE + MAJOR_SCALE_GAIN * perspective
    val length = geometry.baseSpan * scale
    val alpha =
        if (isSelected) 1f else (MAJOR_MIN_ALPHA + MAJOR_ALPHA_GAIN * perspective).coerceIn(0f, 1f)
    val lineTint = priorityTint(priority, spec.palette).copy(alpha = alpha)
    val stroke =
        if (isSelected) SELECTED_STROKE_PX
        else (NORMAL_STROKE_PX * perspective).coerceAtLeast(MIN_MAJOR_STROKE_PX)
    val radius =
        if (isSelected) SELECTED_MARKER_RADIUS
        else (NORMAL_MARKER_RADIUS * perspective).coerceAtLeast(MIN_MARKER_RADIUS)
    val basePad = if (spec.horizontal) EDGE_PAD_PX else MARKER_CLEARANCE_PX
    val crossStart = basePad + (geometry.baseSpan - length) / 2f
    drawOrientedTick(spec.horizontal, lineTint, coord, TickSpan(crossStart, length, stroke))
    val markerCenter =
        if (spec.horizontal) Offset(coord, size.height - MARKER_PAD_PX)
        else Offset(MARKER_PAD_PX, coord)
    val trackTint =
        spec.slots[index].trackColor?.let { raw ->
            runCatching { Color(raw.toColorInt()) }.getOrNull()
        }
    drawPriorityMarker(priority, markerCenter, radius, lineTint, trackTint)
}

private fun DrawScope.drawOrientedTick(
    horizontal: Boolean,
    tint: Color,
    axialCoord: Float,
    span: TickSpan,
) {
    val start = if (horizontal) Offset(axialCoord, span.start) else Offset(span.start, axialCoord)
    val end =
        if (horizontal) Offset(axialCoord, span.start + span.length)
        else Offset(span.start + span.length, axialCoord)
    drawLine(tint, start, end, span.stroke, StrokeCap.Round)
}

private fun DrawScope.drawPriorityMarker(
    priority: RulerSlotPriority,
    center: Offset,
    radius: Float,
    tint: Color,
    trackTint: Color?,
) {
    when (priority) {
        RulerSlotPriority.APPOINTMENT_INCOMPLETE -> {
            val half = radius * DIAMOND_SCALE
            val diamond =
                Path().apply {
                    moveTo(center.x, center.y - half)
                    lineTo(center.x + half, center.y)
                    lineTo(center.x, center.y + half)
                    lineTo(center.x - half, center.y)
                    close()
                }
            drawPath(diamond, tint)
        }
        RulerSlotPriority.TODO_INCOMPLETE -> drawCircle(tint, radius = radius, center = center)
        RulerSlotPriority.COMPLETED_SCHEDULE ->
            drawCircle(
                tint,
                radius = radius,
                center = center,
                style = Stroke(width = RING_STROKE_PX),
            )
        RulerSlotPriority.NORMAL ->
            drawCircle(
                (trackTint ?: tint).copy(alpha = tint.alpha),
                radius = radius * NORMAL_DOT_SCALE,
                center = center,
            )
    }
}

private fun priorityTint(priority: RulerSlotPriority, palette: RulerPalette): Color =
    when (priority) {
        RulerSlotPriority.APPOINTMENT_INCOMPLETE -> palette.appointmentIncomplete
        RulerSlotPriority.TODO_INCOMPLETE -> palette.todoIncomplete
        RulerSlotPriority.COMPLETED_SCHEDULE -> palette.completed
        RulerSlotPriority.NORMAL -> palette.normal
    }

package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dian.model.NodeGeometry
import com.dian.model.ScheduleStatus

private const val TODO_OPEN_BG = 0xFFFFF3DC
private const val TODO_OPEN_FG = 0xFF7D4800
private const val TODO_DONE_BG = 0xFFE2F5EA
private const val TODO_DONE_FG = 0xFF146C43
private const val APPT_OPEN_BG = 0xFFEDE7FF
private const val APPT_OPEN_FG = 0xFF5333A6
private const val APPT_DONE_BG = 0xFFE0F4F4
private const val APPT_DONE_FG = 0xFF0E6B6E
private const val NORMAL_BG = 0xFFEAF0EE
private const val NORMAL_FG = 0xFF3E4C47
private const val BORDER_ALPHA = 0.28f
private val COMPACT_BADGE_H_PAD = 4.dp
private val BADGE_H_PAD = 6.dp
private val COMPACT_BADGE_V_PAD = 2.dp
private val BADGE_V_PAD = 1.dp
private val BADGE_SPACING = 3.dp
private val COMPACT_ICON_SIZE = 12.dp
private val BADGE_ICON_SIZE = 11.dp
private const val HEADER_LARGE_WIDTH = 200.0
private const val HEADER_COMPACT_HEIGHT = 100.0

internal class ScheduleHeaderSpec(
    val schedule: ScheduleStatus?,
    val action: (() -> Unit)?,
    val compactOnly: Boolean,
    val inline: Boolean,
    val celebration: ScheduleCelebrationVisual? = null,
)

@Composable
internal fun NodeHeaderWithSchedule(
    title: String,
    dimensions: NodeGeometry,
    spec: ScheduleHeaderSpec,
) {
    val compact = dimensions.height < HEADER_COMPACT_HEIGHT
    val titleStyle =
        if (dimensions.width >= HEADER_LARGE_WIDTH) MaterialTheme.typography.titleMedium
        else MaterialTheme.typography.titleSmall
    if (spec.schedule != null && spec.inline) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement =
                Arrangement.spacedBy(AppSpace.tiny, Alignment.CenterHorizontally),
        ) {
            Text(
                title,
                modifier = Modifier.weight(1f, fill = false),
                style = titleStyle,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = if (compact) 1 else 2,
                overflow = TextOverflow.Ellipsis,
            )
            ScheduleCardBadge(
                spec.schedule,
                spec.action,
                compactIconOnly = false,
                celebration = spec.celebration,
            )
        }
    } else {
        spec.schedule?.let {
            ScheduleCardBadge(
                it,
                spec.action,
                compactIconOnly = spec.compactOnly,
                celebration = spec.celebration,
            )
        }
        Text(
            title,
            style = titleStyle,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = if (compact) 1 else 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal data class ScheduleVisual(
    val icon: ImageVector,
    val shortLabel: String,
    val fullLabel: String,
    val containerColor: Color,
    val contentColor: Color,
)

internal fun scheduleVisual(status: ScheduleStatus): ScheduleVisual =
    when (status) {
        ScheduleStatus.TODO_INCOMPLETE ->
            ScheduleVisual(
                AppIcons.TodoOpen,
                "待办",
                status.label,
                Color(TODO_OPEN_BG),
                Color(TODO_OPEN_FG),
            )
        ScheduleStatus.TODO_COMPLETE ->
            ScheduleVisual(
                AppIcons.TodoDone,
                "已完成",
                status.label,
                Color(TODO_DONE_BG),
                Color(TODO_DONE_FG),
            )
        ScheduleStatus.APPOINTMENT_INCOMPLETE ->
            ScheduleVisual(
                AppIcons.AppointmentOpen,
                "约定",
                status.label,
                Color(APPT_OPEN_BG),
                Color(APPT_OPEN_FG),
            )
        ScheduleStatus.APPOINTMENT_COMPLETE ->
            ScheduleVisual(
                AppIcons.AppointmentDone,
                "已履约",
                status.label,
                Color(APPT_DONE_BG),
                Color(APPT_DONE_FG),
            )
        ScheduleStatus.NORMAL ->
            ScheduleVisual(
                AppIcons.Timeline,
                "普通",
                status.label,
                Color(NORMAL_BG),
                Color(NORMAL_FG),
            )
    }

@Composable
internal fun ScheduleCardBadge(
    status: ScheduleStatus,
    onAction: (() -> Unit)? = null,
    compactIconOnly: Boolean = false,
    celebration: ScheduleCelebrationVisual? = null,
) {
    val visual = scheduleVisual(status)
    val actionLabel =
        when (status) {
            ScheduleStatus.TODO_INCOMPLETE -> "标记为待办已完成"
            ScheduleStatus.APPOINTMENT_INCOMPLETE -> "标记为约定已完成"
            ScheduleStatus.APPOINTMENT_COMPLETE -> "将约定改回未完成"
            else -> null
        }
    val clickModifier =
        if (onAction == null || actionLabel == null) Modifier
        else
            Modifier.clip(CircleShape)
                .clickable(onClickLabel = actionLabel, role = Role.Button, onClick = onAction)
    val semanticsModifier =
        if (compactIconOnly) Modifier.semantics { contentDescription = visual.fullLabel }
        else Modifier
    val containerColor = celebrationBackgroundColor(visual.containerColor, celebration)
    Surface(
        modifier =
            clickModifier
                .then(semanticsModifier)
                .scheduleCelebrationEffect(celebration, visual.contentColor),
        shape = CircleShape,
        color = containerColor,
        contentColor = visual.contentColor,
        border = BorderStroke(1.dp, visual.contentColor.copy(alpha = BORDER_ALPHA)),
    ) {
        Row(
            Modifier.padding(
                horizontal = if (compactIconOnly) COMPACT_BADGE_H_PAD else BADGE_H_PAD,
                vertical = if (compactIconOnly) COMPACT_BADGE_V_PAD else BADGE_V_PAD,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BADGE_SPACING),
        ) {
            Icon(
                visual.icon,
                contentDescription = null,
                modifier =
                    Modifier.size(if (compactIconOnly) COMPACT_ICON_SIZE else BADGE_ICON_SIZE),
            )
            if (!compactIconOnly) {
                Text(
                    visual.fullLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
internal fun ScheduleRulerBadge(status: ScheduleStatus, compact: Boolean = false) {
    val visual = scheduleVisual(status)
    Surface(
        shape = CircleShape,
        color = visual.containerColor,
        contentColor = visual.contentColor,
        border = BorderStroke(1.dp, visual.contentColor.copy(alpha = BORDER_ALPHA)),
    ) {
        Row(
            Modifier.padding(horizontal = if (compact) 5.dp else 7.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(visual.icon, contentDescription = null, modifier = Modifier.size(12.dp))
            Text(
                if (compact) visual.shortLabel else visual.fullLabel,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

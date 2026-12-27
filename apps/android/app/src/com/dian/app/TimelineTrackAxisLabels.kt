package com.dian.app

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import com.dian.model.TimelineAxisItem
import com.dian.model.TimelineDirection
import java.time.LocalDate

private const val TICK_OUTER_DP = 6f
private const val LABEL_GAP_DP = 4f
private const val TIGHT_INNER_PAD_DP = 4f
private const val TIGHT_GAP_ABOVE_CARD_DP = 2f
private const val TIGHT_PILL_PAD_H_DP = 4f
private const val TIGHT_PILL_PAD_V_DP = 1.5f
private const val TIGHT_PILL_CORNER_DP = 4f
private const val TIGHT_PILL_BG_ALPHA = 0.88f
private const val PILL_DOUBLE_FACTOR = 2f

internal fun DrawScope.drawAxisLabel(
    anchor: Offset,
    text: String,
    dir: TimelineDirection,
    tightOuter: Boolean,
    groupStartScreen: Offset?,
    color: Color,
    style: TextStyle,
    theme: AxisDrawTheme,
) {
    val result = theme.measurer.measure(text, style = style.copy(color = color))
    val gap = (TICK_OUTER_DP + LABEL_GAP_DP) * density
    val topLeft =
        when {
            tightOuter ->
                tightAxisLabelOffset(
                    anchor,
                    groupStartScreen,
                    result.size.width,
                    result.size.height,
                    dir,
                )
            dir == TimelineDirection.HORIZONTAL ->
                Offset(anchor.x - result.size.width / 2f, anchor.y - gap - result.size.height)
            else -> Offset(anchor.x - gap - result.size.width, anchor.y - result.size.height / 2f)
        }
    if (tightOuter) {
        val padH = TIGHT_PILL_PAD_H_DP * density
        val padV = TIGHT_PILL_PAD_V_DP * density
        val corner = TIGHT_PILL_CORNER_DP * density
        drawRoundRect(
            color = theme.surfaceColor.copy(alpha = TIGHT_PILL_BG_ALPHA),
            topLeft = Offset(topLeft.x - padH, topLeft.y - padV),
            size =
                Size(
                    result.size.width + padH * PILL_DOUBLE_FACTOR,
                    result.size.height + padV * PILL_DOUBLE_FACTOR,
                ),
            cornerRadius = CornerRadius(corner, corner),
        )
    }
    drawText(result, topLeft = topLeft)
}

private fun DrawScope.tightAxisLabelOffset(
    anchor: Offset,
    groupStartScreen: Offset?,
    textWidth: Int,
    textHeight: Int,
    dir: TimelineDirection,
): Offset {
    val innerPad = TIGHT_INNER_PAD_DP * density
    val aboveGap = TIGHT_GAP_ABOVE_CARD_DP * density
    return when {
        dir == TimelineDirection.HORIZONTAL && groupStartScreen != null ->
            Offset(groupStartScreen.x + aboveGap, anchor.y + innerPad)
        dir == TimelineDirection.HORIZONTAL ->
            Offset(anchor.x - textWidth / PILL_DOUBLE_FACTOR, anchor.y + innerPad)
        groupStartScreen != null ->
            Offset(anchor.x + innerPad, groupStartScreen.y - textHeight - aboveGap)
        else -> Offset(anchor.x + innerPad, anchor.y - textHeight / PILL_DOUBLE_FACTOR)
    }
}

internal fun formatGroupLabel(item: TimelineAxisItem.DateGroup, today: LocalDate): String {
    val parsed = item.parsedDay
    return when {
        item.isToday -> "今天 ${formatMonthDay(today)}"
        parsed == null -> item.day.ifBlank { "无日期" }
        parsed.year != today.year ->
            "${parsed.year.toString().takeLast(2)}-${formatMonthDay(parsed)}"
        else -> formatMonthDay(parsed)
    }
}

internal fun formatMonthDay(date: LocalDate): String =
    "%02d-%02d".format(date.monthValue, date.dayOfMonth)

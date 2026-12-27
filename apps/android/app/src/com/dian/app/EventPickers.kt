package com.dian.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EventFieldsEditor(
    day: String,
    time: String,
    order: String,
    enabled: Boolean = true,
    change: (String, String, String) -> Unit,
) {
    var dateOpen by remember { mutableStateOf(false) }
    var timeOpen by remember { mutableStateOf(false) }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        OutlinedButton(onClick = { dateOpen = true }, enabled = enabled) {
            Icon(AppIcons.Calendar, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(AppSpace.tiny))
            Text("日期 · $day")
        }
        OutlinedButton(onClick = { timeOpen = true }, enabled = enabled) {
            Icon(AppIcons.Clock, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(AppSpace.tiny))
            Text("时间 · ${time.ifEmpty { "全天" }}")
        }
        if (time.isNotEmpty())
            TextButton(onClick = { change(day, "", order) }, enabled = enabled) { Text("改为全天") }
    }
    if (dateOpen && enabled) {
        CalendarPicker(day, { dateOpen = false }) { value ->
            change(value, time, order)
            dateOpen = false
        }
    }
    if (timeOpen && enabled) {
        ClockPicker(time, { timeOpen = false }) { value ->
            change(day, value, order)
            timeOpen = false
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CalendarPicker(day: String, close: () -> Unit, change: (String) -> Unit) {
    val initial = if (day.isEmpty()) LocalDate.now() else LocalDate.parse(day)
    val state =
        rememberDatePickerState(
            yearRange = 1..9999,
            initialSelectedDateMillis =
                initial.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli(),
        )
    DatePickerDialog(
        onDismissRequest = close,
        confirmButton = {
            TextButton(
                onClick = {
                    state.selectedDateMillis?.let {
                        change(
                            Instant.ofEpochMilli(it)
                                .atOffset(ZoneOffset.UTC)
                                .toLocalDate()
                                .toString()
                        )
                    }
                },
                enabled = state.selectedDateMillis != null,
            ) {
                Text("选择日期")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    ) {
        DatePicker(state)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ClockPicker(time: String, close: () -> Unit, change: (String) -> Unit) {
    val parsed = if (time.isEmpty()) java.time.LocalTime.NOON else java.time.LocalTime.parse(time)
    val state =
        rememberTimePickerState(
            initialHour = parsed.hour,
            initialMinute = parsed.minute,
            is24Hour = true,
        )
    AlertDialog(
        onDismissRequest = close,
        title = { Text("选择时间") },
        text = { TimePicker(state) },
        confirmButton = {
            TextButton(
                onClick = {
                    change(
                        String.format(java.util.Locale.ROOT, "%02d:%02d", state.hour, state.minute)
                    )
                }
            ) {
                Text("选择时间")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

package com.dian.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dian.model.EventFields
import com.dian.model.ModuleContentInput
import com.dian.model.Narrative
import com.dian.model.Scene
import com.dian.model.ScheduleStatus
import com.dian.model.TimelineDirection
import com.dian.model.TrackInfo
import com.dian.model.TrackSpec
import com.dian.model.WorkspaceController
import com.dian.model.changeTimelineDirection
import com.dian.model.createTrackWithModule
import com.dian.model.setTrackPosition
import com.dian.model.upgradeMultitrack
import java.time.LocalDate
import java.util.UUID

internal const val DEFAULT_TRACK_COLOR = "#3B6E8C"
private const val TRACK_POSITION_STEP = 240.0

internal fun nextTrackPosition(tracks: List<TrackInfo>): Double =
    (tracks.maxOfOrNull { it.position } ?: -TRACK_POSITION_STEP) + TRACK_POSITION_STEP

@Composable
internal fun MultitrackUpgradeDialog(controller: WorkspaceController, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("升级多轨时间线") },
        text = {
            Text("将图谱从版本 2 明确升级到多轨时间线（版本 3）。每张现有时间线将迁为一条竖向轨道，保留原有顺序、断点与显式关联；原图保持只读直至确认。")
        },
        confirmButton = {
            TextButton(
                onClick = {
                    close()
                    controller.upgradeMultitrack()
                }
            ) {
                Text("确认升级")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

@Composable
internal fun MultitrackTimelineDialog(
    scene: Scene,
    busy: Boolean,
    controller: WorkspaceController,
    close: () -> Unit,
) {
    val canvas = scene.canvases.find { it.id == scene.canvas } ?: return
    if (canvas.narrative != Narrative.TIMELINE) return
    var creatingTrack by remember { mutableStateOf(false) }
    val direction = canvas.direction ?: TimelineDirection.VERTICAL
    AlertDialog(
        onDismissRequest = close,
        title = { Text("轨道与方向") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpace.small),
            ) {
                Text("主轴方向", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                    TimelineDirection.entries.forEach { entry ->
                        FilterChip(
                            selected = direction == entry,
                            onClick = { controller.changeTimelineDirection(entry) },
                            enabled = !busy && direction != entry,
                            label = { Text(entry.label) },
                        )
                    }
                }
                Text("当前画布轨道（${scene.tracks.size}）", style = MaterialTheme.typography.labelLarge)
                if (scene.tracks.isEmpty()) {
                    Text(
                        "尚无轨道，可点击下方「新建轨道与首事件」创建第一条轨道。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                scene.tracks.forEach { track ->
                    TrackPositionRow(track, !busy) { pos ->
                        controller.setTrackPosition(track.id, pos)
                    }
                }
                OutlinedButton(
                    onClick = { creatingTrack = true },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("新建轨道与首事件")
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("完成") } },
    )
    if (creatingTrack) {
        CreateTrackEventDialog(scene, busy, controller) { creatingTrack = false }
    }
}

@Composable
private fun TrackPositionRow(
    track: TrackInfo,
    enabled: Boolean,
    onApply: (Double) -> Unit,
) {
    var positionText by
        remember(track.id, track.position) {
            mutableStateOf(track.position.toString())
        }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(AppSpace.small),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            ColorSwatchDot(track.color, size = 14.dp)
            Text(track.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(
                value = positionText,
                onValueChange = { positionText = it },
                label = { Text("横向位置") },
                singleLine = true,
                enabled = enabled,
                modifier = Modifier.width(104.dp),
            )
            TextButton(
                onClick = { positionText.toDoubleOrNull()?.let(onApply) },
                enabled = enabled && positionText.toDoubleOrNull() != null,
            ) {
                Text("应用")
            }
        }
    }
}

private class NewTrackEventState(initialPosition: String, initialDay: String) {
    var trackName by mutableStateOf("")
    var trackColor by mutableStateOf(DEFAULT_TRACK_COLOR)
    var positionText by mutableStateOf(initialPosition)
    var title by mutableStateOf("")
    var day by mutableStateOf(initialDay)
    var time by mutableStateOf("")
    var schedule by mutableStateOf(ScheduleStatus.NORMAL)
}

@Composable
private fun CreateTrackEventDialog(
    scene: Scene,
    busy: Boolean,
    controller: WorkspaceController,
    close: () -> Unit,
) {
    val state =
        remember(scene.tracks.size) {
            NewTrackEventState(
                    nextTrackPosition(scene.tracks).toInt().toString(),
                    LocalDate.now().toString(),
                )
                .apply { trackName = "轨道 ${scene.tracks.size + 1}" }
        }
    val pos = state.positionText.toDoubleOrNull()
    AlertDialog(
        onDismissRequest = close,
        title = { Text("新建轨道与首事件") },
        text = { CreateTrackEventBody(state, !busy) },
        confirmButton = {
            TextButton(
                onClick = {
                    val spec =
                        TrackSpec(
                            UUID.randomUUID().toString(),
                            state.trackName.trim(),
                            state.trackColor.trim(),
                            pos ?: 0.0,
                        )
                    controller.createTrackWithModule(
                        ModuleContentInput(state.title, state.trackColor.trim(), ""),
                        spec,
                        EventFields(state.day, state.time.ifBlank { null }),
                        state.schedule,
                    )
                    close()
                },
                enabled = !busy && state.trackName.isNotBlank() && pos != null,
            ) {
                Text("创建轨道")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

@Composable
private fun CreateTrackEventBody(state: NewTrackEventState, enabled: Boolean) {
    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        NewTrackFields(
            name = state.trackName,
            color = state.trackColor,
            position = state.positionText,
            enabled = enabled,
            onName = { state.trackName = it },
            onColor = { state.trackColor = it },
            onPosition = { state.positionText = it },
        )
        OutlinedTextField(
            value = state.title,
            onValueChange = { state.title = it },
            label = { Text("首事件标题") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        EventFieldsEditor(state.day, state.time, "0") { d, t, _ ->
            state.day = d
            state.time = t
        }
        ScheduleStatusChips(state.schedule, enabled) { state.schedule = it }
    }
}

@Composable
internal fun ScheduleStatusChips(
    selected: ScheduleStatus,
    enabled: Boolean,
    onSelect: (ScheduleStatus) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        ScheduleStatus.entries.forEach { status ->
            FilterChip(
                selected = selected == status,
                onClick = { onSelect(status) },
                enabled = enabled,
                label = { Text(status.label) },
            )
        }
    }
}

@Composable
internal fun TrackSelectionChips(
    tracks: List<TrackInfo>,
    selectedTrackId: String?,
    newTrackSelected: Boolean,
    enabled: Boolean,
    onSelectTrack: (String) -> Unit,
    onSelectNewTrack: (() -> Unit)? = null,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        tracks.forEach { track ->
            FilterChip(
                selected = !newTrackSelected && selectedTrackId == track.id,
                onClick = { onSelectTrack(track.id) },
                enabled = enabled,
                leadingIcon = { ColorSwatchDot(track.color, size = 12.dp) },
                label = { Text(track.name) },
            )
        }
        onSelectNewTrack?.let { onCreate ->
            FilterChip(
                selected = newTrackSelected,
                onClick = onCreate,
                enabled = enabled,
                label = { Text("新建轨道") },
            )
        }
    }
}

@Composable
internal fun NewTrackFields(
    name: String,
    color: String,
    position: String,
    enabled: Boolean,
    onName: (String) -> Unit,
    onColor: (String) -> Unit,
    onPosition: (String) -> Unit,
) {
    var pickingColor by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = name,
        onValueChange = onName,
        label = { Text("轨道名称") },
        singleLine = true,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    )
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ColorPickerRow(color, "轨道色", enabled) { pickingColor = true }
        Spacer(Modifier.width(AppSpace.tiny))
        OutlinedTextField(
            value = position,
            onValueChange = onPosition,
            label = { Text("横向位置") },
            singleLine = true,
            enabled = enabled,
            modifier = Modifier.weight(1f),
        )
    }
    if (pickingColor) {
        ColorPicker(color, { pickingColor = false }) { picked ->
            onColor(picked)
            pickingColor = false
        }
    }
}

package com.dian.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.dian.model.Scene
import com.dian.model.TodayEntryPlan
import com.dian.model.WorkspaceController
import com.dian.model.chooseDiary
import com.dian.model.diaryChoices
import com.dian.model.dismissDiaryChoice
import com.dian.model.planTodayEntry
import com.dian.model.recordToday
import com.dian.model.recordTodayWithFirstTrack

private const val DEFAULT_TODAY_CANVAS_TITLE = "我的时间线"
private const val DEFAULT_TODAY_TRACK_NAME = "主线"
private const val SCHEMA_MULTITRACK = 3

internal fun triggerTodayEntry(
    controller: WorkspaceController,
    onDirectCreate: (String) -> Unit = {},
    dialog: (DialogRequest) -> Unit,
) {
    when (val plan = controller.planTodayEntry()) {
        null -> Unit
        is TodayEntryPlan.DirectCreate -> {
            onDirectCreate(plan.canvasId)
            controller.recordToday(plan.canvasId, plan.trackId)
        }
        else -> dialog(DialogRequest.TodayEntry(plan))
    }
}

@Composable
internal fun TodayEntryDialog(
    plan: TodayEntryPlan,
    busy: Boolean,
    controller: WorkspaceController,
    close: () -> Unit,
    scene: Scene? = null,
) {
    when (plan) {
        is TodayEntryPlan.ChooseTarget ->
            ChooseTodayTargetDialog(plan, busy, controller, close, scene)
        is TodayEntryPlan.GuideCreateFirstTrack ->
            GuideTodayFirstTrackDialog(plan, busy, controller, close, scene)
        is TodayEntryPlan.DirectCreate -> Unit
    }
}

@Composable
private fun ChooseTodayTargetDialog(
    plan: TodayEntryPlan.ChooseTarget,
    busy: Boolean,
    controller: WorkspaceController,
    close: () -> Unit,
    scene: Scene?,
) {
    var canvasId by remember(plan) { mutableStateOf(plan.selectedCanvasId) }
    val tracks = plan.tracksByCanvas[canvasId].orEmpty()
    var trackId by remember(plan, canvasId) { mutableStateOf(tracks.firstOrNull()?.id) }
    var newTrackName by remember(plan, canvasId) { mutableStateOf(DEFAULT_TODAY_TRACK_NAME) }
    val multitrack = plan.graphSchema >= SCHEMA_MULTITRACK
    val needsFirstTrack = multitrack && tracks.isEmpty()
    val motion = LocalCanvasMotion.current
    val validTarget =
        if (needsFirstTrack) newTrackName.isNotBlank() else (!multitrack || trackId != null)
    AlertDialog(
        onDismissRequest = close,
        title = { Text("记今天 · 选择位置") },
        text = {
            ChooseTodayBody(
                plan = plan,
                canvasId = canvasId,
                trackId = trackId,
                newTrackName = newTrackName,
                multitrack = multitrack,
                needsFirstTrack = needsFirstTrack,
                busy = busy,
                onCanvas = { canvasId = it },
                onTrack = { trackId = it },
                onNewTrackName = { newTrackName = it },
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (scene != null && canvasId == scene.canvas) {
                        motion.armStandaloneCreation(scene)
                    }
                    if (needsFirstTrack) {
                        controller.recordTodayWithFirstTrack(
                            canvasId,
                            "",
                            newTrackName,
                            DEFAULT_TRACK_COLOR,
                        )
                    } else {
                        controller.recordToday(canvasId, if (multitrack) trackId else null)
                    }
                    close()
                },
                enabled = !busy && validTarget,
            ) {
                Text("记录今天")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

@Composable
private fun ChooseTodayBody(
    plan: TodayEntryPlan.ChooseTarget,
    canvasId: String,
    trackId: String?,
    newTrackName: String,
    multitrack: Boolean,
    needsFirstTrack: Boolean,
    busy: Boolean,
    onCanvas: (String) -> Unit,
    onTrack: (String) -> Unit,
    onNewTrackName: (String) -> Unit,
) {
    val tracks = plan.tracksByCanvas[canvasId].orEmpty()
    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        Text("记录当日：${plan.day}", style = MaterialTheme.typography.bodyMedium)
        if (plan.canvases.size > 1) {
            Text("时间线画布", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                plan.canvases.forEach { canvas ->
                    FilterChip(
                        selected = canvasId == canvas.id,
                        onClick = { onCanvas(canvas.id) },
                        enabled = !busy,
                        label = { Text(canvas.title) },
                    )
                }
            }
        }
        if (multitrack && tracks.isNotEmpty()) {
            Text("目标轨道", style = MaterialTheme.typography.labelLarge)
            TrackSelectionChips(tracks, trackId, false, !busy, onTrack)
        } else if (needsFirstTrack) {
            Text("该时间线暂无轨道，创建首条轨道后记录今天", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(
                value = newTrackName,
                onValueChange = onNewTrackName,
                label = { Text("轨道名称") },
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun GuideTodayFirstTrackDialog(
    plan: TodayEntryPlan.GuideCreateFirstTrack,
    busy: Boolean,
    controller: WorkspaceController,
    close: () -> Unit,
    scene: Scene?,
) {
    var canvasTitle by remember(plan) { mutableStateOf(DEFAULT_TODAY_CANVAS_TITLE) }
    var trackName by remember(plan) { mutableStateOf(DEFAULT_TODAY_TRACK_NAME) }
    var trackColor by remember(plan) { mutableStateOf(DEFAULT_TRACK_COLOR) }
    var pickingColor by remember { mutableStateOf(false) }
    val motion = LocalCanvasMotion.current
    val valid = !busy && trackName.isNotBlank() && (!plan.needNewCanvas || canvasTitle.isNotBlank())
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (plan.needNewCanvas) "新建时间线并记今天" else "创建首轨并记今天") },
        text = {
            GuideTodayBody(
                plan.day,
                plan.needNewCanvas,
                canvasTitle,
                trackName,
                trackColor,
                busy,
                onCanvasTitle = { canvasTitle = it },
                onTrackName = { trackName = it },
                onPickColor = { pickingColor = true },
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (
                        !plan.needNewCanvas &&
                            scene != null &&
                            plan.existingCanvasId == scene.canvas
                    ) {
                        motion.armStandaloneCreation(scene)
                    }
                    controller.recordTodayWithFirstTrack(
                        plan.existingCanvasId,
                        canvasTitle,
                        trackName,
                        trackColor,
                    )
                    close()
                },
                enabled = valid,
            ) {
                Text("创建并记今天")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
    if (pickingColor) {
        ColorPicker(trackColor, { pickingColor = false }) { picked ->
            trackColor = picked
            pickingColor = false
        }
    }
}

@Composable
private fun GuideTodayBody(
    day: String,
    needNewCanvas: Boolean,
    canvasTitle: String,
    trackName: String,
    trackColor: String,
    busy: Boolean,
    onCanvasTitle: (String) -> Unit,
    onTrackName: (String) -> Unit,
    onPickColor: () -> Unit,
) {
    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        Text(
            "工作区暂无可用时间线轨道，先创建起始轨道并记入当日（$day）事件。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (needNewCanvas) {
            OutlinedTextField(
                value = canvasTitle,
                onValueChange = onCanvasTitle,
                label = { Text("时间线名称") },
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        OutlinedTextField(
            value = trackName,
            onValueChange = onTrackName,
            label = { Text("首条轨道名称") },
            singleLine = true,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )
        ColorPickerRow(trackColor, "轨道配色", !busy, onPickColor)
    }
}

@Composable
internal fun DiaryChoiceDialog(
    screen: com.dian.model.WorkspaceScreen,
    controller: WorkspaceController,
) {
    val target = screen.diaryChoice ?: return
    val choices = controller.diaryChoices(target)
    val close = { controller.dismissDiaryChoice() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("选择今天的日记") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                choices.forEachIndexed { index, node ->
                    val title =
                        screen.scene?.modules?.get(node.module)?.title.orEmpty().ifBlank { "未命名日记" }
                    TextButton(
                        onClick = { controller.chooseDiary(target, node.id) },
                        enabled = !screen.busy,
                    ) {
                        Text("${index+1} · $title")
                    }
                }
                if (choices.isEmpty()) Text("日记已变化，请重新打开")
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

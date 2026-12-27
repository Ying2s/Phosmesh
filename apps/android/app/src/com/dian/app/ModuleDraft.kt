package com.dian.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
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
import com.dian.model.TrackSpec
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.addModule
import com.dian.model.createTrackReferencingModule
import com.dian.model.createTrackWithModule
import com.dian.model.previewRemoval
import com.dian.model.reference
import java.time.LocalDate
import java.util.UUID

private val REFERENCE_LIST_MAX_HEIGHT = 240.dp

internal class ModuleDraft {
    var title by mutableStateOf("")
    var body by mutableStateOf("")
    var color by mutableStateOf("#8BB8A8")
    var day by mutableStateOf(LocalDate.now().toString())
    var time by mutableStateOf("")
    var order by mutableStateOf("0")
    var selected by mutableStateOf<String?>(null)
    var query by mutableStateOf("")
    var trackId by mutableStateOf<String?>(null)
    var createNewTrack by mutableStateOf(false)
    var trackName by mutableStateOf("新轨道")
    var trackColor by mutableStateOf(DEFAULT_TRACK_COLOR)
    var trackPosition by mutableStateOf("0")
    var schedule by mutableStateOf(ScheduleStatus.NORMAL)
    var includeDate by mutableStateOf(true)

    fun save(
        controller: WorkspaceController,
        request: DialogRequest.Module,
        timeline: Boolean,
        multitrack: Boolean,
    ) {
        val freeChild = timeline && multitrack && request.parent != null
        val event =
            if (timeline && (!freeChild || includeDate)) EventFields(day, time.ifBlank { null })
            else null
        if (createsTrack(request, timeline, multitrack) && event != null) {
            saveNewTrack(controller, request, event)
            return
        }
        val activeTrack = if (timeline && multitrack && request.parent == null) trackId else null
        val activeSchedule = if (timeline && multitrack) schedule else null
        saveOccurrence(controller, request, event, activeTrack, activeSchedule)
    }

    private fun createsTrack(
        request: DialogRequest.Module,
        timeline: Boolean,
        multitrack: Boolean,
    ): Boolean = timeline && multitrack && request.parent == null && createNewTrack

    private fun saveNewTrack(
        controller: WorkspaceController,
        request: DialogRequest.Module,
        event: EventFields,
    ) {
        val spec =
            TrackSpec(
                UUID.randomUUID().toString(),
                trackName.trim().ifEmpty { "新轨道" },
                trackColor.trim(),
                trackPosition.toDoubleOrNull() ?: 0.0,
            )
        if (request.reference) {
            selected?.let { controller.createTrackReferencingModule(it, spec, event, schedule) }
        } else {
            controller.createTrackWithModule(
                ModuleContentInput(title, color, body),
                spec,
                event,
                schedule,
            )
        }
    }

    private fun saveOccurrence(
        controller: WorkspaceController,
        request: DialogRequest.Module,
        event: EventFields?,
        activeTrack: String?,
        activeSchedule: ScheduleStatus?,
    ) {
        if (request.reference) {
            selected?.let {
                controller.reference(it, request.parent, event, order, activeTrack, activeSchedule)
            }
        } else {
            controller.addModule(
                title,
                color,
                body,
                request.parent,
                event,
                order,
                activeTrack,
                activeSchedule,
            )
        }
    }
}

private const val MULTITRACK_SCHEMA = 3

private fun moduleDialogTitle(
    request: DialogRequest.Module,
    timeline: Boolean,
    multitrack: Boolean,
): String {
    val freeChild = timeline && multitrack && request.parent != null
    return when {
        freeChild && request.reference -> "引用为自由子事件"
        freeChild -> "添加自由子事件"
        request.reference -> "引用已有模块"
        request.parent == null -> "添加模块"
        else -> "添加分支"
    }
}

private fun isModuleTrackValid(
    draft: ModuleDraft,
    request: DialogRequest.Module,
    timeline: Boolean,
    multitrack: Boolean,
): Boolean =
    !timeline ||
        !multitrack ||
        request.parent != null ||
        if (!draft.createNewTrack) draft.trackId != null
        else draft.trackName.isNotBlank() && draft.trackPosition.toDoubleOrNull() != null

@Composable
internal fun ModuleDialog(
    request: DialogRequest.Module,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    close: () -> Unit,
) {
    val scene = screen.scene ?: return
    val timeline = scene.canvases.single { it.id == scene.canvas }.narrative == Narrative.TIMELINE
    val multitrack = (scene.graphSchema ?: 1) >= MULTITRACK_SCHEMA
    val motion = LocalCanvasMotion.current
    val draft = rememberModuleDraft(request, scene, timeline, multitrack)
    val canConfirm =
        !screen.busy &&
            isModuleTrackValid(draft, request, timeline, multitrack) &&
            (!request.reference || draft.selected != null)
    AlertDialog(
        onDismissRequest = close,
        title = { Text(moduleDialogTitle(request, timeline, multitrack)) },
        text = { ModuleFields(draft, request, scene, timeline, multitrack) },
        confirmButton = {
            TextButton(
                onClick = {
                    if (request.parent == null && !request.reference) {
                        motion.armStandaloneCreation(scene)
                    } else if (!request.reference) {
                        motion.extras.armChildCreation(scene, request.parent)
                    }
                    draft.save(controller, request, timeline, multitrack)
                    close()
                },
                enabled = canConfirm,
            ) {
                Text(if (request.reference) "引用" else "保存并添加")
            }
        },
        dismissButton = {
            Row {
                if (request.reference && !screen.viewing) {
                    draft.selected
                        ?.takeIf { it in scene.modules }
                        ?.let { id ->
                            TextButton(
                                onClick = {
                                    close()
                                    controller.previewRemoval(id, true)
                                },
                                enabled = !screen.busy && !screen.dirty,
                            ) {
                                Text("删除模块…", color = MaterialTheme.colorScheme.error)
                            }
                        }
                }
                TextButton(onClick = close) { Text("取消") }
            }
        },
    )
}

@Composable
private fun rememberModuleDraft(
    request: DialogRequest.Module,
    scene: Scene,
    timeline: Boolean,
    multitrack: Boolean,
): ModuleDraft =
    remember(request.parent, scene.canvas) {
        ModuleDraft().apply {
            trackId = scene.tracks.firstOrNull()?.id
            createNewTrack =
                timeline && multitrack && request.parent == null && scene.tracks.isEmpty()
            trackPosition = nextTrackPosition(scene.tracks).toInt().toString()
            request.parent?.let { id ->
                scene.nodes
                    .find { it.id == id }
                    ?.module
                    ?.let { module -> scene.modules[module]?.color?.let { color = it } }
            }
        }
    }

@Composable
private fun ModuleFields(
    draft: ModuleDraft,
    request: DialogRequest.Module,
    scene: Scene,
    timeline: Boolean,
    multitrack: Boolean,
) {
    var pickingColor by remember { mutableStateOf(false) }
    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        if (request.reference) ReferencePicker(scene, draft)
        else ModuleContentFields(draft) { pickingColor = true }
        if (timeline) {
            ModuleTimelineOptions(draft, request, scene, multitrack)
        }
    }
    if (pickingColor) {
        ColorPicker(draft.color, { pickingColor = false }) {
            draft.color = it
            pickingColor = false
        }
    }
}

@Composable
private fun ModuleContentFields(draft: ModuleDraft, onPickColor: () -> Unit) {
    OutlinedTextField(
        draft.title,
        { draft.title = it },
        label = { Text("名称") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ColorPickerRow(draft.color, "节点颜色", true, onPickColor)
    }
    OutlinedTextField(
        draft.body,
        { draft.body = it },
        label = { Text("Markdown 正文") },
        minLines = 3,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ModuleTimelineOptions(
    draft: ModuleDraft,
    request: DialogRequest.Module,
    scene: Scene,
    multitrack: Boolean,
) {
    val freeChild = multitrack && request.parent != null
    if (freeChild) {
        FilterChip(
            selected = !draft.includeDate,
            onClick = { draft.includeDate = !draft.includeDate },
            label = { Text(if (draft.includeDate) "设为无日期" else "已设为无日期（点击恢复日期）") },
        )
    }
    if (!freeChild || draft.includeDate) {
        EventFieldsEditor(draft.day, draft.time, draft.order) { day, time, order ->
            draft.day = day
            draft.time = time
            draft.order = order
        }
    }
    if (multitrack) {
        if (request.parent == null) {
            TrackSelectionChips(
                tracks = scene.tracks,
                selectedTrackId = draft.trackId,
                newTrackSelected = draft.createNewTrack,
                enabled = true,
                onSelectTrack = {
                    draft.trackId = it
                    draft.createNewTrack = false
                },
                onSelectNewTrack = { draft.createNewTrack = true },
            )
            if (draft.createNewTrack) {
                NewTrackFields(
                    name = draft.trackName,
                    color = draft.trackColor,
                    position = draft.trackPosition,
                    enabled = true,
                    onName = { draft.trackName = it },
                    onColor = { draft.trackColor = it },
                    onPosition = { draft.trackPosition = it },
                )
            }
        }
        ScheduleStatusChips(draft.schedule, true) { draft.schedule = it }
    }
}

@Composable
private fun ReferencePicker(scene: Scene, draft: ModuleDraft) {
    Text(
        "共享名称、颜色与正文；位置和子画布独立。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedTextField(
        draft.query,
        { draft.query = it },
        label = { Text("筛选名称") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    val modules =
        remember(scene.modules, draft.query) {
            scene.modules.values
                .filter { it.title.contains(draft.query, true) }
                .sortedBy { it.title }
        }
    LazyColumn(
        Modifier.heightIn(max = REFERENCE_LIST_MAX_HEIGHT).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        items(modules, key = { it.id }) { module ->
            val selected = draft.selected == module.id
            Surface(
                onClick = { draft.selected = module.id },
                shape = MaterialTheme.shapes.medium,
                color =
                    if (selected) MaterialTheme.colorScheme.secondaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(AppSpace.small),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ColorSwatchDot(module.color, size = 14.dp)
                    Spacer(Modifier.width(AppSpace.small))
                    Text(
                        module.title.ifBlank { "未命名点" },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
    if (modules.isEmpty()) Text("没有匹配的模块。")
}

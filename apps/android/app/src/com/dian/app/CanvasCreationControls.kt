package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dian.model.CanvasInteraction
import com.dian.model.CreationStyle
import com.dian.model.EventFields
import com.dian.model.Narrative
import com.dian.model.NodeShape
import com.dian.model.Scene
import com.dian.model.ScheduleStatus
import com.dian.model.TimelineCreationChoice
import com.dian.model.TimelineDirection
import com.dian.model.TimelineLayout
import com.dian.model.TrackInfo
import com.dian.model.TrackSpec
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.cancelCanvasAction
import com.dian.model.confirmCreationDate
import com.dian.model.confirmCreationEvent
import com.dian.model.creationStyle
import com.dian.model.openNewTrackCreation
import com.dian.model.openTrackDateCreation
import java.time.LocalDate
import java.util.UUID
import kotlin.math.roundToInt

private const val MULTITRACK_SCHEMA = 3
private val CREATION_SIZES = listOf(96.0, 160.0, 240.0)

@Composable
internal fun CreationSettings(screen: WorkspaceScreen, controller: WorkspaceController) {
    val scene = screen.scene
    val style = screen.interaction.style
    var open by remember { mutableStateOf(false) }
    var color by remember { mutableStateOf(false) }
    var upgrading by remember { mutableStateOf(false) }
    Surface(
        modifier = Modifier.blockBoardTouch(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = ACTION_BAR_ALPHA),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 4.dp,
    ) {
        Column(
            Modifier.padding(horizontal = AppSpace.medium, vertical = AppSpace.tiny),
            verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        ) {
            CreationSettingsHeader(screen, scene, style, open, { open = !open }, controller)
            if (open) {
                CreationStylePanel(
                    screen,
                    style,
                    controller,
                    { color = true },
                    { upgrading = true },
                )
            }
        }
    }
    if (upgrading) scene?.let { GeometryUpgrade(it, controller) { upgrading = false } }
    if (color) {
        ColorPicker(style.color, { color = false }) {
            controller.creationStyle(style.copy(color = it))
            color = false
        }
    }
}

@Composable
private fun CreationSettingsHeader(
    screen: WorkspaceScreen,
    scene: Scene?,
    style: CreationStyle,
    open: Boolean,
    toggleOpen: () -> Unit,
    controller: WorkspaceController,
) {
    val mediaHost = LocalMediaHost.current
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        val timelineScene = scene?.takeIf {
            (it.graphSchema ?: 1) >= MULTITRACK_SCHEMA &&
                it.canvases.find { c -> c.id == it.canvas }?.narrative == Narrative.TIMELINE
        }
        val trackName =
            timelineScene
                ?.takeIf { style.track != null }
                ?.tracks
                ?.find { it.id == style.track }
                ?.name
        val styleLabel =
            if (trackName != null) {
                val scheduleLabel = (style.schedule ?: ScheduleStatus.NORMAL).label
                "新点样式 · $trackName · $scheduleLabel"
            } else {
                "新点样式"
            }
        FilterChip(
            selected = open,
            onClick = toggleOpen,
            leadingIcon = { ColorSwatchDot(style.color, size = 14.dp) },
            label = { Text(styleLabel) },
        )
        FilterChip(
            selected = false,
            onClick = { mediaHost.quickMedia.openChooser(screen, mediaHost.onDialogError) },
            enabled = !screen.busy && !screen.dirty && scene?.canvas != null,
            label = { Text("媒体新点") },
        )
        StudyCardControls(screen, controller)
        style.event?.let { event ->
            EventFieldsEditor(event.day, event.time.orEmpty(), "0") { day, time, _ ->
                controller.creationStyle(
                    style.copy(event = EventFields(day, time.ifEmpty { null }))
                )
            }
        }
        timelineScene?.let { activeScene ->
            FilterChip(
                selected = false,
                onClick = { controller.openNewTrackCreation() },
                label = { Text("新建时间线") },
            )
            val activeTrackId = style.track ?: activeScene.tracks.firstOrNull()?.id
            activeTrackId?.let { id ->
                FilterChip(
                    selected = false,
                    onClick = { controller.openTrackDateCreation(id) },
                    label = { Text("加新日期") },
                )
            }
        }
    }
}

@Composable
private fun CreationStylePanel(
    screen: WorkspaceScreen,
    style: CreationStyle,
    controller: WorkspaceController,
    onColor: () -> Unit,
    onUpgrade: () -> Unit,
) {
    val scene = screen.scene
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        ColorPickerRow(style.color, "颜色", !screen.busy, onColor)
        if (scene?.graphSchema == 1) {
            TextButton(
                onClick = onUpgrade,
                enabled = !screen.busy && scene.unsupportedCoordinates.isEmpty(),
            ) {
                Text("启用形状与尺寸")
            }
        } else {
            CreationShapeAndSizeChips(style, controller)
        }
    }
    MultitrackStyleControls(screen, style, controller)
}

@Composable
internal fun NewPointStyleDialog(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    close: () -> Unit,
) {
    val scene = screen.scene ?: return
    val style = screen.interaction.style
    var pickingColor by remember { mutableStateOf(false) }
    var upgrading by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("新点样式") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                CreationStylePanel(
                    screen,
                    style,
                    controller,
                    { pickingColor = true },
                    { upgrading = true },
                )
                style.event?.let { event ->
                    EventFieldsEditor(event.day, event.time.orEmpty(), "0") { day, time, _ ->
                        controller.creationStyle(
                            style.copy(event = EventFields(day, time.ifEmpty { null }))
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("完成") } },
    )
    if (upgrading) GeometryUpgrade(scene, controller) { upgrading = false }
    if (pickingColor) {
        ColorPicker(style.color, { pickingColor = false }) { chosen ->
            controller.creationStyle(style.copy(color = chosen))
            pickingColor = false
        }
    }
}

@Composable
private fun CreationShapeAndSizeChips(style: CreationStyle, controller: WorkspaceController) {
    NodeShape.entries.forEach { shape ->
        FilterChip(
            selected = style.geometry.shape == shape,
            onClick = {
                val size = style.geometry
                val nextHeight = if (shape == NodeShape.CIRCLE) size.width else size.height
                controller.creationStyle(
                    style.copy(geometry = size.copy(shape = shape, height = nextHeight))
                )
            },
            leadingIcon = {
                Icon(shapeIcon(shape), contentDescription = null, modifier = Modifier.size(16.dp))
            },
            label = { Text(shapeLabel(shape)) },
        )
    }
    CREATION_SIZES.forEach { size ->
        FilterChip(
            selected = style.geometry.width == size && style.geometry.height == size,
            onClick = {
                controller.creationStyle(
                    style.copy(geometry = style.geometry.copy(width = size, height = size))
                )
            },
            label = { Text("${size.toInt()}") },
        )
    }
}

@Composable
private fun MultitrackStyleControls(
    screen: WorkspaceScreen,
    style: CreationStyle,
    controller: WorkspaceController,
) {
    val scene = screen.scene ?: return
    val isTimeline = scene.canvases.find { it.id == scene.canvas }?.narrative == Narrative.TIMELINE
    if ((scene.graphSchema ?: 1) < MULTITRACK_SCHEMA || !isTimeline) return
    if (scene.tracks.isNotEmpty()) {
        TrackSelectionChips(
            tracks = scene.tracks,
            selectedTrackId = style.track,
            newTrackSelected = false,
            enabled = !screen.busy,
            onSelectTrack = { id -> controller.creationStyle(style.copy(track = id)) },
        )
    }
    ScheduleStatusChips(style.schedule ?: ScheduleStatus.NORMAL, !screen.busy) { status ->
        controller.creationStyle(style.copy(schedule = status))
    }
}

private class CreationDateForm(scene: Scene?, interaction: CanvasInteraction) {
    private val tracks = scene?.tracks.orEmpty()
    private val direction =
        scene?.canvases?.find { it.id == scene.canvas }?.direction ?: TimelineDirection.VERTICAL
    private val suggestedPosition =
        interaction.dateTrackPosition
            ?: if (scene != null) {
                TimelineLayout.nextTrackPosition(
                    scene.nodes,
                    tracks,
                    direction,
                    scene.hiddenNodes,
                )
            } else {
                0.0
            }

    var day by mutableStateOf(interaction.style.event?.day ?: LocalDate.now().toString())
    var time by mutableStateOf(interaction.style.event?.time.orEmpty())
    var selectedTrack by
        mutableStateOf(interaction.dateTrack ?: interaction.style.track ?: tracks.firstOrNull()?.id)
    var createNewTrack by mutableStateOf(interaction.dateNewTrack || tracks.isEmpty())
    var trackName by mutableStateOf("轨道 ${tracks.size + 1}")
    var trackColor by mutableStateOf(DEFAULT_TRACK_COLOR)
    var trackPosition by mutableStateOf(suggestedPosition.roundToInt().toString())
    var schedule by mutableStateOf(interaction.style.schedule ?: ScheduleStatus.NORMAL)

    fun isValid(multitrack: Boolean): Boolean =
        !multitrack ||
            (!createNewTrack && selectedTrack != null) ||
            (createNewTrack && trackName.isNotBlank() && trackPosition.toDoubleOrNull() != null)

    fun submit(multitrack: Boolean, controller: WorkspaceController) {
        val event = EventFields(day, time.ifEmpty { null })
        if (!multitrack) {
            controller.confirmCreationDate(event)
            return
        }
        val spec =
            if (createNewTrack)
                TrackSpec(
                    UUID.randomUUID().toString(),
                    trackName.trim(),
                    trackColor.trim(),
                    trackPosition.toDoubleOrNull() ?: 0.0,
                )
            else null
        controller.confirmCreationEvent(
            TimelineCreationChoice(
                event = event,
                track = if (createNewTrack) null else selectedTrack,
                newTrack = spec,
                schedule = schedule,
            )
        )
    }
}

@Composable
internal fun CreationDateDialog(
    scene: Scene?,
    interaction: CanvasInteraction,
    controller: WorkspaceController,
) {
    val multitrack = (scene?.graphSchema ?: 1) >= MULTITRACK_SCHEMA
    val tracks = scene?.tracks.orEmpty()
    val motion = LocalCanvasMotion.current
    val form =
        remember(
            tracks,
            interaction.dateTrack,
            interaction.dateNewTrack,
            interaction.dateTrackPosition,
        ) {
            CreationDateForm(scene, interaction)
        }
    AlertDialog(
        onDismissRequest = {
            motion.disarmIntents()
            controller.cancelCanvasAction()
        },
        title = { Text("新事件日期") },
        text = { CreationDateDialogContent(form, tracks, multitrack) },
        confirmButton = {
            TextButton(
                onClick = {
                    scene?.let { motion.armStandaloneCreation(it, fromPointQueue = true) }
                    form.submit(multitrack, controller)
                },
                enabled = form.isValid(multitrack),
            ) {
                Text("确认日期并创建")
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    motion.disarmIntents()
                    controller.cancelCanvasAction()
                }
            ) {
                Text("取消")
            }
        },
    )
}

@Composable
private fun CreationDateDialogContent(
    form: CreationDateForm,
    tracks: List<TrackInfo>,
    multitrack: Boolean,
) {
    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        Text("今天 · ${LocalDate.now()}；确认后连续创建沿用所选日期")
        EventFieldsEditor(form.day, form.time, "0") { date, clock, _ ->
            form.day = date
            form.time = clock
        }
        if (multitrack) {
            TrackSelectionChips(
                tracks = tracks,
                selectedTrackId = form.selectedTrack,
                newTrackSelected = form.createNewTrack,
                enabled = true,
                onSelectTrack = {
                    form.selectedTrack = it
                    form.createNewTrack = false
                },
                onSelectNewTrack = { form.createNewTrack = true },
            )
            if (form.createNewTrack) {
                NewTrackFields(
                    name = form.trackName,
                    color = form.trackColor,
                    position = form.trackPosition,
                    enabled = true,
                    onName = { form.trackName = it },
                    onColor = { form.trackColor = it },
                    onPosition = { form.trackPosition = it },
                )
            }
            ScheduleStatusChips(form.schedule, true) { form.schedule = it }
        }
    }
}

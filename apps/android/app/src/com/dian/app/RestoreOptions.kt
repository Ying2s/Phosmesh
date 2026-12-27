package com.dian.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.dian.model.ArchivedTimelineOccurrence
import com.dian.model.NodeGeometry
import com.dian.model.NodeShape
import com.dian.model.RestoreDestination
import com.dian.model.RestoreExtraChoices
import com.dian.model.RestoreRoot
import com.dian.model.Scene
import com.dian.model.TimelineCanvasUpgradeSpec
import com.dian.model.TimelineDirection
import com.dian.model.TrackInfo
import com.dian.model.TrackSpec
import com.dian.model.TrashEntry
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.previewRestorationWithChoices
import java.util.UUID

private const val GEOMETRY_SCHEMA = 2
private const val MULTITRACK_SCHEMA = 3
private const val OCCURRENCE_SHORT_ID_LEN = 8
private const val DEFAULT_LEGACY_SIZE = 160.0

private class RestoreOptionsForm(
    entry: TrashEntry,
    val multitrackTarget: Boolean,
    val needsLegacyGeometry: Boolean,
) {
    var placements by mutableStateOf<Map<String, RestoreDestination>>(emptyMap())
    var contentPath by mutableStateOf(entry.contentPath.orEmpty())
    var legacyGeometry by
        mutableStateOf(NodeGeometry(NodeShape.CIRCLE, DEFAULT_LEGACY_SIZE, DEFAULT_LEGACY_SIZE))
    var canvasTracks by
        mutableStateOf(
            if (multitrackTarget && entry.graphSchema < MULTITRACK_SCHEMA) {
                entry.timelineSubcanvases.associateWith {
                    TimelineCanvasUpgradeSpec(
                        TimelineDirection.VERTICAL,
                        listOf(
                            TrackSpec(
                                UUID.randomUUID().toString(),
                                "主轨道",
                                DEFAULT_TRACK_COLOR,
                                0.0,
                            )
                        ),
                    )
                }
            } else {
                emptyMap()
            }
        )
    var trackChoices by mutableStateOf<Map<String, String>>(emptyMap())

    fun submit(entry: TrashEntry, scene: Scene, controller: WorkspaceController) {
        val geometry =
            if (needsLegacyGeometry) entry.impact.occurrences.associateWith { legacyGeometry }
            else null
        val resolvedTracks =
            if (multitrackTarget)
                resolveChosenTracks(entry, scene, placements, canvasTracks, trackChoices)
            else null
        controller.previewRestorationWithChoices(
            entry.id,
            placements.values.toList(),
            if (entry.contentPath == null) null else contentPath,
            RestoreExtraChoices(
                geometry = geometry,
                tracks = resolvedTracks?.takeIf { it.isNotEmpty() },
                canvasTracks = canvasTracks.takeIf { it.isNotEmpty() },
            ),
        )
    }
}

@Composable
internal fun RestoreOptions(
    entry: TrashEntry,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    back: () -> Unit,
) {
    val scene = screen.scene ?: return
    val form =
        remember(entry.id, scene.graphSchema) {
            RestoreOptionsForm(
                entry = entry,
                multitrackTarget = (scene.graphSchema ?: 1) >= MULTITRACK_SCHEMA,
                needsLegacyGeometry =
                    (scene.graphSchema ?: 1) >= GEOMETRY_SCHEMA && entry.graphSchema == 1,
            )
        }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(adaptivePagePadding(maxWidth)),
            verticalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            PageHeaderBar("恢复位置", "返回回收列表", back, !screen.busy)
            RestoreOptionsBody(
                entry = entry,
                scene = scene,
                form = form,
                busy = screen.busy,
                modifier = Modifier.weight(1f),
            )
            ExpressiveButton(
                onClick = { form.submit(entry, scene, controller) },
                enabled = !screen.busy,
            ) {
                Text("查看恢复影响")
            }
        }
    }
}

internal fun candidateRestoreTracks(
    occ: ArchivedTimelineOccurrence,
    scene: Scene,
    placements: Map<String, RestoreDestination>,
    canvasTracks: Map<String, TimelineCanvasUpgradeSpec>,
): List<TrackInfo> {
    if (occ.inDeletedCanvas) {
        return canvasTracks[occ.canvas]
            ?.tracks
            ?.map { TrackInfo(it.id, occ.canvas, it.name, it.color, it.position) }
            .orEmpty()
    }
    val destCanvas = placements[occ.occurrence]?.canvas ?: occ.canvas
    return scene.tracks.filter { it.canvas == destCanvas }
}

internal fun resolveChosenTracks(
    entry: TrashEntry,
    scene: Scene,
    placements: Map<String, RestoreDestination>,
    canvasTracks: Map<String, TimelineCanvasUpgradeSpec>,
    trackChoices: Map<String, String>,
): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    entry.timelineOccurrences
        .filter { it.parent == null }
        .forEach { occ ->
            if (occ.inDeletedCanvas && entry.graphSchema >= MULTITRACK_SCHEMA) return@forEach
            val candidates = candidateRestoreTracks(occ, scene, placements, canvasTracks)
            val chosen =
                trackChoices[occ.occurrence]?.takeIf { id -> candidates.any { it.id == id } }
                    ?: if (
                        entry.graphSchema >= MULTITRACK_SCHEMA &&
                            candidates.any { it.id == occ.track }
                    )
                        occ.track
                    else candidates.firstOrNull()?.id
            if (chosen != null && (entry.graphSchema < MULTITRACK_SCHEMA || chosen != occ.track)) {
                result[occ.occurrence] = chosen
            }
        }
    return result
}

@Composable
private fun RestoreOptionsBody(
    entry: TrashEntry,
    scene: Scene,
    form: RestoreOptionsForm,
    busy: Boolean,
    modifier: Modifier = Modifier,
) {
    val mainTimelineOccurrences =
        remember(entry.id) { entry.timelineOccurrences.filter { it.parent == null } }
    Column(
        modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
    ) {
        Text(
            "默认恢复到原位置。原画布或父节点已不存在时，请为对应分支选择新位置。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        entry.roots.forEachIndexed { index, root ->
            SectionCard("分支 ${index + 1}") {
                RestoreRootOptions(root, scene, form.placements[root.occurrence], !busy) { choice ->
                    form.placements =
                        if (choice == null) form.placements - root.occurrence
                        else form.placements + (root.occurrence to choice)
                }
            }
        }
        if (form.canvasTracks.isNotEmpty()) {
            form.canvasTracks.forEach { (canvasId, spec) ->
                DeletedTimelineSubcanvasSetup(canvasId, spec, !busy) { updated ->
                    form.canvasTracks = form.canvasTracks + (canvasId to updated)
                }
            }
        }
        if ((scene.graphSchema ?: 1) >= MULTITRACK_SCHEMA && mainTimelineOccurrences.isNotEmpty()) {
            TimelineTrackRestoreSection(
                entry = entry,
                occurrences = mainTimelineOccurrences,
                scene = scene,
                form = form,
                enabled = !busy,
            )
        }
        if (form.needsLegacyGeometry) {
            LegacyGeometryPicker(form.legacyGeometry, !busy) { form.legacyGeometry = it }
        }
        if (entry.contentPath != null) {
            SectionCard("正文路径") {
                OutlinedTextField(
                    form.contentPath,
                    { form.contentPath = it },
                    label = { Text("正文 Markdown 路径") },
                    enabled = !busy,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun DeletedTimelineSubcanvasSetup(
    canvasId: String,
    spec: TimelineCanvasUpgradeSpec,
    enabled: Boolean,
    onChange: (TimelineCanvasUpgradeSpec) -> Unit,
) {
    val primary = spec.tracks.first()
    var positionText by
        remember(canvasId, primary.position) {
            mutableStateOf(primary.position.toString())
        }
    SectionCard("待恢复时间线子画布轨道") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpace.small)) {
            TimelineDirection.entries.forEach { dir ->
                FilterChip(
                    selected = spec.direction == dir,
                    onClick = { onChange(spec.copy(direction = dir)) },
                    enabled = enabled,
                    label = { Text(dir.label) },
                )
            }
        }
        NewTrackFields(
            name = primary.name,
            color = primary.color,
            position = positionText,
            enabled = enabled,
            onName = { name -> onChange(spec.copy(tracks = listOf(primary.copy(name = name)))) },
            onColor = { color ->
                onChange(spec.copy(tracks = listOf(primary.copy(color = color))))
            },
            onPosition = { text ->
                positionText = text
                text.toDoubleOrNull()?.let { pos ->
                    onChange(spec.copy(tracks = listOf(primary.copy(position = pos))))
                }
            },
        )
    }
}

@Composable
private fun TimelineTrackRestoreSection(
    entry: TrashEntry,
    occurrences: List<ArchivedTimelineOccurrence>,
    scene: Scene,
    form: RestoreOptionsForm,
    enabled: Boolean,
) {
    val needsExplicitSection =
        entry.graphSchema < MULTITRACK_SCHEMA ||
            occurrences.any { occ ->
                val candidates =
                    candidateRestoreTracks(occ, scene, form.placements, form.canvasTracks)
                !occ.inDeletedCanvas && candidates.isNotEmpty()
            }
    if (!needsExplicitSection) return
    SectionCard("目标时间线轨道") {
        occurrences.forEachIndexed { index, occ ->
            if (occ.inDeletedCanvas && entry.graphSchema >= MULTITRACK_SCHEMA) return@forEachIndexed
            val candidates = candidateRestoreTracks(occ, scene, form.placements, form.canvasTracks)
            val current =
                form.trackChoices[occ.occurrence]?.takeIf { id -> candidates.any { it.id == id } }
                    ?: if (
                        entry.graphSchema >= MULTITRACK_SCHEMA &&
                            candidates.any { it.id == occ.track }
                    )
                        occ.track
                    else candidates.firstOrNull()?.id
            Text(
                "事件 ${index + 1}（${occ.occurrence.take(OCCURRENCE_SHORT_ID_LEN)}）",
                style = MaterialTheme.typography.labelLarge,
            )
            if (candidates.isEmpty()) {
                Text(
                    "目标画布暂无轨道，请先创建轨道或调整目标位置。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                TrackSelectionChips(
                    tracks = candidates,
                    selectedTrackId = current,
                    newTrackSelected = false,
                    enabled = enabled,
                    onSelectTrack = { trackId ->
                        form.trackChoices = form.trackChoices + (occ.occurrence to trackId)
                    },
                )
            }
        }
    }
}

@Composable
private fun LegacyGeometryPicker(
    selected: NodeGeometry,
    enabled: Boolean,
    select: (NodeGeometry) -> Unit,
) {
    val presets =
        listOf(
            "圆形 160" to NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0),
            "圆角矩形 140×76" to NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 140.0, 76.0),
            "胶囊 200×96" to NodeGeometry(NodeShape.CAPSULE, 200.0, 96.0),
        )
    SectionCard("默认节点外观") {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
            verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        ) {
            presets.forEach { (label, preset) ->
                FilterChip(
                    selected = selected == preset,
                    onClick = { select(preset) },
                    enabled = enabled,
                    label = { Text(label) },
                )
            }
        }
    }
}

@Composable
private fun RestoreRootOptions(
    root: RestoreRoot,
    scene: Scene,
    choice: RestoreDestination?,
    enabled: Boolean,
    select: (RestoreDestination?) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        FilterChip(
            selected = choice == null,
            onClick = { select(null) },
            enabled = enabled,
            label = { Text(if (choice == null) "✓ 使用原位置" else "使用原位置") },
        )
        scene.canvases
            .filter { it.narrative == root.narrative }
            .forEach { canvas ->
                val atRoot = choice?.canvas == canvas.id && choice.parent == null
                FilterChip(
                    selected = atRoot,
                    onClick = { select(RestoreDestination(root.occurrence, canvas.id, null)) },
                    enabled = enabled,
                    label = { Text((if (atRoot) "✓ " else "") + "移至 ${canvas.title} 根部") },
                )
            }
        if (choice != null && choice.canvas == scene.canvas) {
            scene.nodes.forEach { node ->
                val underNode = choice.parent == node.id
                FilterChip(
                    selected = underNode,
                    onClick = {
                        select(RestoreDestination(root.occurrence, choice.canvas, node.id))
                    },
                    enabled = enabled,
                    label = {
                        Text(
                            (if (underNode) "✓ " else "") +
                                "移至 ${scene.modules[node.module]?.title ?: node.module} 下"
                        )
                    },
                )
            }
        }
    }
}

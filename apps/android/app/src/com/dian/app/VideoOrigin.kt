package com.dian.app

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.dian.model.MULTITRACK_GRAPH_SCHEMA
import com.dian.model.Narrative
import com.dian.model.NodeInfo
import com.dian.model.ScheduleStatus
import com.dian.model.StudyCardParent
import com.dian.model.StudyCardPlacement
import com.dian.model.WorkspaceScreen

internal data class VideoOrigin(val node: NodeInfo? = null, val startMs: Long? = null)

@Composable
internal fun videoNoteDestination(
    screen: WorkspaceScreen,
    target: StudyCardPlacement,
    origin: VideoOrigin,
): StudyCardPlacement? {
    val scene = screen.scene
    if (scene == null || scene.workspace != target.workspace || scene.canvas != target.canvas)
        return null
    val canvas = scene.canvases.find { it.id == target.canvas }
    val timeline =
        canvas?.narrative == Narrative.TIMELINE &&
            (scene.graphSchema ?: 1) >= MULTITRACK_GRAPH_SCHEMA
    return if (timeline) timelineDestination(scene, target, origin) else target
}

@Composable
private fun timelineDestination(
    scene: com.dian.model.Scene,
    target: StudyCardPlacement,
    origin: VideoOrigin,
): StudyCardPlacement? {
    val source = origin.node?.let { StudyCardParent.Video(it.id, it.module) }
    val child = source?.let {
        target.copy(parent = it, track = null, event = null, schedule = ScheduleStatus.NORMAL)
    }
    var selected by
        remember(target, origin) {
            mutableStateOf(child ?: scene.tracks.singleOrNull()?.let { target.copy(track = it.id) })
        }
    Text("笔记位置")
    FlowRow {
        if (child != null) {
            FilterChip(selected == child, { selected = child }, { Text("挂在视频下") })
        }
        scene.tracks.forEach { track ->
            val event = target.copy(track = track.id)
            FilterChip(selected == event, { selected = event }, { Text(track.name) })
        }
    }
    return selected
}

package com.dian.app

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import com.dian.model.Narrative
import com.dian.model.Scene

/** Lives above the recycle, search and editor screens. Only entering a canvas reads its default. */
internal class TimelineVisit(val track: MutableState<String?>) {
    private val positions = mutableMapOf<String?, LazyListState>()
    var pendingFocusNodeId by mutableStateOf<String?>(null)

    fun listFor(trackId: String?) = positions.getOrPut(trackId) { LazyListState() }
}

internal val LocalTimelineVisit =
    staticCompositionLocalOf<TimelineVisit> { error("Missing canvas visit") }

@Composable
internal fun rememberTimelineVisit(scene: Scene?): TimelineVisit =
    key(scene?.workspace, scene?.canvas) {
        val context = LocalContext.current
        val track = rememberSaveable {
            val canvas =
                scene?.canvases?.singleOrNull {
                    it.id == scene.canvas && it.narrative == Narrative.TIMELINE
                }
            val pref =
                if (scene != null && canvas != null)
                    TimelineViewModeStore.read(context, scene.workspace, canvas.id)
                else null
            mutableStateOf(if (pref?.defaultToStream == true) pref.lastTrackId.orEmpty() else null)
        }
        remember(track) { TimelineVisit(track) }
    }

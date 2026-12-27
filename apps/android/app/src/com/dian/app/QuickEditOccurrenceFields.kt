package com.dian.app

import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.dian.model.EventFields
import com.dian.model.Narrative
import com.dian.model.NodeInfo
import com.dian.model.QuickOccurrenceEdits
import com.dian.model.Scene
import java.time.LocalDate

private const val SCHEMA_MULTITRACK = 3

internal class QuickOccurrenceDraft(
    private val node: NodeInfo,
    private val edits: QuickOccurrenceEdits?,
    private val change: (QuickOccurrenceEdits.() -> QuickOccurrenceEdits) -> Unit,
) {
    val event: EventFields?
        get() = if (edits?.clearFreeChildDate == true) null else edits?.event ?: node.event

    fun setEvent(value: EventFields?) = change {
        copy(
            event = value?.takeUnless { it == node.event },
            clearFreeChildDate = value == null && node.event != null,
        )
    }
}

@Composable
internal fun QuickEditOccurrenceSection(
    node: NodeInfo,
    scene: Scene,
    occDraft: QuickOccurrenceDraft,
    busy: Boolean,
) {
    val timeline = scene.canvases.find { it.id == scene.canvas }?.narrative == Narrative.TIMELINE
    val multitrack = (scene.graphSchema ?: 1) >= SCHEMA_MULTITRACK
    val freeChild = multitrack && timeline && node.parent != null
    if (timeline && (occDraft.event != null || freeChild)) {
        QuickEditDateEditor(node.order, freeChild, occDraft, busy)
    }
}

@Composable
private fun QuickEditDateEditor(
    order: String,
    freeChild: Boolean,
    occDraft: QuickOccurrenceDraft,
    busy: Boolean,
) {
    val activeEvent = occDraft.event
    if (activeEvent != null) {
        EventFieldsEditor(activeEvent.day, activeEvent.time.orEmpty(), order, enabled = !busy) {
            d,
            t,
            _ ->
            occDraft.setEvent(EventFields(d, t.ifBlank { null }))
        }
        if (freeChild) {
            TextButton(onClick = { occDraft.setEvent(null) }, enabled = !busy) {
                Text("设为无日期")
            }
        }
    } else if (freeChild) {
        OutlinedButton(
            onClick = {
                occDraft.setEvent(EventFields(LocalDate.now().toString(), null))
            },
            enabled = !busy,
        ) {
            Text("设置自由子事件日期")
        }
    }
}

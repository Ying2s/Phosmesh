package com.dian.app

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import com.dian.model.WorkspaceScreen

private const val DRAFT_CONTEXT_PREFS = "phosmesh_draft_canvas_context"
private const val FIELD_SEPARATOR = "|"

internal data class DraftCanvasHint(val canvasId: String, val occurrenceId: String?)

internal object DraftCanvasContextStore {
    fun remember(
        context: Context,
        workspaceId: String,
        moduleId: String,
        canvasId: String,
        occurrenceId: String?,
    ) {
        if (workspaceId.isBlank() || moduleId.isBlank() || canvasId.isBlank()) return
        val value = "$canvasId$FIELD_SEPARATOR${occurrenceId.orEmpty()}"
        prefs(context).edit { putString(entryKey(workspaceId, moduleId), value) }
    }

    fun read(context: Context, workspaceId: String, moduleId: String): DraftCanvasHint? {
        val raw =
            if (workspaceId.isBlank() || moduleId.isBlank()) null
            else prefs(context).getString(entryKey(workspaceId, moduleId), null)
        return raw?.let(::parseHint)
    }

    private fun parseHint(raw: String): DraftCanvasHint? {
        val sep = raw.indexOf(FIELD_SEPARATOR)
        val canvasId = (if (sep >= 0) raw.substring(0, sep) else raw).trim()
        val occurrence = if (sep >= 0) raw.substring(sep + 1).trim().ifEmpty { null } else null
        return if (canvasId.isEmpty()) null else DraftCanvasHint(canvasId, occurrence)
    }

    private fun entryKey(workspaceId: String, moduleId: String): String =
        "$workspaceId$FIELD_SEPARATOR$moduleId"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(DRAFT_CONTEXT_PREFS, Context.MODE_PRIVATE)
}

@Composable
internal fun SyncDraftCanvasContextEffect(screen: WorkspaceScreen) {
    val context = LocalContext.current
    val workspaceId = screen.scene?.workspace
    val canvasId = screen.scene?.canvas
    val moduleId = screen.editor?.module
    val occurrenceId = screen.occurrence
    LaunchedEffect(workspaceId, canvasId, moduleId, occurrenceId) {
        if (workspaceId != null && canvasId != null && moduleId != null) {
            DraftCanvasContextStore.remember(context, workspaceId, moduleId, canvasId, occurrenceId)
        }
    }
}

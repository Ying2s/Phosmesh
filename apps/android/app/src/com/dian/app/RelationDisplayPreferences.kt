package com.dian.app

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import com.dian.model.AssociationDisplay
import com.dian.model.CanvasInteraction
import com.dian.model.HitKind
import com.dian.model.LayoutEdge

private const val PREFS_NAME = "phosmesh_relation_display"
private const val KEY_PRIMARY = "primary"
private const val KEY_PINNED = "pinned"

internal class RelationDisplayPrefs(context: Context) {
    private val prefs =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    var revision by mutableIntStateOf(0)
        private set

    fun resolvePrimaryId(
        workspace: String,
        canvas: String,
        group: List<AssociationDisplay>,
        interaction: CanvasInteraction,
    ): String {
        val edge = group.first().link.edge
        val selectedId =
            interaction.edge
                ?.takeIf { it.kind == HitKind.RELATION && it.from == edge.from && it.to == edge.to }
                ?.relation
        if (selectedId != null && group.any { it.link.id == selectedId }) {
            return selectedId
        }
        val saved = prefs.getString(slotKey(KEY_PRIMARY, workspace, canvas, edge), null)
        return if (saved != null && group.any { it.link.id == saved }) saved
        else group.first().link.id
    }

    fun savedPrimaryId(
        workspace: String,
        canvas: String,
        group: List<AssociationDisplay>,
    ): String {
        val edge = group.first().link.edge
        val saved = prefs.getString(slotKey(KEY_PRIMARY, workspace, canvas, edge), null)
        return if (saved != null && group.any { it.link.id == saved }) saved
        else group.first().link.id
    }

    fun setPrimary(workspace: String, canvas: String, edge: LayoutEdge, edgeId: String) {
        prefs.edit { putString(slotKey(KEY_PRIMARY, workspace, canvas, edge), edgeId) }
        revision++
    }

    fun isPinnedExpanded(workspace: String, canvas: String, edge: LayoutEdge): Boolean =
        prefs.getBoolean(slotKey(KEY_PINNED, workspace, canvas, edge), false)

    fun togglePinnedExpanded(workspace: String, canvas: String, edge: LayoutEdge): Boolean {
        val key = slotKey(KEY_PINNED, workspace, canvas, edge)
        val next = !prefs.getBoolean(key, false)
        prefs.edit { putBoolean(key, next) }
        revision++
        return next
    }

    private fun slotKey(
        prefix: String,
        workspace: String,
        canvas: String,
        edge: LayoutEdge,
    ): String = "$prefix|$workspace|$canvas|${edge.from}|${edge.to}"
}

@Composable
internal fun rememberRelationDisplayPrefs(): RelationDisplayPrefs {
    val context = LocalContext.current
    return remember(context.applicationContext) { RelationDisplayPrefs(context) }
}

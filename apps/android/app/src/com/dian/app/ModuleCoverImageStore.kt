package com.dian.app

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val MODULE_COVER_PREFS = "phosmesh_module_cover_image"
private const val COVER_KEY_SEPARATOR = "|"

internal class ModuleCoverImageStore(context: Context) {
    private val prefs =
        context.applicationContext.getSharedPreferences(MODULE_COVER_PREFS, Context.MODE_PRIVATE)
    private val mutableCovers = MutableStateFlow(loadStoredCovers())
    val covers: StateFlow<Map<String, String>> = mutableCovers.asStateFlow()

    fun setCover(workspaceKey: String?, moduleId: String?, assetPath: String) {
        val key = entryKey(workspaceKey, moduleId) ?: return
        val normalized = assetPath.trim()
        if (normalized.isEmpty() || mutableCovers.value[key] == normalized) return
        prefs.edit { putString(key, normalized) }
        mutableCovers.value = mutableCovers.value + (key to normalized)
    }

    fun preferredPath(
        snapshot: Map<String, String>,
        workspaceKey: String?,
        moduleId: String?,
    ): String? {
        val key = entryKey(workspaceKey, moduleId) ?: return null
        return snapshot[key]
    }

    private fun loadStoredCovers(): Map<String, String> = buildMap {
        prefs.all.forEach { (key, value) ->
            val path = (value as? String)?.trim().orEmpty()
            if (key.isNotBlank() && path.isNotEmpty()) put(key, path)
        }
    }

    private fun entryKey(workspaceKey: String?, moduleId: String?): String? {
        val workspace = workspaceKey?.trim().orEmpty()
        val module = moduleId?.trim().orEmpty()
        return if (workspace.isEmpty() || module.isEmpty()) {
            null
        } else {
            "$workspace$COVER_KEY_SEPARATOR$module"
        }
    }
}

internal fun resolveModuleCoverImage(
    thumbnails: List<String>,
    preferredPath: String?,
): String? {
    val first = thumbnails.firstOrNull()
    val preferred = preferredPath?.trim().orEmpty()
    val matched =
        if (first == null || preferred.isEmpty()) {
            first
        } else {
            val normalizedTarget = normalizeCoverAssetPath(preferred)
            thumbnails.firstOrNull { it == preferred }
                ?: thumbnails.firstOrNull { normalizeCoverAssetPath(it) == normalizedTarget }
                ?: first
        }
    return matched
}

private fun normalizeCoverAssetPath(path: String): String {
    var normalized = path.trim().replace('\\', '/')
    while (normalized.startsWith("./")) normalized = normalized.removePrefix("./")
    return normalized.trimStart('/')
}

@Composable
internal fun rememberModuleCoverImage(
    mediaHost: AppMediaHost,
    workspaceKey: String?,
    moduleId: String?,
    thumbnails: List<String>,
): String? {
    val covers by mediaHost.coverImages.covers.collectAsStateWithLifecycle()
    val preferred = mediaHost.coverImages.preferredPath(covers, workspaceKey, moduleId)
    return resolveModuleCoverImage(thumbnails, preferred)
}

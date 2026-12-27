package com.dian.app

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.content.edit

private const val THEME_PREFS_NAME = "phosmesh_theme"
private const val THEME_MODE_KEY = "palette_mode"
private const val DOT_MOTION_KEY = "dot_matrix_motion"
private const val CONTEXT_TOOLBAR_KEY = "context_toolbar_placement"

internal enum class ContextToolbarPlacement(val storageKey: String, val label: String) {
    NEAR_SELECTION("near", "就近转出"),
    BOTTOM("bottom", "屏幕下方"),
    TOP("top", "屏幕上方"),
}

internal enum class ThemePaletteMode(val storageKey: String, val label: String) {
    CORBUSIER("corbusier", "柯布西耶光脉"),
    WALLPAPER("wallpaper", "跟随壁纸"),
    CANVAS_ACCENT("canvas_accent", "跟随画布"),
}

internal enum class DotMatrixMotionStyle(val storageKey: String, val label: String) {
    SCATTER_MORPH("scatter", "粒子重组"),
    LED_TICKER("led_ticker", "地铁 LED"),
}

@Stable
internal class ThemePaletteController(context: Context) {
    private val preferences = context.getSharedPreferences(THEME_PREFS_NAME, 0)
    val supportsWallpaper: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    var mode by mutableStateOf(loadInitialMode())
        private set

    var dotMotion by mutableStateOf(loadInitialMotion())
        private set

    var contextPlacement by mutableStateOf(loadInitialContextPlacement())
        private set

    val availableModes: List<ThemePaletteMode>
        get() =
            ThemePaletteMode.entries.filter {
                it != ThemePaletteMode.WALLPAPER || supportsWallpaper
            }

    fun select(next: ThemePaletteMode) {
        val resolved =
            if (next == ThemePaletteMode.WALLPAPER && !supportsWallpaper) {
                ThemePaletteMode.CORBUSIER
            } else {
                next
            }
        mode = resolved
        preferences.edit { putString(THEME_MODE_KEY, resolved.storageKey) }
    }

    fun toggle() {
        val modes = availableModes
        val nextIndex = (modes.indexOf(mode) + 1) % modes.size
        select(modes[nextIndex])
    }

    fun selectDotMotion(next: DotMatrixMotionStyle) {
        dotMotion = next
        preferences.edit { putString(DOT_MOTION_KEY, next.storageKey) }
    }

    fun toggleDotMotion() {
        val next =
            if (dotMotion == DotMatrixMotionStyle.SCATTER_MORPH) DotMatrixMotionStyle.LED_TICKER
            else DotMatrixMotionStyle.SCATTER_MORPH
        selectDotMotion(next)
    }

    private fun loadInitialMode(): ThemePaletteMode {
        val saved = preferences.getString(THEME_MODE_KEY, null)
        val parsed = ThemePaletteMode.entries.firstOrNull { it.storageKey == saved }
        return when {
            parsed == null -> ThemePaletteMode.CORBUSIER
            parsed == ThemePaletteMode.WALLPAPER && !supportsWallpaper -> ThemePaletteMode.CORBUSIER
            else -> parsed
        }
    }

    private fun loadInitialMotion(): DotMatrixMotionStyle {
        val saved = preferences.getString(DOT_MOTION_KEY, null)
        return DotMatrixMotionStyle.entries.firstOrNull { it.storageKey == saved }
            ?: DotMatrixMotionStyle.SCATTER_MORPH
    }

    fun selectContextPlacement(next: ContextToolbarPlacement) {
        contextPlacement = next
        preferences.edit { putString(CONTEXT_TOOLBAR_KEY, next.storageKey) }
    }

    private fun loadInitialContextPlacement(): ContextToolbarPlacement {
        val saved = preferences.getString(CONTEXT_TOOLBAR_KEY, null)
        return ContextToolbarPlacement.entries.firstOrNull { it.storageKey == saved }
            ?: ContextToolbarPlacement.NEAR_SELECTION
    }
}

internal val LocalThemePaletteController = compositionLocalOf<ThemePaletteController?> { null }

@Composable
internal fun rememberThemePaletteController(context: Context): ThemePaletteController =
    remember(context) { ThemePaletteController(context) }

internal fun isReducedMotionEnabled(context: Context): Boolean = runCatching {
    Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    ) == 0f
}
    .getOrDefault(false)

@Composable
internal fun ThemeModeChoiceStrip() {
    val controller = LocalThemePaletteController.current ?: return
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "主题色调",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        controller.availableModes.forEach { option ->
            FilterChip(
                selected = controller.mode == option,
                onClick = { controller.select(option) },
                label = { Text(option.label) },
            )
        }
    }
}

@Composable
internal fun DrawerVisualPreferencesSection() {
    val controller = LocalThemePaletteController.current ?: return
    Column(verticalArrangement = Arrangement.spacedBy(AppSpace.tiny)) {
        ThemeModeChoiceStrip()
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "点阵动效",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            DotMatrixMotionStyle.entries.forEach { style ->
                FilterChip(
                    selected = controller.dotMotion == style,
                    onClick = { controller.selectDotMotion(style) },
                    label = { Text(style.label) },
                )
            }
        }
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
            verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "选线与多选栏",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ContextToolbarPlacement.entries.forEach { placement ->
                FilterChip(
                    selected = controller.contextPlacement == placement,
                    onClick = { controller.selectContextPlacement(placement) },
                    label = { Text(placement.label) },
                )
            }
        }
    }
}

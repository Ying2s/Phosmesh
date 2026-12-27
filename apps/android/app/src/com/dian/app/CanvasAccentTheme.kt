package com.dian.app

import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.edit
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.toColorInt
import com.dian.model.Scene
import com.dian.model.WorkspaceScreen
import java.util.Locale
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private const val ACCENT_PREFS_NAME = "phosmesh_canvas_accents"
private const val KEY_SEPARATOR = ":"
private const val HEX_RGB_MASK = 0x00FFFFFF
private const val HUE_BIN_COUNT = 12
private const val FULL_HUE_DEG = 360f
private const val HUE_BIN_DEG = 30f
private const val HUE_BIN_HALF_DEG = 15f
private const val DEG_TO_RAD = (PI / 180.0).toFloat()
private const val RAD_TO_DEG = (180.0 / PI).toFloat()
private const val CHROMATIC_SAT_MIN = 0.14f
private const val CHROMATIC_LIGHT_MIN = 0.10f
private const val CHROMATIC_LIGHT_MAX = 0.92f
private const val MIN_NODE_WEIGHT = 96f
private const val MAX_NODE_WEIGHT = 320f
private const val HYSTERESIS_RATIO = 0.85f
private const val HSL_CHANNEL_COUNT = 3
private const val RADAR_DARK_SAT_MIN = 0.30f
private const val RADAR_DARK_SAT_MAX = 0.62f
private const val RADAR_DARK_LIGHT_MIN = 0.56f
private const val RADAR_DARK_LIGHT_MAX = 0.72f
private const val RADAR_LIGHT_SAT_MIN = 0.34f
private const val RADAR_LIGHT_SAT_MAX = 0.68f
private const val RADAR_LIGHT_LIGHT_MIN = 0.30f
private const val RADAR_LIGHT_LIGHT_MAX = 0.44f
private const val RADAR_NEUTRAL_SAT_MAX = 0.14f
private const val RADAR_NEUTRAL_DARK_LIGHT = 0.64f
private const val RADAR_NEUTRAL_LIGHT_LIGHT = 0.36f
private const val BADGE_DARK_BG_SAT_MIN = 0.32f
private const val BADGE_DARK_BG_SAT_MAX = 0.56f
private const val BADGE_DARK_BG_LIGHT = 0.21f
private const val BADGE_DARK_FG_SAT_MIN = 0.25f
private const val BADGE_DARK_FG_SAT_MAX = 0.48f
private const val BADGE_DARK_FG_LIGHT = 0.87f
private const val BADGE_LIGHT_BG_SAT_MIN = 0.28f
private const val BADGE_LIGHT_BG_SAT_MAX = 0.52f
private const val BADGE_LIGHT_BG_LIGHT = 0.86f
private const val BADGE_LIGHT_FG_SAT_MIN = 0.42f
private const val BADGE_LIGHT_FG_SAT_MAX = 0.68f
private const val BADGE_LIGHT_FG_LIGHT = 0.17f
private const val BADGE_NEUTRAL_BG_SAT_MAX = 0.14f
private const val BADGE_NEUTRAL_FG_SAT_MAX = 0.10f
private const val RADAR_ACCENT_ANIM_MS = 460

internal data class CanvasBadgeColors(val container: Color, val content: Color)

private class HueAccumulator {
    var weight: Float = 0f
    var cosSum: Float = 0f
    var sinSum: Float = 0f
    var satSum: Float = 0f
    var lightSum: Float = 0f

    fun add(hueDeg: Float, sat: Float, light: Float, sampleWeight: Float) {
        val rad = hueDeg * DEG_TO_RAD
        weight += sampleWeight
        cosSum += cos(rad) * sampleWeight
        sinSum += sin(rad) * sampleWeight
        satSum += sat * sampleWeight
        lightSum += light * sampleWeight
    }

    fun toArgb(): Int {
        val meanRad = atan2(sinSum, cosSum)
        val hue = ((meanRad * RAD_TO_DEG) % FULL_HUE_DEG + FULL_HUE_DEG) % FULL_HUE_DEG
        val sat = (satSum / weight).coerceIn(0f, 1f)
        val light = (lightSum / weight).coerceIn(0f, 1f)
        return ColorUtils.HSLToColor(floatArrayOf(hue, sat, light))
    }
}

@Stable
internal class CanvasAccentStore(context: Context) {
    private val preferences = context.getSharedPreferences(ACCENT_PREFS_NAME, 0)
    private val entries = mutableStateMapOf<String, String>()

    init {
        preferences.all.forEach { (key, value) ->
            val hex = value as? String
            if (hex != null) entries[key] = hex
        }
    }

    fun hexFor(workspaceId: String, canvasId: String): String? =
        entries[storageKey(workspaceId, canvasId)]

    fun colorFor(workspaceId: String, canvasId: String): Color? =
        hexFor(workspaceId, canvasId)?.let(::parseHexArgb)?.let(::Color)

    fun update(workspaceId: String, canvasId: String, hex: String?) {
        val key = storageKey(workspaceId, canvasId)
        val current = entries[key]
        if (current == hex) return
        if (hex == null) {
            entries.remove(key)
            preferences.edit { remove(key) }
        } else {
            entries[key] = hex
            preferences.edit { putString(key, hex) }
        }
    }

    fun pruneWorkspace(workspaceId: String, activeCanvasIds: Set<String>) {
        val prefix = "$workspaceId$KEY_SEPARATOR"
        val staleKeys =
            entries.keys.filter { key ->
                key.startsWith(prefix) && key.removePrefix(prefix) !in activeCanvasIds
            }
        if (staleKeys.isEmpty()) return
        staleKeys.forEach(entries::remove)
        preferences.edit { staleKeys.forEach(::remove) }
    }

    private fun storageKey(workspaceId: String, canvasId: String): String =
        "$workspaceId$KEY_SEPARATOR$canvasId"
}

internal val LocalCanvasAccentStore = compositionLocalOf<CanvasAccentStore?> { null }

@Composable
internal fun rememberCanvasAccentStore(context: Context): CanvasAccentStore =
    remember(context) { CanvasAccentStore(context) }

@Composable
internal fun SyncCanvasAccentEffect(scene: Scene?, store: CanvasAccentStore) {
    val workspaceId = scene?.workspace
    val activeCanvasId = scene?.canvas
    val canvasIds = remember(scene?.canvases) { scene?.canvases?.mapTo(mutableSetOf()) { it.id } }
    LaunchedEffect(workspaceId, canvasIds) {
        if (workspaceId != null && canvasIds != null) {
            store.pruneWorkspace(workspaceId, canvasIds)
        }
    }
    LaunchedEffect(workspaceId, activeCanvasId, scene?.nodes, scene?.modules) {
        if (scene != null && workspaceId != null && activeCanvasId != null) {
            val previousHex = store.hexFor(workspaceId, activeCanvasId)
            val dominantHex = extractCanvasDominantHex(scene, previousHex)
            store.update(workspaceId, activeCanvasId, dominantHex)
        }
    }
}

@Composable
internal fun rememberAnimatedRadarAccent(screen: WorkspaceScreen): Color {
    val themeMode = LocalThemePaletteController.current?.mode
    val accentStore = LocalCanvasAccentStore.current
    val dark = isSystemInDarkTheme()
    val scene = screen.scene
    val canvasId = scene?.canvas
    val targetColor =
        if (themeMode == ThemePaletteMode.CANVAS_ACCENT && scene != null && canvasId != null) {
            val seed = accentStore?.colorFor(scene.workspace, canvasId)
            seed?.let { resolveRadarAccentColor(it, dark) } ?: MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.primary
        }
    val animated by
        animateColorAsState(
            targetValue = targetColor,
            animationSpec = tween(RADAR_ACCENT_ANIM_MS),
            label = "radarAccentColor",
        )
    return animated
}

internal fun extractCanvasDominantHex(scene: Scene, previousHex: String? = null): String? {
    val chromaticBins = Array(HUE_BIN_COUNT) { HueAccumulator() }
    val neutral = HueAccumulator()
    val hsl = FloatArray(HSL_CHANNEL_COUNT)
    scene.nodes.forEach { node ->
        val argb = scene.modules[node.module]?.color?.let(::parseHexArgb)
        if (argb != null) {
            ColorUtils.colorToHSL(argb, hsl)
            val dims = node.dimensions
            val weight =
                sqrt((dims.width * dims.height).toFloat())
                    .coerceIn(MIN_NODE_WEIGHT, MAX_NODE_WEIGHT)
            if (isChromatic(hsl)) {
                chromaticBins[hueBinIndex(hsl[0])].add(hsl[0], hsl[1], hsl[2], weight)
            } else {
                neutral.add(hsl[0], hsl[1], hsl[2], weight)
            }
        }
    }
    val selectedArgb = selectDominantArgb(chromaticBins, neutral, previousHex)
    return selectedArgb?.let { String.format(Locale.US, "#%06X", it and HEX_RGB_MASK) }
}

internal fun resolveRadarAccentColor(seed: Color, dark: Boolean): Color {
    val hsl = FloatArray(HSL_CHANNEL_COUNT)
    ColorUtils.colorToHSL(seed.toArgb(), hsl)
    val chromatic = hsl[1] >= CHROMATIC_SAT_MIN
    val adjustedSat =
        when {
            !chromatic -> hsl[1].coerceAtMost(RADAR_NEUTRAL_SAT_MAX)
            dark -> hsl[1].coerceIn(RADAR_DARK_SAT_MIN, RADAR_DARK_SAT_MAX)
            else -> hsl[1].coerceIn(RADAR_LIGHT_SAT_MIN, RADAR_LIGHT_SAT_MAX)
        }
    val adjustedLight =
        when {
            !chromatic && dark -> RADAR_NEUTRAL_DARK_LIGHT
            !chromatic -> RADAR_NEUTRAL_LIGHT_LIGHT
            dark -> hsl[2].coerceIn(RADAR_DARK_LIGHT_MIN, RADAR_DARK_LIGHT_MAX)
            else -> hsl[2].coerceIn(RADAR_LIGHT_LIGHT_MIN, RADAR_LIGHT_LIGHT_MAX)
        }
    return Color(ColorUtils.HSLToColor(floatArrayOf(hsl[0], adjustedSat, adjustedLight)))
}

internal fun resolveCanvasBadgeColors(seed: Color, dark: Boolean): CanvasBadgeColors {
    val hsl = FloatArray(HSL_CHANNEL_COUNT)
    ColorUtils.colorToHSL(seed.toArgb(), hsl)
    val chromatic = hsl[1] >= CHROMATIC_SAT_MIN
    val bgSat =
        when {
            !chromatic -> hsl[1].coerceAtMost(BADGE_NEUTRAL_BG_SAT_MAX)
            dark -> hsl[1].coerceIn(BADGE_DARK_BG_SAT_MIN, BADGE_DARK_BG_SAT_MAX)
            else -> hsl[1].coerceIn(BADGE_LIGHT_BG_SAT_MIN, BADGE_LIGHT_BG_SAT_MAX)
        }
    val fgSat =
        when {
            !chromatic -> hsl[1].coerceAtMost(BADGE_NEUTRAL_FG_SAT_MAX)
            dark -> hsl[1].coerceIn(BADGE_DARK_FG_SAT_MIN, BADGE_DARK_FG_SAT_MAX)
            else -> hsl[1].coerceIn(BADGE_LIGHT_FG_SAT_MIN, BADGE_LIGHT_FG_SAT_MAX)
        }
    val bgLight = if (dark) BADGE_DARK_BG_LIGHT else BADGE_LIGHT_BG_LIGHT
    val fgLight = if (dark) BADGE_DARK_FG_LIGHT else BADGE_LIGHT_FG_LIGHT
    return CanvasBadgeColors(
        container = Color(ColorUtils.HSLToColor(floatArrayOf(hsl[0], bgSat, bgLight))),
        content = Color(ColorUtils.HSLToColor(floatArrayOf(hsl[0], fgSat, fgLight))),
    )
}

private fun selectDominantArgb(
    chromaticBins: Array<HueAccumulator>,
    neutral: HueAccumulator,
    previousHex: String?,
): Int? {
    val bestIdx = chromaticBins.indices.maxByOrNull { chromaticBins[it].weight }
    val bestWeight = bestIdx?.let { chromaticBins[it].weight } ?: 0f
    return when {
        bestIdx != null && bestWeight > 0f -> {
            val stableIdx = resolveHysteresisBin(chromaticBins, bestIdx, bestWeight, previousHex)
            chromaticBins[stableIdx].toArgb()
        }
        neutral.weight > 0f -> neutral.toArgb()
        else -> null
    }
}

private fun resolveHysteresisBin(
    bins: Array<HueAccumulator>,
    bestIdx: Int,
    bestWeight: Float,
    previousHex: String?,
): Int {
    val prevArgb = previousHex?.let(::parseHexArgb)
    val prevBin =
        if (prevArgb != null) {
            val hsl = FloatArray(HSL_CHANNEL_COUNT)
            ColorUtils.colorToHSL(prevArgb, hsl)
            if (isChromatic(hsl)) hueBinIndex(hsl[0]) else null
        } else {
            null
        }
    return if (prevBin != null && bins[prevBin].weight >= bestWeight * HYSTERESIS_RATIO) {
        prevBin
    } else {
        bestIdx
    }
}

private fun isChromatic(hsl: FloatArray): Boolean =
    hsl[1] >= CHROMATIC_SAT_MIN && hsl[2] in CHROMATIC_LIGHT_MIN..CHROMATIC_LIGHT_MAX

private fun hueBinIndex(hueDeg: Float): Int =
    (((hueDeg + HUE_BIN_HALF_DEG) % FULL_HUE_DEG) / HUE_BIN_DEG)
        .toInt()
        .coerceIn(0, HUE_BIN_COUNT - 1)

private fun parseHexArgb(hex: String): Int? = runCatching { hex.toColorInt() }.getOrNull()

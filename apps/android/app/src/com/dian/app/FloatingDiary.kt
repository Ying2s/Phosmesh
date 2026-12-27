package com.dian.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlin.math.roundToInt

private const val PET_STYLE = "pet_style"
private const val RADAR_ENABLED = "enabled"
private const val KEY_SIDE_RIGHT = "side_right"
private const val KEY_FREE_X = "pet_free_x"
private const val KEY_Y_RATIO = "y_ratio"
private const val KEY_AUTO_CAROUSEL = "pet_auto_carousel"
private const val KEY_INTERVAL_SEC = "pet_interval_sec"
private const val KEY_DURATION_SEC = "pet_duration_sec"
private const val KEY_LAST_GOODNIGHT = "pet_last_goodnight"
private const val DEFAULT_Y_RATIO = 0.54f
private const val MIN_Y_RATIO = 0f
private const val MAX_Y_RATIO = 1f
private const val HALF_STEP = 2f

internal fun Context.radarPreferences() =
    getSharedPreferences("floating_diary", Context.MODE_PRIVATE)

internal fun Context.radarEnabled() =
    radarPreferences().getBoolean(RADAR_ENABLED, false) && Settings.canDrawOverlays(this)

internal fun Context.readPetRhythm(): PetRhythmPreferences {
    val prefs = radarPreferences()
    return PetRhythmPreferences(
        autoCarousel = prefs.getBoolean(KEY_AUTO_CAROUSEL, true),
        intervalSec =
            prefs
                .getInt(KEY_INTERVAL_SEC, PET_DEFAULT_INTERVAL_SEC)
                .coerceIn(PET_MIN_INTERVAL_SEC, PET_MAX_INTERVAL_SEC),
        durationSec =
            prefs
                .getFloat(KEY_DURATION_SEC, PET_DEFAULT_DURATION_SEC)
                .coerceIn(PET_MIN_DURATION_SEC, PET_MAX_DURATION_SEC),
        lastGoodnightDate = prefs.getString(KEY_LAST_GOODNIGHT, "").orEmpty(),
    )
}

@Composable
internal fun FloatingDiaryPreference() {
    val context = LocalContext.current
    var active by remember { mutableStateOf(context.radarEnabled()) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        active = context.radarEnabled()
    }
    var pet by remember { mutableStateOf(context.radarPreferences().getBoolean(PET_STYLE, false)) }
    var explain by remember { mutableStateOf(false) }
    var rhythmOpen by remember { mutableStateOf(false) }
    val setEnabled: (Boolean) -> Unit = { value ->
        active = value
        context.radarPreferences().edit { putBoolean(RADAR_ENABLED, value) }
    }
    val request =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val granted = Settings.canDrawOverlays(context)
            setEnabled(granted)
            val msg = if (granted) "悬浮快记已开启，切到后台即可使用" else "未授权悬浮显示，仍可用桌面小组件快记"
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    BlurDrawerRow(if (active) "关闭悬浮快记" else "开启悬浮快记", AppIcons.Edit, true) {
        if (active) setEnabled(false) else explain = true
    }
    if (active) {
        BlurDrawerRow(if (pet) "桌宠版 · 点两次快记" else "简洁版 · 一点快记", AppIcons.Palette, true) {
            pet = !pet
            context.radarPreferences().edit { putBoolean(PET_STYLE, pet) }
        }
        if (pet) {
            BlurDrawerRow("桌宠轮播与节奏", AppIcons.Clock, true) { rhythmOpen = true }
        }
    }
    if (explain) {
        FloatingPermissionExplainDialog(
            onDismiss = { explain = false },
            onConfirm = {
                explain = false
                requestOverlayOrEnable(context, setEnabled) { intent -> request.launch(intent) }
            },
        )
    }
    if (rhythmOpen) {
        FloatingPetRhythmDialog(context) { rhythmOpen = false }
    }
}

private fun requestOverlayOrEnable(
    context: Context,
    setEnabled: (Boolean) -> Unit,
    launchSettings: (Intent) -> Unit,
) {
    if (Settings.canDrawOverlays(context)) {
        setEnabled(true)
    } else {
        try {
            launchSettings(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    "package:${context.packageName}".toUri(),
                )
            )
        } catch (failure: ActivityNotFoundException) {
            android.util.Log.w("FloatingDiary", "无法打开悬浮权限设置", failure)
            Toast.makeText(context, "请在系统设置中允许光脉显示在其他应用上层", Toast.LENGTH_LONG).show()
        }
    }
}

@Composable
private fun FloatingPermissionExplainDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("悬浮快记") },
        text = {
            Text(
                "允许光脉显示在其他应用上层后，切到后台即可轻点侧边浮标写日记（可选简洁短条或点阵水波桌宠）。" +
                    "拖动可移位，长按可关闭；熄屏自动停止绘制，不会读取屏幕或剪贴板。"
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("开启") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun FloatingPetRhythmDialog(context: Context, onDismiss: () -> Unit) {
    val initial = remember(context) { context.readPetRhythm() }
    var auto by remember { mutableStateOf(initial.autoCarousel) }
    var interval by remember { mutableIntStateOf(initial.intervalSec) }
    var duration by remember { mutableFloatStateOf(initial.durationSec) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("点阵桌宠节奏") },
        text = {
            PetRhythmDialogContent(
                auto = auto,
                interval = interval,
                duration = duration,
                onAutoChange = { auto = it },
                onIntervalChange = { interval = it },
                onDurationChange = { duration = it },
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    context.radarPreferences().edit {
                        putBoolean(KEY_AUTO_CAROUSEL, auto)
                        putInt(KEY_INTERVAL_SEC, interval)
                        putFloat(KEY_DURATION_SEC, duration)
                    }
                    onDismiss()
                }
            ) {
                Text("保存")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun PetRhythmDialogContent(
    auto: Boolean,
    interval: Int,
    duration: Float,
    onAutoChange: (Boolean) -> Unit,
    onIntervalChange: (Int) -> Unit,
    onDurationChange: (Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("自动切换表情和短句", style = MaterialTheme.typography.bodyMedium)
            Switch(checked = auto, onCheckedChange = onAutoChange)
        }
        PetRhythmSliders(auto, interval, duration, onIntervalChange, onDurationChange)
        Text(
            "唤醒状态下，本地 23:00 后每晚最多提醒一次「晚安」（不唤屏、不打断输入）；熄屏或开启系统减弱动画时自动停止动画循环。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PetRhythmSliders(
    auto: Boolean,
    interval: Int,
    duration: Float,
    onIntervalChange: (Int) -> Unit,
    onDurationChange: (Float) -> Unit,
) {
    val intervalSpan = (PET_MAX_INTERVAL_SEC - PET_MIN_INTERVAL_SEC).toFloat()
    val durationSpan = PET_MAX_DURATION_SEC - PET_MIN_DURATION_SEC
    val intervalState =
        rememberSliderState(((interval - PET_MIN_INTERVAL_SEC) / intervalSpan).coerceIn(0f, 1f))
    val durationState =
        rememberSliderState(((duration - PET_MIN_DURATION_SEC) / durationSpan).coerceIn(0f, 1f))
    Text(
        text = if (auto) "切换间隔：$interval 秒" else "切换间隔：已关闭",
        style = MaterialTheme.typography.labelMedium,
    )
    Slider(
        state = intervalState,
        enabled = auto,
        onValueChange = { fraction ->
            intervalState.value = fraction
            val sec = (PET_MIN_INTERVAL_SEC + fraction * intervalSpan).roundToInt()
            onIntervalChange(sec.coerceIn(PET_MIN_INTERVAL_SEC, PET_MAX_INTERVAL_SEC))
        },
        onValueChangeFinished = {},
    )
    Text(
        text = "停留时长：${(duration * HALF_STEP).roundToInt() / HALF_STEP} 秒",
        style = MaterialTheme.typography.labelMedium,
    )
    Slider(
        state = durationState,
        onValueChange = { fraction ->
            val raw = PET_MIN_DURATION_SEC + fraction * durationSpan
            val snapped =
                ((raw * HALF_STEP).roundToInt() / HALF_STEP).coerceIn(
                    PET_MIN_DURATION_SEC,
                    PET_MAX_DURATION_SEC,
                )
            durationState.value = ((snapped - PET_MIN_DURATION_SEC) / durationSpan).coerceIn(0f, 1f)
            onDurationChange(snapped)
        },
        onValueChangeFinished = {},
    )
}

internal class FloatingDiary(private val activity: MainActivity) : DefaultLifecycleObserver {
    private val manager = activity.windowManager
    private var overlayView: FloatingPetView? = null

    override fun onStart(owner: LifecycleOwner) {
        remove()
        if (
            activity.radarPreferences().getBoolean(RADAR_ENABLED, false) &&
                !Settings.canDrawOverlays(activity)
        ) {
            activity.radarPreferences().edit { putBoolean(RADAR_ENABLED, false) }
            Toast.makeText(activity, "悬浮权限已撤销，悬浮快记已关闭", Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy(owner: LifecycleOwner) = remove()

    override fun onStop(owner: LifecycleOwner) {
        if (activity.isFinishing || activity.isChangingConfigurations) return
        if (overlayView != null || !activity.radarEnabled()) return
        val prefs = activity.radarPreferences()
        val rightSide = prefs.getBoolean(KEY_SIDE_RIGHT, true)
        val yRatio = prefs.getFloat(KEY_Y_RATIO, DEFAULT_Y_RATIO).coerceIn(MIN_Y_RATIO, MAX_Y_RATIO)
        val view = createFloatingPetView(prefs, rightSide)
        val params = buildOverlayLayoutParams(view, rightSide, yRatio)
        try {
            manager.addView(view, params)
            overlayView = view
        } catch (failure: WindowManager.BadTokenException) {
            denied(failure)
        } catch (failure: SecurityException) {
            denied(failure)
        }
    }

    private fun createFloatingPetView(
        prefs: android.content.SharedPreferences,
        rightSide: Boolean,
    ): FloatingPetView =
        FloatingPetView(activity).apply {
            configure(
                FloatingPetConfig(
                    windowManager = manager,
                    petStyle = prefs.getBoolean(PET_STYLE, false),
                    initialRightSide = rightSide,
                    rhythm = activity.readPetRhythm(),
                    callbacks =
                        FloatingPetCallbacks(
                            onWriteNow = ::launchWriteNow,
                            onLongPressClose = {
                                prefs.edit { putBoolean(RADAR_ENABLED, false) }
                                remove()
                                Toast.makeText(activity, "已关闭悬浮快记", Toast.LENGTH_SHORT).show()
                            },
                            onPersistPlacement = { isRight, ratio, freeX ->
                                prefs.edit {
                                    putBoolean(KEY_SIDE_RIGHT, isRight)
                                    putFloat(KEY_Y_RATIO, ratio)
                                    if (freeX == null) remove(KEY_FREE_X)
                                    else putFloat(KEY_FREE_X, freeX)
                                }
                            },
                            onPersistGoodnight = { dateStr ->
                                prefs.edit { putString(KEY_LAST_GOODNIGHT, dateStr) }
                            },
                        ),
                )
            )
        }

    private fun buildOverlayLayoutParams(
        view: FloatingPetView,
        rightSide: Boolean,
        yRatio: Float,
    ): WindowManager.LayoutParams {
        val metrics = activity.resources.displayMetrics
        val density = metrics.density
        val freeX =
            activity.radarPreferences().getFloat(KEY_FREE_X, -1f).takeIf {
                view.petStyle && it in 0f..1f
            }
        if (freeX != null) {
            view.simulation?.setWokenState(true, android.os.SystemClock.uptimeMillis(), view.rhythm)
            syncPetAccessibilityDescription(view)
        }
        val winW = (petTargetWidthDp(view) * density).roundToInt()
        val winH = (petTargetHeightDp(view) * density).roundToInt()
        val maxX = (metrics.widthPixels - winW).coerceAtLeast(0)
        val winX =
            if (freeX != null)
                (metrics.widthPixels * freeX - winW / HALF_STEP).roundToInt().coerceIn(0, maxX)
            else if (rightSide) maxX else 0
        val maxY = (metrics.heightPixels - winH).coerceAtLeast(0)
        val winY =
            ((metrics.heightPixels * yRatio) - winH / HALF_STEP).roundToInt().coerceIn(0, maxY)
        val flags =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        return WindowManager.LayoutParams(
                winW,
                winH,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                flags,
                PixelFormat.TRANSLUCENT,
            )
            .apply {
                gravity = Gravity.TOP or Gravity.START
                x = winX
                y = winY
            }
    }

    private fun launchWriteNow() {
        activity.startActivity(
            Intent(activity, MainActivity::class.java)
                .setAction(WRITE_NOW)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
    }

    private fun denied(failure: RuntimeException) {
        activity.radarPreferences().edit { putBoolean(RADAR_ENABLED, false) }
        android.util.Log.w("FloatingDiary", "无法显示悬浮快记", failure)
        Toast.makeText(activity, "悬浮快记未开启，请检查系统权限", Toast.LENGTH_LONG).show()
    }

    private fun remove() {
        overlayView?.let { runCatching { manager.removeViewImmediate(it) } }
        overlayView = null
    }
}

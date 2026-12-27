package com.dian.app

import android.content.Context
import android.os.SystemClock
import android.view.View
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val KEY_RECONNECT = "drag_reconnect"
private const val KEY_ALIGNMENT = "drag_alignment"
private const val RULER_FEEDBACK_PREFS = "phosmesh_ruler_feedback"
private const val KEY_HAPTICS_ENABLED = "ruler_haptics_enabled"
private const val KEY_SOUND_ENABLED = "ruler_sound_enabled"
private const val FEEDBACK_MIN_INTERVAL_MS = 32L
private const val MICRO_MIN_INTERVAL_MS = 28L

internal data class RulerFeedbackSettings(
    val hapticsEnabled: Boolean = true,
    val soundEnabled: Boolean = false,
    val reconnectEnabled: Boolean = true,
    val alignmentEnabled: Boolean = true,
)

internal class RulerFeedbackCoordinator(
    context: Context,
    audioRecorder: MediaAudioRecorder,
) {
    private val prefs = context.getSharedPreferences(RULER_FEEDBACK_PREFS, Context.MODE_PRIVATE)
    private val soundEngine = RulerSoundEngine(context, audioRecorder)
    private val mutableSettings = MutableStateFlow(loadSettings())
    val settings: StateFlow<RulerFeedbackSettings> = mutableSettings.asStateFlow()

    private var appForeground = false
    private var rulerVisible = false
    private var lastFeedbackAtMs = -FEEDBACK_MIN_INTERVAL_MS
    private var lastFeedbackStyle = HapticStyle.MICRO_TICK

    var reconnectEnabled: Boolean
        get() = settings.value.reconnectEnabled
        set(enabled) {
            prefs.edit { putBoolean(KEY_RECONNECT, enabled) }
            mutableSettings.value = mutableSettings.value.copy(reconnectEnabled = enabled)
        }

    fun setAlignmentEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_ALIGNMENT, enabled) }
        mutableSettings.value = mutableSettings.value.copy(alignmentEnabled = enabled)
    }

    fun setHapticsEnabled(enabled: Boolean) {
        if (mutableSettings.value.hapticsEnabled != enabled) {
            prefs.edit { putBoolean(KEY_HAPTICS_ENABLED, enabled) }
            mutableSettings.value = mutableSettings.value.copy(hapticsEnabled = enabled)
        }
    }

    fun setSoundEnabled(enabled: Boolean) {
        if (mutableSettings.value.soundEnabled != enabled) {
            prefs.edit { putBoolean(KEY_SOUND_ENABLED, enabled) }
            mutableSettings.value = mutableSettings.value.copy(soundEnabled = enabled)
            syncSoundLifecycle()
        }
    }

    fun setForeground(foreground: Boolean) {
        if (appForeground != foreground) {
            appForeground = foreground
            syncSoundLifecycle()
        }
    }

    fun setRulerVisible(visible: Boolean) {
        if (rulerVisible != visible) {
            rulerVisible = visible
            syncSoundLifecycle()
        }
    }

    fun pulseFeedback(view: View, style: HapticStyle = HapticStyle.LIGHT_TICK) {
        if (!appForeground || !mutableSettings.value.hapticsEnabled) return
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - lastFeedbackAtMs
        val minInterval =
            if (style == HapticStyle.MICRO_TICK) MICRO_MIN_INTERVAL_MS else FEEDBACK_MIN_INTERVAL_MS
        val overridesMicro =
            lastFeedbackStyle == HapticStyle.MICRO_TICK &&
                style != HapticStyle.MICRO_TICK &&
                style != HapticStyle.LIGHT_TICK
        if (elapsed >= minInterval || overridesMicro) {
            lastFeedbackAtMs = now
            lastFeedbackStyle = style
            AppHaptics.pulse(view, appEnabled = true, style = style)
        }
    }

    fun testHaptics(view: View) {
        AppHaptics.pulse(view, appEnabled = true, style = HapticStyle.DOUBLE_CONFIRM)
    }

    fun onSlotCrossed(view: View, priority: RulerSlotPriority, userInitiated: Boolean) {
        if (!userInitiated || !appForeground || !rulerVisible) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastFeedbackAtMs >= FEEDBACK_MIN_INTERVAL_MS) {
            lastFeedbackAtMs = now
            val current = mutableSettings.value
            if (current.hapticsEnabled) {
                AppHaptics.pulse(view, appEnabled = true, style = HapticStyle.LIGHT_TICK)
            }
            if (current.soundEnabled) {
                soundEngine.playTick(
                    accent = priority.rank >= RulerSlotPriority.TODO_INCOMPLETE.rank
                )
            }
        }
    }

    fun release() {
        appForeground = false
        rulerVisible = false
        soundEngine.release()
    }

    private fun syncSoundLifecycle() {
        if (mutableSettings.value.soundEnabled && appForeground && rulerVisible) {
            soundEngine.acquire()
        } else {
            soundEngine.release()
        }
    }

    private fun loadSettings(): RulerFeedbackSettings =
        RulerFeedbackSettings(
            reconnectEnabled = prefs.getBoolean(KEY_RECONNECT, true),
            alignmentEnabled = prefs.getBoolean(KEY_ALIGNMENT, true),
            hapticsEnabled = prefs.getBoolean(KEY_HAPTICS_ENABLED, true),
            soundEnabled = prefs.getBoolean(KEY_SOUND_ENABLED, false),
        )
}

internal val LocalRulerFeedback =
    staticCompositionLocalOf<RulerFeedbackCoordinator> { error("RulerFeedback missing") }

@Composable
internal fun RulerFeedbackDialog(showSoundToggle: Boolean = true, close: () -> Unit) {
    val feedback = LocalRulerFeedback.current
    val settings by feedback.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val view = LocalView.current
    val motorKind = remember(context) { AppHaptics.motorKind(context) }
    val hasMotor = motorKind != HapticMotorKind.NONE
    val hapticsSubtitle =
        when (motorKind) {
            HapticMotorKind.LINEAR -> "已启用线性马达微触感：工具栏折入、框选连线、雷达与翻图触发轻触感"
            HapticMotorKind.ROTOR -> "已自动适配转子马达脉冲：工具栏折入、框选连线、雷达与翻图触发轻触感"
            HapticMotorKind.NONE -> "当前设备未检测到振动马达（部分平板不支持振动反馈）"
        }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (showSoundToggle) "触感与标尺音效" else "触感反馈") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                RulerFeedbackToggleRow(
                    title = "触感反馈",
                    subtitle = hapticsSubtitle,
                    checked = settings.hapticsEnabled,
                    onCheckedChange = feedback::setHapticsEnabled,
                )
                if (hasMotor && settings.hapticsEnabled) {
                    FilledTonalButton(onClick = { feedback.testHaptics(view) }) {
                        Text("轻点测试触感")
                    }
                }
                if (!showSoundToggle)
                    RulerFeedbackToggleRow(
                        title = "智能对齐",
                        subtitle = "慢拖时轻微吸附到附近节点的中心和边缘，快拖时减弱",
                        checked = settings.alignmentEnabled,
                        onCheckedChange = feedback::setAlignmentEnabled,
                    )
                if (showSoundToggle) {
                    RulerFeedbackToggleRow(
                        title = "刻度机械音效",
                        subtitle = "拨动时间标尺跨格时播放短刻度声，静音、勿扰或录音时自动静音",
                        checked = settings.soundEnabled,
                        onCheckedChange = feedback::setSoundEnabled,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("完成") } },
    )
}

@Composable
private fun RulerFeedbackToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Surface(
        modifier =
            Modifier.fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = checked, onCheckedChange = null)
        }
    }
}

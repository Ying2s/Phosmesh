package com.dian.app

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View

private const val ERM_MICRO_MS = 28L
private const val ERM_LIGHT_MS = 36L
private const val ERM_CRISP_MS = 46L
private const val ERM_THUD_MS = 56L
private const val ERM_DOUBLE_FIRST_MS = 35L
private const val ERM_DOUBLE_GAP_MS = 60L
private const val ERM_DOUBLE_SECOND_MS = 50L
private const val PRIM_SCALE_MICRO = 0.55f
private const val PRIM_SCALE_LIGHT = 0.78f
private const val PRIM_SCALE_CRISP = 0.95f
private const val PRIM_SCALE_THUD = 0.85f
private const val PRIM_SCALE_DOUBLE_A = 0.70f
private const val PRIM_SCALE_DOUBLE_B = 0.95f
private const val DOUBLE_GAP_INT_MS = 45

internal enum class HapticStyle {
    MICRO_TICK,
    LIGHT_TICK,
    CRISP_CLICK,
    DOUBLE_CONFIRM,
    SOFT_THUD,
}

internal enum class HapticMotorKind {
    NONE,
    LINEAR,
    ROTOR,
}

internal object AppHaptics {
    fun motorKind(context: Context): HapticMotorKind {
        val vibrator = resolveVibrator(context)
        return when {
            vibrator == null || !vibrator.hasVibrator() -> HapticMotorKind.NONE
            supportsLinearPrimitives(vibrator) -> HapticMotorKind.LINEAR
            else -> HapticMotorKind.ROTOR
        }
    }

    fun hasVibrator(context: Context): Boolean = motorKind(context) != HapticMotorKind.NONE

    fun pulse(
        view: View,
        appEnabled: Boolean,
        style: HapticStyle = HapticStyle.LIGHT_TICK,
    ): Boolean {
        if (!appEnabled) return false
        val vibrator = resolveVibrator(view.context)
        val pulsedByVibrator = vibrator?.hasVibrator() == true && triggerVibrator(vibrator, style)
        return pulsedByVibrator || triggerViewFallback(view, style)
    }

    @Suppress("DEPRECATION")
    private fun resolveVibrator(context: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }

    @Suppress("DEPRECATION")
    private fun triggerVibrator(vibrator: Vibrator, style: HapticStyle): Boolean = runCatching {
        val effect = buildHapticEffect(vibrator, style)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val attrs =
                VibrationAttributes.Builder().setUsage(VibrationAttributes.USAGE_MEDIA).build()
            vibrator.vibrate(effect, attrs)
        } else {
            val attrs =
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            vibrator.vibrate(effect, attrs)
        }
        true
    }
        .getOrDefault(false)
}

internal fun supportsLinearPrimitives(vibrator: Vibrator): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK)

internal fun buildHapticEffect(vibrator: Vibrator, style: HapticStyle): VibrationEffect =
    buildPrimitiveComposition(vibrator, style) ?: buildRotorSafeEffect(style)

private fun buildPrimitiveComposition(vibrator: Vibrator, style: HapticStyle): VibrationEffect? {
    if (!supportsLinearPrimitives(vibrator) || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
        return null
    }
    val composition =
        when (style) {
            HapticStyle.MICRO_TICK -> {
                val id =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        VibrationEffect.Composition.PRIMITIVE_LOW_TICK
                    } else {
                        VibrationEffect.Composition.PRIMITIVE_TICK
                    }
                singlePrimitive(vibrator, id, PRIM_SCALE_MICRO)
            }
            HapticStyle.LIGHT_TICK ->
                singlePrimitive(
                    vibrator,
                    VibrationEffect.Composition.PRIMITIVE_TICK,
                    PRIM_SCALE_LIGHT,
                )
            HapticStyle.CRISP_CLICK ->
                singlePrimitive(
                    vibrator,
                    VibrationEffect.Composition.PRIMITIVE_CLICK,
                    PRIM_SCALE_CRISP,
                )
            HapticStyle.SOFT_THUD ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    singlePrimitive(
                        vibrator,
                        VibrationEffect.Composition.PRIMITIVE_THUD,
                        PRIM_SCALE_THUD,
                    )
                } else {
                    null
                }
            HapticStyle.DOUBLE_CONFIRM -> doublePrimitive(vibrator)
        }
    return composition?.compose()
}

private fun singlePrimitive(
    vibrator: Vibrator,
    primitiveId: Int,
    scale: Float,
): VibrationEffect.Composition? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
    return if (vibrator.areAllPrimitivesSupported(primitiveId)) {
        VibrationEffect.startComposition().addPrimitive(primitiveId, scale)
    } else {
        null
    }
}

private fun doublePrimitive(vibrator: Vibrator): VibrationEffect.Composition? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
    val first = VibrationEffect.Composition.PRIMITIVE_TICK
    val second = VibrationEffect.Composition.PRIMITIVE_CLICK
    return if (vibrator.areAllPrimitivesSupported(first, second)) {
        VibrationEffect.startComposition()
            .addPrimitive(first, PRIM_SCALE_DOUBLE_A)
            .addPrimitive(second, PRIM_SCALE_DOUBLE_B, DOUBLE_GAP_INT_MS)
    } else {
        null
    }
}

private fun buildRotorSafeEffect(style: HapticStyle): VibrationEffect =
    if (style == HapticStyle.DOUBLE_CONFIRM) {
        VibrationEffect.createWaveform(
            longArrayOf(0L, ERM_DOUBLE_FIRST_MS, ERM_DOUBLE_GAP_MS, ERM_DOUBLE_SECOND_MS),
            -1,
        )
    } else {
        val durationMs =
            when (style) {
                HapticStyle.MICRO_TICK -> ERM_MICRO_MS
                HapticStyle.LIGHT_TICK -> ERM_LIGHT_MS
                HapticStyle.CRISP_CLICK -> ERM_CRISP_MS
                HapticStyle.SOFT_THUD -> ERM_THUD_MS
                HapticStyle.DOUBLE_CONFIRM -> ERM_CRISP_MS
            }
        VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE)
    }

internal fun triggerViewFallback(view: View, style: HapticStyle): Boolean {
    val constant =
        when (style) {
            HapticStyle.MICRO_TICK,
            HapticStyle.LIGHT_TICK -> HapticFeedbackConstants.CLOCK_TICK
            HapticStyle.CRISP_CLICK -> HapticFeedbackConstants.CONTEXT_CLICK
            HapticStyle.DOUBLE_CONFIRM ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    HapticFeedbackConstants.CONFIRM
                } else {
                    HapticFeedbackConstants.CONTEXT_CLICK
                }
            HapticStyle.SOFT_THUD ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    HapticFeedbackConstants.REJECT
                } else {
                    HapticFeedbackConstants.LONG_PRESS
                }
        }
    return view.performHapticFeedback(constant)
}

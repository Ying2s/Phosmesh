package com.dian.app

import android.view.View

/**
 * Triggers a light `CLOCK_TICK` haptic pulse using single-argument `View.performHapticFeedback`
 * (without `FLAG_IGNORE_GLOBAL_SETTING` or `FLAG_IGNORE_VIEW_SETTING`) so both view and system
 * haptic settings are respected natively without reading deprecated `Settings.System` constants.
 * Physical slot position and canvas selection never depend on whether hardware feedback succeeded.
 */
internal fun performClockTick(view: View): Boolean =
    AppHaptics.pulse(view, appEnabled = true, style = HapticStyle.LIGHT_TICK)

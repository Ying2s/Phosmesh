package com.dian.devicecheck

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo

internal fun AccessibilityNodeInfo.checkedForProbe(): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA)
        checked == AccessibilityNodeInfo.CHECKED_STATE_TRUE
    else legacyCheckedForProbe()

// API26–35 expose only this getter. The API36 replacement is guarded above;
// this exemption is confined to the platform compatibility bridge.
@Suppress("DEPRECATION")
private fun AccessibilityNodeInfo.legacyCheckedForProbe(): Boolean = isChecked

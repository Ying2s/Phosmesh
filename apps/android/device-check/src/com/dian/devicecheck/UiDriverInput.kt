package com.dian.devicecheck

import android.app.UiAutomation
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

internal fun findEditableField(
    nodes: List<AccessibilityNodeInfo>,
    index: Int,
    currentText: String?,
): AccessibilityNodeInfo? =
    nodes
        .filter { it.isEditable && it.isVisibleToUser && it.isEnabled }
        .filter { currentText == null || it.text?.toString()?.trimEnd() == currentText }
        .getOrNull(index)

internal fun dismissInputMethod(
    automation: UiAutomation,
    retryMs: Long,
    pollMs: Long,
    onBack: () -> Unit,
) {
    if (hasInputMethodWindow(automation)) {
        onBack()
        val deadline = SystemClock.uptimeMillis() + retryMs
        while (hasInputMethodWindow(automation) && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(pollMs)
        }
    }
}

private fun hasInputMethodWindow(automation: UiAutomation): Boolean =
    automation.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

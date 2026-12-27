package com.dian.devicecheck

import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo

internal const val WORKSPACE_MENU = "工作区菜单"
internal const val CANVAS_MENU_PREFIX = "画布菜单 · "
internal const val DETAIL_BACK = "返回画布"
internal const val VIEWPORT_RADAR = "视角雷达与快捷入口"
private const val PERCENT_PER_UNIT = 100f
private const val VIEWPORT_IDLE_MS = 250L

internal fun UiDriver.viewportAction(item: String) {
    click(VIEWPORT_RADAR)
    click(item)
}

internal fun UiDriver.returnToViewportOrigin() {
    viewportAction("回到原点")
    awaitStableViewport()
}

internal fun UiDriver.awaitStableViewport() {
    var previous = emptyList<Pair<String, Rect>>()
    var lastChange = SystemClock.uptimeMillis()
    awaitCondition("visible UI bounds stop moving") {
        val current =
            nodes().mapNotNull { node ->
                (node.contentDescription ?: node.text)
                    ?.toString()
                    ?.takeIf { node.isVisibleToUser }
                    ?.let { label -> label to Rect().also(node::getBoundsInScreen) }
            }
        val now = SystemClock.uptimeMillis()
        if (current != previous) {
            previous = current
            lastChange = now
        }
        current.isNotEmpty() && now - lastChange >= VIEWPORT_IDLE_MS
    }
}

internal fun UiDriver.zoomTo(percent: Int) {
    awaitText(VIEWPORT_RADAR)
    val arguments =
        Bundle().apply {
            putFloat(
                AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,
                percent / PERCENT_PER_UNIT,
            )
        }
    val action = AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id
    val radar = checkNotNull(find(VIEWPORT_RADAR))
    if (radar.stateDescription?.toString() == "$percent%") return
    check(radar.performAction(action, arguments)) { "Failed to set canvas zoom to $percent%" }
    awaitCondition("canvas zoom is $percent%") {
        find(VIEWPORT_RADAR)?.stateDescription?.toString() == "$percent%"
    }
}

internal fun UiDriver.clickResource(resourceId: String) =
    clickMatching(resourceId) {
        nodes().filter { it.isVisibleToUser && it.viewIdResourceName == resourceId }
    }

internal fun UiDriver.clickPrefix(prefix: String) =
    clickMatching("$prefix*; visible=${texts()}") {
        nodes().filter {
            val label = it.text?.toString() ?: it.contentDescription?.toString()
            it.isVisibleToUser && label?.startsWith(prefix) == true
        }
    }

internal fun UiDriver.dismissOptionalNotice() {
    val deadline = SystemClock.uptimeMillis() + NOTICE_DISMISS_WAIT_MS
    while (find("知道了") != null && SystemClock.uptimeMillis() < deadline) {
        val clicked =
            nodes()
                .filter { it.isVisibleToUser && hasLabel(it, "知道了") }
                .any {
                    nearestClickable(it)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
                }
        if (clicked) {
            SystemClock.sleep(ACTION_SETTLE_MS)
            return
        }
        SystemClock.sleep(POLL_MS)
    }
}

internal fun UiDriver.clickableBounds(text: String): Rect {
    awaitText(text)
    return Rect().also {
        checkNotNull(nearestClickable(checkNotNull(find(text)))).getBoundsInScreen(it)
        check(!it.isEmpty)
    }
}

/** Details may repeat a title; physical gestures must address the actual canvas node. */
internal fun UiDriver.canvasNodeBounds(title: String): Rect {
    val bounds = Rect()
    awaitCondition("unique visible canvas node $title with nonempty bounds") {
        bounds.setEmpty()
        nodes()
            .singleOrNull { it.contentDescription?.toString() == title && it.isVisibleToUser }
            ?.getBoundsInScreen(bounds)
        !bounds.isEmpty
    }
    return bounds
}

internal fun UiDriver.toolSelected(label: String): Boolean =
    nodes()
        .filter { it.contentDescription?.toString() == label && it.isVisibleToUser }
        .any { node ->
            selectionOwner(node)?.let {
                it.isSelected || (it.isCheckable && it.checkedForProbe())
            } == true
        }

private fun selectionOwner(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
    var current: AccessibilityNodeInfo? = node
    while (current != null) {
        if (current.isCheckable || current.isSelected) return current
        current = current.parent
    }
    return null
}

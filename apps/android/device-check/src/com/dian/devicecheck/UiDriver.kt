package com.dian.devicecheck

import android.accessibilityservice.AccessibilityService
import android.app.UiAutomation
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo

internal const val UI_TIMEOUT_MS = 15000L
internal const val POLL_MS = 50L
private const val MAX_SCROLLS = 10
internal const val ACTION_SETTLE_MS = 100L
internal const val NOTICE_DISMISS_WAIT_MS = 500L
private const val FILL_RETRY_MS = 500L
private const val SCROLL_START = 0.8f
private const val SCROLL_END = 0.2f

internal fun awaitCondition(
    description: String,
    timeout: Long = UI_TIMEOUT_MS,
    predicate: () -> Boolean,
) {
    val deadline = SystemClock.uptimeMillis() + timeout
    while (!predicate()) {
        check(SystemClock.uptimeMillis() < deadline) { "Timed out: $description" }
        SystemClock.sleep(POLL_MS)
    }
}

internal class UiDriver(private val automation: UiAutomation) {
    internal fun nodes(): List<AccessibilityNodeInfo> {
        val clearsCache =
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        if (clearsCache) check(automation.clearCache()) { "Accessibility cache refresh failed" }
        val root = automation.rootInActiveWindow ?: return emptyList()
        val result = mutableListOf<AccessibilityNodeInfo>()
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        pending.add(root)
        while (pending.isNotEmpty()) {
            val node = pending.removeFirst()
            if (!clearsCache && !node.refresh()) continue
            result.add(node)
            for (index in 0 until node.childCount) node.getChild(index)?.let(pending::add)
        }
        return result
    }

    private fun matching(text: String): List<AccessibilityNodeInfo> =
        nodes().filter {
            val labelMatches =
                it.text?.toString() == text || it.contentDescription?.toString() == text
            it.isVisibleToUser && labelMatches
        }

    fun find(text: String): AccessibilityNodeInfo? = matching(text).firstOrNull()

    fun awaitText(text: String, timeout: Long = UI_TIMEOUT_MS) {
        awaitCondition("UI text '$text'; visible=${texts()}", timeout) { find(text) != null }
    }

    fun click(text: String) = clickMatching("$text; visible=${texts()}") { matching(text) }

    fun scrollTo(text: String, backwards: Boolean = false, scrollClass: String? = null) {
        repeat(MAX_SCROLLS) {
            var visible = false
            var selected: AccessibilityNodeInfo? = null
            awaitCondition("target or scrolling container for $text") {
                val all = nodes()
                visible = all.any { it.isVisibleToUser && hasLabel(it, text) }
                selected = scrollerFor(all, text, scrollClass)
                visible || selected != null
            }
            if (visible) return
            val scrollable = checkNotNull(selected) { "No stable scrolling container for $text" }
            if (scrollByPage(scrollable, backwards)) {
                awaitStableViewport()
                return@repeat
            }
            val bounds = Rect().also(scrollable::getBoundsInScreen)
            val horizontal = scrollable.className.toString().contains("Horizontal")
            val start = if (backwards) SCROLL_END else SCROLL_START
            val end = if (backwards) SCROLL_START else SCROLL_END
            val from =
                if (horizontal)
                    android.graphics.PointF(
                        bounds.left + bounds.width() * start,
                        bounds.exactCenterY(),
                    )
                else
                    android.graphics.PointF(
                        bounds.exactCenterX(),
                        bounds.top + bounds.height() * start,
                    )
            val to =
                if (horizontal)
                    android.graphics.PointF(
                        bounds.left + bounds.width() * end,
                        bounds.exactCenterY(),
                    )
                else
                    android.graphics.PointF(
                        bounds.exactCenterX(),
                        bounds.top + bounds.height() * end,
                    )
            Gestures(automation).move(from, to)
            awaitStableViewport()
        }
        error("Missing after scrolling: $text; visible=${texts()}")
    }

    fun fill(index: Int, value: String, currentText: String? = null) {
        var field: AccessibilityNodeInfo? = null
        var lastDismiss = SystemClock.uptimeMillis()
        awaitCondition("enabled editable field ${currentText ?: index}") {
            field = findEditableField(nodes(), index, currentText)
            if (field == null && SystemClock.uptimeMillis() - lastDismiss >= FILL_RETRY_MS) {
                dismissInputMethod(automation, FILL_RETRY_MS, POLL_MS, ::back)
                lastDismiss = SystemClock.uptimeMillis()
            }
            field != null
        }
        val arguments =
            Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
            }
        checkNotNull(field).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
        var lastAttempt = SystemClock.uptimeMillis()
        awaitCondition("field $index equals supplied text") {
            val applied = nodes().any { it.isEditable && it.text?.toString() == value }
            if (!applied && SystemClock.uptimeMillis() - lastAttempt >= FILL_RETRY_MS) {
                dismissInputMethod(automation, FILL_RETRY_MS, POLL_MS, ::back)
                findEditableField(nodes(), index, currentText)
                    ?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
                lastAttempt = SystemClock.uptimeMillis()
            }
            applied
        }
        dismissInputMethod(automation, FILL_RETRY_MS, POLL_MS, ::back)
    }

    fun bounds(text: String): Rect {
        awaitText(text)
        return Rect().also {
            checkNotNull(find(text)).getBoundsInScreen(it)
            check(!it.isEmpty)
        }
    }

    fun back() {
        check(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
    }

    fun home() {
        check(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME))
    }

    fun texts(): List<String> =
        nodes().mapNotNull { it.text?.toString()?.takeIf(String::isNotEmpty) }
}

private fun scrollByPage(node: AccessibilityNodeInfo, backwards: Boolean): Boolean {
    val action =
        if (backwards) AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD
        else AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD
    return node.performAction(action.id)
}

internal fun clickMatching(description: String, candidates: () -> List<AccessibilityNodeInfo>) {
    awaitCondition("clickable $description") {
        candidates().any {
            nearestClickable(it)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
    }
    SystemClock.sleep(ACTION_SETTLE_MS)
}

internal fun nearestClickable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
    var current = node
    while (!current.isClickable) current = current.parent ?: return null
    return current.takeIf { it.isEnabled && !it.isEditable }
}

private fun scrollingAncestor(
    node: AccessibilityNodeInfo?,
    scrollClass: String?,
): AccessibilityNodeInfo? {
    var at = node?.parent
    while (at != null) {
        val available = at.isScrollable && at.isVisibleToUser && !at.isEditable
        if (available && (scrollClass == null || at.className?.toString() == scrollClass)) return at
        at = at.parent
    }
    return null
}

internal fun hasLabel(node: AccessibilityNodeInfo, text: String): Boolean =
    node.text?.toString() == text || node.contentDescription?.toString() == text

private fun scrollerFor(
    all: List<AccessibilityNodeInfo>,
    text: String,
    scrollClass: String?,
): AccessibilityNodeInfo? =
    scrollingAncestor(all.firstOrNull { hasLabel(it, text) }, scrollClass)
        ?: all.asReversed()
            .filter { it.isScrollable && it.isVisibleToUser && !it.isEditable }
            .filter { scrollClass == null || it.className?.toString() == scrollClass }
            .maxByOrNull { node ->
                val bounds = Rect().also(node::getBoundsInScreen)
                bounds.width() * bounds.height()
            }

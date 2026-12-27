package com.dian.devicecheck

import android.os.SystemClock

/** Uses the actual system picker and the app's persisted grant path. */
internal fun openFixture(
    ui: UiDriver,
    folder: String,
    expectedCanvas: String,
    root: String = "Phosmesh",
): Long {
    ui.openWorkspacePicker()
    ui.click("Show roots")
    ui.click(root)
    ui.click(folder)
    ui.click("USE THIS FOLDER")
    awaitCondition("tree grant dialog") {
        ui.find("ALLOW") != null || ui.find("我的画布") != null || ui.find(expectedCanvas) != null
    }
    val start = SystemClock.elapsedRealtime()
    if (ui.find("ALLOW") != null) ui.click("ALLOW")
    awaitCondition("workspace loaded", LOAD_TIMEOUT_MS) {
        ui.find("我的画布") != null || ui.find(expectedCanvas) != null
    }
    if (ui.find("我的画布") != null) {
        ui.revealCanvas(expectedCanvas)
    } else {
        ui.awaitText(expectedCanvas, LOAD_TIMEOUT_MS)
    }
    return SystemClock.elapsedRealtime() - start
}

private const val LOAD_TIMEOUT_MS = 90000L

/** Canvas UUID order is deliberately unspecified; always search from the start of the list. */
internal fun UiDriver.revealCanvas(title: String) {
    repeat(CANVAS_LIST_SCROLL_LIMIT) {
        val backwards =
            nodes().firstOrNull { node ->
                node.actionList.any {
                    it.id == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                }
            }
        val moved =
            backwards?.performAction(
                android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            )
        if (moved == true) SystemClock.sleep(CANVAS_SCROLL_SETTLE_MS)
    }
    scrollTo(title)
    awaitText(title)
}

private const val CANVAS_LIST_SCROLL_LIMIT = 10
private const val CANVAS_SCROLL_SETTLE_MS = 100L

internal fun UiDriver.workspaceMenu(item: String) {
    click(WORKSPACE_MENU)
    scrollTo(item)
    click(item)
}

internal fun UiDriver.openWorkspacePicker() {
    val label = "打开已有工作区"
    if (find(label) != null) click(label) else workspaceMenu(label)
}

internal fun UiDriver.awaitCanvas(title: String) = awaitText("$CANVAS_MENU_PREFIX$title")

internal fun UiDriver.canvasMenu(item: String) {
    awaitText("画布操作区")
    clickPrefix(CANVAS_MENU_PREFIX)
    val group =
        when (item) {
            "标签云",
            "自动整理",
            "引用已有" -> "画布操作"
            "刷新",
            "备份/恢复",
            "恢复检查" -> "数据维护"
            "触感反馈",
            "触感与标尺音效" -> "外观与体验"
            else -> null
        }
    if (group != null) {
        scrollTo(group)
        click(group)
    }
    scrollTo(item)
    click(item)
}

internal fun UiDriver.returnToCanvasList() {
    awaitText("画布操作区")
    clickPrefix(CANVAS_MENU_PREFIX)
    click("返回全部画布")
    awaitText("我的画布")
}

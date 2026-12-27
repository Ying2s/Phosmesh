package com.dian.devicecheck

import android.graphics.PointF

private const val PAN_FRACTION = 0.35f
private const val PINCH_RADIUS_FRACTION = 0.15f
private const val PINCH_SCALE = 1.5f
private const val CENTER_TOLERANCE = 4

private fun openRelations(ui: UiDriver): android.graphics.Rect {
    ui.click("SharedEdited")
    ui.awaitText("子节点")
    ui.awaitStableViewport()
    val bounds = ui.canvasNodeBounds("SharedEdited")
    ui.scrollTo("更多")
    ui.click("更多")
    ui.click("关系图谱")
    ui.awaitText("中心模块 · SharedEdited")
    return bounds
}

internal fun browseSharedRelations(ui: UiDriver, facts: FixtureFacts, gestures: Gestures) {
    val before = facts.graphSource()
    val bounds = openRelations(ui)
    val peer = "切换中心 · Peer · 其他画布 · DeviceMindmap"
    ui.awaitText(peer)
    ui.awaitStableViewport()
    gestures.capture(facts, "relation-explorer")
    ui.click("当前位置")
    ui.awaitText("当前范围内没有普通关联")
    ui.click("全部关联")
    ui.awaitText(peer)
    ui.click("收到")
    ui.awaitText("当前范围内没有普通关联")
    ui.click("收到")
    ui.click(peer)
    ui.awaitText("中心模块 · Peer")
    awaitCondition("incoming relation shown") { ui.texts().any { "来自 · SharedEdited" in it } }
    ui.click("上一个中心")
    ui.awaitText("中心模块 · SharedEdited")
    ui.click("关闭图谱")
    ui.awaitText("子节点")
    val restored = ui.canvasNodeBounds("SharedEdited")
    check(restored == bounds) { "Editing node moved from $bounds to $restored" }
    check(facts.quiet()) { "Pending transaction after browsing relations" }
    check(facts.graphSource() == before) { "Graph changed while browsing relations" }
    ui.scrollTo("返回", backwards = true)
    ui.click("返回")
}

internal fun locatePeer(ui: UiDriver, facts: FixtureFacts) {
    val before = facts.graphSource()
    ui.click("SharedEdited")
    ui.click("编辑")
    ui.scrollTo("进入子画布")
    ui.click("进入子画布")
    ui.awaitText("› DeviceChild")
    openRelations(ui)
    ui.awaitText("切换中心 · Peer · 其他画布 · DeviceMindmap")
    ui.click("定位")
    ui.awaitText("Peer")
    ui.awaitText("退出命中临时展开")
    ui.awaitText("子节点")
    ui.awaitStableViewport()
    val peer = ui.canvasNodeBounds("Peer")
    val board = ui.bounds("画布操作区")
    check(kotlin.math.abs(board.centerX() - peer.centerX()) <= CENTER_TOLERANCE) {
        "Horizontal centering failed: $peer in $board"
    }
    check(kotlin.math.abs(board.centerY() - peer.centerY()) <= CENTER_TOLERANCE) {
        "Vertical centering failed: $peer in $board"
    }
    check(facts.graphSource() == before && facts.quiet())
}

internal fun focusPeer(ui: UiDriver, facts: FixtureFacts, gestures: Gestures) {
    val before = facts.graphSource()
    // Keep the branch-save banner active so its dismissal can resize the underlying board.
    val bounds = openRelations(ui)
    ui.click("画布聚焦")
    ui.awaitText("聚焦中心 · SharedEdited")
    ui.awaitStableViewport()
    val origin = ui.bounds("聚焦中心 · SharedEdited")
    val board = ui.bounds("关联聚焦画布")
    gestures.capture(facts, "relation-focus")
    locateOffscreenPeer(ui, facts, gestures, board)
    val peer = ui.bounds("画布模块 · Peer")
    gestures.zoom(
        PointF(board.exactCenterX(), board.exactCenterY()),
        board.width() * PINCH_RADIUS_FRACTION,
        PINCH_SCALE,
    )
    ui.awaitStableViewport()
    check(ui.bounds("画布模块 · Peer").width() > peer.width()) { "Pinch did not enlarge Peer" }
    ui.click("回到原位")
    ui.awaitText("聚焦中心 · SharedEdited")
    ui.awaitStableViewport()
    val home = ui.bounds("聚焦中心 · SharedEdited")
    check(home == origin) { "Focus reset moved center from $origin to $home" }
    ui.click("退出聚焦")
    ui.awaitText("子节点")
    ui.awaitStableViewport()
    val restored = ui.canvasNodeBounds("SharedEdited")
    check(restored == bounds) { "Editing node moved from $bounds to $restored" }
    check(facts.quiet()) { "Pending transaction after browsing relations" }
    check(facts.graphSource() == before) { "Graph changed while browsing relations" }
    ui.scrollTo("返回", backwards = true)
    ui.click("返回")
}

private fun locateOffscreenPeer(
    ui: UiDriver,
    facts: FixtureFacts,
    gestures: Gestures,
    board: android.graphics.Rect,
) {
    val distance = board.height() * PAN_FRACTION
    val x = board.exactCenterX()
    val y = board.exactCenterY()
    gestures.move(PointF(x, y - distance), PointF(x, y + distance))
    ui.awaitText("下方关联 · Peer")
    ui.awaitStableViewport()
    gestures.capture(facts, "relation-offscreen")
    ui.click("下方关联 · Peer")
    ui.awaitText("画布模块 · Peer")
    ui.awaitStableViewport()
    val peer = ui.bounds("画布模块 · Peer")
    check(kotlin.math.abs(peer.centerX() - board.centerX()) <= CENTER_TOLERANCE)
    check(kotlin.math.abs(peer.centerY() - board.centerY()) <= CENTER_TOLERANCE)
    check(ui.find("下方关联 · Peer") == null)
}

package com.dian.devicecheck

import android.graphics.PointF

private const val ROUTE_ZOOM = 50
private const val RESTORE_ZOOM = 100
private const val BEND_TO_WIDTH = 0.6f
private const val HOLD_MS = 250L

internal fun checkAutomaticRoute(ui: UiDriver, facts: FixtureFacts, gestures: Gestures) {
    val before = facts.graphSource()
    ui.zoomTo(ROUTE_ZOOM)
    ui.awaitStableViewport()
    val root = ui.canvasNodeBounds("RootShared")
    val branch = ui.canvasNodeBounds("Branch")
    val peer = ui.canvasNodeBounds("Peer")
    gestures.move(
        PointF(peer.exactCenterX(), peer.exactCenterY()),
        PointF(2 * root.exactCenterX() - branch.exactCenterX(), root.exactCenterY()),
        holdBeforeUpMs = HOLD_MS,
    )
    facts.awaitGraph("peer moved to other side of root") { facts.graphSource() != before }
    ui.awaitStableViewport()
    val moved = facts.graphSource()
    val positions = facts.graph().getJSONObject("occurrences").toString()
    ui.scrollTo("连线")
    ui.click("连线")
    ui.click("Peer")
    ui.click("Branch")
    facts.awaitGraph("association crosses the root") {
        it.getJSONObject("relationships").length() == 1
    }
    ui.awaitText("关联起点手柄")
    val linked = facts.graphSource()
    val graph = facts.graph()
    check(graph.getJSONObject("occurrences").toString() == positions)
    check(!graph.has("relationship_curves"))
    ui.click("收起")
    ui.awaitStableViewport()
    check(ui.find("关联起点手柄") == null)
    val a = ui.canvasNodeBounds("Peer")
    val b = ui.canvasNodeBounds("Branch")
    val x = (a.exactCenterX() + b.exactCenterX()) / 2
    val y = (a.exactCenterY() + b.exactCenterY()) / 2 - a.width() * BEND_TO_WIDTH
    gestures.tap(PointF(x, y))
    ui.awaitText("关联起点手柄")
    check(ui.bounds("关联起点手柄").exactCenterY() < a.exactCenterY())
    check(facts.quiet() && facts.graphSource() == linked)
    gestures.capture(facts, "auto-detour")
    for (expected in listOf(moved, before)) {
        ui.scrollTo("撤销")
        ui.click("撤销")
        awaitCondition("undo automatic route fixture") {
            facts.quiet() && facts.graphSource() == expected
        }
    }
    ui.zoomTo(RESTORE_ZOOM)
    ui.awaitStableViewport()
}

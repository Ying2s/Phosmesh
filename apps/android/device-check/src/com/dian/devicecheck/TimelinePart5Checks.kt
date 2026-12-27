package com.dian.devicecheck

import android.graphics.PointF
import android.graphics.Rect
import kotlin.math.abs

private const val PIXEL_TOLERANCE = 6
private const val OVERVIEW_ZOOM_PERCENT = 33
private const val DEFAULT_ZOOM_PERCENT = 100
private const val TRACK_DRAG_DISTANCE = 260f
private const val CHILD_DRAG_X = 70f
private const val CHILD_DRAG_Y = 80f
private const val MIN_TRACK_SEPARATION = 175.0
private const val HORIZ_REVEAL_STEPS = 4
private const val HEADER_SAFE_STEPS = 2
private const val REVEAL_MID_Y = 0.52f
private const val OVERVIEW_PAN_RADIUS = 44f
private const val REVEAL_LEFT_X = 0.18f
private const val REVEAL_RIGHT_X = 0.85f
private const val HEADER_MIN_Y = 0.30f
private const val PAN_RIGHT_EDGE_X = 0.9f
private const val PAN_FROM_Y = 0.55f
private const val PAN_TO_Y = 0.80f

internal class TimelinePart5Checks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val gestures: Gestures,
    private val canvas: String,
    private val eventAId: String,
    private val eventBId: String,
    private val reveal: (String, Boolean) -> Unit,
) {
    fun run() {
        verifyDirectionTogglePreservesClusterVectors()
        verifyChildToolDragAndUndo()
        verifyCollapseExpandKeepsClusterSpacing()
        verifyTrackDragCollisionAndUndo()
    }

    private fun verifyDirectionTogglePreservesClusterVectors() {
        reveal("EventA", true)
        ensureThirdZoomFocused()
        val eventABefore = ui.canvasNodeBounds("EventA")
        val freeBefore = ui.canvasNodeBounds("FreeUndated")
        check(freeBefore.width() == eventABefore.width()) {
            "Before bounds clipped: free=$freeBefore eventA=$eventABefore"
        }
        val dxBefore = freeBefore.left - eventABefore.left
        val dyBefore = freeBefore.top - eventABefore.top

        ui.canvasMenu("轨道与方向")
        ui.click("横向时间线")
        facts.awaitGraph("part5 switched horizontal") {
            it.getJSONObject("canvases").getJSONObject(canvas).getString("direction") ==
                "horizontal"
        }
        ui.click("完成")

        ensureThirdZoomFocused()
        val eventAHoriz = ui.canvasNodeBounds("EventA")
        val freeHoriz = ui.canvasNodeBounds("FreeUndated")
        val eventBHoriz = ui.canvasNodeBounds("EventB")
        val dxHoriz = freeHoriz.left - eventAHoriz.left
        val dyHoriz = freeHoriz.top - eventAHoriz.top
        check(abs(dxHoriz - dxBefore) <= PIXEL_TOLERANCE) {
            "horizontal dx mismatch: $dxHoriz vs $dxBefore ($freeHoriz vs $eventAHoriz)"
        }
        check(abs(dyHoriz - dyBefore) <= PIXEL_TOLERANCE) {
            "horizontal dy mismatch: $dyHoriz vs $dyBefore ($freeHoriz vs $eventAHoriz)"
        }
        check(eventBHoriz.left > eventAHoriz.right) {
            "EventB should sit right of EventA: $eventBHoriz vs $eventAHoriz"
        }

        ui.canvasMenu("轨道与方向")
        ui.click("竖向时间线")
        facts.awaitGraph("part5 switched vertical") {
            it.getJSONObject("canvases").getJSONObject(canvas).getString("direction") == "vertical"
        }
        ui.click("完成")

        ensureThirdZoomFocused()
        val eventAVert = ui.canvasNodeBounds("EventA")
        val freeVert = ui.canvasNodeBounds("FreeUndated")
        val eventBVert = ui.canvasNodeBounds("EventB")
        check(abs((freeVert.left - eventAVert.left) - dxBefore) <= PIXEL_TOLERANCE) {
            "vertical dx mismatch: ${freeVert.left - eventAVert.left} vs $dxBefore"
        }
        check(abs((freeVert.top - eventAVert.top) - dyBefore) <= PIXEL_TOLERANCE) {
            "vertical dy mismatch: ${freeVert.top - eventAVert.top} vs $dyBefore"
        }
        check(eventBVert.top > eventAVert.bottom) {
            "EventB should sit below EventA: $eventBVert vs $eventAVert"
        }
        ui.zoomTo(DEFAULT_ZOOM_PERCENT)
    }

    private fun awaitRadarAfterDetails() {
        ui.awaitText("画布操作区")
        ui.awaitStableViewport()
        awaitCondition("canvas radar or selected event details") {
            ui.find(VIEWPORT_RADAR) != null || ui.find("收起") != null
        }
        if (ui.find("收起") != null) ui.click("收起")
        ui.awaitText(VIEWPORT_RADAR)
    }

    private fun ensureThirdZoomFocused() {
        awaitRadarAfterDetails()
        ui.zoomTo(OVERVIEW_ZOOM_PERCENT)
        ui.returnToViewportOrigin()
        revealCanvasNode("EventA")
        val board = ui.bounds("画布操作区")
        val event = ui.canvasNodeBounds("EventA")
        val dx = board.exactCenterX() - event.exactCenterX()
        val dy = board.exactCenterY() - event.exactCenterY()
        val start = PointF(board.exactCenterX() - dx / 2, board.exactCenterY() - dy / 2)
        gestures.zoom(
            start,
            OVERVIEW_PAN_RADIUS,
            1f,
            endCenter = PointF(start.x + dx, start.y + dy),
        )
    }

    private fun verifyChildToolDragAndUndo() {
        val freeId =
            facts.nodes(canvas).single { it.optString("parent") == eventAId }.getString("id")
        revealCanvasNode("FreeUndated")
        ui.scrollTo("添加子节点")
        ui.click("添加子节点")
        awaitCondition("timeline child tool selected") { ui.toolSelected("添加子节点") }
        val freeRect = ui.canvasNodeBounds("FreeUndated")
        gestures.tap(PointF(freeRect.exactCenterX(), freeRect.exactCenterY()))
        facts.awaitGraph("part5 grandchild added via CHILD tool") {
            facts.nodes(canvas).any { node -> node.optString("parent") == freeId }
        }
        ui.scrollTo("添加子节点")
        ui.click("添加子节点")

        val grandchild = facts.nodes(canvas).single { it.optString("parent") == freeId }
        val grandchildId = grandchild.getString("id")
        val beforeX = grandchild.getDouble("x")
        val beforeY = grandchild.getDouble("y")

        ensureThirdZoomFocused()
        revealCanvasNode("未命名点")
        val grandRect = ui.canvasNodeBounds("未命名点")
        val start = PointF(grandRect.exactCenterX(), grandRect.exactCenterY())
        gestures.move(start, PointF(start.x + CHILD_DRAG_X, start.y + CHILD_DRAG_Y), true)
        facts.awaitGraph("part5 free grandchild dragged") {
            val moved = it.getJSONObject("occurrences").getJSONObject(grandchildId)
            moved.getDouble("x") != beforeX || moved.getDouble("y") != beforeY
        }

        ui.scrollTo("撤销")
        ui.click("撤销")
        facts.awaitGraph("part5 undo grandchild drag") {
            val restored = it.getJSONObject("occurrences").getJSONObject(grandchildId)
            restored.getDouble("x") == beforeX && restored.getDouble("y") == beforeY
        }
        awaitRadarAfterDetails()
        ui.zoomTo(DEFAULT_ZOOM_PERCENT)
    }

    private fun revealCanvasNode(title: String) {
        repeat(HORIZ_REVEAL_STEPS) {
            val visible =
                ui.nodes().any { it.contentDescription?.toString() == title && it.isVisibleToUser }
            if (visible) return
            val screen = gestures.screenshot()
            val y = screen.height * REVEAL_MID_Y
            val left = screen.width * REVEAL_LEFT_X
            val right = screen.width * REVEAL_RIGHT_X
            screen.recycle()
            gestures.move(PointF(left, y), PointF(right, y))
        }
    }

    private fun verifyCollapseExpandKeepsClusterSpacing() {
        reveal("EventA", true)
        ui.click("EventA")
        ui.scrollTo("编辑")
        ui.click("编辑")
        ui.scrollTo("折叠子事件")
        ui.click("折叠子事件")
        facts.awaitGraph("part5 collapsed eventA") {
            it.getJSONObject("occurrences").getJSONObject(eventAId).getBoolean("collapsed")
        }
        ui.click("返回画布")

        ensureThirdZoomFocused()
        val eventACollapsed = ui.canvasNodeBounds("EventA")
        val eventBCollapsed = ui.canvasNodeBounds("EventB")
        val spacingCollapsed = eventBCollapsed.top - eventACollapsed.top
        ui.zoomTo(DEFAULT_ZOOM_PERCENT)

        reveal("EventA", true)
        ui.click("EventA")
        ui.scrollTo("编辑")
        ui.click("编辑")
        ui.scrollTo("展开子事件（2）")
        ui.click("展开子事件（2）")
        facts.awaitGraph("part5 expanded eventA") {
            !it.getJSONObject("occurrences").getJSONObject(eventAId).getBoolean("collapsed")
        }
        ui.click("返回画布")

        ensureThirdZoomFocused()
        val eventAExpanded = ui.canvasNodeBounds("EventA")
        val eventBExpanded = ui.canvasNodeBounds("EventB")
        val freeRect = ui.canvasNodeBounds("FreeUndated")
        val spacingExpanded = eventBExpanded.top - eventAExpanded.top
        check(abs(spacingExpanded - spacingCollapsed) <= PIXEL_TOLERANCE)
        check(!Rect.intersects(freeRect, eventBExpanded))
        ui.zoomTo(DEFAULT_ZOOM_PERCENT)
    }

    private fun verifyTrackDragCollisionAndUndo() {
        reveal("EventA", true)
        val tracksBefore = facts.graph().getJSONObject("tracks")
        val trackIds = tracksBefore.keys().asSequence().toList()
        val firstTrack =
            trackIds.map { tracksBefore.getJSONObject(it) }.minBy { it.getDouble("position") }
        val secondTrack =
            trackIds.map { tracksBefore.getJSONObject(it) }.maxBy { it.getDouble("position") }
        val firstId = firstTrack.getString("id")
        val secondId = secondTrack.getString("id")
        val firstBeforePos = firstTrack.getDouble("position")
        val secondBeforePos = secondTrack.getDouble("position")

        val headerName = "轨道 · ${firstTrack.getString("name")}"
        reveal(headerName, true)
        var headerBounds = ui.canvasNodeBounds(headerName)
        repeat(HEADER_SAFE_STEPS) {
            val screen = gestures.screenshot()
            val minSafeY = screen.height * HEADER_MIN_Y
            val panX = screen.width * PAN_RIGHT_EDGE_X
            val panFromY = screen.height * PAN_FROM_Y
            val panToY = screen.height * PAN_TO_Y
            screen.recycle()
            if (headerBounds.centerY() < minSafeY) {
                gestures.move(PointF(panX, panFromY), PointF(panX, panToY))
                headerBounds = ui.canvasNodeBounds(headerName)
            }
        }
        val start = PointF(headerBounds.exactCenterX(), headerBounds.exactCenterY())
        gestures.move(start, PointF(start.x + TRACK_DRAG_DISTANCE, start.y), true)
        facts.awaitGraph("part5 track drag collision pushes track 2") {
            val tracksNow = it.getJSONObject("tracks")
            val pos1 = tracksNow.getJSONObject(firstId).getDouble("position")
            val pos2 = tracksNow.getJSONObject(secondId).getDouble("position")
            pos1 > firstBeforePos && pos2 > secondBeforePos && pos2 - pos1 >= MIN_TRACK_SEPARATION
        }

        ui.scrollTo("撤销")
        ui.click("撤销")
        facts.awaitGraph("part5 undo track drag") {
            val tracksNow = it.getJSONObject("tracks")
            tracksNow.getJSONObject(firstId).getDouble("position") == firstBeforePos &&
                tracksNow.getJSONObject(secondId).getDouble("position") == secondBeforePos
        }
    }
}

package com.dian.devicecheck

import android.graphics.PointF
import android.os.SystemClock
import org.json.JSONObject

private const val BLANK_X = 980f
private const val BLANK_Y = 1680f
private const val PAN_X = -60f
private const val PAN_Y = -70f
private const val PINCH_RADIUS = 75f
// Travel exceeds the device's density-scaled touch slop before measuring a zoom.
private const val ZOOM_FACTOR = 2f
private const val MIN_SCALE_RATIO = 1.12f
private const val ZOOM_SETTLE_MS = 250L
private const val SAMPLE_STEP = 2
private const val CARD_RED = 139
private const val CARD_GREEN = 184
private const val CARD_BLUE = 168
private const val COLOR_TOLERANCE = 24
private const val DRAG_X = 100f
private const val DRAG_Y = 80f

private const val TIMELINE_LOCK_DRAG_Y = 140f

internal class GeometryChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val gestures: Gestures,
    private val log: ProbeLog,
) {
    fun run(report: JSONObject) {
        ui.click("DeviceMindmap")
        log.check("blank pan changes viewport without durable edits") { pan(report) }
        log.check("two-pointer pinch changes viewport scale only") { zoom(report) }
        log.check(
            "free drag keeps unpinned flag and auto-arrange skips pinned nodes",
            ::dragAndArrange,
        )
        log.check("timeline lock blocks drag while projecting by date and order", ::timelineLock)
    }

    private fun pan(report: JSONObject) {
        val graph = facts.graphSource()
        val before = ui.bounds("RootShared")
        gestures.move(PointF(BLANK_X, BLANK_Y), PointF(BLANK_X + PAN_X, BLANK_Y + PAN_Y))
        awaitCondition("pan reflected in node bounds") {
            ui.bounds("RootShared").left < before.left
        }
        val after = ui.bounds("RootShared")
        check(after.top < before.top)
        check(facts.graphSource() == graph && facts.quiet())
        report.put("pan_dx", after.left - before.left).put("pan_dy", after.top - before.top)
    }

    private fun zoom(report: JSONObject) {
        val graph = facts.graphSource()
        val before = ui.bounds("RootShared")
        val beforePixels = cardWidth()
        gestures.zoom(
            PointF(before.exactCenterX(), before.exactCenterY()),
            PINCH_RADIUS,
            ZOOM_FACTOR,
        )
        SystemClock.sleep(ZOOM_SETTLE_MS)
        val afterPixels = cardWidth()
        report
            .put("accessibility_width_before", before.width())
            .put("accessibility_width_after", ui.bounds("RootShared").width())
        report.put("card_width_before", beforePixels).put("card_width_after", afterPixels)
        report.put("node_scale_ratio", afterPixels.toDouble() / beforePixels)
        check(afterPixels > beforePixels * MIN_SCALE_RATIO) {
            "Rendered card did not scale: $beforePixels -> $afterPixels"
        }
        check(facts.graphSource() == graph && facts.quiet())
    }

    private fun cardWidth(): Int {
        val bounds = ui.canvasNodeBounds("RootShared")
        val bitmap = gestures.screenshot()
        try {
            val minY = bounds.top.coerceIn(0, bitmap.height - 1)
            val maxY = bounds.bottom.coerceIn(0, bitmap.height - 1)
            val minX = bounds.left.coerceIn(0, bitmap.width - 1)
            val maxX = bounds.right.coerceIn(0, bitmap.width - 1)
            var best = 0
            var row = minY
            while (row <= maxY) {
                best = maxOf(best, rowColorSpan(bitmap, row, minX, maxX))
                row += SAMPLE_STEP
            }
            check(best > 0) { "No card color found inside RootShared bounds" }
            return best
        } finally {
            bitmap.recycle()
        }
    }

    private fun rowColorSpan(bitmap: android.graphics.Bitmap, row: Int, minX: Int, maxX: Int): Int {
        var first = -1
        var last = -1
        for (x in minX..maxX) {
            val color = bitmap.getPixel(x, row)
            val match =
                kotlin.math.abs(android.graphics.Color.red(color) - CARD_RED) <= COLOR_TOLERANCE &&
                    kotlin.math.abs(android.graphics.Color.green(color) - CARD_GREEN) <=
                        COLOR_TOLERANCE &&
                    kotlin.math.abs(android.graphics.Color.blue(color) - CARD_BLUE) <=
                        COLOR_TOLERANCE
            if (match) {
                if (first < 0) first = x
                last = x
            }
        }
        return if (first >= 0) last - first + 1 else 0
    }

    private fun dragAndArrange() {
        ui.returnToCanvasList()
        ui.click("DeviceMindmap")
        val canvas = facts.canvas("DeviceMindmap")
        val nodes = facts.nodes(canvas)
        val root = nodes.single { it.getBoolean("pinned") }
        val branch = nodes.single { !it.isNull("parent") }
        val rootId = root.getString("id")
        val branchId = branch.getString("id")
        val rect = ui.canvasNodeBounds("Branch")
        val start = PointF(rect.exactCenterX(), rect.exactCenterY())
        gestures.move(start, PointF(start.x + DRAG_X, start.y + DRAG_Y), true)
        facts.awaitGraph("unlocked branch dragged") {
            val moved = it.getJSONObject("occurrences").getJSONObject(branchId)
            moved.getDouble("x") != branch.getDouble("x") ||
                moved.getDouble("y") != branch.getDouble("y")
        }
        check(
            !facts.graph().getJSONObject("occurrences").getJSONObject(branchId).getBoolean("pinned")
        )
        val arrangedBefore = facts.graphSource()
        ui.canvasMenu("自动整理")
        awaitCondition("auto-arrange completes") { facts.quiet() && ui.find("已完成自动整理") != null }
        val afterArrange = facts.graph().getJSONObject("occurrences")
        check(afterArrange.getJSONObject(rootId).getDouble("x") == root.getDouble("x"))
        check(afterArrange.getJSONObject(rootId).getDouble("y") == root.getDouble("y"))
        check(facts.graphSource() != arrangedBefore)
        ui.scrollTo("撤销")
        ui.click("撤销")
        facts.awaitGraph("undo auto-arrange") { facts.graphSource() == arrangedBefore }
    }

    private fun timelineLock() {
        ui.returnToCanvasList()
        ui.click("DeviceTimeline")
        val canvas = facts.canvas("DeviceTimeline")
        val event = facts.nodes(canvas).single { it.get("order").toString() == "0" }.getString("id")
        ui.click("EventA")
        ui.scrollTo("编辑")
        ui.click("编辑")
        ui.scrollTo("锁定拖动")
        ui.click("锁定拖动")
        facts.awaitGraph("lock timeline drag") {
            it.getJSONObject("occurrences").getJSONObject(event).getBoolean("pinned")
        }
        ui.click("返回画布")
        check(ui.bounds("EventA").bottom < ui.bounds("EventB").top)
        val lockedSource = facts.graphSource()
        val rect = ui.canvasNodeBounds("EventA")
        val from = PointF(rect.exactCenterX(), rect.exactCenterY())
        gestures.move(from, PointF(from.x, from.y + TIMELINE_LOCK_DRAG_Y), true)
        awaitCondition("locked timeline drag feedback") {
            ui.texts().any { it.contains("节点已锁定") }
        }
        check(facts.graphSource() == lockedSource && facts.quiet())
        ui.click("EventA")
        ui.scrollTo("编辑")
        ui.click("编辑")
        ui.scrollTo("解锁拖动")
        ui.click("解锁拖动")
        facts.awaitGraph("unlock timeline drag") {
            !it.getJSONObject("occurrences").getJSONObject(event).getBoolean("pinned")
        }
        ui.click("返回画布")
    }
}

package com.dian.devicecheck

import android.graphics.PointF
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

internal class CanvasGestureChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val gestures: Gestures,
    private val log: ProbeLog,
) {
    private val canvas = facts.canvas("DeviceMindmap")
    private val owner =
        facts
            .nodes(canvas)
            .single { it.getBoolean("pinned") && it.isNull("parent") && it.getDouble("y") == 0.0 }
            .getString("id")
    private val branch = facts.nodes(canvas).single { !it.isNull("parent") }.getString("id")

    fun run(report: JSONObject) {
        ui.revealCanvas("DeviceMindmap")
        ui.click("DeviceMindmap")
        ui.awaitText("RootShared")
        log.check("body tap selects lightweight details without editing or writing") {
            val before = facts.graphSource()
            val point = center("RootShared")
            gestures.move(point, point)
            ui.awaitText("编辑")
            check(ui.nodes().none { it.isEditable })
            check(facts.graphSource() == before && facts.quiet())
        }
        pinches()
        drags(report)
        gestures.capture(facts, "p5-gestures")
        report.put("nodes", facts.nodes(canvas).size)
    }

    private fun pinches() {
        listOf("新建点", "添加子节点", "连线", "删除", "调整大小").forEach { tool ->
            log.check("two fingers cancel single pointer action in $tool") {
                selectTool(tool)
                val before = facts.graphSource()
                gestures.zoom(center("RootShared"), PINCH_RADIUS, PINCH_FACTOR)
                gestures.zoom(center("RootShared"), PINCH_RADIUS, 1 / PINCH_FACTOR)
                check(facts.quiet() && facts.graphSource() == before)
                check(ui.find("删除范围") == null && ui.find("请选择操作对象") == null)
                ui.scrollTo(tool)
                ui.click(tool)
            }
        }
    }

    private fun drags(report: JSONObject) {
        log.check("blank drag pans with create tool and never creates") {
            selectTool("新建点")
            val before = facts.graphSource()
            val area = ui.bounds("画布操作区")
            val start = PointF(area.left + BLANK_INSET, area.bottom - BLANK_INSET)
            gestures.move(start, PointF(start.x + DRAG_TRAVEL, start.y - DRAG_TRAVEL))
            check(facts.graphSource() == before && facts.quiet())
            ui.scrollTo("新建点")
            ui.click("新建点")
        }
        log.check("locked body drag explains unlock and keeps pin and coordinates") {
            val before = facts.graphSource()
            val start = center("RootShared")
            gestures.move(start, PointF(start.x + DRAG_TRAVEL, start.y))
            awaitCondition("locked feedback") { ui.texts().any { it.contains("节点已锁定") } }
            check(facts.graphSource() == before && facts.quiet())
            check(
                facts.graph().getJSONObject("occurrences").getJSONObject(owner).getBoolean("pinned")
            )
        }
        log.check("body drag in delete tool moves once without deleting or changing pin") {
            selectTool("删除")
            val before = facts.graph().getJSONObject("occurrences").getJSONObject(branch)
            val count = facts.nodes(canvas).size
            val start = center("Branch")
            gestures.move(start, PointF(start.x, start.y + DRAG_TRAVEL))
            facts.awaitGraph("unlocked node moved") {
                it.getJSONObject("occurrences").getJSONObject(branch).getDouble("y") !=
                    before.getDouble("y")
            }
            val after = facts.graph().getJSONObject("occurrences").getJSONObject(branch)
            check(!after.getBoolean("pinned") && facts.nodes(canvas).size == count)
            check(ui.find("删除范围") == null)
            ui.scrollTo("删除")
            ui.click("删除")
        }
        log.check("fast drag overshoots smoothly without flashback and settles at target") {
            verifyFastDragOvershoot(report)
        }
        log.check("held-still drag release settles quietly without overshoot") {
            verifyPausedReleaseNoOvershoot(report)
        }
    }

    private fun verifyFastDragOvershoot(report: JSONObject) {
        if (ui.find("收起") != null) ui.click("收起")
        val beforeRect = ui.canvasNodeBounds("Branch")
        val beforeY =
            facts.graph().getJSONObject("occurrences").getJSONObject(branch).getDouble("y")
        val start = PointF(beforeRect.exactCenterX(), beforeRect.exactCenterY())
        gestures.move(
            start,
            PointF(start.x, start.y + FAST_DRAG_TRAVEL),
            stepDelayMs = FAST_STEP_MS,
        )
        val scanBounds =
            android.graphics.Rect(
                beforeRect.left + EDGE_SAMPLE_INSET,
                beforeRect.bottom - SCAN_ABOVE_PX,
                beforeRect.right - EDGE_SAMPLE_INSET,
                beforeRect.bottom + FAST_DRAG_TRAVEL.toInt() + SCAN_BELOW_PX,
            )
        val bottoms = sampleRenderedBottoms(scanBounds, FAST_SCREENSHOT_COUNT)
        facts.awaitGraph("fast drag committed") {
            it.getJSONObject("occurrences").getJSONObject(branch).getDouble("y") > beforeY
        }
        SystemClock.sleep(SETTLE_WAIT_MS)
        val settledRect = ui.canvasNodeBounds("Branch")
        val settledPixelBottom = sampleRenderedBottoms(scanBounds, 1).single().second
        val minBottom = bottoms.minOf { it.second }
        val peakBottom = bottoms.maxOf { it.second }
        report.put(
            "fast_drag_trace",
            JSONObject()
                .put("before_top", beforeRect.top)
                .put("before_bottom", beforeRect.bottom)
                .put("min_bottom", minBottom)
                .put("peak_bottom", peakBottom)
                .put("settled_top", settledRect.top)
                .put("settled_bottom", settledRect.bottom)
                .put("settled_pixel_bottom", settledPixelBottom)
                .put(
                    "samples",
                    JSONArray(bottoms.map { JSONArray().put(it.first).put(it.second) }),
                ),
        )
        check(minBottom >= beforeRect.bottom + NO_FLASHBACK_MARGIN_PX) {
            "Detected flashback during release: before=${beforeRect.bottom}, min=$minBottom"
        }
        check(settledPixelBottom >= 0 && peakBottom >= settledPixelBottom + MIN_OVERSHOOT_PX) {
            "Expected overshoot past target: peak=$peakBottom, settled pixels=$settledPixelBottom"
        }
        val expectedTop = beforeRect.top + FAST_DRAG_TRAVEL.toInt()
        check(kotlin.math.abs(settledRect.top - expectedTop) <= SETTLE_TOLERANCE_PX) {
            "Settled top drifted unexpectedly: expected=$expectedTop, got=${settledRect.top}"
        }
    }

    private fun verifyPausedReleaseNoOvershoot(report: JSONObject) {
        val beforeRect = ui.canvasNodeBounds("Branch")
        val start = PointF(beforeRect.exactCenterX(), beforeRect.exactCenterY())
        gestures.move(
            start,
            PointF(start.x, start.y - PAUSED_DRAG_TRAVEL),
            holdBeforeUpMs = HOLD_BEFORE_UP_MS,
        )
        val scanBounds =
            android.graphics.Rect(
                beforeRect.left + EDGE_SAMPLE_INSET,
                beforeRect.top - PAUSED_DRAG_TRAVEL.toInt(),
                beforeRect.right - EDGE_SAMPLE_INSET,
                beforeRect.bottom,
            )
        val bottoms = sampleRenderedBottoms(scanBounds, PAUSED_SCREENSHOT_COUNT)
        SystemClock.sleep(SETTLE_WAIT_MS)
        val settledRect = ui.canvasNodeBounds("Branch")
        val settledPixelBottom = sampleRenderedBottoms(scanBounds, 1).single().second
        val minBottom = bottoms.minOf { it.second }
        val maxPastUp = settledPixelBottom - minBottom
        report.put(
            "paused_drag_trace",
            JSONObject()
                .put("before_bottom", beforeRect.bottom)
                .put("min_bottom", minBottom)
                .put("settled_pixel_bottom", settledPixelBottom)
                .put("settled_bottom", settledRect.bottom)
                .put("max_past_px", maxPastUp)
                .put(
                    "samples",
                    JSONArray(bottoms.map { JSONArray().put(it.first).put(it.second) }),
                ),
        )
        check(maxPastUp <= MAX_PAUSED_DRIFT_PX) {
            "Paused release drifted too far: min=$minBottom, settledPixel=$settledPixelBottom"
        }
    }

    private fun sampleRenderedBottoms(
        scanBounds: android.graphics.Rect,
        count: Int,
    ): List<Pair<Long, Int>> {
        val origin = SystemClock.uptimeMillis()
        val result = ArrayList<Pair<Long, Int>>(count)
        repeat(count) { index ->
            if (index > 0) SystemClock.sleep(SCREENSHOT_DELAY_MS)
            val bitmap = gestures.screenshot()
            try {
                val xStart = scanBounds.left.coerceIn(0, bitmap.width - 1)
                val xEnd = scanBounds.right.coerceIn(xStart, bitmap.width - 1)
                val yMin = scanBounds.top.coerceIn(0, bitmap.height - 1)
                val yMax = scanBounds.bottom.coerceIn(yMin, bitmap.height - 1)
                val bottom = findLowestCardRow(bitmap, xStart, xEnd, yMin, yMax)
                result.add((SystemClock.uptimeMillis() - origin) to bottom)
            } finally {
                bitmap.recycle()
            }
        }
        return result
    }

    private fun selectTool(label: String) {
        ui.scrollTo(label)
        ui.click(label)
    }

    private fun center(label: String): PointF =
        ui.canvasNodeBounds(label).let { PointF(it.exactCenterX(), it.exactCenterY()) }

    private companion object {
        const val PINCH_RADIUS = 40f
        const val PINCH_FACTOR = 1.1f
        const val BLANK_INSET = 40f
        const val DRAG_TRAVEL = 100f
        const val FAST_DRAG_TRAVEL = 420f
        const val FAST_STEP_MS = 0L
        const val PAUSED_DRAG_TRAVEL = 140f
        const val HOLD_BEFORE_UP_MS = 180L
        const val FAST_SCREENSHOT_COUNT = 5
        const val PAUSED_SCREENSHOT_COUNT = 3
        const val SCREENSHOT_DELAY_MS = 35L
        const val SETTLE_WAIT_MS = 450L
        const val EDGE_SAMPLE_INSET = 28
        const val SCAN_ABOVE_PX = 40
        const val SCAN_BELOW_PX = 140
        const val NO_FLASHBACK_MARGIN_PX = 100
        const val MIN_OVERSHOOT_PX = 10
        const val SETTLE_TOLERANCE_PX = 20
        const val MAX_PAUSED_DRIFT_PX = 10
    }
}

private const val COLOR_STEP_PX = 8
private const val CARD_RED = 139
private const val CARD_GREEN = 184
private const val CARD_BLUE = 168
private const val COLOR_TOLERANCE = 24

internal fun findLowestCardRow(
    bitmap: android.graphics.Bitmap,
    xStart: Int,
    xEnd: Int,
    yMin: Int,
    yMax: Int,
): Int {
    for (y in yMax downTo yMin) {
        var x = xStart
        while (x <= xEnd) {
            val color = bitmap.getPixel(x, y)
            if (isCardColor(color)) return y
            x += COLOR_STEP_PX
        }
    }
    return -1
}

private fun isCardColor(color: Int): Boolean =
    kotlin.math.abs(android.graphics.Color.red(color) - CARD_RED) <= COLOR_TOLERANCE &&
        kotlin.math.abs(android.graphics.Color.green(color) - CARD_GREEN) <= COLOR_TOLERANCE &&
        kotlin.math.abs(android.graphics.Color.blue(color) - CARD_BLUE) <= COLOR_TOLERANCE

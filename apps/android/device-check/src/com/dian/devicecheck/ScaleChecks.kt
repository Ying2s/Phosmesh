package com.dian.devicecheck

import android.app.UiAutomation
import android.graphics.PointF
import android.graphics.RectF
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import java.io.File
import org.json.JSONObject

private const val VISIBLE_NODES = 200
private const val DIARY_YEAR_NODES = 800
private const val DIARY_PAN_COUNT = 3
private const val DIARY_EARLIER_INDEX = 995
private const val MODULES = 10000
private const val MEASURE_MS = 1500L
private const val STOP_SETTLE_MS = 500L
private const val CANVAS_LOAD_TIMEOUT_MS = 90000L
private const val ARRANGE_TIMEOUT_MS = 60000L
private const val NANOS_PER_MILLI = 1000000.0
private const val MILLIS_PER_SECOND = 1000.0
private const val PERCENTILE_95 = 0.95

internal class ScaleChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val automation: UiAutomation,
    private val log: ProbeLog,
) {
    fun run(report: JSONObject, resume: () -> Unit) {
        log.check("10000 modules load through real SAF resources") {
            check(facts.nodes(facts.canvas("DeviceScale200")).size == VISIBLE_NODES)
            check(facts.nodes(facts.canvas("2020 日记")).size == DIARY_YEAR_NODES)
            check(checkNotNull(facts.root.listFiles()).count { it.extension == "md" } == MODULES)
        }
        log.check("800-entry diary year opens and scrolls to earlier cards without writes") {
            diaryYear(report)
            checkpoint(report)
        }
        ui.click("DeviceScale200")
        awaitCanvasCount("DeviceScale200", VISIBLE_NODES)
        log.check("200-node idle CPU and memory baseline stays quiet") {
            foreground(report)
            checkpoint(report)
        }
        log.check("200-node explicit auto-arrange settles with zero overlap") {
            arrange(report)
            checkpoint(report)
        }
        log.check("background preserves graph and returns to same canvas") {
            background(report, resume)
            checkpoint(report)
        }
        log.check("10000-module library search and shared detail") { library(report) }
    }

    private fun awaitCanvasCount(title: String, count: Int) {
        awaitCondition("$title presents $count locations", CANVAS_LOAD_TIMEOUT_MS) {
            ui.find(CANVAS_MENU_PREFIX + title)?.stateDescription?.toString() == "$count 个可见位置"
        }
    }

    private fun diaryYear(report: JSONObject) {
        val before = facts.graphSource()
        ui.revealCanvas("2020 日记")
        val openStart = SystemClock.elapsedRealtime()
        ui.click("2020 日记")
        awaitCanvasCount("2020 日记", DIARY_YEAR_NODES)
        ui.awaitText("Scale00998", CANVAS_LOAD_TIMEOUT_MS)
        report.put("diary_open_ms", SystemClock.elapsedRealtime() - openStart)
        report.put("diary_memory", memory())

        val area = ui.bounds("画布操作区")
        check(area.contains(ui.canvasNodeBounds("轨道时间轴 · 日记")))
        val x = area.right - area.width() / 6f
        val from = PointF(x, area.top + area.height() / 4f)
        val to = PointF(x, area.bottom - area.height() / 4f)
        val gestures = Gestures(automation)
        val panStart = SystemClock.elapsedRealtime()
        repeat(DIARY_PAN_COUNT) { gestures.move(from, to) }
        awaitCondition("earlier diary loaded after panning", CANVAS_LOAD_TIMEOUT_MS) {
            ui.nodes().any {
                val title = it.contentDescription?.toString()
                it.isVisibleToUser &&
                    title?.startsWith("Scale") == true &&
                    (title.removePrefix("Scale").toIntOrNull() ?: Int.MAX_VALUE) <
                        DIARY_EARLIER_INDEX
            }
        }
        report.put("diary_pan_ms", SystemClock.elapsedRealtime() - panStart)
        check(facts.graphSource() == before && facts.quiet())
        ui.returnToCanvasList()
        ui.revealCanvas("DeviceScale200")
    }

    private fun checkpoint(report: JSONObject) {
        File(facts.root, "scale-measurement.json").writeText(report.toString(2))
    }

    private fun memory(): JSONObject {
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        return JSONObject()
            .put("total_pss_kb", info.totalPss)
            .put("native_heap_bytes", Debug.getNativeHeapAllocatedSize())
    }

    private fun foreground(report: JSONObject) {
        val window = checkNotNull(automation.windows.firstOrNull { it.isActive })
        check(automation.clearWindowContentFrameStats(window.id)) { "Frame stats unavailable" }
        val before = facts.graphSource()
        val cpu = Process.getElapsedCpuTime()
        val start = SystemClock.elapsedRealtime()
        SystemClock.sleep(MEASURE_MS)
        report.put("foreground_cpu_ms", Process.getElapsedCpuTime() - cpu)
        report.put("foreground_window_ms", SystemClock.elapsedRealtime() - start)
        report.put("canvas_memory", memory())
        check(facts.graphSource() == before && facts.quiet())
        val stats =
            checkNotNull(automation.getWindowContentFrameStats(window.id)) {
                "Missing frame measurement"
            }
        val presented =
            (0 until stats.frameCount).map(stats::getFramePresentedTimeNano).filter { it > 0 }
        report.put("presented_frames", presented.size)
        if (presented.size > 1) {
            val intervals =
                presented
                    .zipWithNext()
                    .map { (a, b) -> (b - a) / NANOS_PER_MILLI }
                    .filter { it > 0 }
                    .sorted()
            if (intervals.isNotEmpty()) {
                val p95 = intervals[((intervals.size - 1) * PERCENTILE_95).toInt()]
                report.put("frame_interval_p95_ms", p95)
                report.put(
                    "observed_fps",
                    (presented.size - 1) * MILLIS_PER_SECOND /
                        ((presented.last() - presented.first()) / NANOS_PER_MILLI),
                )
            }
        }
        settledForeground(report, window.id)
        check(facts.graphSource() == before && facts.quiet())
    }

    private fun settledForeground(report: JSONObject, windowId: Int) {
        check(automation.clearWindowContentFrameStats(windowId)) { "Frame stats unavailable" }
        val cpu = Process.getElapsedCpuTime()
        val start = SystemClock.elapsedRealtime()
        SystemClock.sleep(MEASURE_MS)
        report.put("settled_foreground_cpu_ms", Process.getElapsedCpuTime() - cpu)
        report.put("settled_foreground_window_ms", SystemClock.elapsedRealtime() - start)
        report.put("settled_canvas_memory", memory())
        val stats = checkNotNull(automation.getWindowContentFrameStats(windowId))
        val presented = (0 until stats.frameCount).count { stats.getFramePresentedTimeNano(it) > 0 }
        report.put("settled_presented_frames", presented)
    }

    private fun arrange(report: JSONObject) {
        val before = facts.graphSource()
        val startCpu = Process.getElapsedCpuTime()
        val startTime = SystemClock.elapsedRealtime()
        ui.canvasMenu("自动整理")
        awaitCondition("scale auto-arrange", ARRANGE_TIMEOUT_MS) {
            facts.quiet() && ui.find("已完成自动整理") != null && facts.graphSource() != before
        }
        report.put("arrange_elapsed_ms", SystemClock.elapsedRealtime() - startTime)
        report.put("arrange_cpu_ms", Process.getElapsedCpuTime() - startCpu)
        val scaleCanvas = facts.canvas("DeviceScale200")
        val nodes = facts.nodes(scaleCanvas)
        check(nodes.size == VISIBLE_NODES)
        verifySeparatedBounds(nodes)
    }

    private fun background(report: JSONObject, resume: () -> Unit) {
        ui.home()
        SystemClock.sleep(STOP_SETTLE_MS)
        val before = facts.graphSource()
        val cpu = Process.getElapsedCpuTime()
        SystemClock.sleep(MEASURE_MS)
        report.put("background_cpu_ms", Process.getElapsedCpuTime() - cpu)
        check(facts.graphSource() == before && facts.quiet())
        resume()
        ui.awaitCanvas("DeviceScale200")
    }

    private fun library(report: JSONObject) {
        ui.canvasMenu("标签云")
        awaitCondition("library opens after the foreground scan", CANVAS_LOAD_TIMEOUT_MS) {
            ui.texts().any { it.startsWith("查看命中 ") }
        }
        ui.clickPrefix("查看命中 ")
        ui.awaitText("标签与正文检索")
        val before = facts.graphSource()
        val cpu = Process.getElapsedCpuTime()
        SystemClock.sleep(MEASURE_MS)
        report.put("hidden_canvas_cpu_ms", Process.getElapsedCpuTime() - cpu)
        check(facts.graphSource() == before && facts.quiet())
        ui.click("当前画布及子画布")
        ui.fill(0, "Scale09999")
        ui.click("应用检索条件")
        ui.awaitText("Scale09999")
        ui.scrollTo("打开正文")
        ui.click("打开正文")
        ui.awaitText(DETAIL_BACK)
        check(ui.texts().any { it.contains("Original body 9999") })
        report.put("library_memory", memory())
        checkpoint(report)
    }
}

private fun verifySeparatedBounds(nodes: List<JSONObject>) {
    val bounds = nodes.map { node ->
        val left = node.getDouble("x").toFloat()
        val top = node.getDouble("y").toFloat()
        val right = left + node.getDouble("width").toFloat()
        val bottom = top + node.getDouble("height").toFloat()
        node.getString("id") to RectF(left, top, right, bottom)
    }
    for ((index, entry) in bounds.withIndex()) {
        val (id, box) = entry
        for (other in index + 1 until bounds.size) {
            val (otherId, otherBox) = bounds[other]
            check(!RectF.intersects(box, otherBox)) { "Arranged nodes overlap: $id and $otherId" }
        }
    }
}

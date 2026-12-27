package com.dian.devicecheck

import android.graphics.PointF
import android.graphics.Rect
import android.os.SystemClock
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

internal class DragReleaseChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val gestures: Gestures,
    private val log: ProbeLog,
) {
    fun run(report: JSONObject) {
        ui.revealCanvas("DeviceMindmap")
        ui.click("DeviceMindmap")
        ui.awaitText("Branch")
        ui.zoomTo(ZOOM)
        for (count in 0..2) {
            log.check("drag release stays at destination with $count selected") {
                if (count > 0) {
                    ui.scrollTo("多选", backwards = true)
                    ui.click("多选")
                    ui.click("Branch")
                    if (count == 2) ui.click("Peer")
                    ui.awaitText("已选 $count 个点")
                }
                ui.awaitStableViewport()
                verifyRelease(count, report)
            }
        }
    }

    private fun verifyRelease(count: Int, report: JSONObject) {
        val before = facts.graphSource()
        val cards = listOf("Branch", "Peer").take(maxOf(1, count)).map(ui::canvasNodeBounds)
        val start = PointF(cards.first().exactCenterX(), cards.first().exactCenterY())
        val trace = JSONArray()
        report.put("release_$count", trace)
        val original = bottoms(cards)
        var held = emptyList<Int>()
        gestures.move(start, PointF(start.x, start.y + TRAVEL), holdBeforeUpMs = HOLD_MS) {
            held = bottoms(cards)
            check(facts.quiet() && facts.graphSource() == before)
        }
        val release = SystemClock.uptimeMillis()
        val samples =
            List(SAMPLES) {
                val frame = bottoms(cards)
                trace.put(
                    JSONArray().put(SystemClock.uptimeMillis() - release).put(JSONArray(frame))
                )
                frame
            }
        facts.awaitGraph("drag writes new coordinates") { facts.graphSource() != before }
        ui.awaitStableViewport()
        val settled = bottoms(cards)
        cards.indices.forEach { index ->
            val values = samples.map { it[index] }
            check(original[index] >= 0 && held[index] - original[index] >= MIN_TRAVEL) {
                "Insufficient drag: before=$original held=$held"
            }
            check(
                abs(held[index] - settled[index]) <= TOLERANCE &&
                    values.all { abs(it - held[index]) <= TOLERANCE }
            ) {
                "Release flashback: before=$original held=$held settled=$settled samples=$trace"
            }
        }
        ui.scrollTo("撤销")
        ui.click("撤销")
        awaitCondition("one undo restores the entire drag") {
            facts.quiet() && facts.graphSource() == before
        }
    }

    private fun bottoms(cards: List<Rect>): List<Int> {
        val bitmap = gestures.screenshot()
        return try {
            cards.map { card ->
                val inset = card.width() / INSET_DIVISOR
                findLowestCardRow(
                    bitmap,
                    card.left + inset,
                    card.right - inset,
                    card.centerY(),
                    minOf(bitmap.height - 1, card.bottom + TRAVEL.toInt() + TOLERANCE),
                )
            }
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val INSET_DIVISOR = 3
        const val ZOOM = 50
        const val TRAVEL = 180f
        const val MIN_TRAVEL = 115
        const val TOLERANCE = 18
        const val SAMPLES = 12
        const val HOLD_MS = 240L
    }
}

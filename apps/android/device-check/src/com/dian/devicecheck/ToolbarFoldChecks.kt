package com.dian.devicecheck

import android.graphics.PointF
import android.graphics.Rect
import kotlin.math.abs

private const val FOLD_HANDLE = "拖动收起至专注工具栏"
private const val FIRST_MINI_TOOL = "新点样式"
private const val LAST_MINI_TOOL = "论文与链接"
private const val APPROACH_X = 6f
private const val APPROACH_Y = 18f
private const val ROTATE_X = 65f
private const val ROTATE_Y = 88f
private const val FOLD_ALIGNMENT_DP = 7f

internal fun verifyToolbarFold(
    ui: UiDriver,
    gestures: Gestures,
    facts: FixtureFacts,
    density: Float,
    log: ProbeLog,
) {
    log.check("toolbar reaches a horizontal sweep and reverses before release") {
        val before = facts.graphSource()
        ui.click("新建点")
        ui.awaitText("点空白新建")
        ui.awaitStableViewport()
        val originalHandle = ui.bounds(FOLD_HANDLE)
        val start = originalHandle.center()
        val approaching = PointF(start.x + APPROACH_X * density, start.y - APPROACH_Y * density)
        val horizontal = PointF(start.x + ROTATE_X * density, start.y - ROTATE_Y * density)
        val oldTool = ui.bounds("连线")
        val tolerance = FOLD_ALIGNMENT_DP * density
        gestures.capture(facts, "toolbar-fold-radar")
        gestures.moveThrough(listOf(start, approaching, horizontal, start)) { index ->
            when (index) {
                0 -> {
                    val oldCurrent = ui.bounds("连线").center()
                    check(abs(oldCurrent.y - oldTool.exactCenterY()) < tolerance)
                    gestures.capture(facts, "toolbar-fold-approach")
                }
                1 -> {
                    val first = ui.bounds(FIRST_MINI_TOOL)
                    val last = ui.bounds(LAST_MINI_TOOL)
                    check(last.exactCenterX() > first.exactCenterX())
                    check(abs(last.exactCenterY() - first.exactCenterY()) < tolerance)
                    ui.awaitText(FOLD_HANDLE)
                    gestures.capture(facts, "toolbar-fold-horizontal-held")
                }
                else -> {
                    val back = ui.bounds(FOLD_HANDLE).center()
                    check(abs(back.x - start.x) < tolerance && abs(back.y - start.y) < tolerance)
                    gestures.capture(facts, "toolbar-fold-reversed-held")
                }
            }
        }
        ui.awaitText(FOLD_HANDLE)
        gestures.move(start, horizontal)
        awaitCondition("releasing after contact commits the compact toolbar") {
            ui.find(FOLD_HANDLE) == null && ui.find(FIRST_MINI_TOOL) != null
        }
        ui.click("新建点")
        ui.awaitText(FOLD_HANDLE)
        ui.click("新建点")
        check(facts.quiet() && facts.graphSource() == before)
    }
}

private fun Rect.center(): PointF = PointF(exactCenterX(), exactCenterY())

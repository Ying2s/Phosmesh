package com.dian.devicecheck

import android.graphics.PointF
import android.graphics.Rect
import java.time.LocalDate
import kotlin.math.abs
import org.json.JSONObject

private const val CENTER_TOLERANCE_PX = 42
private const val PAN_MARGIN_PX = 80f
private const val PAN_DELTA_PX = 160f
private const val REFRESH_TOLERANCE_PX = 6
private const val RETURN_TODAY = "回到今天"
private const val NEXT_INCOMPLETE = "跳到下一个未完成项"
private const val ROTATE_CLOCKWISE = "顺时针旋转快捷菜单"
private const val ROTATE_COUNTERCLOCKWISE = "逆时针旋转快捷菜单"

internal class TimelinePart6Checks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val gestures: Gestures,
    private val canvas: String,
    private val report: JSONObject,
) {
    fun run() {
        clearSelection()
        verifyPerTrackAxesReplaceGlobalRulerAndCycleTodos()
        verifyReturnTodayAndHorizontalTrackAxis()
        verifyManualPanAndRefreshDoesNotPullBack()
        verifyRecordTodayInMultitrackTimeline()
        report.put("ruler_pointer_fixed", true).put("ruler_event_centered", true)
    }

    private fun verifyTodoBadgeCompletesThroughTouch() {
        val badge = ui.bounds("待办未完成")
        val before = facts.nodes(canvas).single { it.optString("schedule") == "todo_incomplete" }
        val id = before.getString("id")
        val note = facts.note(before.getString("module"))
        val source = note.readText()
        gestures.tap(PointF(badge.exactCenterX(), badge.exactCenterY()))
        facts.awaitGraph("touching the incomplete todo badge completes its occurrence") {
            it.getJSONObject("occurrences").getJSONObject(id).optString("schedule") ==
                "todo_complete"
        }
        ui.awaitText("待办已完成")
        check(ui.find("收起") == null && note.readText() == source)
    }

    private fun clearSelection() {
        while (ui.find("收起") != null) {
            ui.click("收起")
        }
    }

    private fun verifyPerTrackAxesReplaceGlobalRulerAndCycleTodos() {
        check(ui.find("时间标尺滚动带") == null && ui.find("时间标尺指针") == null) {
            "Global sliding ruler must be replaced by per-track axes on schema-3 multitrack"
        }
        ui.returnToViewportOrigin()
        ui.canvasNodeBounds("轨道时间轴 · DeviceTimeline")
        ui.click(VIEWPORT_RADAR)
        ui.awaitText("回到原点")
        check(ui.find(RETURN_TODAY) == null && ui.find(NEXT_INCOMPLETE) == null)
        rotateRadar(ROTATE_COUNTERCLOCKWISE)
        ui.awaitText(RETURN_TODAY)
        ui.back()
        awaitCondition("back closes timeline radar menu") {
            ui.find(RETURN_TODAY) == null && ui.find("回到原点") == null
        }
        ui.awaitCanvas("DeviceTimeline")

        timelineRadarAction(NEXT_INCOMPLETE, ROTATE_CLOCKWISE)
        awaitCenteredOnBoard("FreeUndated")
        ui.canvasNodeBounds("日期刻度 · DeviceTimeline · 2026-01-01")
        awaitCondition("appointment badge rendered for FreeUndated jump") {
            ui.texts().any { it.contains("约定未完成") }
        }

        timelineRadarAction(NEXT_INCOMPLETE, ROTATE_CLOCKWISE)
        awaitCenteredOnBoard("TrackTwoFirst")
        awaitCondition("todo badge rendered for TrackTwoFirst jump") {
            ui.texts().any { it.contains("待办未完成") }
        }
        ui.canvasNodeBounds("轨道时间轴 · 轨道二")
        verifyTodoBadgeCompletesThroughTouch()
    }

    private fun verifyReturnTodayAndHorizontalTrackAxis() {
        timelineRadarAction(RETURN_TODAY, ROTATE_COUNTERCLOCKWISE)
        awaitCondition("return-today focuses built-in today marker on track") {
            ui.find("今天刻度 · DeviceTimeline") != null || ui.find("今天刻度 · 轨道二") != null
        }

        ui.canvasMenu("轨道与方向")
        ui.click("横向时间线")
        facts.awaitGraph("part6 horizontal mode") {
            it.getJSONObject("canvases").getJSONObject(canvas).getString("direction") ==
                "horizontal"
        }
        ui.click("完成")
        clearSelection()
        check(ui.find("时间标尺滚动带") == null) {
            "Global sliding ruler must remain hidden in horizontal multitrack mode"
        }
        timelineRadarAction(RETURN_TODAY, ROTATE_COUNTERCLOCKWISE)
        awaitCondition("horizontal per-track axis and today tick rendered") {
            val spine = ui.find("轨道时间轴 · DeviceTimeline")
            val desc = spine?.stateDescription?.toString().orEmpty()
            desc.contains("横向") &&
                (ui.find("今天刻度 · DeviceTimeline") != null || ui.find("今天刻度 · 轨道二") != null)
        }

        ui.canvasMenu("轨道与方向")
        ui.click("竖向时间线")
        facts.awaitGraph("part6 vertical restored") {
            it.getJSONObject("canvases").getJSONObject(canvas).getString("direction") == "vertical"
        }
        ui.click("完成")
    }

    private fun verifyManualPanAndRefreshDoesNotPullBack() {
        timelineRadarAction(NEXT_INCOMPLETE, ROTATE_CLOCKWISE)
        awaitCenteredOnBoard("FreeUndated")
        val before = ui.canvasNodeBounds("FreeUndated")
        val from = PointF(before.exactCenterX(), before.bottom + PAN_MARGIN_PX)
        val to = PointF(from.x - PAN_DELTA_PX, from.y - PAN_DELTA_PX)
        gestures.move(from, to)
        awaitCondition("FreeUndated panned manually") {
            val now = ui.canvasNodeBounds("FreeUndated")
            abs(now.left - before.left) > REFRESH_TOLERANCE_PX ||
                abs(now.top - before.top) > REFRESH_TOLERANCE_PX
        }
        val panned = ui.canvasNodeBounds("FreeUndated")
        ui.canvasMenu("刷新")
        awaitCondition("refresh finishes without pulling viewport back") { facts.quiet() }
        val afterRefresh = ui.canvasNodeBounds("FreeUndated")
        check(abs(afterRefresh.left - panned.left) <= REFRESH_TOLERANCE_PX) {
            "Refresh pulled horizontal pan back: $panned vs $afterRefresh"
        }
        check(abs(afterRefresh.top - panned.top) <= REFRESH_TOLERANCE_PX) {
            "Refresh pulled vertical pan back: $panned vs $afterRefresh"
        }
    }

    private fun verifyRecordTodayInMultitrackTimeline() {
        val beforeIds = facts.nodes(canvas).map { it.getString("id") }.toSet()
        val trackTwoId = trackTwoId()
        val today = LocalDate.now().toString()
        ui.viewportAction("记今天")
        ui.awaitText("记今天 · 选择位置")
        ui.click("轨道二")
        ui.click("记录今天")
        facts.awaitGraph("part6 today recorded on track 2") {
            val single = facts.nodes(canvas).singleOrNull { it.getString("id") !in beforeIds }
            val isTrackTwo = single?.optString("track") == trackTwoId
            val isTodayRoot =
                single?.isNull("parent") == true &&
                    single.optJSONObject("date")?.optString("day") == today
            isTrackTwo && isTodayRoot
        }
        val createdNode = facts.nodes(canvas).single { it.getString("id") !in beforeIds }
        check(createdNode.optString("track") == trackTwoId) {
            "Expected today entry on 轨道二 ($trackTwoId), got ${createdNode.optString("track")}"
        }
        ui.awaitText("编辑")
        ui.awaitText("收起")
        clearSelection()
    }

    private fun timelineRadarAction(item: String, rotation: String) {
        ui.click(VIEWPORT_RADAR)
        rotateRadar(rotation)
        ui.click(item)
    }

    private fun rotateRadar(label: String) {
        awaitCondition("rotate timeline radar: $label") {
            val radar = ui.find(VIEWPORT_RADAR) ?: return@awaitCondition false
            val action = radar.actionList.singleOrNull { it.label?.toString() == label }
            action != null && radar.performAction(action.id)
        }
    }

    private fun awaitCenteredOnBoard(nodeTitle: String) {
        awaitCondition("$nodeTitle centered on board") {
            val board: Rect = ui.canvasNodeBounds("画布操作区")
            val node: Rect = ui.canvasNodeBounds(nodeTitle)
            abs(node.centerX() - board.centerX()) <= CENTER_TOLERANCE_PX &&
                abs(node.centerY() - board.centerY()) <= CENTER_TOLERANCE_PX
        }
    }

    private fun trackTwoId(): String =
        facts
            .graph()
            .getJSONObject("tracks")
            .objects()
            .single { it.getString("canvas") == canvas && it.getString("name") == "轨道二" }
            .getString("id")
}

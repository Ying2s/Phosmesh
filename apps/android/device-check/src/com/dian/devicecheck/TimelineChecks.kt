package com.dian.devicecheck

import android.graphics.PointF
import org.json.JSONObject

private const val MAX_PANS = 4
private const val PAN_X = 0.9f
private const val PAN_TOP = 0.62f
private const val PAN_BOTTOM = 0.88f
private const val EXTRA_DRAG = 60f
private const val INSERTED_NODES = 3
private const val MAX_ORDER = "18446744073709551615"

internal class TimelineChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val log: ProbeLog,
    private val gestures: Gestures,
) {
    private val canvas = facts.canvas("DeviceTimeline")
    private val eventAId =
        facts.nodes(canvas).single { it.get("order").toString() == "0" }.getString("id")
    private val eventBId =
        facts.nodes(canvas).single { it.getString("id") != eventAId }.getString("id")

    fun run(report: JSONObject) {
        ui.click("DeviceTimeline")
        log.check("same-group drag reorders and undo restores") { sameGroupReorder() }
        ui.canvasMenu("时间链")
        log.check("cut auto-chain and insert stays on its side", ::cutAndInsert)
        log.check("ordinary association survives explicit chain restore", ::relationAndRestore)
        log.check("cross-date drag is rejected without mutating graph", ::rejectCrossDateDrag)
        log.check("time picker updates event without dropping u64 order", ::timePickerAndOrder)
        log.check(
            "explicit 1->2->3 migration, multitrack controls, free child promotion, and legacy restore"
        ) {
            TimelineMultitrackChecks(ui, facts, gestures, canvas, eventAId, eventBId, ::reveal)
                .run()
        }
        log.check("Part 6 fixed ruler, damping, todo jump, and today entry") {
            TimelinePart6Checks(ui, facts, gestures, canvas, report).run()
        }
    }

    private fun segments(): Set<String> =
        facts.nodes(canvas).map { it.getString("segment") }.toSet()

    private fun sameGroupReorder() {
        val before = facts.graphSource()
        val aRect = ui.bounds("EventA")
        val bRect = ui.bounds("EventB")
        gestures.move(
            PointF(aRect.exactCenterX(), aRect.exactCenterY()),
            PointF(aRect.exactCenterX(), bRect.bottom.toFloat() + EXTRA_DRAG),
            true,
        )
        facts.awaitGraph("same group reorder") {
            it.getJSONObject("occurrences").getJSONObject(eventAId).get("order").toString() == "1"
        }
        ui.scrollTo("撤销")
        ui.click("撤销")
        facts.awaitGraph("undo reorder") {
            it.getJSONObject("occurrences").getJSONObject(eventAId).get("order").toString() == "0"
        }
        check(facts.graphSource() == before)
    }

    private fun cutAndInsert() {
        check(facts.graphSource().contains(MAX_ORDER))
        ui.click("断开 EventA → EventB")
        awaitCondition("two timeline segments") { facts.quiet() && segments().size == 2 }
        ui.scrollTo("新建点", backwards = true)
        ui.click("新建点")
        if (ui.find("收起") != null) ui.click("收起")
        val area = ui.bounds("画布操作区")
        val blankStart =
            listOf("时间标尺滚动带", "EventA", "EventB")
                .filter { ui.find(it) != null }
                .maxOf { ui.canvasNodeBounds(it).right }
        gestures.tap(PointF((blankStart + area.right) / 2f, area.exactCenterY()))
        ui.awaitText("新事件日期")
        ui.click("确认日期并创建")
        awaitCondition("inserted timeline event created") {
            facts.quiet() &&
                facts.nodes(canvas).size == INSERTED_NODES &&
                ui.texts().none { it.startsWith("正在创建") }
        }
        ui.scrollTo("新建点", backwards = true)
        ui.click("新建点")
        if (ui.find("编辑") == null) {
            reveal("未命名点")
            ui.click("未命名点")
        }
        ui.scrollTo("编辑")
        ui.click("编辑")
        ui.awaitText(DETAIL_BACK)
        ui.fill(0, "Inserted")
        awaitCondition("inserted timeline event title saved") {
            val inserted =
                facts.nodes(canvas).single { it.getString("id") !in setOf(eventAId, eventBId) }
            facts.quiet() &&
                facts.note(inserted.getString("module")).readText().contains("Inserted")
        }
        ui.dismissOptionalNotice()
        ui.click("返回画布")
        reveal("Inserted")
        val nodes = facts.nodes(canvas)
        val eventA = nodes.single { it.getString("id") == eventAId }
        val eventB = nodes.single { it.getString("id") == eventBId }
        val inserted = nodes.single { it.getString("id") !in setOf(eventAId, eventBId) }
        check(inserted.getString("segment") == eventB.getString("segment"))
        check(inserted.getString("segment") != eventA.getString("segment"))
        check(segments().size == 2)
    }

    private fun reveal(text: String, down: Boolean = false) {
        repeat(MAX_PANS) {
            if (ui.find(text) != null) return
            val screen = gestures.screenshot()
            val x = screen.width * PAN_X
            val bottom = screen.height * PAN_BOTTOM
            val top = screen.height * PAN_TOP
            screen.recycle()
            val from = if (down) top else bottom
            val to = if (down) bottom else top
            gestures.move(PointF(x, from), PointF(x, to))
        }
        ui.awaitText(text)
    }

    private fun relationAndRestore() {
        reveal("EventA", down = true)
        ui.click("EventA")
        ui.scrollTo("编辑")
        ui.click("编辑")
        ui.scrollTo("建立普通关联")
        ui.click("建立普通关联")
        ui.click("EventB")
        facts.awaitGraph("timeline ordinary relation") {
            it.getJSONObject("relationships").length() == 1
        }
        ui.click("返回画布")
        if (ui.find("恢复连接 EventA → EventB") == null) {
            ui.canvasMenu("时间链")
        }
        ui.scrollTo("恢复连接 EventA → EventB")
        ui.click("恢复连接 EventA → EventB")
        awaitCondition("restored segment") { facts.quiet() && segments().size == 1 }
        check(facts.graph().getJSONObject("relationships").length() == 1)
        while (ui.find("收起") != null) {
            ui.click("收起")
        }
    }

    private fun rejectCrossDateDrag() {
        reveal("Inserted")
        val before = facts.graphSource()
        val bRect = ui.bounds("EventB")
        val iRect = ui.bounds("Inserted")
        gestures.move(
            PointF(bRect.exactCenterX(), bRect.exactCenterY()),
            PointF(bRect.exactCenterX(), iRect.bottom.toFloat() + EXTRA_DRAG),
            true,
        )
        awaitCondition("cross-date timeline drag rejected") {
            ui.texts().any { it.contains("同一日期时间组") }
        }
        check(facts.graphSource() == before && facts.quiet())
        ui.dismissOptionalNotice()
    }

    private fun timePickerAndOrder() {
        val moduleSource =
            facts
                .note(
                    facts
                        .nodes(canvas)
                        .single { it.getString("id") == eventBId }
                        .getString("module")
                )
                .readText()
        reveal("EventB", down = true)
        ui.click("EventB")
        ui.scrollTo("编辑")
        ui.click("编辑")
        ui.scrollTo("修改日期与顺序")
        ui.click("修改日期与顺序")
        ui.click(ui.texts().single { it.startsWith("时间 ·") })
        ui.click("选择时间")
        ui.click("保存并重排")
        facts.awaitGraph("changed event time") {
            !it.getJSONObject("occurrences")
                .getJSONObject(eventBId)
                .getJSONObject("date")
                .isNull("time")
        }
        check(
            facts
                .note(
                    facts
                        .nodes(canvas)
                        .single { it.getString("id") == eventBId }
                        .getString("module")
                )
                .readText() == moduleSource
        )
        ui.click("返回画布")
    }
}

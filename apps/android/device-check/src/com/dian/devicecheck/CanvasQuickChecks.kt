package com.dian.devicecheck

import android.graphics.PointF
import org.json.JSONObject

internal class CanvasQuickChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val gestures: Gestures,
    private val log: ProbeLog,
) {
    private val canvas = facts.canvas("DeviceQuick")
    private val main = facts.canvas("DeviceMindmap")
    private val root =
        facts
            .nodes(main)
            .single { it.getBoolean("pinned") && it.getDouble("y") == 0.0 }
            .getString("id")

    fun run(report: JSONObject) {
        create()
        child()
        link()
        ambiguity()
        deletion()
        timeline()
        report.put("quick_nodes", facts.nodes(canvas).size)
        gestures.capture(facts, "p5-tools")
        CanvasLineChecks(ui, facts, gestures, log).run()
    }

    private fun create() {
        ui.revealCanvas("DeviceQuick")
        ui.click("DeviceQuick")
        ui.awaitText("画布操作区")
        ui.scrollTo("新建点")
        ui.click("新建点")
        log.check("continuous blank taps create three distinct blank modules") {
            val area = ui.bounds("画布操作区")
            val y = area.exactCenterY()
            listOf(
                    PointF(-CREATE_OFFSET, -CREATE_OFFSET),
                    PointF(CREATE_OFFSET, -CREATE_OFFSET),
                    PointF(0f, CREATE_OFFSET),
                )
                .forEach { offset ->
                    val point = PointF(area.exactCenterX() + offset.x, y + offset.y)
                    gestures.tap(point)
                }
            facts.awaitGraph("three queued point transactions") {
                facts.nodes(canvas).size == CREATED_POINTS
            }
            awaitCondition("creation queue drained") { ui.texts().none { it.startsWith("正在创建") } }
            val nodes = facts.nodes(canvas)
            check(ui.bounds("画布操作区") == area) {
                "Saving must not move the continuous-create target"
            }
            check(nodes.map { it.getString("module") }.distinct().size == CREATED_POINTS)
            nodes.forEach { check(!facts.note(it.getString("module")).readText().contains("未命名点")) }
            check(ui.toolSelected("新建点"))
        }
        ui.scrollTo("新建点")
        ui.click("新建点")
        ui.returnToCanvasList()
    }

    private fun child() {
        ui.revealCanvas("DeviceMindmap")
        ui.click("DeviceMindmap")
        ui.awaitText("画布操作区")
        ui.awaitText("RootShared")
        log.check("automatic detour follows the visible stroke without storing controls") {
            checkAutomaticRoute(ui, facts, gestures)
        }
        log.check("child creation inherits color and shape and tool stays active") {
            val originalIds = facts.nodes(main).map { it.getString("id") }.toSet()
            val before = originalIds.size
            ui.scrollTo("添加子节点")
            ui.click("添加子节点")
            ui.click("RootShared")
            facts.awaitGraph("one child attached") { facts.nodes(main).size == before + 1 }
            val child = facts.nodes(main).single { it.getString("id") !in originalIds }
            check(child.getString("parent") == root && child.getDouble("width") == MEDIUM_SIZE)
            check(child.getString("shape") == "circle")
            val module = child.getString("module")
            check(facts.note(module).readText().contains("#8bb8a8", ignoreCase = true))
            check(ui.toolSelected("添加子节点"))
            ui.scrollTo("添加子节点")
            ui.click("添加子节点")
        }
    }

    private fun link() {
        ui.returnToCanvasList()
        ui.revealCanvas("DeviceMindmap")
        ui.click("DeviceMindmap")
        ui.awaitText("画布操作区")
        ui.awaitText("RootShared")
        ui.scrollTo("连线")
        ui.click("连线")
        log.check("same start cancels without a self edge") {
            val before = facts.graphSource()
            ui.click("RootShared")
            ui.awaitText("点终点")
            ui.click("RootShared")
            awaitCondition("self-link clears the end-point prompt") { ui.find("点终点") == null }
            check(facts.graphSource() == before && facts.quiet())
        }
        log.check("two taps create direction and duplicate selects existing line") {
            ui.click("RootShared")
            ui.click("Branch")
            facts.awaitGraph("directed association") {
                it.getJSONObject("relationships").length() == 1
            }
            awaitCondition("link save acknowledged") { ui.texts().any { it.contains("连线已保存") } }
            val before = facts.graphSource()
            ui.click("RootShared")
            ui.click("Branch")
            awaitCondition("duplicate feedback") { ui.texts().any { it.contains("已有同向连线") } }
            check(facts.graphSource() == before)
        }
        log.check("cancel or reconnect a selected association and undo", ::reconnectLink)
        log.check(
            "reverse a selected association and undo without changing identity",
            ::reverseLink,
        )
        log.check("reverse direction is a separate ordinary association") {
            ui.click("Branch")
            ui.click("RootShared")
            facts.awaitGraph("reverse association") {
                it.getJSONObject("relationships").length() == 2
            }
            awaitCondition("reverse save acknowledged") { ui.texts().any { it.contains("连线已保存") } }
            check(ui.toolSelected("连线"))
        }
        log.check("back cancels unfinished link before exiting the tool") {
            ui.click("RootShared")
            ui.awaitText("点终点")
            ui.back()
            awaitCondition("start cleared") { ui.find("点终点") == null }
            check(ui.toolSelected("连线"))
            ui.back()
            awaitCondition("tool cleared") { !ui.toolSelected("连线") }
        }
    }

    private fun reconnectLink() {
        val before = facts.graphSource()
        val original = facts.graph().getJSONObject("relationships").objects().single()
        val id = original.getString("id")
        ui.click("更多")
        ui.click("更换起点")
        ui.awaitText("确认换接")
        ui.click("取消")
        check(facts.graphSource() == before)
        ui.click("更多")
        ui.click("更换终点")
        ui.awaitText("确认换接")
        ui.click("Peer")
        ui.click("确认换接")
        facts.awaitGraph("same association now ends at Peer") {
            val edge = it.getJSONObject("relationships").getJSONObject(id)
            edge.getString("from") == original.getString("from") &&
                edge.getString("to") == "00000000-0000-4000-8000-000000000003"
        }
        ui.scrollTo("撤销")
        ui.click("撤销")
        awaitCondition("one undo restores endpoints") {
            facts.quiet() && facts.graphSource() == before
        }
        ui.scrollTo("连线", backwards = true)
        ui.click("连线")
        ui.awaitText("关联")
        ui.click("RootShared")
        ui.click("Branch")
        ui.awaitText("反转方向")
    }

    private fun reverseLink() {
        val before = facts.graphSource()
        val original = facts.graph().getJSONObject("relationships").objects().single()
        val id = original.getString("id")
        ui.click("反转方向")
        facts.awaitGraph("same association points in the opposite direction") {
            val edge = it.getJSONObject("relationships").getJSONObject(id)
            edge.getString("from") == original.getString("to") &&
                edge.getString("to") == original.getString("from")
        }
        check(ui.toolSelected("连线"))
        ui.scrollTo("撤销")
        ui.click("撤销")
        awaitCondition("one undo restores direction") {
            facts.quiet() && facts.graphSource() == before
        }
        ui.scrollTo("连线", backwards = true)
        ui.click("连线")
        ui.awaitText("关联")
    }

    private fun ambiguity() {
        log.check(
            "overlapping directed and parent lines require candidate choice without writing"
        ) {
            val before = facts.graphSource()
            ui.awaitStableViewport()
            if (ui.find("收起") != null) ui.click("收起")
            ui.zoomTo(OVERLAP_ZOOM)
            ui.awaitStableViewport()
            val rootBounds = ui.canvasNodeBounds("RootShared")
            check(ui.canvasNodeBounds("Branch").left > rootBounds.right)
            val point = PointF(rootBounds.right + 1f, rootBounds.exactCenterY())
            gestures.tap(point)
            ui.awaitText("请选择操作对象")
            val candidates = ui.texts().map { it.substringAfter(" · ") }
            check("父子关系 · RootShared → Branch" in candidates)
            check("关联线 · RootShared → Branch" in candidates)
            check("关联线 · Branch → RootShared" in candidates)
            gestures.capture(facts, "p5-candidates")
            check(facts.graphSource() == before && facts.quiet())
            ui.click("取消")
            check(facts.graphSource() == before)
            gestures.tap(point)
            ui.awaitText("请选择操作对象")
            ui.click(ui.texts().single { it.endsWith("关联线 · RootShared → Branch") })
            ui.click("反转方向")
            ui.awaitText("已有反向关联，原连线保持不变")
            ui.click("编辑曲线")
            ui.awaitText("曲线")
            check(ui.toolSelected("连线"))
            check(facts.graphSource() == before && facts.quiet())
            ui.click("连线")
            ui.zoomTo(NORMAL_ZOOM)
            ui.awaitStableViewport()
        }
    }

    private fun deletion() {
        log.check("delete scope cancellation preserves owned subcanvas and exact graph") {
            ui.scrollTo("删除")
            ui.click("删除")
            val before = facts.graphSource()
            ui.click("RootShared")
            ui.awaitText("删除范围")
            ui.click("取消")
            check(facts.graphSource() == before && facts.quiet())
            check(facts.graph().getJSONObject("canvases").has(facts.canvas("DeviceChild")))
        }
        ui.scrollTo("删除")
        ui.click("删除")
        ui.returnToCanvasList()
    }

    private fun timeline() {
        ui.revealCanvas("DeviceQuickTime")
        ui.click("DeviceQuickTime")
        ui.awaitText("画布操作区")
        ui.scrollTo("新建点")
        ui.click("新建点")
        log.check("timeline requires explicit calendar choice then reuses its date") {
            val before = facts.graphSource()
            val area = ui.bounds("画布操作区")
            val point = PointF(area.exactCenterX(), area.exactCenterY())
            gestures.move(point, point)
            ui.awaitText("新事件日期")
            check(facts.graphSource() == before && facts.quiet())
            ui.click("确认日期并创建")
            facts.awaitGraph("dated point created") {
                facts.nodes(facts.canvas("DeviceQuickTime")).size == 1
            }
            awaitCondition("point acknowledged") {
                ui.texts().none { it.startsWith("正在创建") } && ui.find("未命名点")?.isEnabled == true
            }
            val event = facts.nodes(facts.canvas("DeviceQuickTime")).single().getJSONObject("date")
            check(
                event.getString("day") == java.time.LocalDate.now().toString() &&
                    event.isNull("time")
            )
            check(ui.toolSelected("新建点"))
            repeatTimeline(event.getString("day"))
        }
    }

    private fun repeatTimeline(day: String) {
        val area = ui.bounds("画布操作区")
        val ruler = ui.canvasNodeBounds("时间标尺滚动带")
        val event = ui.canvasNodeBounds("未命名点")
        val blankStart = maxOf(ruler.right, event.right)
        check(blankStart < area.right) {
            "No blank canvas strip beyond ruler $ruler and event $event"
        }
        gestures.tap(PointF((blankStart + area.right) / 2f, area.exactCenterY()))
        facts.awaitGraph("next event reuses the selected day") {
            facts.nodes(facts.canvas("DeviceQuickTime")).size == 2
        }
        check(ui.find("新事件日期") == null)
        check(
            facts.nodes(facts.canvas("DeviceQuickTime")).all {
                val event = it.getJSONObject("date")
                event.getString("day") == day && event.isNull("time")
            }
        )
    }

    private companion object {
        const val OVERLAP_ZOOM = 33
        const val NORMAL_ZOOM = 100
        const val CREATED_POINTS = 3
        const val MEDIUM_SIZE = 160.0
        const val CREATE_OFFSET = 180f
    }
}

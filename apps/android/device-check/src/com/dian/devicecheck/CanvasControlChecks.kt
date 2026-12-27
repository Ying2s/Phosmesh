package com.dian.devicecheck

import android.app.UiAutomation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.PointF
import java.io.File
import org.json.JSONObject

private const val SORT_TRAVEL = 64f
private const val CANVAS_IDLE_MS = 500L

internal class CanvasControlChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val log: ProbeLog,
    private val gestures: Gestures,
    private val context: Context,
    private val automation: UiAutomation,
) {
    private val canvas = facts.canvas("DeviceMindmap")
    private val child = facts.canvas("DeviceChild")
    private val owner =
        facts.graph().getJSONObject("canvases").getJSONObject(child).getString("owner")
    private val branch = facts.nodes(canvas).single { !it.isNull("parent") }.getString("id")
    private val module =
        facts.graph().getJSONObject("occurrences").getJSONObject(owner).getString("module")

    private val shapes = CanvasShapeChecks(ui, facts, gestures, context)

    fun run(phase: String, report: JSONObject) {
        ui.click("DeviceMindmap")
        awaitCondition("canvas scene is ready for interaction") {
            ui.find("RootShared")?.isEnabled == true && ui.find(WORKSPACE_MENU) == null
        }
        automation.waitForIdle(CANVAS_IDLE_MS, UI_TIMEOUT_MS)
        if (phase == "canvas-reopen") {
            log.check(
                "toolbar order persists across process/workspace while tool activation resets",
                ::verifyReopen,
            )
            log.check("landscape toolbar preserves configuration and compact canvas", ::landscape)
            log.check(
                "external graph observation preserves the view until explicit refresh",
                ::externalGraph,
            )
            return
        }
        verifyToolbarFold(ui, gestures, facts, context.resources.displayMetrics.density, log)
        log.check(
            "compact canvas and lightweight selection leave sources and graph unchanged",
            ::selection,
        )
        log.check(
            "color preview cancel is read only and one confirmation is one reversible write",
            ::color,
        )
        log.check("explicit geometry migration preserves anchors and original content", ::upgrade)
        log.check(
            "shape resize handles preserve center and pin and undo/redo use transactions",
            shapes::resize,
        )
        log.check("resize edge follows the pointer after canvas zoom", shapes::zoomedResize)
        log.check(
            "shape presets and independent dimensions retain read-only preview",
            shapes::presets,
        )
        log.check(
            "transparent corners miss while the circle center selects without an editor",
            shapes::hit,
        )
        log.check(
            "single-point preview cancel is read only and committed removal keeps children",
            ::pointRemoval,
        )
        BoxRecycleChecks(ui, facts, gestures, log).run()
        log.check("date/time use pickers and cancelling a new event creates nothing", ::pickers)
        log.check("tool library and long-press sorting persist independent lists", ::sortTools)
        QuickEditCardChecks(ui, facts, gestures, context, log, module, owner).run()
        report.put("graph_schema", facts.graph().getInt("schema"))
    }

    private fun selection() {
        val before = facts.graphSource()
        val source = facts.note(module).readText()
        check(ui.find(WORKSPACE_MENU) == null) { "Compact canvas did not replace the home header" }
        ui.click("RootShared")
        ui.awaitText("编辑")
        check(ui.find(DETAIL_BACK) == null)
        check(
            facts.graphSource() == before &&
                facts.note(module).readText() == source &&
                facts.quiet()
        )
    }

    private fun color() {
        val source = facts.note(module).readText()
        ui.click("颜色")
        ui.click("高级色值输入")
        ui.fill(0, "#102030")
        check(facts.note(module).readText() == source && facts.quiet())
        ui.click("取消")
        check(facts.note(module).readText() == source)
        ui.click("颜色")
        ui.click("高级色值输入")
        ui.fill(0, "#102030")
        ui.click("提交颜色")
        awaitCondition("confirmed module color") {
            facts.quiet() && facts.note(module).readText().contains("#102030")
        }
        ui.scrollTo("撤销")
        ui.click("撤销")
        awaitCondition("undo changes only module color") {
            facts.quiet() && facts.note(module).readText() == source
        }
        ui.click("RootShared")
        gestures.capture(facts, "canvas-portrait")
    }

    private fun landscape() {
        ui.returnToCanvasList()
        ui.click("DeviceMindmap")
        ui.awaitText("RootShared")
        try {
            check(automation.setRotation(UiAutomation.ROTATION_FREEZE_90))
            awaitCondition("landscape canvas") {
                val bounds = android.graphics.Rect()
                automation.rootInActiveWindow?.getBoundsInScreen(bounds)
                val configured =
                    context.resources.configuration.orientation ==
                        android.content.res.Configuration.ORIENTATION_LANDSCAPE
                val canvasReady = ui.find("RootShared") != null && ui.find(WORKSPACE_MENU) == null
                bounds.width() > bounds.height() && configured && canvasReady
            }
            ui.scrollTo("浏览移动")
            check(!ui.toolSelected("浏览移动"))
            check(ui.find("展开或收起工具栏") == null)
            automation.waitForIdle(CANVAS_IDLE_MS, UI_TIMEOUT_MS)
            check(ui.texts().none { it.startsWith("数据校验 ·") }) {
                "Observer reply was not decoded"
            }
            gestures.capture(facts, "canvas-landscape")
        } finally {
            check(automation.setRotation(UiAutomation.ROTATION_FREEZE_0))
            check(automation.setRotation(UiAutomation.ROTATION_UNFREEZE))
        }
    }

    private fun externalGraph() {
        val source = facts.note(module).readText()
        val original = facts.graphSource()
        val title = "\"title\":\"DeviceMindmap\""
        check(original.split(title).size == 2)
        // Preserve unsigned ordering keys; JSONObject would round u64::MAX through Double.
        val external = original.replace(title, "\"title\":\"ObservedCanvas\"")
        File(facts.root, ".dian/graph.json").writeText(external)
        ui.home()
        awaitCondition("application is backgrounded") {
            ui.find(CANVAS_MENU_PREFIX + "DeviceMindmap") == null
        }
        context.startActivity(
            Intent(Intent.ACTION_MAIN)
                .setComponent(ComponentName("com.dian.app", "com.dian.app.MainActivity"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        ui.awaitText("检测到外部图谱变化，当前画面和未保存修改已保留。请刷新画布后再操作。")
        check(ui.find(CANVAS_MENU_PREFIX + "DeviceMindmap") != null)
        check(facts.graphSource() == external && facts.note(module).readText() == source)
        ui.canvasMenu("刷新")
        ui.awaitCanvas("ObservedCanvas")
        check(facts.graphSource() == external && facts.quiet())
        check(ui.texts().none { it.startsWith("数据校验 ·") })
    }

    private fun upgrade() {
        val source = facts.graphSource()
        val before = facts.graph().getJSONObject("occurrences")
        ui.scrollTo("新建点", backwards = true)
        ui.click("新建点")
        ui.click("新点样式")
        ui.awaitText("启用形状与尺寸")
        check(ui.find("圆形") == null && ui.find("96") == null)
        ui.click("启用形状与尺寸")
        ui.awaitText("升级节点几何")
        gestures.capture(facts, "p5-legacy-styles")
        ui.click("取消")
        check(facts.graphSource() == source && facts.quiet())
        ui.click("启用形状与尺寸")
        ui.awaitText("升级节点几何")
        ui.click("确认升级")
        facts.awaitGraph("schema2 migration") { it.getInt("schema") == 2 }
        if (ui.find("完成") != null) ui.click("完成")
        ui.scrollTo("新建点", backwards = true)
        ui.click("新建点")
        val after = facts.graph().getJSONObject("occurrences")
        before.keys().forEach { id ->
            check(after.getJSONObject(id).getDouble("x") == before.getJSONObject(id).getDouble("x"))
            check(after.getJSONObject(id).getDouble("y") == before.getJSONObject(id).getDouble("y"))
            check(after.getJSONObject(id).getString("shape") == "circle")
        }
    }

    private fun pointRemoval() {
        gestures.capture(facts, "canvas-resized")
        val before = facts.graphSource()
        val source = facts.note(module).readText()
        ui.click("RootShared")
        ui.click("删除…")
        ui.click("只删这个点")
        ui.awaitText("范围：只删此点及自有子画布；普通孩子保留")
        check(facts.graphSource() == before && facts.quiet())
        ui.click("取消，返回")
        check(facts.graphSource() == before)
        ui.click("删除…")
        ui.click("只删这个点")
        ui.click("确认移入回收站")
        facts.awaitGraph("point removed and child retained") {
            !it.getJSONObject("occurrences").has(owner)
        }
        val graph = facts.graph()
        check(graph.getJSONObject("occurrences").getJSONObject(branch).isNull("parent"))
        check(!graph.getJSONObject("canvases").has(child))
        check(facts.note(module).readText() == source)
        ui.dismissOptionalNotice()
        ui.awaitText("画布操作区")
        ui.awaitCanvas("DeviceMindmap")
        check(ui.find("我的画布") == null && ui.find("RootShared") == null)
        ui.scrollTo("撤销")
        ui.click("撤销")
        facts.awaitGraph("undo restores point, owned canvas and child attachment") {
            it.getJSONObject("occurrences").getJSONObject(branch).getString("parent") == owner
        }
        check(facts.graphSource() == before && facts.note(module).readText() == source)
    }

    private fun pickers() {
        ui.returnToCanvasList()
        ui.click("DeviceTimeline")
        ui.awaitText("画布操作区")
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
        val before = facts.graphSource()
        ui.click(ui.texts().single { it.startsWith("日期 ·") })
        ui.click("选择日期")
        ui.click(ui.texts().single { it.startsWith("时间 ·") })
        ui.click("选择时间")
        check(ui.texts().any { it == "时间 · 12:00" })
        ui.click("取消")
        ui.scrollTo("新建点", backwards = true)
        ui.click("新建点")
        check(facts.graphSource() == before && facts.quiet())
        check(ui.find("添加子节点") == null)
        ui.returnToCanvasList()
        ui.click("DeviceMindmap")
        ui.awaitText("画布操作区")
    }

    private fun sortTools() {
        ui.scrollTo("添加工具")
        ui.click("添加工具")
        if (ui.find("移出 · 浏览移动") != null) ui.click("移出 · 浏览移动")
        ui.click("添加 · 浏览移动")
        ui.click("完成")
        ui.scrollTo("浏览移动")
        val rect = ui.bounds("浏览移动")
        val start = PointF(rect.exactCenterX(), rect.exactCenterY())
        gestures.move(
            start,
            PointF(start.x - SORT_TRAVEL * context.resources.displayMetrics.density, start.y),
            true,
        )
        val prefs = context.getSharedPreferences("canvas_tools", Context.MODE_PRIVATE)
        awaitCondition("browse moved before resize") {
            val tools = prefs.getString("mindmap", "").orEmpty().split(',')
            tools.indexOf("BROWSE") in 0 until tools.indexOf("RESIZE")
        }
        check(prefs.getString("timeline", null) == null)
        check(!ui.toolSelected("浏览移动"))
    }

    private fun verifyReopen() {
        ui.scrollTo("浏览移动")
        check(!ui.toolSelected("浏览移动"))
        val tools =
            context
                .getSharedPreferences("canvas_tools", Context.MODE_PRIVATE)
                .getString("mindmap", "")
                .orEmpty()
                .split(',')
        check(tools.indexOf("BROWSE") in 0 until tools.indexOf("RESIZE"))
        ui.returnToCanvasList()
        ui.click("DeviceTimeline")
        check(ui.find("添加子节点") == null)
    }
}

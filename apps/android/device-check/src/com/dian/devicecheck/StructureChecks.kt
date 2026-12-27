package com.dian.devicecheck

import android.graphics.PointF

internal class StructureChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val gestures: Gestures,
    private val log: ProbeLog,
) {
    private val canvas = facts.canvas("DeviceMindmap")
    private val child = facts.canvas("DeviceChild")
    private val owner =
        facts.graph().getJSONObject("canvases").getJSONObject(child).getString("owner")
    private val module =
        facts.graph().getJSONObject("occurrences").getJSONObject(owner).getString("module")

    fun run() {
        ui.click("DeviceMindmap")
        log.check(
            "inline branch arrow toggles once and restores the original placement",
            ::branchArrow,
        )
        log.check("node actions respect selection and cancel without writes") {
            nodeToolbar(ui, facts)
        }
        log.check("reference preview at original zoom") { originalPreview(ui, gestures, facts) }
        log.check("pin selected positions and undo together") { batchPins(ui, facts, canvas) }
        log.check("group references share modules and undo together", ::groupReference)
        log.check("collapse and hidden descendant count", ::collapse)
        log.check("cycle rejected without graph replacement", ::rejectCycle)
        log.check("ordinary association", ::relation)
        log.check("shared source editing and child navigation", ::sharedEdit)
        log.check("hidden child entrance remains accessible from details", ::hideEntrance)
        log.check("independent child for another occurrence of the same module", ::independentChild)
        log.check("reference existing unclassified module", ::reference)
        log.check("add branch stays in current canvas", ::addBranch)
        log.check("focus pans to a real offscreen relation and restores the editing viewport") {
            focusPeer(ui, facts, gestures)
        }
        log.check("relationship graph locates the exact neighbor") { locatePeer(ui, facts) }
    }

    private fun branchArrow() {
        ui.awaitText("Branch")
        ui.awaitStableViewport()
        val original = facts.graphSource()
        val originalBranch = ui.canvasNodeBounds("Branch")
        check(ui.find("收起分支 · Branch") == null && ui.find("展开分支 · Branch") == null)
        val collapse = ui.clickableBounds("收起分支 · RootShared")
        gestures.tap(PointF(collapse.exactCenterX(), collapse.exactCenterY()))
        facts.awaitGraph("branch arrow collapsed once") {
            it.getJSONObject("occurrences").getJSONObject(owner).getBoolean("collapsed")
        }
        ui.awaitText("展开分支 · RootShared")
        check(ui.find("Branch") == null)

        val clipped = originalBranch.right >= ui.bounds("画布操作区").right
        val collapsed = facts.graphSource()
        ui.click("展开分支 · RootShared")
        if (clipped) {
            ui.awaitText("再点展开")
            check(facts.graphSource() == collapsed && facts.quiet())
            check(ui.find("Branch") == null)
            ui.back()
            awaitCondition("back dismisses the ghost without expanding") {
                ui.find("再点展开") == null && ui.find("展开分支 · RootShared") != null
            }
            check(facts.graphSource() == collapsed && facts.quiet())
            ui.click("展开分支 · RootShared")
            ui.awaitText("再点展开")
            check(facts.graphSource() == collapsed && facts.quiet())
            ui.click("展开分支 · RootShared")
        }
        facts.awaitGraph("accessibility branch arrow expanded") {
            !it.getJSONObject("occurrences").getJSONObject(owner).getBoolean("collapsed")
        }
        awaitCondition("branch returned to the same screen position") {
            ui.find("收起分支 · RootShared") != null &&
                ui.find("Branch") != null &&
                ui.canvasNodeBounds("Branch") == originalBranch
        }
        check(facts.graphSource() == original && facts.quiet())
    }

    private fun groupReference() {
        val before = facts.graphSource()
        val originals =
            facts.nodes(canvas).associate { it.getString("id") to it.getString("module") }
        val branchModule =
            facts.nodes(canvas).single { it.optString("parent") == owner }.getString("module")
        ui.zoomTo(REFERENCE_ZOOM)
        ui.awaitStableViewport()
        ui.scrollTo("多选")
        ui.click("多选")
        ui.click("RootShared")
        ui.click("Branch")
        ui.awaitText("已选 2 个点")
        val board = ui.bounds("画布操作区")
        val point = PointF(board.exactCenterX(), board.top + board.height() * REFERENCE_HEIGHT)
        ui.click("引用")
        ui.click("引用到当前导图 · DeviceMindmap")
        ui.awaitText("取消引用")
        ui.awaitStableViewport()
        gestures.tap(point)
        ui.awaitText("引用 2 个点")
        ui.click("取消引用")
        ui.awaitText("已选 2 个点")
        check(facts.graphSource() == before && facts.quiet())
        ui.click("引用")
        ui.click("引用到当前导图 · DeviceMindmap")
        ui.awaitText("取消引用")
        ui.awaitStableViewport()
        gestures.tap(point)
        ui.awaitText("引用 2 个点")
        ui.click("确认引用")
        facts.awaitGraph("two new placements") { graph ->
            graph.getJSONObject("occurrences").length() ==
                org.json.JSONObject(before).getJSONObject("occurrences").length() + 2
        }
        val added = facts.nodes(canvas).filter { it.getString("id") !in originals }
        check(
            added.size == 2 &&
                added.map { it.getString("module") }.toSet() == setOf(module, branchModule)
        )
        ui.scrollTo("撤销")
        ui.click("撤销")
        awaitCondition("one undo restores the original graph") {
            facts.quiet() && facts.graphSource() == before
        }
        ui.awaitText("RootShared")
        ui.zoomTo(ORIGINAL_ZOOM)
        ui.awaitStableViewport()
    }

    private fun collapse() {
        ui.click("RootShared")
        ui.click("编辑")
        ui.scrollTo("折叠分支")
        ui.click("折叠分支")
        facts.awaitGraph("collapsed flag") {
            it.getJSONObject("occurrences").getJSONObject(owner).getBoolean("collapsed")
        }
        ui.click("返回画布")
        ui.awaitText("隐藏 1 个后代")
        check(ui.find("Branch") == null)
        ui.click("RootShared")
        ui.click("编辑")
        ui.scrollTo("展开分支（1）")
        ui.click("展开分支（1）")
        facts.awaitGraph("expanded flag") {
            !it.getJSONObject("occurrences").getJSONObject(owner).getBoolean("collapsed")
        }
        ui.click("返回画布")
        ui.awaitText("Branch")
    }

    private fun rejectCycle() {
        val before = facts.graphSource()
        ui.click("RootShared")
        ui.click("编辑")
        ui.scrollTo("调整父节点")
        ui.click("调整父节点")
        ui.click("Branch")
        awaitCondition("cycle error") {
            ui.texts().any { it.contains("cycle", true) || it.contains("环") }
        }
        check(facts.graphSource() == before && facts.quiet())
        ui.click("知道了")
    }

    private fun relation() {
        ui.scrollTo("建立普通关联")
        ui.click("建立普通关联")
        ui.click("Peer")
        facts.awaitGraph("ordinary link") { it.getJSONObject("relationships").length() == 1 }
        check(facts.nodes(canvas).single { it.getString("id") == owner }.isNull("parent"))
    }

    private fun sharedEdit() {
        ui.click("返回画布")
        ui.click("RootShared")
        ui.click("编辑")
        ui.awaitText(DETAIL_BACK)
        ui.fill(0, "SharedEdited")
        ui.fill(1, "SharedEditedBody")
        awaitCondition("shared Markdown saved") {
            facts.quiet() && facts.note(module).readText().endsWith("SharedEditedBody")
        }
        ui.dismissOptionalNotice()
        ui.scrollTo("进入子画布")
        ui.click("进入子画布")
        ui.awaitText("SharedEdited")
        check(facts.nodes(child).single().getString("module") == module)
        log.check("relationship graph follows a shared module across canvases without writing") {
            browseSharedRelations(ui, facts, gestures)
        }
        ui.click("› DeviceMindmap")
    }

    private fun hideEntrance() {
        ui.click("SharedEdited")
        ui.click("编辑")
        ui.scrollTo("隐藏子画布入口")
        ui.click("隐藏子画布入口")
        facts.awaitGraph("hidden entrance") {
            it.getJSONObject("occurrences").getJSONObject(owner).getBoolean("hide_subcanvas")
        }
        ui.click("返回画布")
        ui.awaitText("SharedEdited")
        check(ui.find("进入子画布 ›") == null)
        ui.click("SharedEdited")
        ui.click("编辑")
        ui.scrollTo("进入子画布")
        ui.click("进入子画布")
        ui.awaitText("› DeviceChild")
    }

    private fun independentChild() {
        val occurrence = facts.nodes(child).single().getString("id")
        ui.click("SharedEdited")
        ui.click("编辑")
        ui.scrollTo("创建独立子画布")
        ui.click("创建独立子画布")
        ui.fill(0, "SecondChild")
        ui.click("创建")
        ui.awaitCanvas("SecondChild")
        val canvases = facts.graph().getJSONObject("canvases")
        check(canvases.getJSONObject(child).getString("owner") == owner)
        check(canvases.getJSONObject(facts.canvas("SecondChild")).getString("owner") == occurrence)
    }

    private fun reference() {
        ui.canvasMenu("引用已有")
        ui.fill(0, "LibraryOnly")
        ui.click("LibraryOnly")
        ui.click("引用")
        ui.awaitText("LibraryOnly")
        check(facts.nodes(facts.canvas("SecondChild")).size == 1)
        check(facts.root.listFiles()?.count { it.extension == "md" } == INITIAL_MODULES)
    }

    private fun addBranch() {
        ui.click("› DeviceMindmap")
        ui.click("SharedEdited")
        ui.click("编辑")
        ui.scrollTo("添加分支")
        ui.click("添加分支")
        ui.fill(0, "AddedBranch")
        ui.fill(1, "AddedBranchBody")
        ui.click("保存并添加")
        ui.awaitText("AddedBranch")
        facts.awaitGraph("new branch parent") { graph ->
            graph.getJSONObject("occurrences").objects().count {
                !it.isNull("parent") && it.getString("parent") == owner
            } == 2
        }
        check(facts.nodes(canvas).size == FINAL_MINDMAP_NODES)
    }

    private companion object {
        const val INITIAL_MODULES = 6
        const val FINAL_MINDMAP_NODES = 4
    }
}

private const val REFERENCE_HEIGHT = 0.73f
private const val REFERENCE_ZOOM = 50
private const val ORIGINAL_HEIGHT = 0.15f
private const val CLEAR_HEIGHT = 0.18f
private const val CLEAR_WIDTH = 0.81f
private const val ORIGINAL_ZOOM = 100

private fun originalPreview(ui: UiDriver, gestures: Gestures, facts: FixtureFacts) {
    val before = facts.graphSource()
    ui.zoomTo(ORIGINAL_ZOOM)
    ui.scrollTo("多选")
    ui.click("多选")
    ui.click("RootShared")
    ui.click("Branch")
    ui.awaitText("已选 2 个点")
    ui.click("引用")
    ui.click("引用到当前导图 · DeviceMindmap")
    ui.awaitText("取消引用")
    ui.awaitStableViewport()
    val area = ui.bounds("画布操作区")
    gestures.tap(PointF(area.exactCenterX(), area.top + area.height() * ORIGINAL_HEIGHT))
    ui.awaitText("间距不足或越界，请换位置")
    check(facts.graphSource() == before && facts.quiet())
    gestures.tap(
        PointF(area.left + area.width() * CLEAR_WIDTH, area.top + area.height() * CLEAR_HEIGHT)
    )
    ui.awaitText("引用 2 个点")
    ui.click("取消引用")
    ui.awaitText("已选 2 个点")
    check(facts.graphSource() == before && facts.quiet())
    ui.click("取消")
}

private fun batchPins(ui: UiDriver, facts: FixtureFacts, canvas: String) {
    val before = facts.graphSource()
    val targets =
        facts.nodes(canvas).filterNot { it.getBoolean("pinned") }.map { it.getString("id") }
    check(targets.size == 2)
    ui.scrollTo("多选")
    ui.click("多选")
    ui.click("Branch")
    ui.click("Peer")
    ui.awaitText("已选 2 个点")
    ui.scrollTo("更多")
    ui.click("更多")
    ui.click("固定 2 个点")
    facts.awaitGraph("both positions pinned") { graph ->
        val nodes = graph.getJSONObject("occurrences")
        targets.all { nodes.getJSONObject(it).getBoolean("pinned") }
    }
    ui.scrollTo("撤销")
    ui.click("撤销")
    awaitCondition("undo restores both positions") {
        facts.quiet() && facts.graphSource() == before
    }
    ui.awaitText("RootShared")
}

private fun nodeToolbar(ui: UiDriver, facts: FixtureFacts) {
    val before = facts.graphSource()
    ui.click("RootShared")
    ui.awaitText("子节点")
    ui.click("调整")
    ui.awaitText("升级节点几何")
    ui.click("取消")
    check(facts.graphSource() == before && facts.quiet())
    ui.click("子节点")
    ui.awaitText("添加分支")
    ui.click("取消")
    ui.scrollTo("更多")
    ui.click("更多")
    ui.awaitText("建立普通关联")
    ui.click("引用为子节点")
    ui.awaitText("引用已有模块")
    ui.click("取消")
    ui.scrollTo("返回", backwards = true)
    ui.click("返回")
    awaitCondition("node actions dismissed") { ui.find("子节点") == null && ui.find("收起") == null }
    check(facts.graphSource() == before && facts.quiet())
}

package com.dian.devicecheck

import java.io.File
import org.json.JSONObject

/** Active UI operations, not pre-staged fixture recovery. All files belong to this fixture. */
internal class RecycleActionChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val log: ProbeLog,
) {
    private val original = facts.graph()
    private val mindmap = facts.canvas("DeviceMindmap")
    private val child = facts.canvas("DeviceChild")
    private val owner = original.getJSONObject("canvases").getJSONObject(child).getString("owner")
    private val module =
        original.getJSONObject("occurrences").getJSONObject(owner).getString("module")
    private val branch = facts.nodes(mindmap).single { !it.isNull("parent") }.getString("id")
    private val branchModule =
        original.getJSONObject("occurrences").getJSONObject(branch).getString("module")
    private val rootSource = facts.note(module).readText()
    private val branchSource = facts.note(branchModule).readText()

    fun run(folder: String) {
        log.check("system tree grant loads active recycle fixture") {
            openFixture(ui, folder, "DeviceMindmap")
        }
        log.check("removal impact preview and cancel perform no durable writes", ::cancelPreview)
        log.check("local removal keeps shared Markdown and other occurrences", ::localRemoval)
        log.check("explicit destination restores a branch to another canvas", ::moveRestoration)
        log.check("global removal archives target content and owned subcanvas", ::globalRemoval)
        log.check(
            "global restoration accepts a new Markdown path and retains history",
            ::globalRestoration,
        )
    }

    private fun cancelPreview() {
        val before = facts.graphSource()
        ui.click("DeviceMindmap")
        ui.click("RootShared")
        ui.click("编辑")
        ui.scrollTo("全局移除模块…")
        ui.click("全局移除模块…")
        ui.awaitText("确认移除影响")
        ui.awaitText("范围：全局模块及所有引用分支")
        check(facts.graphSource() == before && facts.quiet())
        check(!File(facts.root, ".dian/trash-index.json").exists())
        ui.click("取消，返回")
        ui.click("返回画布")
    }

    private fun localRemoval() {
        ui.scrollTo("删除")
        ui.click("删除")
        awaitCondition("delete tool selected") { ui.toolSelected("删除") }
        ui.click("Branch")
        ui.awaitText("范围：全局模块及所有引用分支")
        check(facts.note(branchModule).readText() == branchSource && facts.quiet())
        ui.click("仅移除此处，保留正文")
        ui.awaitText("已移入回收站")
        facts.awaitGraph("branch removed") { !it.getJSONObject("occurrences").has(branch) }
        check(facts.note(branchModule).readText() == branchSource)
        check(facts.note(module).readText() == rootSource)
        check(facts.graph().getJSONObject("occurrences").length() == INITIAL_NODES - 1)
        ui.dismissOptionalNotice()
        ui.awaitText("画布操作区")
        ui.awaitCanvas("DeviceMindmap")
        check(ui.find("我的画布") == null && ui.find("Branch") == null)
        awaitCondition("delete tool retained after local removal") { ui.toolSelected("删除") }
    }

    private fun moveRestoration() {
        ui.canvasMenu("回收站")
        ui.click("选择恢复位置")
        ui.click("移至 DeviceChild 根部")
        ui.click("查看恢复影响")
        ui.awaitText("确认恢复影响")
        ui.click("确认恢复")
        ui.awaitText("已从回收站恢复")
        facts.awaitGraph("branch restored in selected canvas") {
            val node = it.getJSONObject("occurrences").getJSONObject(branch)
            node.getString("canvas") == child && node.isNull("parent")
        }
        check(facts.note(branchModule).readText() == branchSource)
        ui.dismissOptionalNotice()
        ui.awaitText("画布操作区")
        ui.awaitCanvas("DeviceMindmap")
        check(ui.find("我的画布") == null)
        awaitCondition("delete tool retained after branch restoration") { ui.toolSelected("删除") }
        ui.scrollTo("删除")
        ui.click("删除")
        awaitCondition("delete tool cleared") { !ui.toolSelected("删除") }
    }

    private fun globalRemoval() {
        ui.click("RootShared")
        ui.click("进入子画布")
        ui.awaitText("› DeviceChild")
        ui.click("RootShared")
        ui.click("编辑")
        ui.scrollTo("全局移除模块…")
        ui.click("全局移除模块…")
        ui.click("确认移入回收站")
        ui.awaitText("已移入回收站")
        facts.awaitGraph("global target and owned canvas removed") {
            !it.getJSONObject("canvases").has(child) &&
                it.getJSONObject("occurrences").objects().none { node ->
                    node.getString("module") == module
                }
        }
        check(!facts.note(module).exists())
        check(facts.note(branchModule).readText() == branchSource)
        ui.dismissOptionalNotice()
        ui.awaitText("画布操作区")
        ui.awaitCanvas("DeviceMindmap")
        check(
            ui.find("› DeviceChild") == null &&
                ui.find("RootShared") == null &&
                ui.find("我的画布") == null
        )
    }

    private fun globalRestoration() {
        ui.canvasMenu("回收站")
        ui.scrollTo("选择恢复位置")
        ui.click("选择恢复位置")
        ui.fill(0, RESTORED_PATH)
        ui.click("查看恢复影响")
        ui.awaitText("恢复正文至：$RESTORED_PATH")
        ui.click("确认恢复")
        ui.awaitText("已从回收站恢复")
        facts.awaitGraph("global graph restored") {
            it.getJSONObject("occurrences").length() == INITIAL_NODES
        }
        check(File(facts.root, RESTORED_PATH).readText() == rootSource)
        check(!facts.note(module).exists())
        check(facts.note(branchModule).readText() == branchSource)
        ui.dismissOptionalNotice()
        ui.awaitText("画布操作区")
        ui.awaitCanvas("DeviceMindmap")
        ui.awaitText("RootShared")
        check(ui.find("我的画布") == null)
        val items =
            JSONObject(File(facts.root, ".dian/trash-index.json").readText()).getJSONArray("items")
        check(items.length() == 2)
        repeat(items.length()) { index ->
            val item = items.getJSONObject(index)
            check(item.getJSONObject("status").getString("kind") == "restored")
            check(File(facts.root, ".dian/trash/${item.getString("operation")}.json").isFile)
        }
    }

    private companion object {
        const val INITIAL_NODES = 6
        const val RESTORED_PATH = "restored/shared.md"
    }
}

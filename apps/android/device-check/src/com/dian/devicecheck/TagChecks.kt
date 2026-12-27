package com.dian.devicecheck

import android.app.UiAutomation
import android.graphics.Color
import android.graphics.Rect
import org.json.JSONObject

internal class TagChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val automation: UiAutomation,
    private val log: ProbeLog,
) {
    private val originalGraph = facts.graphSource()

    fun run(folder: String) {
        log.check("system picker opens checked hidden tag fixture") {
            openFixture(ui, folder, "DeviceMindmap")
            ui.click("DeviceMindmap")
            check(ui.find("Branch") == null)
        }
        log.check("scoped cloud counts shared modules once and retains missing targets", ::cloud)
        log.check("multiple tag colors draw above the unchanged module fill", ::colors)
        log.check(
            "paragraph search temporarily reveals a hidden branch without graph writes",
            ::locate,
        )
        log.check("global union search opens unreferenced Markdown by identity", ::unreferenced)
        log.check("tag creation attachment and explicit stable markers preserve body", ::editTags)
    }

    private fun cloud() {
        ui.canvasMenu("标签云")
        ui.awaitText("AlphaDevice · 2")
        ui.awaitText("BetaDevice · 2")
        ui.click("AlphaDevice · 2")
        ui.click("BetaDevice · 2")
        ui.scrollTo("查看命中 4")
        ui.awaitText("查看命中 4")
        ui.scrollTo("1 处段落标签目标丢失，结果保留诊断，不会自动迁移。")
        ui.awaitText("1 处段落标签目标丢失，结果保留诊断，不会自动迁移。")
        ui.scrollTo("收起词云", backwards = true)
        ui.click("收起词云")
    }

    private fun colors() {
        val region = ui.clickableBounds("RootShared")
        awaitCondition("two colored outlines and original module fill") {
            val image = checkNotNull(automation.takeScreenshot())
            try {
                val counts = mutableMapOf<Int, Int>()
                val clipped = Rect(region)
                check(clipped.intersect(0, 0, image.width, image.height))
                for (y in clipped.top until clipped.bottom) {
                    for (x in clipped.left until clipped.right) {
                        val color = image.getPixel(x, y)
                        counts[color] = (counts[color] ?: 0) + 1
                    }
                }
                listOf("#cf334b", "#355ed8", "#8bb8a8").all {
                    (counts[Color.parseColor(it)] ?: 0) > MIN_COLOR_PIXELS
                }
            } finally {
                image.recycle()
            }
        }
        check(facts.graphSource() == originalGraph)
    }

    private fun locate() {
        ui.canvasMenu("标签云")
        ui.fill(0, "Branch needle")
        ui.click("应用检索条件")
        ui.scrollTo("查看命中 1")
        ui.click("查看命中 1")
        ui.scrollTo("定位到画布")
        ui.awaitText("编辑正文")
        ui.click("定位到画布")
        ui.awaitText("Branch")
        ui.awaitText("来自检索结果")
        ui.awaitText("已临时展开命中位置")
        check(ui.find(DETAIL_BACK) == null)
        ui.click("返回检索结果")
        ui.awaitText("标签与正文检索")
        ui.scrollTo("编辑正文")
        ui.click("编辑正文")
        ui.awaitText("标签目标：已选择段落")
        check(facts.graphSource() == originalGraph && facts.quiet())
        ui.click("返回画布")
        ui.awaitText("Branch")
        ui.click("退出命中临时展开")
        awaitCondition("persistent collapsed state restored") { ui.find("Branch") == null }
        check(facts.graphSource() == originalGraph)
    }

    private fun unreferenced() {
        if (ui.find("收起词云") != null) ui.click("收起词云")
        ui.canvasMenu("标签云")
        ui.fill(0, "LibraryOnly")
        ui.click("当前画布及子画布")
        ui.click("交集")
        ui.click("应用检索条件")
        ui.scrollTo("查看命中 1")
        ui.click("查看命中 1")
        ui.awaitText("未放置到画布")
        ui.scrollTo("打开正文")
        ui.click("打开正文")
        ui.awaitText(DETAIL_BACK)
        check(facts.graphSource() == originalGraph)
    }

    private fun editTags() {
        val file =
            checkNotNull(facts.root.listFiles()).single {
                it.extension == "md" && it.readText().contains("title: LibraryOnly")
            }
        val original = file.readText()
        ui.scrollTo("标签与段落 · 1 个模块标签")
        ui.click("标签与段落 · 1 个模块标签")
        ui.scrollTo("新建标签…")
        ui.click("新建标签…")
        ui.fill(0, "GammaDevice")
        ui.click("标签颜色")
        ui.click("高级色值输入")
        ui.fill(0, "#337755")
        ui.click("提交颜色")
        ui.click("保存标签")
        facts.awaitGraph("tag definition committed") {
            it.getJSONObject("tags").objects().any { tag ->
                tag.getString("title") == "GammaDevice"
            }
        }
        val tag =
            facts
                .graph()
                .getJSONObject("tags")
                .objects()
                .single {
                    it.getString("title") == "GammaDevice"
                }
                .getString("id")
        ui.scrollTo("GammaDevice")
        ui.click("GammaDevice")
        awaitCondition("new module tag persisted") {
            facts.quiet() && file.readText().contains(tag)
        }
        check(file.readText().substringAfter("\n---\n") == original.substringAfter("\n---\n"))
        ui.dismissOptionalNotice()
        ui.scrollTo("为正文段落建立稳定标记")
        ui.click("为正文段落建立稳定标记")
        awaitCondition("explicit block marker persisted") {
            facts.quiet() && file.readText().contains("<!-- dian:block:")
        }
        val body = file.readText().substringAfter("\n---\n")
        check(
            body.lines().filterNot { it.startsWith("<!-- dian:block:") }.joinToString("\n") ==
                original.substringAfter("\n---\n")
        )
        val before = JSONObject(originalGraph).getJSONObject("occurrences")
        check(facts.graph().getJSONObject("occurrences").toString() == before.toString())
    }

    private companion object {
        const val MIN_COLOR_PIXELS = 20
    }
}

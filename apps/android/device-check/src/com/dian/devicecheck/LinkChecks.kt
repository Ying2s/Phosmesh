package com.dian.devicecheck

import android.content.ClipboardManager
import android.content.Context

internal class LinkChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val context: Context,
    private val log: ProbeLog,
) {
    private val graph = facts.graphSource()
    private val owner =
        facts
            .graph()
            .getJSONObject("canvases")
            .getJSONObject(facts.canvas("DeviceChild"))
            .getString("owner")
    private val module =
        facts.graph().getJSONObject("occurrences").getJSONObject(owner).getString("module")
    private val source = facts.note(module).readText()

    fun run(folder: String) {
        log.check("system picker opens internal Markdown reference fixture") {
            openFixture(ui, folder, "DeviceMindmap")
        }
        log.check("checked module Markdown reference copies without a content write") {
            openRoot()
            ui.scrollTo("复制模块Markdown链接")
            ui.click("复制模块Markdown链接")
            check(clipboard().contains("phosmesh://module/$module"))
            check(facts.note(module).readText() == source)
        }
        log.check("internal module link opens an unreferenced module by identity", ::library)
        log.check("internal paragraph link locates and copies its stable target", ::paragraph)
        log.check("missing and malformed link targets retain the original document", ::missing)
        log.check(
            "Markdown headings lists tasks and links save without changing graph facts",
            ::edit,
        )
    }

    private fun openRoot() {
        ui.click("DeviceMindmap")
        ui.click("RootShared")
        ui.click("编辑")
    }

    private fun links() {
        ui.scrollTo("文中链接 · 5")
        ui.click("文中链接 · 5")
    }

    private fun library() {
        links()
        ui.scrollTo("打开链接 · Go Library")
        ui.click("打开链接 · Go Library")
        ui.awaitText(DETAIL_BACK)
        check(ui.texts().any { it.contains("Original body 5") })
        ui.click("返回画布")
        openRoot()
    }

    private fun paragraph() {
        links()
        ui.scrollTo("打开链接 · Go Paragraph")
        ui.click("打开链接 · Go Paragraph")
        ui.awaitText("标签目标：已选择段落")
        ui.scrollTo("复制段落Markdown链接")
        ui.click("复制段落Markdown链接")
        val reference = clipboard()
        check(reference.contains("phosmesh://module/") && reference.contains('#'))
        check(facts.graphSource() == graph)
        ui.click("返回画布")
        openRoot()
    }

    private fun missing() {
        links()
        ui.scrollTo("打开链接 · Gone")
        ui.click("打开链接 · Gone")
        awaitCondition("typed missing link target") { ui.texts().any { it.startsWith("数据校验") } }
        check(facts.note(module).readText() == source && facts.quiet())
        ui.click("知道了")
        ui.scrollTo("Invalid：内部链接的模块身份无效")
        ui.awaitText("Invalid：内部链接的模块身份无效")
        ui.scrollTo("打开链接 · Web")
        ui.awaitText("打开链接 · Web")
    }

    private fun edit() {
        val body = source.substringAfter("\n---\n") + "\n- [x] Saved task α\n"
        ui.scrollTo("调色盘", backwards = true)
        ui.fill(1, body)
        ui.awaitText("共享内容已保存，所有位置引用同一模块")
        awaitCondition("Markdown source committed exactly") {
            facts.quiet() && facts.note(module).readText().endsWith(body)
        }
        check(facts.graphSource() == graph)
    }

    private fun clipboard(): String =
        context
            .getSystemService(ClipboardManager::class.java)
            .primaryClip
            ?.getItemAt(0)
            ?.coerceToText(context)
            ?.toString() ?: error("No copied reference")
}

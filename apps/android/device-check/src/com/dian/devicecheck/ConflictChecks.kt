package com.dian.devicecheck

import java.io.File

internal class ConflictChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val log: ProbeLog,
) {
    private val child = facts.canvas("DeviceChild")
    private val owner =
        facts.graph().getJSONObject("canvases").getJSONObject(child).getString("owner")
    private val module =
        facts.graph().getJSONObject("occurrences").getJSONObject(owner).getString("module")

    fun run() {
        ui.click("DeviceMindmap")
        log.check(
            "incomplete restore blocks refresh and retains the visible graph",
            ::incompleteRestore,
        )
        log.check(
            "external change during conflict review cannot be overwritten",
            ::reviewChangesAgain,
        )
        log.check("explicit external choice retains external bytes", ::chooseExternal)
        log.check("external deletion requires explicit local restoration", ::restoreDeletion)
        log.check("invalid UTF-8 scan keeps prior canvas and content", ::scanFailure)
        log.check(
            "graph conflict rechecks external guard and keeps archive lineage",
            ::graphConflict,
        )
    }

    private fun incompleteRestore() {
        val before = facts.graphSource()
        val marker = File(facts.root, ".dian/restore-incomplete")
        check(!marker.exists())
        java.io.FileOutputStream(marker).use { stream ->
            stream.write("device-check-owned-incomplete-restore".toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        try {
            ui.canvasMenu("刷新")
            awaitCondition("typed incomplete restore failure") {
                ui.texts().any { it.startsWith("存储异常") && it.contains("restore is incomplete") }
            }
            check(facts.graphSource() == before && facts.quiet())
            ui.awaitText("RootShared")
        } finally {
            check(marker.delete()) { "Cannot remove owned restore marker" }
        }
        ui.click("知道了")
        ui.canvasMenu("刷新")
        ui.awaitText("RootShared")
    }

    private fun reviewChangesAgain() {
        ui.click("RootShared")
        ui.click("编辑")
        facts.replaceBody(module, "External first\n")
        ui.fill(1, "Local body\n")
        ui.awaitText("保存冲突 · edit")
        check(facts.note(module).readText().endsWith("External first\n"))
        facts.replaceBody(module, "External second\n")
        ui.scrollTo("保留本地版本")
        ui.click("保留本地版本")
        ui.awaitText("保存冲突 · document")
        check(facts.note(module).readText().endsWith("External second\n"))
        ui.scrollTo("保留本地版本")
        ui.click("保留本地版本")
        ui.awaitText("RootShared")
        awaitCondition("explicit local choice saved") {
            facts.quiet() && facts.note(module).readText().endsWith("Local body\n")
        }
    }

    private fun chooseExternal() {
        ui.click("RootShared")
        ui.click("编辑")
        facts.replaceBody(module, "Adopt external\n")
        ui.fill(1, "Another local\n")
        ui.awaitText("保存冲突 · edit")
        ui.scrollTo("采用外部版本")
        ui.click("采用外部版本")
        ui.awaitText("RootShared")
        awaitCondition("external bytes retained") {
            facts.quiet() && facts.note(module).readText().endsWith("Adopt external\n")
        }
    }

    private fun restoreDeletion() {
        ui.click("RootShared")
        ui.click("编辑")
        check(facts.note(module).delete())
        ui.fill(1, "Restored local\n")
        ui.awaitText("保存冲突 · edit")
        check(!facts.note(module).exists())
        ui.scrollTo("保留本地版本")
        ui.click("保留本地版本")
        ui.awaitText("RootShared")
        awaitCondition("same module restored") {
            facts.quiet() &&
                facts.note(module).isFile &&
                facts.note(module).readText().endsWith("Restored local\n")
        }
        check(
            facts.graph().getJSONObject("occurrences").getJSONObject(owner).getString("module") ==
                module
        )
    }

    private fun scanFailure() {
        val before = facts.graphSource()
        val invalid = File(facts.root, "broken.md")
        invalid.writeBytes(byteArrayOf(-1))
        try {
            ui.canvasMenu("刷新")
            awaitCondition("typed rejected scan") {
                ui.texts().any { it.startsWith("数据校验") && it.contains("scan was rejected") }
            }
            check(ui.find("RootShared") != null && facts.graphSource() == before)
        } finally {
            check(invalid.delete())
        }
        ui.click("知道了")
        ui.canvasMenu("刷新")
        ui.awaitText("RootShared")
    }

    private fun graphConflict() {
        ui.click("RootShared")
        ui.click("编辑")
        val file = File(facts.root, ".dian/graph.json")
        file.appendText(" ")
        ui.scrollTo("隐藏子画布入口")
        ui.click("隐藏子画布入口")
        ui.awaitText("保存冲突 · graph")
        file.appendText(" ")
        val external = file.readText()
        ui.scrollTo("保留本地版本")
        ui.click("保留本地版本")
        awaitCondition("graph reviewed again") {
            ui.find("保存冲突 · graph") != null && file.readText() == external
        }
        ui.scrollTo("保留本地版本")
        ui.click("保留本地版本")
        facts.awaitGraph("graph resolution flag") {
            it.getJSONObject("occurrences").getJSONObject(owner).getBoolean("hide_subcanvas")
        }
        check(checkNotNull(File(facts.root, ".dian/superseded").listFiles()).isNotEmpty())
    }
}

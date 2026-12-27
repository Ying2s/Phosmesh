package com.dian.devicecheck

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import org.json.JSONObject

internal class BackupChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    context: Context,
    private val area: String,
    private val log: ProbeLog,
    private val legacyUi: Boolean = false,
) {
    private val outputs = File(context.filesDir, "restored-workspaces/$area")
    private val original = snapshot(facts.root)
    private val storageErrorPrefix = if (legacyUi) "STORAGE · " else "存储异常 · "

    init {
        require(area.matches(Regex("Acceptance-[0-9a-f]{32}"))) {
            "Only runner-owned restoration areas"
        }
        check(File(outputs, "fixture-mode.txt").readText().trim() == "backup-area")
    }

    fun run(folder: String) {
        log.check("system picker opens backup source") { openFixture(ui, folder, "DeviceMindmap") }
        if (!legacyUi) {
            log.check("home logo opens workspace tools and both discovery entries") {
                check(ui.find("备份/恢复") == null)
                ui.click("工作区菜单")
                listOf("标签与正文检索", "备份/恢复", "恢复检查", "回收站", "媒体清理").forEach {
                    ui.scrollTo(it)
                    ui.awaitText(it)
                }
                ui.scrollTo("备份/恢复", backwards = true)
            }
        }
        ui.click("备份/恢复")
        if (!legacyUi) {
            log.check("preflight counts managed binary assets and external videos before export") {
                awaitCondition("backup preflight summary visible") {
                    val visible = ui.texts()
                    visible.any { it.startsWith("预算预检 · ") } &&
                        visible.any {
                            it.contains("受控媒体 3 项") && it.contains("外部视频引用 1 项")
                        }
                }
            }
        }
        log.check("complete archive is exported through system picker and read back", ::export)
        log.check(
            "original byte files empty directories and metadata restore into a new folder",
            { restore(RESTORED) },
        )
        log.check("occupied restoration leaves existing contents unchanged", ::occupied)
        log.check("bad archive version creates no restoration output", ::invalid)
        log.check("verified restoration opens through the ordinary workspace mount", ::openRestored)
    }

    fun restoreLegacyArchive(folder: String) {
        log.check("upgraded application reopens the preserved source workspace") {
            openFixture(ui, folder, "DeviceMindmap")
        }
        ui.workspaceMenu("备份/恢复")
        log.check("preflight counts managed binary assets and external videos before export") {
            awaitCondition("backup preflight summary visible") {
                val visible = ui.texts()
                visible.any { it.startsWith("预算预检 · ") } &&
                    visible.any { it.contains("受控媒体 3 项") && it.contains("外部视频引用 1 项") }
            }
        }
        log.check("version1 archive restores through version2 without replacing original files") {
            restore("LegacyFromVersionOne")
        }
    }

    fun studyRoundTrip(): File {
        ui.workspaceMenu("备份/恢复")
        export()
        return openRestored(chooseParent = true)
    }

    private fun export() {
        ui.click("导出完整备份…")
        chooseArea()
        ui.fill(0, ARCHIVE)
        ui.click("SAVE")
        ui.awaitText("完整备份已写入并读回核验")
        val archive = File(outputs, ARCHIVE)
        check(archive.isFile)
        val record = JSONObject(archive.readText())
        check(
            record.getInt("schema") == 1 && record.getJSONArray("entries").length() == original.size
        )
        check(snapshot(facts.root) == original)
        ui.dismissOptionalNotice()
    }

    private fun chooseArea() {
        ui.click("Show roots")
        ui.click("Phosmesh 恢复目录")
        ui.click(area)
    }

    private fun chooseInput(name: String) {
        ui.scrollTo("选择备份文件…")
        ui.click("选择备份文件…")
        chooseArea()
        ui.click(name)
        ui.awaitText("备份文件已选择")
    }

    private fun setFolder(name: String) {
        ui.scrollTo("新工作区目录名")
        ui.fill(0, name)
    }

    private fun restore(folder: String) {
        chooseInput(ARCHIVE)
        ui.click("选择恢复父目录…")
        chooseArea()
        ui.click("USE THIS FOLDER")
        awaitCondition("restoration parent grant") {
            ui.find("ALLOW") != null || ui.find("恢复父目录已选择") != null
        }
        if (ui.find("ALLOW") != null) ui.click("ALLOW")
        setFolder(folder)
        ui.scrollTo("校验并恢复到新目录")
        ui.click("校验并恢复到新目录")
        ui.awaitText("恢复目录已逐项核验，可以打开")
        check(snapshot(File(outputs, folder)) == original)
        check(!File(outputs, "$folder/.dian/restore-incomplete").exists())
        check(snapshot(facts.root) == original)
        ui.dismissOptionalNotice()
    }

    private fun occupied() {
        ui.scrollTo("校验并恢复到新目录")
        ui.click("校验并恢复到新目录")
        awaitCondition("occupied directory fails visibly") {
            ui.texts().any { it.startsWith(storageErrorPrefix) }
        }
        check(snapshot(File(outputs, RESTORED)) == original)
        check(snapshot(facts.root) == original)
        ui.dismissOptionalNotice()
    }

    private fun invalid() {
        val invalid = JSONObject(File(outputs, ARCHIVE).readText()).put("schema", 99).toString()
        FileOutputStream(File(outputs, CORRUPT)).use {
            it.write(invalid.toByteArray())
            it.fd.sync()
        }
        chooseInput(CORRUPT)
        setFolder("Rejected")
        ui.scrollTo("校验并恢复到新目录")
        ui.click("校验并恢复到新目录")
        awaitCondition("bad archive is rejected visibly") {
            ui.texts().any { it.startsWith(storageErrorPrefix) }
        }
        check(!File(outputs, "Rejected").exists())
        check(snapshot(facts.root) == original)
        ui.dismissOptionalNotice()
    }

    private fun openRestored(chooseParent: Boolean = false): File {
        if (chooseParent) restore(OPENED)
        else {
            chooseInput(ARCHIVE)
            setFolder(OPENED)
            ui.scrollTo("校验并恢复到新目录")
            ui.click("校验并恢复到新目录")
            ui.awaitText("恢复目录已逐项核验，可以打开")
            ui.dismissOptionalNotice()
        }
        ui.scrollTo("打开恢复工作区")
        ui.click("打开恢复工作区")
        if (legacyUi) {
            ui.awaitText("DeviceMindmap")
        } else {
            ui.awaitText("我的画布")
            ui.revealCanvas(if (chooseParent) "DeviceQuick" else "DeviceMindmap")
        }
        val restored = File(outputs, OPENED)
        check(snapshot(restored) == original)
        check(snapshot(facts.root) == original)
        return restored
    }

    private companion object {
        const val ARCHIVE = "roundtrip.phosmesh-backup"
        const val CORRUPT = "corrupt.phosmesh-backup"
        const val RESTORED = "Restored"
        const val OPENED = "Opened"
    }
}

private fun snapshot(root: File): Map<String, String> {
    check(root.isDirectory)
    return root.walkTopDown().drop(1).associate { file ->
        val value =
            if (file.isDirectory) "directory"
            else
                MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") {
                    "%02x".format(it)
                }
        file.relativeTo(root).invariantSeparatorsPath to value
    }
}

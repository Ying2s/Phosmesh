package com.dian.devicecheck

import android.content.Context
import android.content.Intent
import android.os.Process
import android.provider.DocumentsContract
import java.io.File
import java.io.FileOutputStream
import org.json.JSONObject

/** Runs in two genuinely different app processes; the host driver kills between steps. */
internal class DraftChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val context: Context,
    private val log: ProbeLog,
    private val report: JSONObject,
) {
    private val module =
        facts
            .graph()
            .getJSONObject("occurrences")
            .getJSONObject(
                facts
                    .graph()
                    .getJSONObject("canvases")
                    .getJSONObject(facts.canvas("DeviceChild"))
                    .getString("owner")
            )
            .getString("module")
    private val workspace =
        JSONObject(File(facts.root, ".dian/workspace.json").readText()).getString("id")
    private val drafts = File(context.filesDir, "editor-drafts/$workspace")
    private val current = File(drafts, "current.bin")
    private val pending = File(drafts, "pending.bin")

    fun run(folder: String, step: String) {
        report.put("app_pid", Process.myPid()).put("workspace", workspace)
        when (step) {
            "prepare" -> prepare(folder)
            "recover" -> recover(folder)
            else -> error("Unsupported draft check step: $step")
        }
    }

    private fun prepare(folder: String) {
        val original = facts.note(module).readBytes()
        log.check(
            "advanced color rejects invalid input and revoked storage retains a private checkpoint"
        ) {
            openFixture(ui, folder, "DeviceMindmap", ROOT_LABEL)
            ui.click("DeviceMindmap")
            ui.click("RootShared")
            ui.click("编辑")
            ui.click("调色盘")
            ui.click("高级色值输入")
            ui.fill(0, "#unfinished")
            ui.awaitText("提交颜色")
            check(nearestClickable(checkNotNull(ui.find("提交颜色"))) == null)
            ui.click("取消")
            revoke(folder)
            ui.fill(1, FIRST)
            awaitSaved()
            check(current.isFile && !pending.exists())
            check(facts.note(module).readBytes().contentEquals(original) && facts.quiet())
        }
        log.check("private draft still syncs after the original directory grant is revoked") {
            ui.click("知道了")
            val previousDraft = current.readBytes()
            ui.fill(1, LOCAL)
            awaitSaved(previousDraft)
            awaitCondition("typed missing grant refusal") {
                ui.texts().any { it.startsWith("存储异常") && it.contains("授权") }
            }
            check(facts.note(module).readBytes().contentEquals(original) && facts.quiet())
            check(current.isFile && !pending.exists())
            report.put("draft_bytes_before_kill", current.length())
        }
    }

    private fun recover(folder: String) {
        val source = facts.note(module).readBytes()
        val saved = current.readBytes()
        log.check("new process previews private input while original directory grant is absent") {
            openRecovery()
            ui.click("查看这份草稿")
            ui.awaitText(LOCAL)
            ui.click("恢复这份编辑")
            awaitCondition("restore requires original directory authorization") {
                ui.texts().any { it.contains("授权") }
            }
            check(current.readBytes().contentEquals(saved))
            ui.back()
            openFixture(ui, folder, "DeviceMindmap", ROOT_LABEL)
        }
        log.check("stale preview cannot discard a newly appeared interrupted copy") {
            openRecovery()
            ui.click("查看这份草稿")
            ui.awaitText(LOCAL)
            check(!pending.exists())
            FileOutputStream(pending).use {
                it.write(byteArrayOf(0, 1, 2))
                it.fd.sync()
            }
            ui.click("恢复这份编辑")
            awaitCondition("stale peer guard rejected") {
                ui.texts().any { it.contains("草稿版本已变化") }
            }
            check(current.readBytes().contentEquals(saved) && pending.length() == CORRUPT_LENGTH)
            ui.click("返回副本列表")
            ui.click("重新检查草稿")
            ui.awaitText("中断写入副本")
            check(pending.exists())
        }
        log.check("explicit selection keeps the valid copy and discards only its reviewed peer") {
            ui.click("查看这份草稿")
            ui.awaitText(LOCAL)
            ui.click("恢复此份并放弃另一份")
            ui.awaitText("未保存编辑已恢复，仍使用原编辑基线")
            ui.dismissOptionalNotice()
            check(current.readBytes().contentEquals(saved) && !pending.exists())
            check(facts.note(module).readBytes().contentEquals(source))
            awaitCondition("recovered local content visible") {
                ui.texts().any { it.contains(LOCAL) }
            }
        }
        saveRecovered(source, saved)
    }

    private fun saveRecovered(source: ByteArray, saved: ByteArray) {
        check(
            current.readBytes().contentEquals(saved) &&
                facts.note(module).readBytes().contentEquals(source)
        )
        log.check(
            "save after process death detects overlapping external edits and retains local input"
        ) {
            ui.awaitText("保存冲突 · edit")
            check(facts.note(module).readBytes().contentEquals(source) && current.isFile)
            ui.scrollTo("采用外部版本")
            ui.click("采用外部版本")
            ui.awaitText("画布菜单 · DeviceMindmap")
            ui.awaitText("RootShared")
            awaitCondition("receipt acknowledged before private cache deletion") {
                !current.exists() && !pending.exists() && facts.quiet()
            }
            check(facts.note(module).readBytes().contentEquals(source))
        }
    }

    private fun awaitSaved(previousDraft: ByteArray? = null) {
        awaitCondition("private draft checkpoint") {
            current.isFile &&
                !pending.exists() &&
                (previousDraft == null || !current.readBytes().contentEquals(previousDraft))
        }
    }

    private fun openRecovery() {
        awaitCondition("recovery banner") { ui.texts().any { it.endsWith("· 查看草稿") } }
        ui.click(ui.texts().single { it.endsWith("· 查看草稿") })
        ui.awaitText("恢复未保存编辑")
    }

    private fun revoke(folder: String) {
        val id = "restores/$folder"
        val resolver = context.contentResolver
        val grants =
            resolver.persistedUriPermissions.filter {
                it.uri.authority == AUTHORITY &&
                    DocumentsContract.isTreeUri(it.uri) &&
                    DocumentsContract.getTreeDocumentId(it.uri) == id
            }
        check(grants.isNotEmpty())
        grants.forEach {
            resolver.releasePersistableUriPermission(
                it.uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        check(
            resolver.persistedUriPermissions.none {
                it.uri.authority == AUTHORITY &&
                    DocumentsContract.isTreeUri(it.uri) &&
                    (it.isReadPermission || it.isWritePermission) &&
                    DocumentsContract.getTreeDocumentId(it.uri).let { parent ->
                        id == parent || id.startsWith("$parent/")
                    }
            }
        ) {
            "A user parent grant authorizes this fixture; it will not be revoked"
        }
    }

    private companion object {
        const val AUTHORITY = "com.dian.workspace"
        const val ROOT_LABEL = "Phosmesh 恢复目录"
        const val CORRUPT_LENGTH = 3L
        const val FIRST = "DraftBeforeGrantRevocation\n"
        const val LOCAL = "DraftAfterGrantRevocation\n"
    }
}

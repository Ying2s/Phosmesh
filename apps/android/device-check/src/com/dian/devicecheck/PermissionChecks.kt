package com.dian.devicecheck

import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import java.io.File
import org.json.JSONObject

internal class PermissionChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val context: Context,
    private val log: ProbeLog,
    private val report: JSONObject,
) {
    private val owner =
        facts
            .graph()
            .getJSONObject("canvases")
            .getJSONObject(facts.canvas("DeviceChild"))
            .getString("owner")
    private val module =
        facts.graph().getJSONObject("occurrences").getJSONObject(owner).getString("module")
    private val source = facts.note(module).readText()
    private val graph = facts.graphSource()
    private var remaining = false
    private var receipts = 0

    fun run(folder: String) {
        log.check("system picker grants an isolated restoration-container workspace") {
            openFixture(ui, folder, "DeviceMindmap", ROOT_LABEL)
            ui.click("DeviceMindmap")
            ui.click("RootShared")
            ui.click("编辑")
            receipts = receiptCount()
        }
        log.check("revoking the fixture grant respects remaining parent authority") {
            revoke(folder)
        }
        log.check("reauthorizing the original directory preserves the dirty edit session") {
            restore(folder)
        }
        log.check("original edit commits exactly once after valid directory authorization", ::save)
    }

    private fun revoke(folder: String) {
        val resolver = context.contentResolver
        val id = "restores/$folder"
        val exact =
            resolver.persistedUriPermissions.filter {
                it.uri.authority == AUTHORITY &&
                    DocumentsContract.isTreeUri(it.uri) &&
                    DocumentsContract.getTreeDocumentId(it.uri) == id
            }
        check(exact.isNotEmpty())
        exact.forEach {
            resolver.releasePersistableUriPermission(
                it.uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        remaining =
            resolver.persistedUriPermissions.any {
                it.uri.authority == AUTHORITY &&
                    DocumentsContract.isTreeUri(it.uri) &&
                    it.isReadPermission &&
                    it.isWritePermission &&
                    DocumentsContract.getTreeDocumentId(it.uri).let { parent ->
                        id == parent || id.startsWith("$parent/")
                    }
            }
        report.put("fixture_grant_revoked", true).put("remaining_parent_authority", remaining)
        check(!remaining) {
            "A user parent grant still authorizes this fixture; it will not be revoked to manufacture this test"
        }
        ui.fill(1, DRAFT)
        awaitCondition("typed authorization refusal") {
            ui.texts().any { it.startsWith("存储异常") && it.contains("授权") }
        }
        check(
            facts.note(module).readText() == source && facts.graphSource() == graph && facts.quiet()
        )
        check(receiptCount() == receipts)
    }

    private fun restore(folder: String) {
        ui.click("重新授权目录")
        ui.click("Show roots")
        ui.click(ROOT_LABEL)
        ui.click(folder)
        ui.click("USE THIS FOLDER")
        awaitCondition("grant confirmation or preserved draft") {
            ui.find("ALLOW") != null || ui.find("目录授权已恢复，未保存修改已保留") != null
        }
        if (ui.find("ALLOW") != null) ui.click("ALLOW")
        ui.awaitText("目录授权已恢复，未保存修改已保留")
        ui.dismissOptionalNotice()
        ui.scrollTo(DRAFT)
        ui.awaitText(DRAFT)
    }

    private fun save() {
        ui.click(DETAIL_BACK)
        awaitCondition("original draft committed") {
            facts.quiet() && facts.note(module).readText().endsWith(DRAFT)
        }
        check(receiptCount() == receipts + 1)
        check(facts.graphSource() == graph)
    }

    private fun receiptCount(): Int {
        val directory = File(facts.root, ".dian/completed")
        return if (!directory.exists()) 0 else checkNotNull(directory.list()).size
    }

    private companion object {
        const val AUTHORITY = "com.dian.workspace"
        const val ROOT_LABEL = "Phosmesh 恢复目录"
        const val DRAFT = "PermissionDraft\n"
    }
}

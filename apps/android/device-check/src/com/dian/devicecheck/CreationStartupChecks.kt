package com.dian.devicecheck

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import java.io.File
import java.security.MessageDigest
import org.json.JSONObject

private const val STARTUP_PREFS_TIMEOUT_MS = 10_000L
private const val AUTO_REOPEN_TIMEOUT_MS = 20_000L
private const val POLL_INTERVAL_MS = 100L
private const val BYTE_HEX_WIDTH = 0xff

internal fun runAutoReopenCheck(ui: UiDriver, log: ProbeLog) {
    log.check("cold start automatically reopens remembered workspace into home canvas list") {
        ui.awaitText("我的画布", AUTO_REOPEN_TIMEOUT_MS)
        ui.revealCanvas("创建验收")
        check(ui.find("打开已有工作区") == null)
    }
}

internal fun verifyWorkspaceMenuAndSwitchBack(
    ui: UiDriver,
    context: Context,
    log: ProbeLog,
    folder: String,
    fresh: File,
    originalId: String,
) {
    log.check("top-left workspace menu cancels cleanly and switches back to 日记") {
        ui.click("工作区菜单")
        ui.scrollTo("打开已有工作区")
        ui.awaitText("打开已有工作区")
        ui.scrollTo("新建工作区", backwards = true)
        ui.click("新建工作区")
        ui.awaitText("USE THIS FOLDER")
        dismissSystemPicker(ui, context)
        ui.awaitText("我的画布")
        ui.workspaceMenu("打开已有工作区")
        selectFolderAndConfirm(ui, folder, "日记")
        ui.awaitText("我的画布")
        ui.revealCanvas("创建验收")
        check(File(fresh, ".dian/workspace.json").isFile)
        awaitRememberedWorkspace(context, originalId)
    }
}

internal fun runMismatchFailClosedCheck(
    ui: UiDriver,
    context: Context,
    log: ProbeLog,
    folder: String,
    fresh: File,
    options: Bundle,
) {
    val expectedPartSha = requireNotNull(options.getString("expected_part_sha256"))
    val expectedPrefsSha = requireNotNull(options.getString("expected_prefs_sha256"))
    val expectedWorkspaceB = requireNotNull(options.getString("expected_workspace_b_id"))
    val prefs = startupPrefsFile(context)
    log.check("identity mismatch stops auto attach with clear message and zero writes") {
        ui.awaitText("该目录已不再是上次打开的工作区，请重新选择", AUTO_REOPEN_TIMEOUT_MS)
        ui.awaitText("打开已有工作区")
        check(ui.find("我的画布") == null)
        val partFile = File(fresh, ".dian/workspace.json.part")
        check(!File(fresh, ".dian/workspace.json").exists())
        check(partFile.isFile && fileSha256(partFile) == expectedPartSha)
        check(fileSha256(prefs) == expectedPrefsSha)
        check(noCapabilityProbeTemps(fresh))
    }
    verifyGuardedProbeRejectsStaleManifest(context, log, folder, fresh)
    log.check("manual selection remains available after fail-closed mismatch") {
        ui.click("打开已有工作区")
        selectFolderAndConfirm(ui, folder, "日记")
        ui.awaitText("我的画布")
        val formal = File(fresh, ".dian/workspace.json")
        check(formal.isFile && !File(fresh, ".dian/workspace.json.part").exists())
        check(JSONObject(formal.readText()).getString("id") == expectedWorkspaceB)
        awaitRememberedWorkspace(context, expectedWorkspaceB)
    }
}

private fun verifyGuardedProbeRejectsStaleManifest(
    context: Context,
    log: ProbeLog,
    folder: String,
    fresh: File,
) {
    log.check("guarded capability probe rejects stale manifest bytes with zero probe writes") {
        val treeUri = findWorkspaceTreeUri(context, "workspace/$folder/日记")
        val staleRequest =
            JSONObject()
                .put("schema", 1)
                .put(
                    "action",
                    JSONObject()
                        .put("kind", "verify_capabilities_guarded")
                        .put("manifest", "{\"schema\":1,\"id\":\"stale\"}")
                        .put("staged_manifest", JSONObject.NULL),
                )
                .toString()
        val extras = Bundle().apply { putString("root", "workspace/$folder/日记") }
        val result =
            checkNotNull(
                context.contentResolver.call(treeUri, "dian.resource", staleRequest, extras)
            )
        val reply = JSONObject(checkNotNull(result.getString("response"))).getJSONObject("reply")
        check(reply.getString("kind") == "changed")
        check(!File(fresh, ".dian/workspace.json").exists())
        check(noCapabilityProbeTemps(fresh))
    }
}

private fun selectFolderAndConfirm(ui: UiDriver, folder: String, child: String) {
    ui.click("Show roots")
    ui.click("Phosmesh")
    ui.click(folder)
    ui.click(child)
    ui.click("USE THIS FOLDER")
    awaitCondition("directory grant or newly opened workspace") {
        ui.find("ALLOW") != null || ui.find("我的画布") != null
    }
    if (ui.find("ALLOW") != null) ui.click("ALLOW")
}

private fun awaitRememberedWorkspace(context: Context, expectedId: String) {
    val prefs = startupPrefsFile(context)
    val deadline = System.currentTimeMillis() + STARTUP_PREFS_TIMEOUT_MS
    while (System.currentTimeMillis() < deadline) {
        if (prefs.isFile) {
            val text = prefs.readText()
            if (text.contains(expectedId) && text.contains("tree_uri")) return
        }
        Thread.sleep(POLL_INTERVAL_MS)
    }
    error("Remembered workspace preference was not persisted for $expectedId")
}

private fun startupPrefsFile(context: Context): File =
    File(context.filesDir.parentFile, "shared_prefs/phosmesh_workspace_startup.xml")

private fun findWorkspaceTreeUri(context: Context, documentId: String): Uri =
    context.contentResolver.persistedUriPermissions
        .first { permission ->
            val uri = permission.uri
            uri.authority == "com.dian.workspace" &&
                DocumentsContract.isTreeUri(uri) &&
                DocumentsContract.getTreeDocumentId(uri) == documentId
        }
        .uri

private fun noCapabilityProbeTemps(dir: File): Boolean =
    dir.listFiles()?.none { it.name.startsWith(".dian-capability-") } == true

private fun dismissSystemPicker(ui: UiDriver, context: Context) {
    val deadline = System.currentTimeMillis() + UI_TIMEOUT_MS
    while (
        System.currentTimeMillis() < deadline &&
            ui.nodes().firstOrNull()?.packageName?.toString() != context.packageName
    ) {
        val before = ui.texts()
        ui.back()
        awaitCondition("system picker navigates or closes") {
            val currentPackage = ui.nodes().firstOrNull()?.packageName?.toString()
            currentPackage == context.packageName ||
                (currentPackage != null &&
                    ui.find("USE THIS FOLDER") != null &&
                    ui.texts() != before)
        }
    }
    check(ui.nodes().firstOrNull()?.packageName?.toString() == context.packageName) {
        "Timed out dismissing system picker; visible=${ui.texts()}"
    }
}

private fun fileSha256(file: File): String =
    MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { byte ->
        "%02x".format(byte.toInt() and BYTE_HEX_WIDTH)
    }

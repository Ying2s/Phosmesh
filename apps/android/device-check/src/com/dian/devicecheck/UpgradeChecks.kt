package com.dian.devicecheck

import android.content.Context
import android.os.Process
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import org.json.JSONObject

/** Only the separate, disposable release device is allowed to execute this probe. */
internal class UpgradeChecks(
    private val ui: UiDriver,
    private val context: Context,
    private val log: ProbeLog,
    private val report: JSONObject,
) {
    fun run(folder: String, area: String, prepare: Boolean) {
        val marker = File(context.filesDir, "release-upgrade-evidence.json")
        val facts = FixtureFacts(context, folder)
        val backup = BackupChecks(ui, facts, context, area, log, legacyUi = prepare)
        if (prepare) {
            check(!marker.exists()) { "Upgrade evidence must be exclusively created" }
            backup.run(folder)
            persist(marker, facts, area)
        } else {
            verify(marker, facts, area)
            backup.restoreLegacyArchive(folder)
        }
    }

    private fun persist(marker: File, facts: FixtureFacts, area: String) {
        log.check("version1 persists private state and original directory grants before upgrade") {
            val proof =
                JSONObject()
                    .put("uid", Process.myUid())
                    .put("package", context.packageName)
                    .put("workspace", snapshot(facts.root))
                    .put(
                        "grants",
                        context.contentResolver.persistedUriPermissions
                            .map { it.uri.toString() }
                            .sorted()
                            .joinToString("\n"),
                    )
            check(proof.getString("grants").isNotBlank())
            proof.put(
                "archive",
                hash(
                    File(
                        context.filesDir,
                        "restored-workspaces/$area/roundtrip.phosmesh-backup",
                    )
                ),
            )
            FileOutputStream(marker).use {
                it.write(proof.toString().toByteArray())
                it.fd.sync()
            }
            report.put("uid", Process.myUid())
        }
    }

    private fun verify(marker: File, facts: FixtureFacts, area: String) {
        log.check(
            "in-place signed upgrade preserves UID private state workspace bytes and URI grants"
        ) {
            val proof = JSONObject(marker.readText())
            check(
                proof.getInt("uid") == Process.myUid() &&
                    proof.getString("package") == context.packageName
            )
            check(
                proof.getString("grants") ==
                    context.contentResolver.persistedUriPermissions
                        .map { it.uri.toString() }
                        .sorted()
                        .joinToString("\n")
            )
            check(proof.getJSONObject("workspace").toString() == snapshot(facts.root).toString())
            check(
                proof.getString("archive") ==
                    hash(
                        File(
                            context.filesDir,
                            "restored-workspaces/$area/roundtrip.phosmesh-backup",
                        )
                    )
            )
            report.put("uid", Process.myUid())
        }
    }

    private fun snapshot(root: File): JSONObject =
        JSONObject().apply {
            root
                .walkTopDown()
                .drop(1)
                .sortedBy { it.relativeTo(root).invariantSeparatorsPath }
                .forEach {
                    put(
                        it.relativeTo(root).invariantSeparatorsPath,
                        if (it.isDirectory) "directory" else hash(it),
                    )
                }
        }

    private fun hash(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") {
            "%02x".format(it)
        }
}

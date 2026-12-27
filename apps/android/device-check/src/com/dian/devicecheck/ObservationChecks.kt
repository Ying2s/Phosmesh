package com.dian.devicecheck

import android.app.UiAutomation
import android.content.Context
import android.os.SystemClock
import android.provider.DocumentsContract
import java.io.File

internal class ObservationChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val context: Context,
    private val automation: UiAutomation,
    private val log: ProbeLog,
    private val resume: () -> Unit,
) {
    private val owner =
        facts
            .graph()
            .getJSONObject("canvases")
            .getJSONObject(facts.canvas("DeviceChild"))
            .getString("owner")
    private val module =
        facts.graph().getJSONObject("occurrences").getJSONObject(owner).getString("module")
    private val note = facts.note(module)

    fun run(folder: String) {
        log.check("system tree grant opens foreground reconciliation fixture") {
            openFixture(ui, folder, "DeviceMindmap")
            ui.click("DeviceMindmap")
        }
        log.check(
            "sibling notification is ignored and the selected tree refreshes without a manual reload",
            ::notification,
        )
        log.check(
            "rotation preserves the dirty draft and its original conflict baseline",
            ::rotation,
        )
        log.check(
            "foreground return compensates for an external change with no notification",
            ::foreground,
        )
        log.check("periodic foreground scan discovers a lost notification", ::periodic)
        log.check(
            "invalid external file retains the prior canvas and recovers after repair",
            ::invalid,
        )
        log.check(
            "external graph notification retains graph bytes until explicit refresh",
            ::graphChange,
        )
        log.check("external rename to .MARKDOWN preserves stable module identity", ::rename)
    }

    private fun notification() {
        note.writeText(note.readText().replace("RootShared", "ObservedShared"))
        signalDocument("workspace/${facts.root.name}-neighbor/${note.name}")
        val deadline = SystemClock.uptimeMillis() + SIBLING_QUIET_MS
        awaitCondition("sibling notification leaves selected workspace unchanged") {
            check(ui.find("ObservedShared") == null) {
                "Sibling notification refreshed selected tree"
            }
            SystemClock.uptimeMillis() >= deadline
        }
        signal(note)
        ui.awaitText("ObservedShared")
    }

    private fun rotation() {
        ui.click("ObservedShared")
        ui.click("编辑")
        facts.replaceBody(module, "ExternalDuringDraft\n")
        signal(note)
        ui.fill(1, "UnsavedRotationBody\n")
        ui.awaitText("保存冲突 · edit")
        try {
            check(automation.setRotation(UiAutomation.ROTATION_FREEZE_90))
            orientation(landscape = true)
            awaitCondition("rotated conflict keeps local text") {
                ui.texts().any { it.contains("UnsavedRotationBody") }
            }
            check(automation.setRotation(UiAutomation.ROTATION_FREEZE_0))
            orientation(landscape = false)
            awaitCondition("rotated conflict keeps local text") {
                ui.texts().any { it.contains("UnsavedRotationBody") }
            }
        } finally {
            check(automation.setRotation(UiAutomation.ROTATION_UNFREEZE))
        }
        check(note.readText().endsWith("ExternalDuringDraft\n"))
        ui.scrollTo("采用外部版本")
        ui.click("采用外部版本")
        ui.awaitText("ObservedShared")
    }

    private fun foreground() {
        ui.home()
        awaitCondition("application reaches the background before resume") {
            ui.find("PeriodicShared") == null && ui.find("ObservedShared") == null
        }
        note.writeText(note.readText().replace("ObservedShared", "ForegroundShared"))
        resume()
        ui.awaitText("ForegroundShared")
    }

    private fun orientation(landscape: Boolean) {
        awaitCondition("resized application window") {
            val root = automation.rootInActiveWindow
            val bounds = android.graphics.Rect()
            root?.getBoundsInScreen(bounds)
            !bounds.isEmpty &&
                (bounds.width() > bounds.height()) == landscape &&
                ui.find("保存冲突 · edit") != null
        }
    }

    private fun periodic() {
        note.writeText(note.readText().replace("ForegroundShared", "PeriodicShared"))
        awaitCondition("periodic content reconciliation", PERIODIC_TIMEOUT) {
            ui.find("PeriodicShared") != null
        }
    }

    private fun invalid() {
        val graph = facts.graphSource()
        val bad = File(facts.root, "broken-external.md")
        bad.writeBytes(byteArrayOf(-1))
        signal(bad)
        try {
            awaitCondition("typed rejected observation") {
                ui.texts().any { it.startsWith("数据校验") && it.contains("scan was rejected") }
            }
            ui.awaitText("PeriodicShared")
            check(facts.graphSource() == graph)
        } finally {
            check(bad.delete())
            signal(bad)
        }
        awaitCondition("repaired observation clears its failure") {
            ui.texts().none { it.startsWith("数据校验") }
        }
    }

    private fun graphChange() {
        val file = File(facts.root, ".dian/graph.json")
        file.appendText(" ")
        val external = file.readText()
        signal(file)
        ui.awaitText("检测到外部图谱变化，当前画面和未保存修改已保留。请刷新画布后再操作。")
        check(facts.graphSource() == external && facts.quiet())
        ui.dismissOptionalNotice()
        ui.canvasMenu("刷新")
        ui.awaitText("PeriodicShared")
        check(facts.graphSource() == external)
    }

    private fun rename() {
        val renamed = File(facts.root, "renamed-note.MARKDOWN")
        check(note.renameTo(renamed))
        signal(renamed)
        ui.canvasMenu("刷新")
        ui.click("PeriodicShared")
        ui.click("编辑")
        ui.awaitText(DETAIL_BACK)
        check(renamed.readText().endsWith("ExternalDuringDraft\n"))
        check(renamed.readText().contains(module))
    }

    private fun signal(file: File) {
        signalDocument(
            "workspace/${facts.root.name}/${file.relativeTo(facts.root).invariantSeparatorsPath}"
        )
    }

    private fun signalDocument(documentId: String) {
        context.contentResolver.notifyChange(
            DocumentsContract.buildDocumentUri("com.dian.workspace", documentId),
            null,
        )
    }

    private companion object {
        const val PERIODIC_TIMEOUT = 75_000L
        const val SIBLING_QUIET_MS = 2_000L
    }
}

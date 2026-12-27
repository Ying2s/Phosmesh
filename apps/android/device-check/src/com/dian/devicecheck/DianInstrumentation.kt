package com.dian.devicecheck

import android.app.Activity
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import java.io.IOException
import org.json.JSONException
import org.json.JSONObject

private const val SMALL_NODES = 6
private const val LEGACY_STARTUP_TITLE = "Phosmesh · 光脉"
private val SMALL_PHASES =
    setOf(
        "canvas-gestures",
        "drag-release",
        "canvas-tools",
        "canvas-controls",
        "canvas-reopen",
        "open",
        "structure",
        "geometry",
        "timeline",
        "conflict",
        "recycle",
        "recycle-prefix",
        "recycle-restore",
        "recycle-resolved",
        "recovery",
    )

class DianInstrumentation : Instrumentation() {
    private lateinit var options: Bundle

    override fun onCreate(arguments: Bundle?) {
        options = requireNotNull(arguments) { "Explicit probe arguments required" }
        start()
    }

    override fun onStart() {
        val report = JSONObject().put("schema", 1).put("phase", options.getString("phase"))
        try {
            execute(report)
            releaseFixtureGrants(targetContext, options)
            report.put("status", "passed")
            finish(Activity.RESULT_OK, Bundle().apply { putString("report", report.toString()) })
        } catch (failure: IllegalStateException) {
            failed(report, failure)
        } catch (failure: IllegalArgumentException) {
            failed(report, failure)
        } catch (failure: IOException) {
            failed(report, failure)
        } catch (failure: JSONException) {
            failed(report, failure)
        } catch (failure: SecurityException) {
            failed(report, failure)
        }
    }

    private fun mainIntent(): Intent =
        Intent(Intent.ACTION_MAIN)
            .setComponent(ComponentName("com.dian.app", "com.dian.app.MainActivity"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun prepareProbe(report: JSONObject): Pair<UiDriver, ProbeLog> {
        val service = checkNotNull(uiAutomation.serviceInfo)
        service.flags =
            service.flags or
                android.accessibilityservice.AccessibilityServiceInfo
                    .FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        uiAutomation.serviceInfo = service
        startActivitySync(mainIntent().addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val ui = UiDriver(uiAutomation)
        val log =
            ProbeLog(report) { name ->
                sendStatus(0, Bundle().apply { putString("stream", "$name\n") })
            }
        log.check("application startup") {
            when (options.getString("phase")) {
                "upgrade-prepare" -> ui.awaitText(LEGACY_STARTUP_TITLE)
                "launch" ->
                    awaitCondition("archive or current application startup") {
                        ui.find(LEGACY_STARTUP_TITLE) != null || ui.find(WORKSPACE_MENU) != null
                    }
                else -> ui.awaitText(WORKSPACE_MENU)
            }
        }
        return ui to log
    }

    private fun execute(report: JSONObject) {
        val (ui, log) = prepareProbe(report)
        when (val phase = requireNotNull(options.getString("phase"))) {
            "launch" -> report.put("visible", ui.texts().toString())
            "scale" -> scale(ui, log, report)
            "permission",
            "creation",
            "draft" -> resources(phase, ui, log, report)
            "upgrade-prepare",
            "upgrade-verify" -> upgrade(ui, log, report, phase == "upgrade-prepare")
            else -> dispatchWorkspacePhase(phase, ui, log, report)
        }
    }

    private fun dispatchWorkspacePhase(
        phase: String,
        ui: UiDriver,
        log: ProbeLog,
        report: JSONObject,
    ) {
        val folder = requireNotNull(options.getString("folder"))
        when (phase) {
            "tags" ->
                TagChecks(ui, FixtureFacts(targetContext, folder), uiAutomation, log).run(folder)
            "study" ->
                StudyChecks(
                        ui,
                        FixtureFacts(targetContext, folder),
                        Gestures(uiAutomation),
                        targetContext,
                        log,
                    )
                    .run(folder, requireNotNull(options.getString("backup_area")))
            "links" ->
                LinkChecks(ui, FixtureFacts(targetContext, folder), targetContext, log).run(folder)
            "media" ->
                MediaChecks(
                        ui,
                        FixtureFacts(targetContext, folder),
                        targetContext,
                        Gestures(uiAutomation),
                        log,
                    )
                    .run(folder)
            "observation" ->
                ObservationChecks(
                        ui,
                        FixtureFacts(targetContext, folder),
                        targetContext,
                        uiAutomation,
                        log,
                    ) {
                        targetContext.startActivity(mainIntent())
                    }
                    .run(folder)
            "backup" ->
                BackupChecks(
                        ui,
                        FixtureFacts(targetContext, folder),
                        targetContext,
                        requireNotNull(options.getString("backup_area")),
                        log,
                    )
                    .run(folder)
            "recycle-active" ->
                RecycleActionChecks(ui, FixtureFacts(targetContext, folder), log).run(folder)
            "recycle-choice",
            "recycle-undo" ->
                RecycleChoiceChecks(ui, FixtureFacts(targetContext, folder), log)
                    .run(folder, phase == "recycle-choice")
            else -> {
                check(phase in SMALL_PHASES) { "Unsupported device phase: $phase" }
                small(checkNotNull(phase), ui, log, report)
            }
        }
    }

    private fun resources(phase: String, ui: UiDriver, log: ProbeLog, report: JSONObject) {
        val folder = requireNotNull(options.getString("folder"))
        when (phase) {
            "creation" ->
                CreationChecks(ui, targetContext, Gestures(uiAutomation), log, report)
                    .run(folder, options)
            "permission" ->
                PermissionChecks(
                        ui,
                        FixtureFacts(targetContext, folder, "restored-workspaces"),
                        targetContext,
                        log,
                        report,
                    )
                    .run(folder)
            "draft" ->
                DraftChecks(
                        ui,
                        FixtureFacts(targetContext, folder, "restored-workspaces"),
                        targetContext,
                        log,
                        report,
                    )
                    .run(folder, requireNotNull(options.getString("step")))
            else -> error("Unsupported resource phase: $phase")
        }
    }

    private fun upgrade(ui: UiDriver, log: ProbeLog, report: JSONObject, prepare: Boolean) {
        check(options.getString("isolated_release_device") == "true") {
            "Explicit isolated release device required"
        }
        UpgradeChecks(ui, targetContext, log, report)
            .run(
                requireNotNull(options.getString("folder")),
                requireNotNull(options.getString("backup_area")),
                prepare,
            )
    }

    private fun small(phase: String, ui: UiDriver, log: ProbeLog, report: JSONObject) {
        val folder = requireNotNull(options.getString("folder"))
        val facts = FixtureFacts(targetContext, folder)
        log.check("system tree grant and checked workspace load") {
            report.put("load_ms", openFixture(ui, folder, "DeviceMindmap"))
            val expectedNodes =
                if (phase in listOf("recycle", "recycle-prefix", "recycle-resolved"))
                    SMALL_NODES - 1
                else SMALL_NODES
            check(
                facts.graph().getJSONObject("occurrences").length() == expectedNodes &&
                    facts.quiet()
            )
        }
        when (phase) {
            "drag-release" -> DragReleaseChecks(ui, facts, Gestures(uiAutomation), log).run(report)
            "canvas-gestures" ->
                CanvasGestureChecks(ui, facts, Gestures(uiAutomation), log).run(report)
            "canvas-tools" -> CanvasQuickChecks(ui, facts, Gestures(uiAutomation), log).run(report)
            "canvas-controls",
            "canvas-reopen" ->
                CanvasControlChecks(
                        ui,
                        facts,
                        log,
                        Gestures(uiAutomation),
                        targetContext,
                        uiAutomation,
                    )
                    .run(phase, report)
            "structure" -> StructureChecks(ui, facts, Gestures(uiAutomation), log).run()
            "geometry" -> GeometryChecks(ui, facts, Gestures(uiAutomation), log).run(report)
            "timeline" -> TimelineChecks(ui, facts, log, Gestures(uiAutomation)).run(report)
            "conflict" -> ConflictChecks(ui, facts, log).run()
            "recycle",
            "recycle-prefix",
            "recycle-resolved",
            "recycle-restore" -> RecycleChecks(facts, log).run()
            "recovery" ->
                log.check("pending graph recovers through owned SAF executor") {
                    check(
                        checkNotNull(java.io.File(facts.root, ".dian/completed").listFiles())
                            .isNotEmpty()
                    )
                }
        }
    }

    private fun scale(ui: UiDriver, log: ProbeLog, report: JSONObject) {
        val folder = requireNotNull(options.getString("folder"))
        val facts = FixtureFacts(targetContext, folder)
        log.check("system tree grant and 10000 module load") {
            report.put("load_ms", openFixture(ui, folder, "DeviceScale200"))
        }
        ScaleChecks(ui, facts, uiAutomation, log).run(report) {
            targetContext.startActivity(mainIntent())
        }
    }

    private fun failed(report: JSONObject, failure: Exception) {
        report.put("status", "failed").put("error", failure.toString())
        try {
            failureDiagnostics(
                uiAutomation,
                targetContext.filesDir,
                options.getString("folder"),
                report,
            )
        } catch (diagnostic: IOException) {
            report.put("diagnostic_error", diagnostic.toString())
        } catch (diagnostic: IllegalStateException) {
            report.put("diagnostic_error", diagnostic.toString())
        }
        try {
            releaseFixtureGrants(targetContext, options, releasingFailure = true)
        } catch (cleanup: SecurityException) {
            report.put("grant_cleanup_error", cleanup.toString())
        }
        finish(Activity.RESULT_CANCELED, Bundle().apply { putString("report", report.toString()) })
    }
}

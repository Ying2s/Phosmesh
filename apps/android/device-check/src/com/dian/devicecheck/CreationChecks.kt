package com.dian.devicecheck

import android.content.Context
import android.graphics.PointF
import android.os.Bundle
import android.os.Process
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import org.json.JSONObject

private const val EXPECTED_DOCS_WITH_TODAY = 2

/** Exercise the real Create action, not a pre-generated workspace import. */
internal class CreationChecks(
    private val ui: UiDriver,
    private val context: Context,
    private val gestures: Gestures,
    private val log: ProbeLog,
    private val report: JSONObject,
) {
    fun run(folder: String, options: Bundle) {
        require(folder.matches(Regex("Acceptance-[0-9a-f]{32}")))
        val parent = File(context.filesDir, "workspace/$folder")
        check(File(parent, "fixture-mode.txt").readText().trim() == "creation")
        val fresh = File(parent, "日记")
        val step = options.getString("step") ?: "prepare"
        report.put("app_pid", Process.myPid())
        when (step) {
            "prepare" -> runPrepare(folder, parent, fresh)
            "auto_reopen" -> runAutoReopenCheck(ui, log)
            "mismatch_fail_closed" ->
                runMismatchFailClosedCheck(ui, context, log, folder, fresh, options)
            else -> error("Unsupported creation check step: $step")
        }
    }

    private fun runPrepare(folder: String, parent: File, fresh: File) {
        create(folder, fresh)
        content(fresh)
        val manifest = File(fresh, ".dian/workspace.json").readBytes()
        val originalId = JSONObject(String(manifest, Charsets.UTF_8)).getString("id")
        recordTodayFlow(fresh)
        val interrupted = File(parent, "未完成创建")
        prepare(interrupted, manifest)
        recover(folder, interrupted, manifest)
        verifyWorkspaceMenuAndSwitchBack(ui, context, log, folder, fresh, originalId)
        report.put("remembered_workspace_id", originalId)
    }

    private fun create(folder: String, fresh: File) {
        log.check("create a Chinese named empty folder through the system picker") {
            ui.click("创建工作区")
            roots(folder)
            ui.click("New folder")
            ui.fill(0, "日记")
            ui.click("OK")
            ui.awaitText("日记")
            choose()
            ui.awaitText("我的画布")
            check(File(fresh, ".dian/workspace.json").isFile)
            check(!File(fresh, ".dian/workspace.json.part").exists())
        }
    }

    private fun content(fresh: File) {
        log.check("new canvas and module publish complete files without hard links") {
            ui.click("快捷新建与记今天")
            ui.click("新建画布")
            ui.fill(0, "创建验收")
            ui.click("创建")
            ui.awaitCanvas("创建验收")
            ui.scrollTo("新建点")
            ui.click("新建点")
            val area = ui.bounds("画布操作区")
            gestures.tap(PointF(area.exactCenterX(), area.exactCenterY()))
            awaitCondition("quick point created on new canvas") {
                ui.texts().none { it.startsWith("正在创建") } && ui.find("未命名点")?.isEnabled == true
            }
            ui.scrollTo("新建点")
            ui.click("新建点")
            ui.click("未命名点")
            ui.click("编辑")
            ui.awaitText(DETAIL_BACK)
            ui.fill(0, "第一条日记")
            ui.fill(1, "新建工作区正文\n")
            awaitCondition("created module saved to disk") {
                fresh
                    .listFiles()
                    ?.singleOrNull { it.extension == "md" }
                    ?.readText()
                    ?.endsWith("新建工作区正文\n") == true
            }
            ui.dismissOptionalNotice()
            ui.click("返回画布")
            ui.awaitText("第一条日记")
            val documents = checkNotNull(fresh.listFiles()).filter { it.extension == "md" }
            check(documents.size == 1 && documents.single().readText().endsWith("新建工作区正文\n"))
            check(File(fresh, ".dian/graph.json").isFile)
        }
    }

    private fun recordTodayFlow(fresh: File) {
        log.check("record today creates a track then reopens the same daily entry without writes") {
            val today = LocalDate.now().toString()
            ui.returnToCanvasList()
            ui.awaitText("我的画布")
            ui.click("快捷新建与记今天")
            ui.click("记今天")
            ui.awaitText("新建时间线并记今天")
            ui.fill(0, "今日日记")
            ui.fill(1, "主线记录")
            ui.click("创建并记今天")
            ui.awaitCanvas("今日日记")
            ui.awaitText("编辑")
            ui.awaitText("收起")
            ui.click("收起")
            ui.returnToCanvasList()
            val graphFile = File(fresh, ".dian/graph.json")
            val original = graphFile.readText()
            val documents = diaryDocuments(fresh)
            check(documents.size == EXPECTED_DOCS_WITH_TODAY)
            verifyToday(JSONObject(original), today)
            ui.awaitText("我的画布")
            ui.click("快捷新建与记今天")
            ui.click("记今天")
            ui.awaitCanvas("今日日记")
            ui.awaitText("编辑")
            ui.awaitText("收起")
            ui.awaitText("主线记录")
            ui.click("收起")
            ui.returnToCanvasList()
            ui.awaitText("我的画布")
            check(!File(fresh, ".dian/pending.jsonl").exists())
            check(graphFile.readText() == original) { "Reopening today changed the graph" }
            check(diaryDocuments(fresh) == documents) { "Reopening today changed documents" }
        }
    }

    private fun prepare(interrupted: File, manifest: ByteArray) {
        log.check("prepare the exact interrupted initialization shape from the phone report") {
            check(interrupted.mkdir())
            val metadata = File(interrupted, ".dian")
            check(metadata.mkdir())
            staged(File(metadata, "workspace.json.part"), manifest)
            staged(File(metadata, ".dian-replace-interrupted.tmp"), manifest)
        }
    }

    private fun recover(folder: String, interrupted: File, manifest: ByteArray) {
        log.check("open resumes the original manifest and preserves interrupted evidence") {
            // Restart the activity while preserving all workspace resources.
            val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            checkNotNull(intent)
                .addFlags(
                    android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                        android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK
                )
            context.startActivity(intent)
            ui.awaitText(WORKSPACE_MENU)
            ui.openWorkspacePicker()
            roots(folder)
            ui.click("未完成创建")
            choose()
            ui.awaitText("我的画布")
            check(File(interrupted, ".dian/workspace.json").readBytes().contentEquals(manifest))
            check(!File(interrupted, ".dian/workspace.json.part").exists())
            check(
                File(interrupted, ".dian/.dian-replace-interrupted.tmp")
                    .readBytes()
                    .contentEquals(manifest)
            )
            check(JSONObject(String(manifest, Charsets.UTF_8)).getInt("schema") == 1)
        }
    }

    private fun roots(folder: String) {
        ui.click("Show roots")
        ui.click("Phosmesh")
        ui.click(folder)
    }

    private fun choose() {
        ui.click("USE THIS FOLDER")
        awaitCondition("directory grant or newly opened workspace") {
            ui.find("ALLOW") != null || ui.find("我的画布") != null
        }
        if (ui.find("ALLOW") != null) ui.click("ALLOW")
    }

    private fun staged(file: File, bytes: ByteArray) {
        FileOutputStream(file).use {
            it.write(bytes)
            it.fd.sync()
        }
    }
}

private fun diaryDocuments(fresh: File) =
    checkNotNull(fresh.listFiles())
        .filter { it.extension == "md" }
        .associate { it.name to it.readText() }

private fun verifyToday(graph: JSONObject, today: String) {
    val tracks = graph.getJSONObject("tracks")
    val mainTrackId =
        tracks
            .keys()
            .asSequence()
            .map { tracks.getJSONObject(it) }
            .single { it.getString("name") == "主线记录" }
            .getString("id")
    val occs = graph.getJSONObject("occurrences")
    val todayOccs =
        occs
            .keys()
            .asSequence()
            .map { occs.getJSONObject(it) }
            .filter { it.optJSONObject("date")?.optString("day") == today }
            .toList()
    val entry = todayOccs.single()
    check(entry.isNull("parent") && entry.optString("track") == mainTrackId)
}

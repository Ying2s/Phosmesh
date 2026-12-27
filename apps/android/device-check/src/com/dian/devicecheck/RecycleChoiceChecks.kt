package com.dian.devicecheck

import java.io.File
import org.json.JSONObject

internal class RecycleChoiceChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val log: ProbeLog,
) {
    fun run(folder: String, complete: Boolean) {
        val expected = JSONObject(File(facts.root, "fixture-recycle.json").readText(Charsets.UTF_8))
        val module = expected.getString("module")
        val originalOperation = expected.getString("operation")
        log.check("system SAF grant opens a preserved recycle conflict") {
            openFixture(ui, folder, "回收操作冲突")
            check(!facts.quiet())
            check(facts.note(module).readText().endsWith("External first recycle\n"))
        }
        if (complete) {
            log.check("stale recycle decision cannot replace pending or overwrite later content") {
                facts.replaceBody(module, "External second recycle\n")
                ui.click("完成原操作")
                ui.awaitText("外部内容再次变化，请重新确认选择")
                check(
                    File(facts.root, ".dian/pending.jsonl").readText() ==
                        expected.getString("journal")
                )
                check(facts.note(module).readText().endsWith("External second recycle\n"))
                check(!File(facts.root, ".dian/superseded/$originalOperation.jsonl").exists())
                ui.dismissOptionalNotice()
            }
        }
        log.check("explicit recycle choice completes through version 7 SAF handoff") {
            completeChoice(expected, complete)
        }
        log.check("recycle resolution retains exact predecessor and reviewed external bytes") {
            checkEvidence(expected, complete)
        }
    }

    private fun completeChoice(expected: JSONObject, complete: Boolean) {
        val module = expected.getString("module")
        val originalOperation = expected.getString("operation")
        ui.click(if (complete) "完成原操作" else "恢复操作前状态")
        ui.awaitText("DeviceMindmap")
        awaitCondition("recycle choice acknowledged") { facts.quiet() }
        check(facts.graphSource() == expected.getString(if (complete) "graph" else "before_graph"))
        if (complete) check(!facts.note(module).exists())
        else check(facts.note(module).readText() == expected.getString("source"))
        check(
            File(facts.root, ".dian/trash/$originalOperation.json").readText() ==
                expected.getString("archive")
        )
        if (complete) {
            val catalog = JSONObject(File(facts.root, ".dian/trash-index.json").readText())
            check(
                catalog
                    .getJSONArray("items")
                    .getJSONObject(0)
                    .getJSONObject("status")
                    .getString("kind") == "removed"
            )
        } else check(!File(facts.root, ".dian/trash-index.json").exists())
    }

    private fun checkEvidence(expected: JSONObject, complete: Boolean) {
        val originalOperation = expected.getString("operation")
        check(
            File(facts.root, ".dian/superseded/$originalOperation.jsonl").readText() ==
                expected.getString("journal")
        )
        val receipts = checkNotNull(File(facts.root, ".dian/completed").listFiles())
        val successor =
            receipts
                .map { it.readText() }
                .single {
                    JSONObject(it.substringBefore('\n')).getInt("schema") == RESOLUTION_SCHEMA
                }
        val header = JSONObject(successor.substringBefore('\n'))
        val body = JSONObject(successor.substringAfter('\n'))
        check(header.getJSONObject("supersedes").getString("operation") == originalOperation)
        check(body.getString("choice") == if (complete) "complete_original" else "restore_before")
        val observed = body.getJSONArray("observed")
        val marker = if (complete) "External second recycle\n" else "External first recycle\n"
        check(
            (0 until observed.length()).any {
                !observed.isNull(it) && observed.getString(it).endsWith(marker)
            }
        )
    }

    private companion object {
        const val RESOLUTION_SCHEMA = 7
    }
}

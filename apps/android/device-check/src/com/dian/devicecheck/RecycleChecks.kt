package com.dian.devicecheck

import java.io.File
import org.json.JSONObject

/** Compare checked Rust fixture evidence with actual SAF recovery outputs. */
internal class RecycleChecks(private val facts: FixtureFacts, private val log: ProbeLog) {
    fun run() {
        val expected = JSONObject(File(facts.root, "fixture-recycle.json").readText(Charsets.UTF_8))
        val operation = expected.getString("operation")
        val archiveOperation = expected.getString("archive_operation")
        val restoration = expected.getBoolean("restoration")
        log.check("version 6 recovery completes exact journal and clears pending") {
            check(facts.quiet())
            check(
                File(facts.root, ".dian/completed/$operation.jsonl").readText(Charsets.UTF_8) ==
                    expected.getString("journal")
            )
        }
        log.check("recycle recovery preserves archive and records catalog status") {
            check(
                File(facts.root, ".dian/trash/$archiveOperation.json").readText(Charsets.UTF_8) ==
                    expected.getString("archive")
            )
            val catalog =
                JSONObject(File(facts.root, ".dian/trash-index.json").readText(Charsets.UTF_8))
            val items = catalog.getJSONArray("items")
            check(items.length() == 1)
            val item = items.getJSONObject(0)
            check(item.getString("operation") == archiveOperation)
            val status = item.getJSONObject("status")
            check(status.getString("kind") == if (restoration) "restored" else "removed")
            if (restoration) check(status.getString("operation") == operation)
        }
        log.check("recycle graph and content match checked removal or restoration") {
            check(facts.graphSource() == expected.getString("graph"))
            val note = facts.note(expected.getString("module"))
            if (restoration) check(note.readText(Charsets.UTF_8) == expected.getString("source"))
            else check(!note.exists())
        }
    }
}

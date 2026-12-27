package com.dian.devicecheck

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import org.json.JSONObject

internal class FixtureFacts(context: Context, folder: String, container: String = "workspace") {
    val root = File(context.filesDir, "$container/$folder")

    init {
        require(container in setOf("workspace", "restored-workspaces"))
        require(folder.matches(Regex("Acceptance-[a-zA-Z0-9-]+"))) {
            "Only isolated acceptance workspaces may be used"
        }
        check(File(root, "fixture-mode.txt").isFile) { "Missing checked fixture marker" }
    }

    fun graph(): JSONObject = JSONObject(File(root, ".dian/graph.json").readText(Charsets.UTF_8))

    fun graphSource(): String = File(root, ".dian/graph.json").readText(Charsets.UTF_8)

    fun quiet(): Boolean =
        !File(root, ".dian/pending.jsonl").exists() &&
            !File(root, ".dian/pending.jsonl.part").exists()

    fun awaitGraph(description: String, predicate: (JSONObject) -> Boolean) {
        awaitCondition(description) { quiet() && predicate(graph()) }
    }

    fun canvas(title: String): String =
        graph()
            .getJSONObject("canvases")
            .objects()
            .single { it.getString("title") == title }
            .getString("id")

    fun nodes(canvas: String): List<JSONObject> =
        graph().getJSONObject("occurrences").objects().filter { it.getString("canvas") == canvas }

    fun note(module: String): File =
        File(root, "$module.md").also { require(module.matches(Regex("[0-9a-f-]{36}"))) }

    fun replaceBody(module: String, body: String) {
        val file = note(module)
        val source = file.readText(Charsets.UTF_8)
        val end = source.indexOf("\n---\n")
        check(end > 0) { "Expected generated fixture front matter" }
        FileOutputStream(file).use {
            it.write(
                (source.substring(0, end + HEADER_END_LENGTH) + body).toByteArray(Charsets.UTF_8)
            )
            it.fd.sync()
        }
    }

    private companion object {
        const val HEADER_END_LENGTH = 5
    }
}

internal fun JSONObject.objects(): List<JSONObject> =
    keys().asSequence().map(::getJSONObject).toList()

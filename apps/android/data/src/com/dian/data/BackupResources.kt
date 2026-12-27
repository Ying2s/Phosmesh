package com.dian.data

import android.content.Context
import android.net.Uri
import java.io.File
import org.json.JSONObject

internal class BackupResources(
    context: Context,
    source: Uri?,
    archive: Uri?,
    parent: Uri?,
    folder: String?,
) : AutoCloseable {
    private val parentGrant = parent?.let { SafResourceStore(context, it) }

    init {
        source?.let { SafResourceStore(context, it).requireGrant() }
        parentGrant?.requireGrant()
    }

    private val sourceTree = source?.let { BackupFileTree(ownedBackupFile(context, it)) }
    private val parentFile = parent?.let { ownedBackupFile(context, it) }
    private val boundary = parentFile?.let {
        val directory = ProviderDirectory(context)
        if (it.canonicalPath.startsWith(directory.restores.canonicalPath)) directory.restores
        else directory.base
    }
    private val destination = parentFile?.let {
        val name = requireNotNull(folder)
        require(name.isNotBlank() && name != "." && name != ".." && '/' !in name && '\\' !in name) {
            "无效新工作区名称"
        }
        BackupFileTree(File(it, name))
    }
    private val archiveFile = archive?.let { BackupArchive(context, it, sourceTree?.root) }
    private val lock = resourceLock(ProviderDirectory(context).base)

    fun perform(request: String): String =
        synchronized(lock) {
            val value = JSONObject(request)
            require(value.getInt("schema") == 1) { "未知备份资源版本" }
            val action = value.getJSONObject("action")
            val reply = execute(action)
            obj("schema" to 1, "reply" to reply).toString()
        }

    private fun tree(action: JSONObject): BackupFileTree =
        when (action.getString("tree")) {
            "source" -> checkNotNull(sourceTree) { "缺少备份源" }
            "destination" -> checkNotNull(destination) { "缺少恢复目的地" }
            else -> throw IllegalArgumentException("未知备份资源树")
        }

    private fun execute(action: JSONObject): JSONObject =
        when (action.getString("kind")) {
            "list" ->
                obj(
                    "kind" to "nodes",
                    "entries" to tree(action).list(action.getInt("limit"), action.getInt("depth")),
                )
            "read" -> obj("kind" to "bytes", "hex" to bytesHex(read(action)))
            else -> {
                mutate(action)
                obj("kind" to "done")
            }
        }

    private fun mutate(action: JSONObject) {
        parentGrant?.requireGrant()
        when (action.getString("kind")) {
            "create_archive" -> checkNotNull(archiveFile) { "缺少备份档案目标" }.create()
            "begin_restore" ->
                checkNotNull(destination)
                    .begin(checkNotNull(boundary), action.getString("forbidden_ancestor"))
            "create_directory" ->
                checkNotNull(destination).createDirectory(action.getString("path"))
            "create_file" -> checkNotNull(destination).createFile(action.getString("path"))
            "append" -> append(action)
            "sync" ->
                if (action.getString("tree") == "archive") {
                    checkNotNull(archiveFile) { "缺少备份档案目标" }.sync()
                } else tree(action).sync(action.getString("path"))
            "clear_marker" ->
                checkNotNull(destination)
                    .remove(action.getString("path"), hexBytes(action.getString("expected")))
            else -> throw IllegalArgumentException("未知备份资源动作")
        }
    }

    private fun read(action: JSONObject): ByteArray =
        if (action.getString("tree") == "archive")
            checkNotNull(archiveFile) { "缺少备份档案源" }
                .read(action.getLong("offset"), action.getInt("limit"))
        else
            tree(action)
                .read(action.getString("path"), action.getLong("offset"), action.getInt("limit"))

    private fun append(action: JSONObject) {
        val bytes = hexBytes(action.getString("hex"))
        if (action.getString("tree") == "archive") {
            checkNotNull(archiveFile) { "缺少备份档案目标" }.append(action.getLong("offset"), bytes)
        } else {
            require(action.getString("tree") == "destination") { "备份源只允许读取" }
            tree(action).append(action.getString("path"), action.getLong("offset"), bytes)
        }
    }

    override fun close() {
        archiveFile?.close()
    }
}

package com.dian.data

import android.system.Os
import android.system.OsConstants
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal fun File.hasMarkdownExtension(): Boolean =
    extension.equals("md", ignoreCase = true) || extension.equals("markdown", ignoreCase = true)

internal fun openNew(file: File): FileOutputStream {
    val descriptor =
        Os.open(
            file.absolutePath,
            OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL,
            384,
        )
    return FileOutputStream(descriptor)
}

internal fun writeSynced(stream: FileOutputStream, source: String) {
    stream.write(source.toByteArray(StandardCharsets.UTF_8))
    stream.fd.sync()
}

internal fun listMetadata(directory: File): JSONArray {
    if (!directory.exists()) return JSONArray()
    val names = checkNotNull(directory.list()) { "元数据目录枚举失败" }
    return JSONArray(names.toList())
}

/** Provider resource primitives only: no knowledge of graph versions or journal lineage. */
internal class FileResources(val root: File) {
    fun resolve(relative: String): File {
        val absolute = relative.isEmpty() || relative.startsWith('/')
        val unsafePart = relative.split('/').any { it.isEmpty() || it == "." || it == ".." }
        require(!absolute && !unsafePart && '\\' !in relative) { "无效的工作区相对路径" }
        var current = root
        for (part in relative.split('/')) {
            current = File(current, part)
            if (Files.isSymbolicLink(current.toPath())) throw FileNotFoundException("拒绝符号链接资源")
        }
        if (!current.canonicalPath.startsWith(root.canonicalPath + File.separator))
            throw FileNotFoundException("资源超出工作区")
        return current
    }

    internal fun read(file: File, limit: Int): String? {
        require(limit in 0..MAX_SOURCE_BYTES) { "无效的读取字节上限" }
        val attributes =
            try {
                Files.readAttributes(
                    file.toPath(),
                    BasicFileAttributes::class.java,
                    LinkOption.NOFOLLOW_LINKS,
                )
            } catch (_: NoSuchFileException) {
                return null
            }
        if (!attributes.isRegularFile) throw FileNotFoundException("资源不是普通文件")
        // The size hint controls allocation. Count actual bytes through EOF or the limit.
        val boundedSize = attributes.size().coerceIn(MIN_READ_BUFFER, MAX_READ_BUFFER)
        val buffer = ByteArray(minOf(boundedSize.toInt(), limit + 1))
        val bytes =
            file.inputStream().use { input ->
                val output =
                    ByteArrayOutputStream(minOf(attributes.size(), buffer.size.toLong()).toInt())
                while (output.size() <= limit) {
                    val count = input.read(buffer, 0, minOf(buffer.size, limit + 1 - output.size()))
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        if (bytes.size > limit) throw IllegalStateException("资源超过字节上限")
        return StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    }

    private fun directories(directory: File) {
        if (directory == root) return
        if (!directory.exists()) {
            val parent = checkNotNull(directory.parentFile) { "缺少父目录" }
            directories(parent)
            check(directory.mkdir()) { "目录创建失败" }
            syncDirectory(parent)
        }
        if (!directory.isDirectory || Files.isSymbolicLink(directory.toPath()))
            throw FileNotFoundException("父路径不是普通目录")
    }

    private fun writeNew(file: File, source: String) {
        directories(file.parentFile ?: throw FileNotFoundException("缺少父目录"))
        openNew(file).use { writeSynced(it, source) }
        syncDirectory(file.parentFile ?: throw FileNotFoundException("缺少父目录"))
    }

    private fun syncFile(file: File) {
        if (!file.isFile || Files.isSymbolicLink(file.toPath()))
            throw FileNotFoundException("同步目标缺失或无效")
        val descriptor = Os.open(file.absolutePath, OsConstants.O_RDONLY, 0)
        try {
            Os.fsync(descriptor)
        } finally {
            Os.close(descriptor)
        }
        syncDirectory(file.parentFile ?: throw FileNotFoundException("缺少父目录"))
    }

    private fun syncAbsent(file: File) {
        check(!file.exists()) { "同步删除的目标已重新出现" }
        syncDirectory(file.parentFile ?: throw FileNotFoundException("缺少父目录"))
    }

    fun verifyCapabilities() {
        if (!root.isDirectory || Files.isSymbolicLink(root.toPath()))
            throw FileNotFoundException("工作区目录不存在")
        val file = File(root, ".dian-capability-${UUID.randomUUID()}.tmp")
        val published = File(root, "${file.name}.published")
        val collision = File(root, "${file.name}.collision")
        writeNew(file, "dian-resource-probe")
        check(NativeBridge.publishNewFile(file.absolutePath, published.absolutePath)) {
            "提供方独占发布失败"
        }
        syncDirectory(root)
        writeNew(collision, "retained-proposal")
        check(!NativeBridge.publishNewFile(collision.absolutePath, published.absolutePath)) {
            "提供方覆盖了已有资源"
        }
        check(
            read(published, PROBE_READ_LIMIT) == "dian-resource-probe" &&
                read(collision, PROBE_READ_LIMIT) == "retained-proposal"
        ) {
            "提供方独占保护读回不同"
        }
        check(published.delete() && collision.delete()) { "提供方删除失败" }
        syncDirectory(root)
    }

    fun execute(raw: String): String {
        val request = JSONObject(raw)
        require(request.getInt("schema") == 1) { "未知资源请求版本" }
        val action = request.getJSONObject("action")
        val reply =
            when (val kind = action.getString("kind")) {
                "read" ->
                    obj(
                        "kind" to "source",
                        "source" to read(resolve(action.getString("path")), action.getInt("limit")),
                    )
                "read_guarded_document" -> readGuardedDocument(this, action)
                "create" -> {
                    writeNew(resolve(action.getString("path")), action.getString("source"))
                    obj("kind" to "written")
                }
                "sync" -> {
                    syncFile(resolve(action.getString("path")))
                    obj("kind" to "written")
                }
                "sync_absent" -> {
                    syncAbsent(resolve(action.getString("path")))
                    obj("kind" to "written")
                }
                "remove" -> {
                    val file = resolve(action.getString("path"))
                    check(read(file, MAX_SOURCE_BYTES) == action.getString("expected")) {
                        "删除保护版本变化"
                    }
                    check(file.delete()) { "资源删除失败" }
                    syncDirectory(file.parentFile ?: throw FileNotFoundException("缺少父目录"))
                    obj("kind" to "written")
                }
                "replace" -> replace(action)
                "list_documents" -> obj("kind" to "names", "names" to JSONArray(listDocuments()))
                "list_metadata" -> obj("kind" to "names", "names" to listMetadata(resolve(".dian")))
                "list_assets",
                "read_asset_chunk",
                "write_asset_stage",
                "publish_asset_stage",
                "replace_asset_stage",
                "discard_asset_stage",
                "remove_asset",
                "supports_guarded_asset_delete" -> executeAssetAction(this, kind, action)
                "verify_capabilities_guarded" -> verifyCapabilitiesGuarded(this, action)
                else -> throw IllegalArgumentException("未知资源动作")
            }
        return obj("schema" to 1, "reply" to reply).toString()
    }

    private fun replace(action: JSONObject): JSONObject {
        val file = resolve(action.getString("path"))
        val expected =
            action.get("expected").let {
                if (it == JSONObject.NULL) null else action.getString("expected")
            }
        val observed = read(file, MAX_SOURCE_BYTES)
        if (observed != expected) return obj("kind" to "changed", "observed" to observed)
        val parent = file.parentFile ?: throw FileNotFoundException("缺少父目录")
        directories(parent)
        val scratch = File(parent, ".dian-replace-${UUID.randomUUID()}.tmp")
        val proposed = action.getString("proposed")
        val output = openNew(scratch)
        return AutoCloseable { Files.deleteIfExists(scratch.toPath()) }
            .use {
                output.use { writeSynced(it, proposed) }
                syncDirectory(parent)
                val finalRead = read(file, MAX_SOURCE_BYTES)
                if (finalRead != expected) obj("kind" to "changed", "observed" to finalRead)
                else publishReplacement(file, scratch, parent, expected)
            }
    }

    private fun publishReplacement(
        file: File,
        scratch: File,
        parent: File,
        expected: String?,
    ): JSONObject {
        val published =
            if (expected == null) {
                NativeBridge.publishNewFile(scratch.absolutePath, file.absolutePath)
            } else {
                Files.move(
                    scratch.toPath(),
                    file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
                true
            }
        return if (published) {
            syncDirectory(parent)
            obj("kind" to "written")
        } else obj("kind" to "changed", "observed" to read(file, MAX_SOURCE_BYTES))
    }

    private fun listDocuments(): List<String> {
        val result = mutableListOf<String>()
        var entries = 0
        fun visit(directory: File, depth: Int) {
            check(depth <= MAX_DIRECTORY_DEPTH) { "工作区目录层数超限" }
            Files.newDirectoryStream(directory.toPath()).use { children ->
                for (path in children) {
                    entries += 1
                    check(entries <= MAX_DIRECTORY_ENTRIES) { "工作区目录项数量超限" }
                    val child = path.toFile()
                    if (depth == 0 && child.name.lowercase() == ".dian") continue
                    val kind =
                        Files.readAttributes(
                            path,
                            BasicFileAttributes::class.java,
                            LinkOption.NOFOLLOW_LINKS,
                        )
                    when {
                        kind.isDirectory -> visit(child, depth + 1)
                        !kind.isRegularFile -> throw FileNotFoundException("工作区含有符号链接或非普通文件")
                        child.hasMarkdownExtension() -> {
                            result.add(child.relativeTo(root).invariantSeparatorsPath)
                            check(result.size <= MAX_DOCUMENT_COUNT) { "笔记数量超限" }
                        }
                    }
                }
            }
        }
        visit(root, 0)
        return result.sorted()
    }

    companion object {
        private const val MAX_SOURCE_BYTES = 16 * 1024 * 1024
        private const val MIN_READ_BUFFER = 1024L
        private const val MAX_READ_BUFFER = 8192L
        private const val PROBE_READ_LIMIT = 100
        private const val MAX_DIRECTORY_DEPTH = 64
        private const val MAX_DIRECTORY_ENTRIES = 100_000
        private const val MAX_DOCUMENT_COUNT = 20000

        fun syncDirectory(directory: File) {
            require(directory.isDirectory) { "同步目标不是目录" }
            val descriptor = Os.open(directory.absolutePath, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(descriptor)
            } finally {
                Os.close(descriptor)
            }
        }
    }
}

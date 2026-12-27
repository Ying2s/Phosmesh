package com.dian.data

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import org.json.JSONArray

/** Filesystem primitives only. Rust supplies paths, budgets and forbidden-ancestor probes. */
internal class BackupFileTree(val root: File) {
    fun resolve(path: String): File =
        if (path.isEmpty()) root else FileResources(root).resolve(path)

    fun list(limit: Int, depth: Int): JSONArray {
        require(limit > 0 && depth > 0) { "无效备份枚举预算" }
        val entries = JSONArray()
        fun visit(directory: File, level: Int) {
            val children = checkNotNull(directory.listFiles()) { "备份目录枚举失败" }
            for (child in children.sortedBy { it.name }) {
                check(level <= depth && entries.length() < limit) { "备份路径或数量超限" }
                val path = child.relativeTo(root).invariantSeparatorsPath
                resolve(path)
                val attrs =
                    Files.readAttributes(
                        child.toPath(),
                        BasicFileAttributes::class.java,
                        LinkOption.NOFOLLOW_LINKS,
                    )
                require(!attrs.isSymbolicLink && (attrs.isDirectory || attrs.isRegularFile)) {
                    "备份拒绝链接和特殊资源"
                }
                entries.put(obj("path" to path, "directory" to attrs.isDirectory))
                if (attrs.isDirectory) visit(child, level + 1)
            }
        }
        require(root.isDirectory) { "备份根目录不存在" }
        visit(root, 1)
        return entries
    }

    fun read(path: String, offset: Long, limit: Int): ByteArray {
        val file = resolve(path)
        requireRegular(file)
        require(offset >= 0) { "无效备份偏移" }
        require(limit in 1..BACKUP_CHUNK) { "无效的备份块大小" }
        return RandomAccessFile(file, "r").use {
            it.seek(offset)
            val bytes = ByteArray(limit)
            var total = 0
            while (total < limit) {
                val count = it.read(bytes, total, limit - total)
                if (count < 0) break
                check(count > 0) { "备份读取没有进展" }
                total += count
            }
            if (total == limit) bytes else bytes.copyOf(total)
        }
    }

    fun createDirectory(path: String) {
        val file = resolve(path)
        Files.createDirectory(file.toPath())
        sync(path)
    }

    fun createFile(path: String) {
        val file = resolve(path)
        Files.createFile(file.toPath())
        sync(path)
    }

    fun append(path: String, offset: Long, bytes: ByteArray) {
        val file = resolve(path)
        requireRegular(file)
        RandomAccessFile(file, "rw").use {
            check(it.length() == offset) { "备份写入位置发生变化" }
            it.seek(offset)
            it.write(bytes)
        }
    }

    fun sync(path: String) {
        val file = resolve(path)
        if (file.isDirectory) FileResources.syncDirectory(file)
        else {
            requireRegular(file)
            FileOutputStream(file, true).use { it.fd.sync() }
        }
        FileResources.syncDirectory(checkNotNull(file.parentFile) { "资源没有父目录" })
    }

    fun begin(parentBoundary: File, probe: String) {
        var parent = checkNotNull(root.parentFile)
        while (true) {
            val candidate = FileResources(parent).resolve(probe)
            val exists =
                try {
                    Files.readAttributes(
                        candidate.toPath(),
                        BasicFileAttributes::class.java,
                        LinkOption.NOFOLLOW_LINKS,
                    )
                    true
                } catch (_: NoSuchFileException) {
                    false
                }
            require(!exists) { "不能将恢复目录嵌套在已有工作区" }
            if (parent == parentBoundary) break
            parent = checkNotNull(parent.parentFile) { "恢复位置超出授权边界" }
        }
        Files.createDirectory(root.toPath())
        sync("")
    }

    fun remove(path: String, expected: ByteArray) {
        check(read(path, 0, BACKUP_CHUNK).contentEquals(expected)) { "恢复标记已变化" }
        val file = resolve(path)
        Files.delete(file.toPath())
        FileResources.syncDirectory(checkNotNull(file.parentFile))
    }
}

package com.dian.data

import com.dian.model.DraftCopy
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

internal class DraftDirectory(private val files: File) {
    val root = File(files, "editor-drafts")

    fun namespaces(): List<File> {
        val attributes = attributes(root) ?: return emptyList()
        check(attributes.isDirectory && !attributes.isSymbolicLink) { "草稿目录不是普通目录" }
        val folders = checkNotNull(root.listFiles()) { "草稿目录枚举失败" }.sortedBy { it.name }
        check(folders.size <= MAX_NAMESPACES) { "待恢复草稿工作区数量超限，原数据已保留" }
        for (folder in folders) {
            check(folder.isDirectory && !Files.isSymbolicLink(folder.toPath())) { "未知草稿资源，已保留" }
            val entries = checkNotNull(folder.listFiles()) { "草稿工作区枚举失败" }
            check(entries.all { it.name in setOf("current.bin", "pending.bin") }) {
                "草稿目录有未知资源，已保留"
            }
        }
        return folders
    }

    fun folder(workspace: String, create: Boolean = false): File {
        require(
            workspace.isNotBlank() &&
                workspace.length <= MAX_COMPONENT_LENGTH &&
                workspace.none { it == '/' || it == '\\' || it.isISOControl() } &&
                workspace !in setOf(".", "..")
        ) {
            "无效草稿资源位置"
        }
        val folder = File(root, workspace)
        if (create) {
            if (attributes(root) == null) {
                check(root.mkdir()) { "草稿目录创建失败" }
                FileResources.syncDirectory(files)
            }
            if (attributes(folder) == null) {
                check(namespaces().size < MAX_NAMESPACES) { "待恢复工作区数量达到上限" }
                check(folder.mkdir()) { "草稿工作区创建失败" }
                FileResources.syncDirectory(root)
            }
        }
        for (path in listOf(root, folder)) {
            val found = attributes(path)
            if (found != null) check(found.isDirectory && !found.isSymbolicLink) { "草稿资源位置无效" }
        }
        return folder
    }

    fun file(workspace: String, copy: DraftCopy): File =
        File(folder(workspace), if (copy == DraftCopy.SAVED) "current.bin" else "pending.bin")

    fun read(file: File): ByteArray? {
        val found = attributes(file) ?: return null
        check(found.isRegularFile && !found.isSymbolicLink) { "恢复草稿不是普通文件，已保留" }
        return FileInputStream(file).use { input ->
            val length = input.channel.size()
            require(length in 0..DraftFrame.RESOURCE_LIMIT.toLong()) { "草稿资源超过读取上限，已保留" }
            val bytes = ByteArray(length.toInt())
            DataInputStream(input).readFully(bytes)
            check(input.read() == -1) { "草稿资源在读取期间增长" }
            bytes
        }
    }

    fun cleanup(workspace: String) {
        val folder = folder(workspace)
        if (attributes(folder) != null && checkNotNull(folder.listFiles()).isEmpty()) {
            Files.delete(folder.toPath())
            FileResources.syncDirectory(root)
        }
    }

    private fun attributes(file: File): BasicFileAttributes? =
        try {
            Files.readAttributes(
                file.toPath(),
                BasicFileAttributes::class.java,
                LinkOption.NOFOLLOW_LINKS,
            )
        } catch (_: NoSuchFileException) {
            null
        }

    private companion object {
        const val MAX_NAMESPACES = 16
        const val MAX_COMPONENT_LENGTH = 80
    }
}

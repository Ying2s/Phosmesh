package com.dian.data

import android.system.Os
import android.system.OsConstants
import com.dian.model.DraftCopy
import com.dian.model.RecoverableDraft
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal class PrivateDraftStore(files: File) {
    private val directory = DraftDirectory(files)

    fun candidates(): List<RecoverableDraft> =
        directory.namespaces().flatMap { folder ->
            DraftCopy.entries.mapNotNull { copy ->
                val bytes =
                    directory.read(directory.file(folder.name, copy)) ?: return@mapNotNull null
                val guard = DraftFrame.guard(bytes)
                try {
                    val frame = DraftFrame.read(bytes, false)
                    RecoverableDraft.Ready(folder.name, copy, guard, frame.treeUri)
                } catch (failure: IOException) {
                    RecoverableDraft.Damaged(folder.name, copy, guard, failure.message ?: "草稿资源被截断")
                } catch (failure: IllegalArgumentException) {
                    RecoverableDraft.Damaged(
                        folder.name,
                        copy,
                        guard,
                        failure.message ?: "草稿资源格式无效",
                    )
                } catch (failure: IllegalStateException) {
                    RecoverableDraft.Damaged(folder.name, copy, guard, failure.message ?: "草稿资源不完整")
                }
            }
        }

    fun frame(candidate: RecoverableDraft.Ready): DraftFrame {
        val bytes =
            directory.read(directory.file(candidate.workspace, candidate.copy))
                ?: error("恢复草稿已不存在，请重新查看")
        check(DraftFrame.guard(bytes) == candidate.guard) { "草稿版本已变化，请重新查看" }
        val frame = DraftFrame.read(bytes)
        check(frame.treeUri == candidate.treeUri) { "草稿原目录已变化" }
        return frame
    }

    fun guards(workspace: String): Map<DraftCopy, String> =
        DraftCopy.entries
            .mapNotNull { copy ->
                directory.read(directory.file(workspace, copy))?.let {
                    copy to DraftFrame.guard(it)
                }
            }
            .toMap()

    fun write(workspace: String, bytes: ByteArray, expected: String?) {
        val folder = directory.folder(workspace, true)
        val current = directory.file(workspace, DraftCopy.SAVED)
        val pending = directory.file(workspace, DraftCopy.INTERRUPTED)
        check(directory.read(pending) == null) { "有中断草稿待处理，请先查看恢复副本" }
        check(directory.read(current)?.let(DraftFrame::guard) == expected) { "草稿保护版本已变化" }
        val descriptor =
            Os.open(
                pending.absolutePath,
                OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL,
                384,
            )
        FileOutputStream(descriptor).use {
            it.write(bytes)
            it.fd.sync()
        }
        FileResources.syncDirectory(folder)
        check(directory.read(current)?.let(DraftFrame::guard) == expected) { "草稿发布前保护版本已变化" }
        Files.move(
            pending.toPath(),
            current.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
        FileResources.syncDirectory(folder)
        check(directory.read(current)?.contentEquals(bytes) == true) { "草稿同步读回不一致" }
    }

    /** The caller has previewed these exact copies and explicitly chosen to discard the peer. */
    fun choose(candidate: RecoverableDraft.Ready, peers: Map<DraftCopy, String>) {
        check(guards(candidate.workspace) == peers && peers[candidate.copy] == candidate.guard) {
            "草稿版本已变化，请重新查看"
        }
        val current = directory.file(candidate.workspace, DraftCopy.SAVED)
        val pending = directory.file(candidate.workspace, DraftCopy.INTERRUPTED)
        if (candidate.copy == DraftCopy.INTERRUPTED) {
            Files.move(
                pending.toPath(),
                current.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } else if (peers.containsKey(DraftCopy.INTERRUPTED)) Files.delete(pending.toPath())
        FileResources.syncDirectory(directory.folder(candidate.workspace))
        check(guards(candidate.workspace) == mapOf(DraftCopy.SAVED to candidate.guard)) {
            "草稿选择未完成，副本已保留"
        }
    }

    fun discard(candidate: RecoverableDraft) {
        val file = directory.file(candidate.workspace, candidate.copy)
        check(directory.read(file)?.let(DraftFrame::guard) == candidate.guard) { "草稿版本已变化，请重新查看" }
        Files.delete(file.toPath())
        FileResources.syncDirectory(directory.folder(candidate.workspace))
        check(directory.read(file) == null) { "草稿删除读回失败" }
        directory.cleanup(candidate.workspace)
    }

    fun clearOwned(workspace: String, owned: Set<String>) {
        val observed = guards(workspace)
        check(observed.values.all { it in owned }) { "草稿存在未查看的变化，已保留" }
        for ((copy, guard) in observed) {
            discard(RecoverableDraft.Damaged(workspace, copy, guard, "明确放弃或笔记保存后的资源清理"))
        }
    }
}

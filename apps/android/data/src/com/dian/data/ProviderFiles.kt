package com.dian.data

import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files

internal class ProviderFiles(private val directory: ProviderDirectory) {
    private fun name(value: String) {
        val reserved = value.isBlank() || value == "." || value == ".."
        val unsafe = '/' in value || '\\' in value || value.any { it.isISOControl() }
        require(!reserved && !unsafe) { "无效文件名" }
    }

    fun create(parentId: String, mime: String, displayName: String): String {
        name(displayName)
        val parent = directory.file(parentId)
        val created = File(parent, displayName)
        synchronized(resourceLock(directory.base)) {
            check(!created.exists()) { "同名资源已经存在" }
            if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                check(created.mkdir()) { "目录创建失败" }
            } else {
                check(created.createNewFile()) { "文档创建失败" }
                FileOutputStream(created, true).use { it.fd.sync() }
            }
            FileResources.syncDirectory(parent)
        }
        directory.notify(created)
        return directory.id(created)
    }

    fun rename(id: String, displayName: String): String {
        name(displayName)
        val original = directory.file(id)
        require(original != directory.base && original != directory.restores) { "不能重命名工作区根目录" }
        val parent = checkNotNull(original.parentFile) { "缺少父目录" }
        val renamed = File(parent, displayName)
        synchronized(resourceLock(directory.base)) {
            check(!renamed.exists()) { "同名资源已经存在" }
            Files.move(original.toPath(), renamed.toPath())
            FileResources.syncDirectory(parent)
        }
        val renamedId = directory.id(renamed)
        directory.notify(id)
        directory.notify(renamedId)
        return renamedId
    }

    fun delete(id: String) {
        val target = directory.file(id)
        require(target != directory.base && target != directory.restores) { "不能删除工作区根目录" }
        val parent = checkNotNull(target.parentFile) { "缺少父目录" }
        synchronized(resourceLock(directory.base)) {
            check(target.delete()) { "删除失败；目录必须为空" }
            FileResources.syncDirectory(parent)
        }
        directory.notify(parent)
    }

    fun open(id: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        signal?.throwIfCanceled()
        val target = directory.file(id)
        require(target.isFile) { "文档不是普通文件" }
        return ParcelFileDescriptor.open(
            target,
            ParcelFileDescriptor.parseMode(mode),
            Handler(Looper.getMainLooper()),
        ) { error ->
            if (error != null)
                Log.e("DianDocuments", "External descriptor closed with an error", error)
            if ('w' in mode || 'a' in mode) directory.notify(target)
        }
    }
}

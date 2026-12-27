package com.dian.data

import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.DocumentsContract
import android.provider.DocumentsProvider

/** Owned SAF provider. Resource calls explicitly sync files and directory entries. */
class DianDocumentsProvider : DocumentsProvider() {
    private lateinit var directory: ProviderDirectory
    private lateinit var files: ProviderFiles

    override fun onCreate(): Boolean {
        val owner = context ?: return false
        directory = ProviderDirectory(owner)
        files = ProviderFiles(directory)
        return true
    }

    override fun queryRoots(projection: Array<out String>?): Cursor = directory.roots(projection)

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val target = directory.file(documentId)
        require(target.exists()) { "文档不存在" }
        return MatrixCursor(projection ?: ProviderDirectory.DOCUMENT_COLUMNS).also {
            directory.row(it, target)
        }
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val children = checkNotNull(directory.file(parentDocumentId).listFiles()) { "目录枚举失败" }
        return MatrixCursor(projection ?: ProviderDirectory.DOCUMENT_COLUMNS).also { cursor ->
            for (child in children.sortedBy { it.name }) {
                directory.file(directory.id(child))
                directory.row(cursor, child)
            }
        }
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        directory
            .file(documentId)
            .canonicalPath
            .startsWith(directory.file(parentDocumentId).canonicalPath + java.io.File.separator)

    override fun createDocument(
        parentDocumentId: String,
        mimeType: String,
        displayName: String,
    ): String = files.create(parentDocumentId, mimeType, displayName)

    override fun renameDocument(documentId: String, displayName: String): String =
        files.rename(documentId, displayName)

    override fun deleteDocument(documentId: String) = files.delete(documentId)

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?,
    ): ParcelFileDescriptor = files.open(documentId, mode, signal)

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (!method.startsWith("dian.")) return super.call(method, arg, extras)
        if (Binder.getCallingUid() != Process.myUid()) throw SecurityException("仅 Dian 可执行资源事务")
        return resourceCall(directory, method, arg, extras)
    }

    companion object {
        const val AUTHORITY = "com.dian.workspace"

        fun initialUri(): Uri =
            DocumentsContract.buildDocumentUri(AUTHORITY, ProviderDirectory.ROOT)

        fun restoresUri(): Uri =
            DocumentsContract.buildDocumentUri(AUTHORITY, ProviderDirectory.RESTORES)
    }
}

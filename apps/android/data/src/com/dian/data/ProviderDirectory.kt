package com.dian.data

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import java.io.File
import java.io.FileNotFoundException

internal class ProviderDirectory(private val context: Context) {
    val base = File(context.filesDir, "workspace")
    val restores = File(context.filesDir, "restored-workspaces")
    private val appName: String
        get() = context.applicationInfo.loadLabel(context.packageManager).toString()

    init {
        check(base.exists() || base.mkdir()) { "工作区目录创建失败" }
        FileResources.syncDirectory(context.filesDir)
        check(base.isDirectory) { "工作区根不是目录" }
        check(restores.exists() || restores.mkdir()) { "恢复目录创建失败" }
        check(restores.isDirectory) { "恢复根不是目录" }
        FileResources.syncDirectory(context.filesDir)
    }

    fun file(id: String): File =
        when {
            id == ROOT -> base
            id == RESTORES -> restores
            id.startsWith("$RESTORES/") ->
                FileResources(restores).resolve(id.removePrefix("$RESTORES/"))
            id.startsWith("$ROOT/") -> FileResources(base).resolve(id.removePrefix("$ROOT/"))
            else -> throw FileNotFoundException("未知文档身份")
        }

    fun id(file: File): String =
        when {
            file == base -> ROOT
            file == restores -> RESTORES
            file.canonicalPath.startsWith(restores.canonicalPath + File.separator) ->
                "$RESTORES/${file.relativeTo(restores).invariantSeparatorsPath}"
            else -> "$ROOT/${file.relativeTo(base).invariantSeparatorsPath}"
        }

    fun notify(documentId: String) {
        context.contentResolver.notifyChange(
            DocumentsContract.buildDocumentUri(DianDocumentsProvider.AUTHORITY, documentId),
            null,
        )
    }

    fun notify(file: File) = notify(id(file))

    fun row(cursor: MatrixCursor, file: File) {
        val values =
            mapOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID to id(file),
                DocumentsContract.Document.COLUMN_DISPLAY_NAME to
                    if (file == base) "$appName 工作区" else file.name,
                DocumentsContract.Document.COLUMN_MIME_TYPE to mime(file),
                DocumentsContract.Document.COLUMN_SIZE to if (file.isFile) file.length() else null,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED to file.lastModified(),
                DocumentsContract.Document.COLUMN_FLAGS to flags(file),
            )
        cursor.addRow(cursor.columnNames.map { values[it] })
    }

    private fun mime(file: File): String =
        when {
            file.isDirectory -> DocumentsContract.Document.MIME_TYPE_DIR
            file.extension.equals("pdf", true) -> "application/pdf"
            file.hasMarkdownExtension() -> "text/markdown"
            else -> "application/octet-stream"
        }

    private fun flags(file: File): Int =
        when {
            file == base || file == restores -> DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE
            file.isDirectory ->
                DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE or
                    DocumentsContract.Document.FLAG_SUPPORTS_RENAME or
                    DocumentsContract.Document.FLAG_SUPPORTS_DELETE
            else ->
                DocumentsContract.Document.FLAG_SUPPORTS_WRITE or
                    DocumentsContract.Document.FLAG_SUPPORTS_RENAME or
                    DocumentsContract.Document.FLAG_SUPPORTS_DELETE
        }

    fun roots(projection: Array<out String>?): Cursor {
        val values =
            mapOf(
                DocumentsContract.Root.COLUMN_ROOT_ID to ROOT,
                DocumentsContract.Root.COLUMN_DOCUMENT_ID to ROOT,
                DocumentsContract.Root.COLUMN_TITLE to appName,
                DocumentsContract.Root.COLUMN_SUMMARY to "离线 Markdown 与图谱",
                DocumentsContract.Root.COLUMN_FLAGS to
                    (DocumentsContract.Root.FLAG_SUPPORTS_CREATE or
                        DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD or
                        DocumentsContract.Root.FLAG_LOCAL_ONLY),
                DocumentsContract.Root.COLUMN_ICON to android.R.drawable.ic_menu_agenda,
                DocumentsContract.Root.COLUMN_MIME_TYPES to "*/*",
                DocumentsContract.Root.COLUMN_AVAILABLE_BYTES to
                    checkNotNull(context.getSystemService(StorageManager::class.java))
                        .getAllocatableBytes(StorageManager.UUID_DEFAULT),
            )
        return MatrixCursor(projection ?: ROOT_COLUMNS).also {
            it.addRow(it.columnNames.map(values::get))
            val restored =
                values +
                    mapOf(
                        DocumentsContract.Root.COLUMN_ROOT_ID to RESTORES,
                        DocumentsContract.Root.COLUMN_DOCUMENT_ID to RESTORES,
                        DocumentsContract.Root.COLUMN_TITLE to "$appName 恢复目录",
                    )
            it.addRow(it.columnNames.map(restored::get))
        }
    }

    companion object {
        const val ROOT = "workspace"
        const val RESTORES = "restores"
        val DOCUMENT_COLUMNS =
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_FLAGS,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            )
        private val ROOT_COLUMNS =
            arrayOf(
                DocumentsContract.Root.COLUMN_ROOT_ID,
                DocumentsContract.Root.COLUMN_DOCUMENT_ID,
                DocumentsContract.Root.COLUMN_TITLE,
                DocumentsContract.Root.COLUMN_SUMMARY,
                DocumentsContract.Root.COLUMN_FLAGS,
                DocumentsContract.Root.COLUMN_ICON,
                DocumentsContract.Root.COLUMN_MIME_TYPES,
                DocumentsContract.Root.COLUMN_AVAILABLE_BYTES,
            )
    }
}

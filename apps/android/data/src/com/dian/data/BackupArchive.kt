package com.dian.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.InputStream

internal fun ownedBackupFile(context: Context, uri: Uri): File {
    require(uri.authority == DianDocumentsProvider.AUTHORITY) { "请选择 Phosmesh 提供方以核验真实同步能力" }
    val id =
        if (DocumentsContract.isDocumentUri(context, uri)) DocumentsContract.getDocumentId(uri)
        else DocumentsContract.getTreeDocumentId(uri)
    return ProviderDirectory(context).file(id)
}

/** Archive descriptor I/O stays bounded; format interpretation belongs to Rust. */
internal class BackupArchive(
    private val context: Context,
    private val uri: Uri,
    private val source: File?,
) : AutoCloseable {
    private var input: InputStream? = null
    private var readOffset = 0L
    private var output: BackupFileTree? = null

    fun create() {
        check(output == null) { "备份输出已经开始" }
        val file = ownedBackupFile(context, uri)
        requireRegular(file)
        val withinSource =
            source?.let { file.canonicalPath.startsWith(it.canonicalPath + File.separator) } == true
        require(!withinSource && file != source) { "备份文件必须位于当前工作区之外" }
        check(file.length() == 0L) { "备份只能写入新建空文件，不能覆盖已有文件" }
        output = BackupFileTree(checkNotNull(file.parentFile))
    }

    fun read(offset: Long, limit: Int): ByteArray {
        require(offset >= 0) { "无效档案偏移" }
        if (input == null || offset != readOffset) {
            input?.close()
            input = checkNotNull(context.contentResolver.openInputStream(uri)) { "档案无法读取" }
            readOffset = 0
            while (readOffset < offset) {
                val bytes =
                    readChunk(
                        checkNotNull(input),
                        minOf(BACKUP_CHUNK.toLong(), offset - readOffset).toInt(),
                    )
                check(bytes.isNotEmpty()) { "档案在指定偏移前已结束" }
                readOffset += bytes.size
            }
        }
        return readChunk(checkNotNull(input), limit).also { readOffset += it.size }
    }

    fun append(offset: Long, bytes: ByteArray) {
        val tree = checkNotNull(output) { "备份输出尚未准入" }
        tree.append(ownedBackupFile(context, uri).name, offset, bytes)
    }

    fun sync() {
        checkNotNull(output) { "备份输出尚未准入" }.sync(ownedBackupFile(context, uri).name)
    }

    override fun close() {
        input?.close()
        input = null
    }
}

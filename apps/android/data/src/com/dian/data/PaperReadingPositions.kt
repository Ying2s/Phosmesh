package com.dian.data

import android.content.Context
import android.util.AtomicFile
import androidx.core.util.tryWrite
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val readingPositionIo = Dispatchers.IO.limitedParallelism(1)

/** Device-local reading state, scoped by workspace and managed PDF path. */
class PaperReadingPositions(context: Context) {
    private val directory = File(context.applicationContext.filesDir, "paper-reading-positions")

    suspend fun read(workspace: String, path: String): Int? =
        withContext(readingPositionIo) {
            val record = record(workspace, path)
            try {
                readPage(record)
            } catch (missing: FileNotFoundException) {
                if (record.baseFile.exists()) throw missing
                null
            }
        }

    suspend fun save(workspace: String, path: String, page: Int) {
        require(page > 0) { "PDF 阅读页码无效" }
        withContext(readingPositionIo) {
            val record = record(workspace, path)
            record.tryWrite { DataOutputStream(it).writeInt(page) }
            if (readPage(record) != page) throw IOException("无法保存 PDF 阅读位置")
        }
    }

    private fun readPage(record: AtomicFile): Int =
        DataInputStream(record.openRead()).use { input ->
            val page = input.readInt()
            if (page <= 0 || input.read() != -1) throw IOException("PDF 阅读位置记录无效")
            page
        }

    private fun record(workspace: String, path: String): AtomicFile {
        require(workspace.isNotBlank() && path.startsWith("assets/papers/")) { "PDF 阅读位置缺少有效来源" }
        require(workspace.none(Char::isISOControl) && path.none(Char::isISOControl)) {
            "PDF 阅读位置来源无效"
        }
        val key = "${workspace.length}:$workspace$path".toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(key)
        return AtomicFile(File(directory, hash.toHexString()))
    }
}

package com.dian.app

import com.dian.model.PaperRegion
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val MAX_INDEX_BYTES = 16 * 1024 * 1024
private const val MAX_INDEX_LINES = 100_000
private const val MAX_INDEX_PAGES = 10_000

/** Local, rebuildable cache. Only complete indexes keyed by the source bytes are visible. */
internal class PaperOcrIndex private constructor(private val pages: List<List<RecognizedLine>>) {
    fun matches(page: Int, query: String): List<PaperSearchMatch> {
        require(
            query.isNotBlank() &&
                query.length <= MAX_PAPER_SEARCH_QUERY &&
                query.none(Char::isISOControl)
        ) {
            "PDF 搜索词无效或过长"
        }
        return pages[page - 1]
            .mapIndexedNotNull { index, line ->
                if (line.value.contains(query, ignoreCase = true))
                    PaperSearchMatch(index, listOf(line.region))
                else null
            }
            .also { require(it.size <= MAX_PAPER_SEARCH_MATCHES) { "本页匹配过多，请缩小搜索范围" } }
    }

    companion object {
        suspend fun load(cache: File, file: File, total: Int): PaperOcrIndex? =
            withContext(Dispatchers.IO) {
                val target = indexFile(cache, file)
                if (!target.exists()) return@withContext null
                require(target.length() in 1..MAX_INDEX_BYTES.toLong()) { "识别缓存大小异常，请重建" }
                DataInputStream(target.inputStream().buffered()).use { input ->
                    require(total in 1..MAX_INDEX_PAGES && input.readInt() == total) {
                        "识别页数不匹配，请重建"
                    }
                    var remaining = MAX_INDEX_LINES
                    val pages =
                        List(total) {
                            val count = input.readInt()
                            require(count in 0..remaining) { "识别行数异常，请重建" }
                            remaining -= count
                            List(count) { input.readLineRecord() }
                        }
                    require(input.read() == -1) { "识别缓存损坏，请重建" }
                    PaperOcrIndex(pages)
                }
            }

        suspend fun build(
            cache: File,
            file: File,
            total: Int,
            progress: (Int) -> Unit,
        ): PaperOcrIndex =
            withContext(Dispatchers.IO) {
                require(total in 1..MAX_INDEX_PAGES) { "文档页数过多，请分册识别" }
                val target = indexFile(cache, file)
                val temp = File.createTempFile("scan-", ".part", cache)
                try {
                    val pages = mutableListOf<List<RecognizedLine>>()
                    PaperRecognizer().use { reader ->
                        DataOutputStream(temp.outputStream().buffered()).use { output ->
                            output.writeInt(total)
                            var remaining = MAX_INDEX_LINES
                            for (page in 1..total) {
                                ensureActive()
                                val lines = reader.read(file, page)
                                remaining -= lines.size
                                require(remaining >= 0) { "识别文字过多，请分册识别" }
                                output.writeInt(lines.size)
                                lines.forEach { output.writeLineRecord(it) }
                                require(output.size() <= MAX_INDEX_BYTES) { "识别缓存过大，请分册识别" }
                                pages.add(lines)
                                withContext(Dispatchers.Main) { progress(page) }
                            }
                        }
                    }
                    require(indexFile(cache, file) == target) { "文档已更改，请重新识别" }
                    ensureActive()
                    if (!temp.renameTo(target)) throw IOException("无法保存识别索引")
                    PaperOcrIndex(pages)
                } finally {
                    if (temp.exists() && !temp.delete()) temp.deleteOnExit()
                }
            }
    }
}

private fun indexFile(cache: File, file: File): File {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return File(cache, "ocr-1-" + digest.digest().toHexString())
}

private fun DataInputStream.readLineRecord(): RecognizedLine =
    RecognizedLine(readUTF(), PaperRegion(readInt(), readInt(), readInt(), readInt()))

private fun DataOutputStream.writeLineRecord(line: RecognizedLine) {
    writeUTF(line.value)
    with(line.region) {
        writeInt(left)
        writeInt(top)
        writeInt(right)
        writeInt(bottom)
    }
}

package com.dian.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** Platform envelope: only a resource URI and opaque Rust bytes, never business fields. */
internal data class DraftFrame(val treeUri: String, val source: String) {
    fun bytes(): ByteArray {
        val uri = treeUri.toByteArray(StandardCharsets.UTF_8)
        val record = source.toByteArray(StandardCharsets.UTF_8)
        require(uri.isNotEmpty() && uri.size <= URI_LIMIT) { "草稿目录地址超限" }
        require(record.size <= RESOURCE_LIMIT) { "恢复草稿资源超过读取上限" }
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use {
            it.write(MAGIC)
            it.writeInt(1)
            it.writeInt(uri.size)
            it.writeInt(record.size)
            it.write(uri)
            it.write(record)
        }
        return output.toByteArray()
    }

    companion object {
        const val RESOURCE_LIMIT = 64 * 1024 * 1024
        private const val URI_LIMIT = 16384
        private val MAGIC = "PhosmeshDraft\u0000".toByteArray(StandardCharsets.US_ASCII)

        fun read(bytes: ByteArray, includeSource: Boolean = true): DraftFrame =
            DataInputStream(ByteArrayInputStream(bytes)).use {
                val magic = ByteArray(MAGIC.size)
                it.readFully(magic)
                require(magic.contentEquals(MAGIC) && it.readInt() == 1) { "未知恢复草稿资源格式，已保留" }
                val uriLength = it.readInt()
                val length = it.readInt()
                require(uriLength in 1..URI_LIMIT && length in 0..RESOURCE_LIMIT) { "草稿资源长度无效" }
                val uri = ByteArray(uriLength)
                it.readFully(uri)
                val source =
                    if (includeSource) {
                        val content = ByteArray(length)
                        it.readFully(content)
                        utf8(content)
                    } else {
                        check(it.skipBytes(length) == length) { "恢复草稿资源被截断" }
                        ""
                    }
                check(it.read() == -1) { "草稿资源包含未识别的尾部字节，已保留" }
                DraftFrame(utf8(uri), source)
            }

        fun guard(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
                "%02x".format(it)
            }

        private fun utf8(bytes: ByteArray): String =
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
    }
}

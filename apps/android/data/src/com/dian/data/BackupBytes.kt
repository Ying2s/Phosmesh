package com.dian.data

import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes

internal const val BACKUP_CHUNK = 65536
private const val BYTE_MASK = 255
private const val NIBBLE_MASK = 15
private const val NIBBLE_BITS = 4
private const val HEX_RADIX = 16

internal fun requireRegular(file: File) {
    val attrs =
        Files.readAttributes(
            file.toPath(),
            BasicFileAttributes::class.java,
            LinkOption.NOFOLLOW_LINKS,
        )
    require(attrs.isRegularFile && !attrs.isSymbolicLink) { "备份资源不是普通文件" }
}

internal fun readChunk(input: InputStream, limit: Int): ByteArray {
    require(limit in 1..BACKUP_CHUNK) { "无效的备份块大小" }
    val bytes = ByteArray(limit)
    var total = 0
    while (total < limit) {
        val n = input.read(bytes, total, limit - total)
        if (n < 0) break
        check(n > 0) { "备份资源读取没有进展" }
        total += n
    }
    return if (total == limit) bytes else bytes.copyOf(total)
}

internal fun bytesHex(bytes: ByteArray): String =
    buildString(bytes.size * 2) {
        val digits = "0123456789abcdef"
        bytes.forEach { byte ->
            val value = byte.toInt() and BYTE_MASK
            append(digits[value shr NIBBLE_BITS])
            append(digits[value and NIBBLE_MASK])
        }
    }

internal fun hexBytes(hex: String): ByteArray {
    require(hex.length <= 2 * BACKUP_CHUNK && hex.length % 2 == 0) { "备份数据块超限或不完整" }
    return ByteArray(hex.length / 2) { index ->
        ((hex[index * 2].digitToInt(HEX_RADIX) shl NIBBLE_BITS) or
                hex[index * 2 + 1].digitToInt(HEX_RADIX))
            .toByte()
    }
}

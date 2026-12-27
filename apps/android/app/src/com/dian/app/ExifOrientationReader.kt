package com.dian.app

import java.io.File
import java.io.IOException

internal const val EXIF_NORMAL = 1
internal const val EXIF_FLIP_H = 2
internal const val EXIF_ROTATE_180 = 3
internal const val EXIF_FLIP_V = 4
internal const val EXIF_TRANSPOSE = 5
internal const val EXIF_ROTATE_90 = 6
internal const val EXIF_TRANSVERSE = 7
internal const val EXIF_ROTATE_270 = 8

private const val MAX_HEADER_SCAN_BYTES = 256 * 1024
private const val BYTE_MASK = 0xFF
private const val SHORT_HIGH_SHIFT = 8
private const val WORD_HIGH_SHIFT = 16
private const val DWORD_HIGH_SHIFT = 24
private const val JPEG_MARKER_PREFIX = 0xFF
private const val JPEG_SOI = 0xD8
private const val JPEG_EOI = 0xD9
private const val JPEG_SOS = 0xDA
private const val JPEG_APP1 = 0xE1
private const val EXIF_HEADER_LEN = 6
private const val TIFF_MAGIC = 0x2A
private const val TIFF_HEADER_MIN = 8
private const val IFD_ENTRY_SIZE = 12
private const val IFD_VALUE_OFFSET = 8
private const val TAG_ORIENTATION = 0x0112
private const val TYPE_SHORT = 3
private const val MAX_IFD_ENTRIES = 128
private const val WEBP_HEADER_MIN = 12
private const val CHUNK_HEADER_LEN = 8
private const val TAG_FOUR_BYTES = 4
private const val BYTE_INDEX_TWO = 2
private const val BYTE_INDEX_THREE = 3

internal fun readExifOrientation(file: File): Int =
    try {
        val bytes = readHeaderBytes(file)
        val jpeg =
            bytes.size >= BYTE_INDEX_TWO &&
                (bytes[0].toInt() and BYTE_MASK) == JPEG_MARKER_PREFIX &&
                (bytes[1].toInt() and BYTE_MASK) == JPEG_SOI
        val webp =
            bytes.size >= WEBP_HEADER_MIN &&
                matchesAscii(bytes, 0, "RIFF") &&
                matchesAscii(bytes, CHUNK_HEADER_LEN, "WEBP")
        when {
            jpeg -> findJpegExif(bytes)
            webp -> findWebpExif(bytes)
            else -> EXIF_NORMAL
        }
    } catch (_: IOException) {
        EXIF_NORMAL
    } catch (_: IllegalArgumentException) {
        EXIF_NORMAL
    }

private fun readHeaderBytes(file: File): ByteArray {
    val limit = file.length().coerceAtMost(MAX_HEADER_SCAN_BYTES.toLong()).toInt()
    val buffer = ByteArray(limit)
    file.inputStream().use { stream ->
        var total = 0
        while (total < limit) {
            val read = stream.read(buffer, total, limit - total)
            if (read < 0) break
            total += read
        }
        return if (total == limit) buffer else buffer.copyOf(total)
    }
}

private fun findJpegExif(bytes: ByteArray): Int {
    var pos = BYTE_INDEX_TWO
    var orientation = EXIF_NORMAL
    var done = false
    while (!done && pos + 1 < bytes.size) {
        while (pos < bytes.size && (bytes[pos].toInt() and BYTE_MASK) == JPEG_MARKER_PREFIX) pos++
        val marker = if (pos < bytes.size) bytes[pos++].toInt() and BYTE_MASK else 0
        val stop = marker == JPEG_EOI || marker == JPEG_SOS || marker == 0
        if (stop || pos + BYTE_INDEX_TWO > bytes.size) {
            done = true
        } else {
            val segLen = readU16(bytes, pos, littleEndian = false)
            if (segLen < BYTE_INDEX_TWO || pos + segLen > bytes.size) {
                done = true
            } else if (
                marker == JPEG_APP1 && matchesAscii(bytes, pos + BYTE_INDEX_TWO, "Exif\u0000\u0000")
            ) {
                orientation =
                    parseTiffOrientation(
                        bytes,
                        pos + BYTE_INDEX_TWO + EXIF_HEADER_LEN,
                        pos + segLen,
                    )
                done = true
            } else {
                pos += segLen
            }
        }
    }
    return orientation
}

private fun findWebpExif(bytes: ByteArray): Int {
    var pos = WEBP_HEADER_MIN
    while (pos + CHUNK_HEADER_LEN <= bytes.size) {
        val start = pos + CHUNK_HEADER_LEN
        val len = readU32(bytes, pos + TAG_FOUR_BYTES, littleEndian = true)
        if (len !in 1..(bytes.size - start)) break
        val payloadEnd = start + len
        if (len >= TIFF_HEADER_MIN && matchesAscii(bytes, pos, "EXIF")) {
            val tiff =
                if (matchesAscii(bytes, start, "Exif\u0000\u0000")) start + EXIF_HEADER_LEN
                else start
            return parseTiffOrientation(bytes, tiff, payloadEnd)
        }
        pos = payloadEnd + (len and 1)
    }
    return EXIF_NORMAL
}

private fun parseTiffOrientation(bytes: ByteArray, tiffStart: Int, limit: Int): Int {
    val validHeader = tiffStart >= 0 && tiffStart + TIFF_HEADER_MIN <= limit
    val little =
        validHeader &&
            matchesAscii(bytes, tiffStart, "II") &&
            readU16(bytes, tiffStart + BYTE_INDEX_TWO, true) == TIFF_MAGIC
    val big =
        validHeader &&
            matchesAscii(bytes, tiffStart, "MM") &&
            readU16(bytes, tiffStart + BYTE_INDEX_TWO, false) == TIFF_MAGIC
    return if (little || big) searchIfdEntries(bytes, tiffStart, limit, little) else EXIF_NORMAL
}

private fun searchIfdEntries(
    bytes: ByteArray,
    tiffStart: Int,
    limit: Int,
    little: Boolean,
): Int {
    val ifdRel = readU32(bytes, tiffStart + TAG_FOUR_BYTES, little)
    if (ifdRel !in TIFF_HEADER_MIN..(limit - tiffStart - BYTE_INDEX_TWO)) return EXIF_NORMAL
    val ifdStart = tiffStart + ifdRel
    val count = readU16(bytes, ifdStart, little).coerceAtMost(MAX_IFD_ENTRIES)
    var index = 0
    var result = EXIF_NORMAL
    var done = false
    while (!done && index < count) {
        val entry = ifdStart + BYTE_INDEX_TWO + index * IFD_ENTRY_SIZE
        if (entry + IFD_ENTRY_SIZE > limit) {
            done = true
        } else if (
            readU16(bytes, entry, little) == TAG_ORIENTATION &&
                readU16(bytes, entry + BYTE_INDEX_TWO, little) == TYPE_SHORT
        ) {
            val value = readU16(bytes, entry + IFD_VALUE_OFFSET, little)
            if (value in EXIF_NORMAL..EXIF_ROTATE_270) result = value
            done = true
        } else {
            index++
        }
    }
    return result
}

private fun matchesAscii(bytes: ByteArray, offset: Int, expected: String): Boolean =
    offset >= 0 &&
        offset + expected.length <= bytes.size &&
        expected.indices.all { i -> (bytes[offset + i].toInt() and BYTE_MASK) == expected[i].code }

private fun readU16(bytes: ByteArray, offset: Int, littleEndian: Boolean): Int {
    val b0 = bytes[offset].toInt() and BYTE_MASK
    val b1 = bytes[offset + 1].toInt() and BYTE_MASK
    return if (littleEndian) b0 or (b1 shl SHORT_HIGH_SHIFT) else (b0 shl SHORT_HIGH_SHIFT) or b1
}

private fun readU32(bytes: ByteArray, offset: Int, littleEndian: Boolean): Int {
    val b0 = bytes[offset].toInt() and BYTE_MASK
    val b1 = bytes[offset + 1].toInt() and BYTE_MASK
    val b2 = bytes[offset + BYTE_INDEX_TWO].toInt() and BYTE_MASK
    val b3 = bytes[offset + BYTE_INDEX_THREE].toInt() and BYTE_MASK
    return if (littleEndian) {
        b0 or (b1 shl SHORT_HIGH_SHIFT) or (b2 shl WORD_HIGH_SHIFT) or (b3 shl DWORD_HIGH_SHIFT)
    } else {
        (b0 shl DWORD_HIGH_SHIFT) or (b1 shl WORD_HIGH_SHIFT) or (b2 shl SHORT_HIGH_SHIFT) or b3
    }
}

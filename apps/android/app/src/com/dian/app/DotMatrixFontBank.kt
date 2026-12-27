package com.dian.app

import android.content.Context
import java.util.concurrent.atomic.AtomicReference

private const val FONT_HEADER_BYTES = 8
private const val FONT_RECORD_META_BYTES = 3
private const val FONT_VERSION_V1 = 1
private const val FONT_ROWS_12 = 12
private const val FONT_ROWS_16 = 16
private const val BYTE_MASK = 0xFF
private const val BYTE_SHIFT = 8
private const val MAGIC_P = 'P'.code.toByte()
private const val MAGIC_M = 'M'.code.toByte()
private const val MAGIC_B = 'B'.code.toByte()
private const val MAGIC_F = 'F'.code.toByte()
private const val MAGIC_IDX_0 = 0
private const val MAGIC_IDX_1 = 1
private const val MAGIC_IDX_2 = 2
private const val MAGIC_IDX_3 = 3
private const val HEADER_VERSION_IDX = 4
private const val HEADER_ROWS_IDX = 5
private const val HEADER_COUNT_HI_IDX = 6
private const val HEADER_COUNT_LO_IDX = 7

internal data class BitmapGlyph(val advance: Int, val dots: List<DotCoord>)

internal object DotMatrixFontBank {
    private val appContext = AtomicReference<Context?>(null)
    private val table12 = AtomicReference<PackedBitmapFont?>(null)
    private val table16 = AtomicReference<PackedBitmapFont?>(null)

    fun init(context: Context) {
        appContext.compareAndSet(null, context.applicationContext)
    }

    fun hasTable(rows: Int): Boolean = resolveTable(rows) != null

    fun lookup(ch: Char, rows: Int): BitmapGlyph? = resolveTable(rows)?.lookup(ch.code)

    private fun resolveTable(rows: Int): PackedBitmapFont? =
        when (rows) {
            FONT_ROWS_12 -> loadCached(table12, R.raw.dot_font_12, FONT_ROWS_12)
            FONT_ROWS_16 -> loadCached(table16, R.raw.dot_font_16, FONT_ROWS_16)
            else -> null
        }

    private fun loadCached(
        slot: AtomicReference<PackedBitmapFont?>,
        rawResId: Int,
        expectedRows: Int,
    ): PackedBitmapFont? {
        val existing = slot.get()
        val loaded =
            if (existing != null) {
                existing
            } else {
                val ctx = appContext.get()
                val parsed = ctx?.let { context ->
                    runCatching {
                        context.resources.openRawResource(rawResId).use { it.readBytes() }
                    }
                        .getOrNull()
                        ?.let { parsePackedBitmapFont(it, expectedRows) }
                }
                if (parsed != null) slot.compareAndSet(null, parsed)
                slot.get() ?: parsed
            }
        return loaded
    }

    private fun parsePackedBitmapFont(bytes: ByteArray, expectedRows: Int): PackedBitmapFont? {
        val validHeader =
            bytes.size >= FONT_HEADER_BYTES &&
                bytes[MAGIC_IDX_0] == MAGIC_P &&
                bytes[MAGIC_IDX_1] == MAGIC_M &&
                bytes[MAGIC_IDX_2] == MAGIC_B &&
                bytes[MAGIC_IDX_3] == MAGIC_F &&
                (bytes[HEADER_VERSION_IDX].toInt() and BYTE_MASK) == FONT_VERSION_V1 &&
                (bytes[HEADER_ROWS_IDX].toInt() and BYTE_MASK) == expectedRows
        val count =
            if (validHeader) {
                ((bytes[HEADER_COUNT_HI_IDX].toInt() and BYTE_MASK) shl BYTE_SHIFT) or
                    (bytes[HEADER_COUNT_LO_IDX].toInt() and BYTE_MASK)
            } else {
                0
            }
        val expectedSize = FONT_HEADER_BYTES + count * (FONT_RECORD_META_BYTES + expectedRows * 2)
        return if (validHeader && count > 0 && bytes.size == expectedSize) {
            PackedBitmapFont(bytes, expectedRows, count)
        } else {
            null
        }
    }
}

private class PackedBitmapFont(
    private val data: ByteArray,
    private val rows: Int,
    private val count: Int,
) {
    private val recordBytes = FONT_RECORD_META_BYTES + rows * 2

    fun lookup(codePoint: Int): BitmapGlyph? {
        var lo = 0
        var hi = count - 1
        var matchIndex = -1
        while (lo <= hi && matchIndex < 0) {
            val mid = (lo + hi) ushr 1
            val midCode = readUint16(FONT_HEADER_BYTES + mid * recordBytes)
            when {
                midCode < codePoint -> lo = mid + 1
                midCode > codePoint -> hi = mid - 1
                else -> matchIndex = mid
            }
        }
        return if (matchIndex >= 0) decodeGlyph(matchIndex) else null
    }

    private fun decodeGlyph(index: Int): BitmapGlyph {
        val base = FONT_HEADER_BYTES + index * recordBytes
        val advance = (data[base + 2].toInt() and BYTE_MASK).coerceIn(1, rows)
        val topBit = rows - 1
        val dots = buildList {
            for (row in 0 until rows) {
                val mask = readUint16(base + FONT_RECORD_META_BYTES + row * 2)
                if (mask != 0) {
                    for (col in 0 until advance) {
                        if ((mask and (1 shl (topBit - col))) != 0) {
                            add(DotCoord(col, row))
                        }
                    }
                }
            }
        }
        return BitmapGlyph(advance = advance, dots = dots)
    }

    private fun readUint16(offset: Int): Int =
        ((data[offset].toInt() and BYTE_MASK) shl BYTE_SHIFT) or
            (data[offset + 1].toInt() and BYTE_MASK)
}

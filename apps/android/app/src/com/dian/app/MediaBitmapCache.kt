package com.dian.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val CACHE_CAPACITY_KB = 16 * 1024
private const val BYTES_PER_KB = 1024

internal object MediaBitmapCache {
    private val cache =
        object : LruCache<String, Bitmap>(CACHE_CAPACITY_KB) {
            override fun sizeOf(key: String, value: Bitmap): Int =
                (value.allocationByteCount / BYTES_PER_KB).coerceAtLeast(1)
        }

    suspend fun load(file: File, maxEdgePx: Int): Bitmap? {
        val result: Bitmap? =
            if (!file.isFile) {
                null
            } else {
                val key = "${file.absolutePath}|${file.length()}|${file.lastModified()}|$maxEdgePx"
                val cached = cache.get(key)?.takeIf { !it.isRecycled }
                cached
                    ?: withContext(Dispatchers.IO) {
                        runCatching { decodeSampled(file, maxEdgePx) }
                            .onFailure { if (it is CancellationException) throw it }
                            .getOrNull()
                            ?.also { cache.put(key, it) }
                    }
            }
        return result
    }

    private fun decodeSampled(file: File, maxEdgePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val decoded =
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                val options =
                    BitmapFactory.Options().apply {
                        inSampleSize =
                            computeSampleSize(bounds.outWidth, bounds.outHeight, maxEdgePx)
                    }
                BitmapFactory.decodeFile(file.absolutePath, options)
            } else {
                null
            }
        return decoded?.let { raw ->
            val orientation = readExifOrientation(file)
            val normalized = transformBitmapWithExif(raw, orientation, maxEdgePx)
            if (normalized !== raw && !raw.isRecycled) raw.recycle()
            normalized
        }
    }
}

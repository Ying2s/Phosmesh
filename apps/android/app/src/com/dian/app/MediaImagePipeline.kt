package com.dian.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MAX_INPUT_BYTES = 32L * 1024L * 1024L
private const val MAX_IMAGE_OUTPUT_BYTES = 8 * 1024 * 1024
private const val MAX_POSTER_OUTPUT_BYTES = 512 * 1024
internal const val MAX_IMAGE_LONG_EDGE_PX = 1600
internal const val MAX_POSTER_LONG_EDGE_PX = 640
private const val COPY_BUFFER_BYTES = 16 * 1024
private const val TURN_90 = 90f
private const val TURN_180 = 180f
private const val TURN_270 = 270f
private const val QUALITY_90 = 90
private const val QUALITY_82 = 82
private const val QUALITY_74 = 74
private const val QUALITY_65 = 65
private const val QUALITY_55 = 55
private const val QUALITY_45 = 45
private val QUALITY_STEPS =
    intArrayOf(QUALITY_90, QUALITY_82, QUALITY_74, QUALITY_65, QUALITY_55, QUALITY_45)

internal class EncodedMediaImage(
    val extension: String,
    val bytes: ByteArray,
    val label: String,
)

internal object MediaImagePipeline {
    suspend fun encodeUri(
        context: Context,
        uri: Uri,
        defaultLabel: String = "相册图片",
    ): Result<EncodedMediaImage> =
        withContext(Dispatchers.IO) {
            val stageDir = File(context.cacheDir, "image_stage").apply { mkdirs() }
            val tempFile = File(stageDir, "${UUID.randomUUID()}.tmp")
            try {
                val label = queryDisplayLabel(context, uri) ?: defaultLabel
                copyBoundedToTemp(context, uri, tempFile)
                Result.success(encodeTempFile(tempFile, label))
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: IOException) {
                Result.failure(failure)
            } catch (failure: SecurityException) {
                Result.failure(failure)
            } catch (failure: IllegalArgumentException) {
                Result.failure(failure)
            } catch (failure: IllegalStateException) {
                Result.failure(failure)
            } finally {
                tempFile.delete()
            }
        }

    suspend fun encodeCaptureFile(
        file: File,
        label: String = "拍照图片",
    ): Result<EncodedMediaImage> =
        withContext(Dispatchers.IO) {
            try {
                require(file.isFile) { "未找到拍照结果文件" }
                val len = file.length()
                require(len in 1L..MAX_INPUT_BYTES) {
                    if (len == 0L) "拍照图片为空" else "图片超过 32 MB 读取上限"
                }
                Result.success(encodeTempFile(file, label))
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: IOException) {
                Result.failure(failure)
            } catch (failure: IllegalArgumentException) {
                Result.failure(failure)
            } catch (failure: IllegalStateException) {
                Result.failure(failure)
            }
        }

    fun encodePosterBitmap(bitmap: Bitmap): Pair<String, ByteArray>? {
        val scaled =
            transformBitmapWithExif(
                bitmap = bitmap,
                orientation = EXIF_NORMAL,
                maxEdgePx = MAX_POSTER_LONG_EDGE_PX,
            )
        return try {
            val encoded = compressStepped(scaled, MAX_POSTER_OUTPUT_BYTES)
            if (encoded != null && verifyDecodable(encoded.second)) encoded else null
        } finally {
            if (scaled !== bitmap && !scaled.isRecycled) scaled.recycle()
        }
    }

    private fun encodeTempFile(file: File, label: String): EncodedMediaImage {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "无法识别或解码所选图片" }
        val sample = computeSampleSize(bounds.outWidth, bounds.outHeight, MAX_IMAGE_LONG_EDGE_PX)
        val decodeOpts =
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        val decoded =
            BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
                ?: throw IllegalArgumentException("图片解码失败")
        val orientation = readExifOrientation(file)
        val normalized = transformBitmapWithExif(decoded, orientation, MAX_IMAGE_LONG_EDGE_PX)
        if (normalized !== decoded && !decoded.isRecycled) decoded.recycle()
        return try {
            val compressed =
                compressStepped(normalized, MAX_IMAGE_OUTPUT_BYTES)
                    ?: throw IllegalArgumentException("图片压缩后仍超过 8 MB 上限")
            require(verifyDecodable(compressed.second)) { "压缩后的图片无法回读解码" }
            EncodedMediaImage(compressed.first, compressed.second, label)
        } finally {
            if (!normalized.isRecycled) normalized.recycle()
        }
    }

    private fun compressStepped(bitmap: Bitmap, maxBytes: Int): Pair<String, ByteArray>? {
        val (format, ext) = preferredFormat()
        val buffer = ByteArrayOutputStream()
        for (quality in QUALITY_STEPS) {
            buffer.reset()
            if (bitmap.compress(format, quality, buffer)) {
                val bytes = buffer.toByteArray()
                if (bytes.isNotEmpty() && bytes.size <= maxBytes) return ext to bytes
            }
        }
        return null
    }

    private fun verifyDecodable(bytes: ByteArray): Boolean {
        val check = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, check)
        return check.outWidth > 0 && check.outHeight > 0
    }

    private fun copyBoundedToTemp(context: Context, uri: Uri, destination: File) {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("无法读取所选图片内容")
        input.use { stream ->
            FileOutputStream(destination).use { output ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                var total = 0L
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    if (read == 0) throw IOException("图片读取没有进展")
                    total += read.toLong()
                    require(total <= MAX_INPUT_BYTES) { "原图超过 32 MB 读取上限" }
                    output.write(buffer, 0, read)
                }
                require(total > 0L) { "所选图片内容为空" }
            }
        }
    }

    private fun queryDisplayLabel(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.substringBeforeLast('.') else null
            }
    }
        .getOrNull()
        ?.takeIf { it.isNotBlank() }

    private fun preferredFormat(): Pair<Bitmap.CompressFormat, String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY to "webp"
        } else {
            Bitmap.CompressFormat.JPEG to "jpg"
        }
}

internal fun computeSampleSize(width: Int, height: Int, maxEdgePx: Int): Int {
    var sample = 1
    while (maxOf(width / (sample * 2), height / (sample * 2)) >= maxEdgePx) {
        sample *= 2
    }
    return sample
}

internal fun transformBitmapWithExif(bitmap: Bitmap, orientation: Int, maxEdgePx: Int?): Bitmap {
    val matrix = Matrix()
    val swapsAxes = applyOrientation(matrix, orientation)
    val rotatedWidth = if (swapsAxes) bitmap.height else bitmap.width
    val rotatedHeight = if (swapsAxes) bitmap.width else bitmap.height
    val maxRotated = maxOf(rotatedWidth, rotatedHeight)
    val needsScale = maxEdgePx != null && maxRotated > maxEdgePx && maxRotated > 0
    if (needsScale) {
        val ratio = maxEdgePx.toFloat() / maxRotated.toFloat()
        matrix.postScale(ratio, ratio)
    }
    return if (matrix.isIdentity) bitmap
    else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

private fun applyOrientation(matrix: Matrix, orientation: Int): Boolean =
    when (orientation) {
        EXIF_FLIP_H -> {
            matrix.postScale(-1f, 1f)
            false
        }
        EXIF_ROTATE_180 -> {
            matrix.postRotate(TURN_180)
            false
        }
        EXIF_FLIP_V -> {
            matrix.postScale(1f, -1f)
            false
        }
        EXIF_TRANSPOSE -> {
            matrix.postRotate(TURN_90)
            matrix.postScale(-1f, 1f)
            true
        }
        EXIF_ROTATE_90 -> {
            matrix.postRotate(TURN_90)
            true
        }
        EXIF_TRANSVERSE -> {
            matrix.postRotate(TURN_270)
            matrix.postScale(-1f, 1f)
            true
        }
        EXIF_ROTATE_270 -> {
            matrix.postRotate(TURN_270)
            true
        }
        else -> false
    }

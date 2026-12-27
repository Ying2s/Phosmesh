package com.dian.app

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.util.UUID

private const val IMAGE_PROVIDER_AUTHORITY = "com.dian.app.capture"
private const val SHARED_IMAGE_DIR = "shared_image_views"
private const val MAX_SHARED_IMAGE_FILES = 8
private const val MAX_SHARED_IMAGE_TOTAL_BYTES = 16L * 1024L * 1024L
private const val SHARED_IMAGE_TTL_MS = 10L * 60L * 1000L

private val IMAGE_MIME_BY_EXT =
    mapOf(
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "png" to "image/png",
        "webp" to "image/webp",
        "gif" to "image/gif",
    )

internal fun openImageExternally(
    context: Context,
    sourceFile: File,
    onError: (String) -> Unit,
) {
    val spec = resolveExternalImageSpec(sourceFile, onError) ?: return
    val (ext, mime, size) = spec
    val cacheDir = File(context.cacheDir, SHARED_IMAGE_DIR).apply { mkdirs() }
    pruneSharedImageCache(cacheDir, System.currentTimeMillis(), MAX_SHARED_IMAGE_FILES - 1, size)
    val tempFile = File(cacheDir, "${UUID.randomUUID()}.$ext")
    launchSharedImageTempFile(context, sourceFile, tempFile, mime, onError)
}

private fun resolveExternalImageSpec(
    sourceFile: File,
    onError: (String) -> Unit,
): Triple<String, String, Long>? {
    val ext = sourceFile.extension.lowercase()
    val mime = IMAGE_MIME_BY_EXT[ext]
    val size = if (sourceFile.isFile && sourceFile.canRead()) sourceFile.length() else -1L
    val error =
        when {
            size < 0L -> "找不到可读图片文件，无法系统打开"
            mime == null -> "不支持系统打开此图片格式"
            size <= 0L || size > MAX_SHARED_IMAGE_TOTAL_BYTES -> "图片大小超出外部查看缓存限额"
            else -> null
        }
    return if (error != null) {
        onError(error)
        null
    } else {
        Triple(ext, checkNotNull(mime), size)
    }
}

private fun launchSharedImageTempFile(
    context: Context,
    sourceFile: File,
    tempFile: File,
    mime: String,
    onError: (String) -> Unit,
) {
    val failure =
        try {
            sourceFile.inputStream().use { input ->
                tempFile.outputStream().use { output -> input.copyTo(output) }
            }
            val uri = FileProvider.getUriForFile(context, IMAGE_PROVIDER_AUTHORITY, tempFile)
            val intent =
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    clipData = ClipData.newRawUri("image", uri)
                }
            context.startActivity(intent)
            null
        } catch (_: ActivityNotFoundException) {
            "设备上没有可用的系统图片查看应用"
        } catch (_: SecurityException) {
            "无法授予系统查看器只读图片权限"
        } catch (_: IllegalArgumentException) {
            "无法共享图片缓存路径给系统查看器"
        } catch (io: IOException) {
            io.message ?: "无法复制图片至临时查看缓存"
        }
    if (failure != null) {
        tempFile.delete()
        onError(failure)
    }
}

internal fun pruneSharedImageCache(
    dir: File,
    nowMs: Long,
    maxKeepCount: Int = MAX_SHARED_IMAGE_FILES,
    reserveBytes: Long = 0L,
) {
    if (!dir.isDirectory) return
    val existing =
        dir.listFiles()
            ?.filter { it.isFile }
            ?.sortedBy { it.lastModified() }
            .orEmpty()
            .toMutableList()
    val iterator = existing.iterator()
    while (iterator.hasNext()) {
        val file = iterator.next()
        if (nowMs - file.lastModified() > SHARED_IMAGE_TTL_MS) {
            file.delete()
            iterator.remove()
        }
    }
    var totalBytes = existing.sumOf { it.length() } + reserveBytes
    while (
        existing.isNotEmpty() &&
            (existing.size > maxKeepCount || totalBytes > MAX_SHARED_IMAGE_TOTAL_BYTES)
    ) {
        val oldest = existing.removeAt(0)
        val len = oldest.length()
        if (oldest.delete()) {
            totalBytes -= len
        }
    }
}

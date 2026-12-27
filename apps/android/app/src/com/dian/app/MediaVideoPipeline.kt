package com.dian.app

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.core.net.toUri
import com.dian.model.VideoLinkPayload
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object MediaVideoPipeline {
    suspend fun inspectPickedVideo(context: Context, uri: Uri): Result<VideoLinkPayload> =
        withContext(Dispatchers.IO) {
            try {
                // Persistable grants exist for SAF documents; system photo picker URIs rely on
                // temporary read grants verified directly below.
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
                val readable =
                    context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
                require(readable) { "无法读取所选视频，请重新选择本地视频" }
                val mimeType =
                    context.contentResolver.getType(uri)?.takeIf { it.isNotBlank() } ?: "video/*"
                val displayName = queryVideoDisplayName(context, uri) ?: "视频片段"
                val (durationMs, poster) = extractMetadataAndPoster(context, uri)
                Result.success(
                    VideoLinkPayload(
                        uri = uri.toString(),
                        displayName = displayName,
                        mimeType = mimeType,
                        durationMs = durationMs,
                        posterExtension = poster?.first,
                        posterBytes = poster?.second ?: ByteArray(0),
                    )
                )
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: SecurityException) {
                Result.failure(failure)
            } catch (failure: IllegalArgumentException) {
                Result.failure(failure)
            } catch (failure: IllegalStateException) {
                Result.failure(failure)
            } catch (failure: IOException) {
                Result.failure(failure)
            }
        }

    fun canReadVideoUri(context: Context, uriString: String): Boolean =
        try {
            val uri = uriString.toUri()
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
        } catch (_: SecurityException) {
            false
        } catch (_: FileNotFoundException) {
            false
        } catch (_: IOException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }

    fun launchExternalVideo(context: Context, uriString: String, mimeType: String): Result<Unit> =
        try {
            val uri = uriString.toUri()
            val viewIntent =
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, mimeType.ifBlank { "video/*" })
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .apply { clipData = ClipData.newRawUri(null, uri) }
            context.startActivity(viewIntent)
            Result.success(Unit)
        } catch (failure: ActivityNotFoundException) {
            Result.failure(IllegalStateException("设备上没有可用于打开该视频的应用", failure))
        } catch (failure: SecurityException) {
            Result.failure(IllegalStateException("视频读取权限已失效，请重新选择视频", failure))
        }

    private fun extractMetadataAndPoster(
        context: Context,
        uri: Uri,
    ): Pair<Long?, Pair<String, ByteArray>?> {
        val retriever = MediaMetadataRetriever()
        return runCatching {
            retriever.setDataSource(context, uri)
            val durationMs =
                retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.takeIf { it >= 0L }
            val frame =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(
                        -1L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        MAX_POSTER_LONG_EDGE_PX,
                        MAX_POSTER_LONG_EDGE_PX,
                    )
                } else {
                    retriever.getFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
            val poster = frame?.let { bitmap ->
                try {
                    MediaImagePipeline.encodePosterBitmap(bitmap)
                } finally {
                    if (!bitmap.isRecycled) bitmap.recycle()
                }
            }
            durationMs to poster
        }
            .getOrElse { null to null }
            .also { runCatching { retriever.release() } }
    }

    private fun queryVideoDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }
        .getOrNull()
        ?.takeIf { it.isNotBlank() }
}

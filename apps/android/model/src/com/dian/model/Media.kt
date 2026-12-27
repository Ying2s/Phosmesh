package com.dian.model

import java.util.Locale

private const val BYTES_PER_MB_DOUBLE = 1_048_576.0
private const val MIN_VISIBLE_MB_BYTES = 10_486L

fun formatSizeMb(bytes: Long): String =
    when {
        bytes <= 0L -> "0.00 MB"
        bytes < MIN_VISIBLE_MB_BYTES -> "< 0.01 MB"
        else -> String.format(Locale.US, "%.2f MB", bytes.toDouble() / BYTES_PER_MB_DOUBLE)
    }

enum class MediaKind(val wireName: String) {
    PDF("pdf"),
    IMAGE("image"),
    AUDIO("audio"),
    VIDEO("video"),
    VIDEO_POSTER("video_poster");

    companion object {
        fun fromWire(value: String): MediaKind =
            entries.firstOrNull { it.wireName == value }
                ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "未知媒体类型：$value")
    }
}

class MediaUploadRequest(
    val editToken: String,
    val kind: MediaKind,
    val extension: String,
    val label: String,
    val bytes: ByteArray,
    val canvas: String? = null,
)

class VideoLinkPayload(
    val uri: String,
    val displayName: String,
    val mimeType: String,
    val durationMs: Long?,
    val posterExtension: String? = null,
    val posterBytes: ByteArray = ByteArray(0),
)

data class PublishedMediaResult(
    val assetPath: String,
    val kind: MediaKind,
    val relativeTarget: String,
    val markdown: String,
    val bytes: Long,
    val sha256: String,
)

data class VideoDescriptor(
    val schema: Int,
    val uri: String,
    val displayName: String,
    val mimeType: String,
    val durationMs: Long?,
    val poster: String?,
)

data class PublishedVideoResult(
    val assetPath: String,
    val posterPath: String?,
    val relativeTarget: String,
    val markdown: String,
    val descriptor: VideoDescriptor,
)

data class OrphanAssetCandidate(
    val path: String,
    val kind: MediaKind?,
    val bytes: Long,
    val sha256: String,
)

data class OrphanAssetReview(
    val token: String,
    val candidates: List<OrphanAssetCandidate>,
    val totalBytes: Long,
    val deletionSupported: Boolean,
    val blockedReason: String?,
    val truncated: Boolean,
)

data class OrphanCleanupReceipt(
    val deleted: List<String>,
    val skipped: List<String>,
    val freedBytes: Long,
)

data class BackupPreflight(
    val workspace: String,
    val entries: Int,
    val sourceBytes: Long,
    val limitBytes: Long,
    val managedAssetCount: Int,
    val managedAssetBytes: Long,
    val externalVideoCount: Int,
    val overLimitReason: String?,
)

interface WorkspaceMediaRepository {
    suspend fun publishMedia(operation: String, request: MediaUploadRequest): PublishedMediaResult

    suspend fun publishVideoLink(
        operation: String,
        editToken: String,
        payload: VideoLinkPayload,
    ): PublishedVideoResult

    suspend fun rebindVideoLink(
        operation: String,
        assetPath: String,
        payload: VideoLinkPayload,
    ): VideoDescriptor

    suspend fun readVideoDescriptor(assetPath: String): VideoDescriptor

    suspend fun collectWorkspaceDrafts(): Pair<List<String>, Boolean>
}

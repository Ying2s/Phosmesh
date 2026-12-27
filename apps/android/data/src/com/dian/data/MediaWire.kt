package com.dian.data

import com.dian.model.BackupPreflight
import com.dian.model.FailureKind
import com.dian.model.MediaKind
import com.dian.model.OrphanAssetCandidate
import com.dian.model.OrphanAssetReview
import com.dian.model.OrphanCleanupReceipt
import com.dian.model.PublishedMediaResult
import com.dian.model.PublishedVideoResult
import com.dian.model.VideoDescriptor
import com.dian.model.WorkspaceCommand
import com.dian.model.WorkspaceFailure
import com.dian.model.WorkspaceReply
import org.json.JSONArray
import org.json.JSONObject

private fun JSONObject.optNullableLong(key: String): Long? =
    if (!has(key) || isNull(key)) null else getLong(key)

private fun JSONObject.optNullableString(key: String): String? =
    if (!has(key) || isNull(key)) null else getString(key)

internal fun decodeOrphanReview(result: JSONObject): OrphanAssetReview {
    val items = result.getJSONArray("candidates")
    val candidates =
        List(items.length()) { idx ->
            val item = items.getJSONObject(idx)
            OrphanAssetCandidate(
                path = item.getString("path"),
                kind = item.optNullableString("kind")?.let(MediaKind::fromWire),
                bytes = item.getLong("bytes"),
                sha256 = item.getString("sha256"),
            )
        }
    return OrphanAssetReview(
        token = result.getString("review"),
        candidates = candidates,
        totalBytes = result.getLong("total_bytes"),
        deletionSupported = result.getBoolean("deletion_supported"),
        blockedReason = result.optNullableString("blocked_reason"),
        truncated = result.getBoolean("truncated"),
    )
}

internal fun decodeOrphanCleanup(result: JSONObject): OrphanCleanupReceipt =
    OrphanCleanupReceipt(
        deleted = jsonStrings(result.getJSONArray("deleted")),
        skipped = jsonStrings(result.getJSONArray("skipped")),
        freedBytes = result.getLong("freed_bytes"),
    )

internal fun decodeBackupPreflight(json: JSONObject): BackupPreflight =
    BackupPreflight(
        workspace = json.getString("workspace"),
        entries = json.getInt("entries"),
        sourceBytes = json.getLong("source_bytes"),
        limitBytes = json.getLong("max_source_bytes"),
        managedAssetCount = json.getInt("managed_asset_files"),
        managedAssetBytes = json.getLong("managed_asset_bytes"),
        externalVideoCount = json.getInt("external_video_links"),
        overLimitReason = json.optNullableString("over_limit_reason"),
    )

internal fun decodeVideoDescriptor(json: JSONObject): VideoDescriptor =
    VideoDescriptor(
        schema = json.getInt("schema"),
        uri = json.getString("uri"),
        displayName = json.getString("display_name"),
        mimeType = json.getString("mime_type"),
        durationMs = json.optNullableLong("duration_ms"),
        poster = json.optNullableString("poster"),
    )

internal fun decodePublishedMedia(json: JSONObject): PublishedMediaResult =
    PublishedMediaResult(
        assetPath = json.getString("asset_path"),
        kind = MediaKind.fromWire(json.getString("kind")),
        relativeTarget = json.getString("relative_target"),
        markdown = json.getString("markdown"),
        bytes = json.getLong("bytes"),
        sha256 = json.getString("sha256"),
    )

internal fun decodePublishedVideo(json: JSONObject): PublishedVideoResult =
    PublishedVideoResult(
        assetPath = json.getString("asset_path"),
        posterPath = json.optNullableString("poster_path"),
        relativeTarget = json.getString("relative_target"),
        markdown = json.getString("markdown"),
        descriptor = decodeVideoDescriptor(json.getJSONObject("descriptor")),
    )

private fun jsonStrings(array: JSONArray): List<String> =
    List(array.length()) { array.getString(it) }

internal fun encodeMediaCommand(action: WorkspaceCommand): JSONObject =
    when (action) {
        is WorkspaceCommand.ReviewOrphans ->
            command(
                "media",
                command(
                    "review_orphans",
                    obj(
                        "drafts" to JSONArray(action.drafts),
                        "unverified_drafts" to action.unverifiedDrafts,
                    ),
                ),
            )
        is WorkspaceCommand.CommitOrphanCleanup ->
            command(
                "media",
                command(
                    "commit_orphan_cleanup",
                    obj(
                        "review" to action.review,
                        "selected" to JSONArray(action.selected),
                        "drafts" to JSONArray(action.drafts),
                        "unverified_drafts" to action.unverifiedDrafts,
                    ),
                ),
            )
        else -> throw IllegalArgumentException("Unexpected media command: $action")
    }

internal fun decodeMediaReply(kind: String, result: JSONObject): WorkspaceReply =
    when (kind) {
        "orphan_review" -> WorkspaceReply.OrphanReviewed(decodeOrphanReview(result))
        "orphan_cleanup" -> WorkspaceReply.OrphanCleaned(decodeOrphanCleanup(result))
        else -> throw WorkspaceFailure(FailureKind.PROTOCOL, "Unknown media reply: $kind")
    }

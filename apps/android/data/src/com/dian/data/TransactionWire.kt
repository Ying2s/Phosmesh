package com.dian.data

import com.dian.model.ConflictReview
import com.dian.model.FailureKind
import com.dian.model.WorkspaceFailure
import com.dian.model.WorkspaceReply
import org.json.JSONObject

internal fun decodeTransactionReply(kind: String, result: JSONObject): WorkspaceReply =
    when (kind) {
        "committed" ->
            WorkspaceReply.Committed(
                result.getString("operation"),
                result.getString("target"),
                result.getBoolean("replayed"),
            )
        "pending_conflict" -> WorkspaceReply.PendingConflict(result.getString("target"))
        "no_pending" -> WorkspaceReply.NoPending
        "conflict_review" ->
            WorkspaceReply.Reviewed(
                ConflictReview(
                    result.getString("review"),
                    result.getString("target"),
                    result.getString("local"),
                    result.nullableString("external"),
                    result.summary("local_summary"),
                    result.summary("external_summary"),
                )
            )
        else -> throw WorkspaceFailure(FailureKind.PROTOCOL, "Unknown native reply: $kind")
    }

private fun JSONObject.summary(key: String): String? {
    if (!has(key)) return null // Only graph reviews define this explicitly optional extension.
    val value = getJSONObject(key)
    return when (value.getString("kind")) {
        "valid" -> "${value.getInt("canvases")} 张画布 · ${value.getInt("occurrences")} 个位置"
        "deleted" -> "外部文件已删除"
        "invalid" -> "外部图无法解析：${value.getString("message")}"
        else -> throw WorkspaceFailure(FailureKind.PROTOCOL, "Unknown graph preview status")
    }
}

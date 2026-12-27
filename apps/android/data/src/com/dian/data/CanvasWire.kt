package com.dian.data

import com.dian.model.BodyPreview
import com.dian.model.CanvasHistory
import com.dian.model.FailureKind
import com.dian.model.PaperExcerptKind
import com.dian.model.WorkspaceFailure
import com.dian.model.WorkspaceReply
import org.json.JSONObject

internal fun decodeHistory(value: JSONObject): CanvasHistory =
    CanvasHistory(
        value.getInt("undo"),
        value.getInt("redo"),
        value.getBoolean("truncated"),
        value.optBoolean("invalidated", false),
    )

internal fun decodePreviews(value: JSONObject): Map<String, BodyPreview> {
    value.getBoolean("complete") // Omitted items explicitly remain not loaded.
    val items = value.getJSONObject("items")
    return items.keys().asSequence().associateWith { id ->
        val preview = items.getJSONObject(id)
        when (val status = preview.getString("status")) {
            "ready" ->
                BodyPreview(
                    status = status,
                    text = preview.getString("text"),
                    link = preview.optJSONObject("card_link")?.let(::decodeNoteLink),
                    truncated = preview.getBoolean("truncated"),
                    blocks = decodeCardBlocks(preview.optJSONArray("blocks")),
                    media = decodeCardMedia(preview.optJSONObject("media")),
                    cardTruncated = preview.optBoolean("card_truncated", false),
                    paperExcerpt = decodePaperExcerpt(preview),
                )
            "missing" -> BodyPreview(status)
            else -> throw WorkspaceFailure(FailureKind.PROTOCOL, "未知预览状态：$status")
        }
    }
}

private fun decodePaperExcerpt(preview: JSONObject): PaperExcerptKind? {
    if (preview.isNull("paper_excerpt")) return null
    return when (val kind = preview.getString("paper_excerpt")) {
        "text" -> PaperExcerptKind.TEXT
        "image" -> PaperExcerptKind.IMAGE
        else -> throw WorkspaceFailure(FailureKind.PROTOCOL, "未知 PDF 摘录类型：$kind")
    }
}

internal fun decodeCanvasReply(value: JSONObject): WorkspaceReply =
    when (value.getString("kind")) {
        "unchanged" -> WorkspaceReply.Unchanged
        "external_graph_changed" -> WorkspaceReply.ExternalGraphChanged
        "previews" -> WorkspaceReply.Previews(decodePreviews(value))
        else ->
            WorkspaceReply.HistoryResult(
                decode(value.getJSONObject("result")),
                if (value.isNull("canvas")) null else value.getString("canvas"),
            )
    }

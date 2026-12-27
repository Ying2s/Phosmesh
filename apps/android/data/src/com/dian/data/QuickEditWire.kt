package com.dian.data

import com.dian.model.CardInlineSpan
import com.dian.model.CardMediaSummary
import com.dian.model.CardPreviewBlock
import com.dian.model.FailureKind
import com.dian.model.QuickBodyEditability
import com.dian.model.QuickBodySegment
import com.dian.model.QuickSegmentPatch
import com.dian.model.WorkspaceCommand
import com.dian.model.WorkspaceFailure
import org.json.JSONArray
import org.json.JSONObject

internal fun decodeCardBlocks(array: JSONArray?): List<CardPreviewBlock> {
    if (array == null) return emptyList()
    return List(array.length()) { index -> decodeCardBlock(array.getJSONObject(index)) }
}

private fun decodeCardBlock(json: JSONObject): CardPreviewBlock {
    val spans = decodeCardSpans(json.optJSONArray("spans"))
    return when (val kind = json.getString("kind")) {
        "heading" -> CardPreviewBlock.Heading(json.getInt("level"), spans)
        "paragraph" -> CardPreviewBlock.Paragraph(spans)
        "quote" -> CardPreviewBlock.Quote(spans)
        "todo" -> CardPreviewBlock.Todo(json.getBoolean("checked"), spans)
        "list_item" -> CardPreviewBlock.ListItem(spans)
        else -> throw WorkspaceFailure(FailureKind.PROTOCOL, "未知卡片区块类型：$kind")
    }
}

private fun decodeCardSpans(array: JSONArray?): List<CardInlineSpan> {
    if (array == null) return emptyList()
    return List(array.length()) { index ->
        val item = array.getJSONObject(index)
        CardInlineSpan(
            text = item.getString("text"),
            bold = item.optBoolean("bold", false),
            code = item.optBoolean("code", false),
            italic = item.has("italic") && item.getBoolean("italic"),
            underline = item.has("underline") && item.getBoolean("underline"),
            strikethrough = item.has("strikethrough") && item.getBoolean("strikethrough"),
        )
    }
}

internal fun decodeCardMedia(json: JSONObject?): CardMediaSummary {
    if (json == null) return CardMediaSummary()
    return CardMediaSummary(
        imageCount = json.optInt("image_count", 0),
        audioCount = json.optInt("audio_count", 0),
        videoCount = json.optInt("video_count", 0),
        thumbnails = stringList(json.optJSONArray("thumbnails")),
        audioLabels = stringList(json.optJSONArray("audio_labels")),
        audioTargets = stringList(json.optJSONArray("audio_targets")),
        videoLabels = stringList(json.optJSONArray("video_labels")),
        videoTargets = stringList(json.optJSONArray("video_targets")),
        videoStartMs = if (json.has("video_start_ms")) json.getLong("video_start_ms") else null,
    )
}

internal fun decodeQuickBody(json: JSONObject?): QuickBodyEditability {
    if (json == null) return QuickBodyEditability.FullBody
    return when (val kind = json.getString("kind")) {
        "full_body" -> QuickBodyEditability.FullBody
        "marked_segments" -> {
            val segs = json.getJSONArray("segments")
            val decoded =
                List(segs.length()) { index ->
                    val seg = segs.getJSONObject(index)
                    QuickBodySegment(
                        id = seg.getString("id"),
                        prefix = seg.getString("prefix"),
                        text = seg.getString("text"),
                    )
                }
            QuickBodyEditability.MarkedSegments(decoded, json.getString("suffix"))
        }
        "unsupported" -> QuickBodyEditability.Unsupported(json.getString("reason"))
        else -> throw WorkspaceFailure(FailureKind.PROTOCOL, "未知快捷正文类型：$kind")
    }
}

internal fun encodeQuickSegments(patches: List<QuickSegmentPatch>): JSONArray =
    JSONArray(patches.map { patch -> obj("id" to patch.id, "text" to patch.text) })

internal fun encodeSaveEdit(action: WorkspaceCommand.SaveEdit): JSONObject =
    obj(
            "edit" to action.edit,
            "title" to action.title,
            "color" to action.color,
            "body" to action.body,
        )
        .apply { action.quickSegments?.let { put("quick_segments", encodeQuickSegments(it)) } }

private fun stringList(array: JSONArray?): List<String> =
    if (array == null) emptyList() else List(array.length()) { array.getString(it) }

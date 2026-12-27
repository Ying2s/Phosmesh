package com.dian.data

import com.dian.model.FailureKind
import com.dian.model.MediaKind
import com.dian.model.NoteLink
import com.dian.model.NoteLinkTarget
import com.dian.model.PaperRegion
import com.dian.model.WorkspaceFailure
import org.json.JSONObject

internal fun decodeNoteLinks(editor: JSONObject): List<NoteLink> {
    val links = editor.getJSONArray("links")
    return List(links.length()) { index ->
        decodeNoteLink(links.getJSONObject(index))
    }
}

internal fun decodeNoteLink(link: JSONObject): NoteLink {
    val target = link.getJSONObject("target")
    val action =
        when (val kind = target.getString("kind")) {
            "module" ->
                NoteLinkTarget.Module(
                    target.getString("module"),
                    target.get("paragraph").let {
                        if (it == JSONObject.NULL) null else target.getString("paragraph")
                    },
                )
            "pdf" ->
                NoteLinkTarget.Pdf(
                    target.getString("path"),
                    target.getInt("page"),
                    if (target.isNull("region")) null
                    else decodePaperRegion(target.getJSONObject("region")),
                )
            "external" -> NoteLinkTarget.External(target.getString("url"))
            "media" ->
                NoteLinkTarget.Media(
                    MediaKind.fromWire(target.getString("media_kind")),
                    target.getString("target"),
                )
            "unavailable" -> NoteLinkTarget.Unavailable(target.getString("reason"))
            else -> throw WorkspaceFailure(FailureKind.PROTOCOL, "未知正文链接类型：$kind")
        }
    return NoteLink(link.getString("label"), action)
}

private fun decodePaperRegion(value: JSONObject): PaperRegion =
    PaperRegion(
        value.getInt("left"),
        value.getInt("top"),
        value.getInt("right"),
        value.getInt("bottom"),
    )

package com.dian.data

import com.dian.model.CloudTagInfo
import com.dian.model.ParagraphInfo
import com.dian.model.SearchTextSpan
import com.dian.model.TagAction
import com.dian.model.TagHit
import com.dian.model.TagInfo
import com.dian.model.TagSearchPage
import org.json.JSONArray
import org.json.JSONObject

private fun action(kind: String, value: JSONObject) = obj("kind" to kind, "value" to value)

internal fun encodeTags(tag: TagAction): JSONObject =
    when (tag) {
        is TagAction.Create ->
            action(
                "create",
                obj(
                    "id" to tag.id,
                    "title" to tag.title,
                    "color" to tag.color,
                    "create_graph" to tag.createGraph,
                ),
            )
        is TagAction.Update ->
            action("update", obj("id" to tag.id, "title" to tag.title, "color" to tag.color))
        is TagAction.Attach ->
            action(
                "attach",
                obj(
                    "edit" to tag.edit,
                    "target" to
                        (tag.paragraph?.let { obj("kind" to "paragraph", "id" to it) }
                            ?: obj("kind" to "module")),
                    "tag" to tag.tag,
                    "attached" to tag.attached,
                ),
            )
        is TagAction.MarkParagraphs -> action("mark_paragraphs", obj("edit" to tag.edit))
        is TagAction.Query ->
            action(
                "query",
                obj(
                    "canvas" to tag.canvas,
                    "tags" to JSONArray(tag.tags.toList()),
                    "mode" to if (tag.union) "any" else "all",
                    "text" to tag.text,
                ),
            )
        is TagAction.Page -> action("page", obj("search" to tag.search, "offset" to tag.offset))
        is TagAction.Locate ->
            action(
                "locate",
                obj(
                    "module" to tag.module,
                    "occurrence" to tag.occurrence,
                    "paragraph" to tag.paragraph,
                ),
            )
        is TagAction.EditTarget ->
            action("edit_target", obj("module" to tag.module, "paragraph" to tag.paragraph))
    }

private fun JSONObject.nullable(key: String): String? =
    get(key).let { if (it == JSONObject.NULL) null else getString(key) }

private fun JSONArray.strings(): List<String> = List(length()) { getString(it) }

private fun <T> JSONArray.mapObjects(convert: (JSONObject) -> T): List<T> =
    List(length()) { convert(getJSONObject(it)) }

private fun decodeTextSpans(array: JSONArray?): List<SearchTextSpan> =
    array?.mapObjects { SearchTextSpan(it.getInt("start"), it.getInt("end")) } ?: emptyList()

internal fun decodeTagDefinitions(graph: JSONObject?): List<TagInfo> =
    graph?.getJSONObject("tags")?.let { tags ->
        tags
            .keys()
            .asSequence()
            .map { key ->
                val tag = tags.getJSONObject(key)
                TagInfo(tag.getString("id"), tag.getString("title"), tag.getString("color"))
            }
            .toList()
    } ?: emptyList()

internal fun decodeParagraphs(editor: JSONObject): List<ParagraphInfo> =
    editor.getJSONArray("paragraphs").mapObjects {
        ParagraphInfo(
            it.getString("id"),
            it.nullable("text"),
            it.getJSONArray("tags").strings().toSet(),
            it.getBoolean("missing"),
            it.nullable("reference"),
        )
    }

internal fun decodeTagSearch(value: JSONObject): TagSearchPage {
    val cloud =
        value.getJSONArray("cloud").mapObjects {
            CloudTagInfo(
                it.getString("id"),
                it.nullable("title"),
                it.nullable("color"),
                it.getInt("modules"),
                it.getInt("paragraphs"),
                it.getInt("missing_targets"),
            )
        }
    val hits =
        value.getJSONArray("hits").mapObjects {
            TagHit(
                it.getString("module"),
                it.nullable("paragraph"),
                it.nullable("occurrence"),
                it.nullable("canvas"),
                it.getJSONArray("path").strings(),
                it.nullable("excerpt"),
                it.getBoolean("missing"),
                decodeTextSpans(it.optJSONArray("title_spans")),
                decodeTextSpans(it.optJSONArray("excerpt_spans")),
                it.optJSONArray("matched_tags")?.strings().orEmpty(),
            )
        }
    val colors = value.getJSONObject("highlights")
    val highlights =
        colors.keys().asSequence().associateWith { colors.getJSONArray(it).strings().toSet() }
    return TagSearchPage(
        value.getString("search"),
        cloud,
        hits,
        value.getInt("total"),
        value.get("next").let { if (it == JSONObject.NULL) null else value.getInt("next") },
        highlights,
        value.getJSONArray("missing_modules").strings().toSet(),
    )
}

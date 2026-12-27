package com.dian.model

data class TagInfo(val id: String, val title: String, val color: String)

data class ParagraphInfo(
    val id: String,
    val text: String?,
    val tags: Set<String>,
    val missing: Boolean,
    val reference: String? = null,
)

data class CloudTagInfo(
    val id: String,
    val title: String?,
    val color: String?,
    val modules: Int,
    val paragraphs: Int,
    val missingTargets: Int,
)

data class SearchTextSpan(val start: Int, val end: Int)

data class TagHit(
    val module: String,
    val paragraph: String?,
    val occurrence: String?,
    val canvas: String?,
    val path: List<String>,
    val excerpt: String?,
    val missing: Boolean,
    val titleSpans: List<SearchTextSpan> = emptyList(),
    val excerptSpans: List<SearchTextSpan> = emptyList(),
    val matchedTags: List<String> = emptyList(),
)

data class SearchReturnState(
    val sourceCanvas: String?,
    val filter: TagFilter,
    val searchToken: String?,
    val loadedCount: Int,
    val focusedModule: String,
    val focusedOccurrence: String?,
    val focusedParagraph: String?,
    val scrollIndex: Int = 0,
)

data class SearchRestoreAnchor(
    val module: String,
    val occurrence: String?,
    val paragraph: String?,
)

data class TagSearchPage(
    val token: String,
    val cloud: List<CloudTagInfo>,
    val hits: List<TagHit>,
    val total: Int,
    val next: Int?,
    val highlights: Map<String, Set<String>>,
    val missingModules: Set<String>,
)

data class TagFilter(
    val selected: Set<String> = emptySet(),
    val workspace: Boolean = false,
    val union: Boolean = false,
    val text: String = "",
)

sealed interface TagAction {
    data class Create(
        val id: String,
        val title: String,
        val color: String,
        val createGraph: Boolean,
    ) : TagAction

    data class Update(val id: String, val title: String, val color: String) : TagAction

    data class Attach(
        val edit: String,
        val paragraph: String?,
        val tag: String,
        val attached: Boolean,
    ) : TagAction

    data class MarkParagraphs(val edit: String) : TagAction

    data class Query(
        val canvas: String?,
        val tags: Set<String>,
        val union: Boolean,
        val text: String,
    ) : TagAction

    data class Page(val search: String, val offset: Int) : TagAction

    data class Locate(val module: String, val occurrence: String?, val paragraph: String?) :
        TagAction

    data class EditTarget(val module: String, val paragraph: String?) : TagAction
}

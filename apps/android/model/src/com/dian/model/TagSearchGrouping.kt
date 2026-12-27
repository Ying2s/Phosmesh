package com.dian.model

data class GroupedSearchLocation(
    val occurrence: String,
    val canvas: String?,
    val path: List<String>,
)

data class GroupedSearchParagraph(
    val paragraph: String?,
    val excerpt: String?,
    val excerptSpans: List<SearchTextSpan>,
    val missing: Boolean,
    val matchedTags: List<String>,
    val hit: TagHit,
)

data class GroupedTagResult(
    val module: String,
    val primaryExcerpt: String?,
    val primaryExcerptSpans: List<SearchTextSpan>,
    val titleSpans: List<SearchTextSpan>,
    val matchedTags: List<String>,
    val locations: List<GroupedSearchLocation>,
    val paragraphs: List<GroupedSearchParagraph>,
    val hasMissingParagraph: Boolean,
    val hits: List<TagHit>,
) {
    fun resolveHit(
        location: GroupedSearchLocation? = locations.firstOrNull(),
        paragraph: GroupedSearchParagraph? = null,
    ): TagHit {
        val targetOccurrence = location?.occurrence
        val targetParagraph = paragraph?.paragraph
        val targetMissing = paragraph?.missing == true
        val exact = hits.firstOrNull {
            it.occurrence == targetOccurrence &&
                (paragraph == null ||
                    (it.paragraph == targetParagraph && it.missing == targetMissing))
        }
        if (exact != null) return exact
        val fallback = paragraph?.hit ?: hits.first()
        return if (location == null) {
            fallback
        } else {
            fallback.copy(
                occurrence = location.occurrence,
                canvas = location.canvas,
                path = location.path,
            )
        }
    }
}

fun groupTagHitsByModule(hits: List<TagHit>): List<GroupedTagResult> {
    if (hits.isEmpty()) return emptyList()
    val byModule = LinkedHashMap<String, MutableList<TagHit>>()
    hits.forEach { hit -> byModule.getOrPut(hit.module) { ArrayList() }.add(hit) }
    return byModule.entries.map { (module, moduleHits) ->
        buildGroupedModuleResult(module, moduleHits)
    }
}

private fun buildGroupedModuleResult(module: String, moduleHits: List<TagHit>): GroupedTagResult {
    val locations = LinkedHashMap<String, GroupedSearchLocation>()
    val paragraphs = LinkedHashMap<Pair<String?, Boolean>, GroupedSearchParagraph>()
    val matchedTags = LinkedHashSet<String>()
    var primaryExcerptHit: TagHit? = null
    var titleSpans: List<SearchTextSpan> = emptyList()
    var hasMissing = false
    moduleHits.forEach { hit ->
        if (hit.missing) hasMissing = true
        matchedTags.addAll(hit.matchedTags)
        if (titleSpans.isEmpty() && hit.titleSpans.isNotEmpty()) titleSpans = hit.titleSpans
        hit.occurrence?.let { occ ->
            locations.putIfAbsent(occ, GroupedSearchLocation(occ, hit.canvas, hit.path))
        }
        val paraKey = hit.paragraph to hit.missing
        if (!paragraphs.containsKey(paraKey) && (hit.paragraph != null || hit.missing)) {
            paragraphs[paraKey] =
                GroupedSearchParagraph(
                    paragraph = hit.paragraph,
                    excerpt = hit.excerpt,
                    excerptSpans = hit.excerptSpans,
                    missing = hit.missing,
                    matchedTags = hit.matchedTags,
                    hit = hit,
                )
        }
        if (shouldPreferPrimaryHit(primaryExcerptHit, hit)) {
            primaryExcerptHit = hit
        }
    }
    val chosen = primaryExcerptHit ?: moduleHits.first()
    return GroupedTagResult(
        module = module,
        primaryExcerpt = chosen.excerpt,
        primaryExcerptSpans = chosen.excerptSpans,
        titleSpans = titleSpans,
        matchedTags = matchedTags.toList(),
        locations = locations.values.toList(),
        paragraphs = paragraphs.values.toList(),
        hasMissingParagraph = hasMissing,
        hits = moduleHits,
    )
}

private fun shouldPreferPrimaryHit(current: TagHit?, candidate: TagHit): Boolean =
    when {
        current == null -> true
        current.excerptSpans.isEmpty() && candidate.excerptSpans.isNotEmpty() -> true
        current.excerpt.isNullOrBlank() && !candidate.excerpt.isNullOrBlank() -> true
        else -> false
    }

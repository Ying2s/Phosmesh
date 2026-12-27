package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TagSearchGroupingTest {
    @Test
    fun groupsByStableModuleIdentityPreservesOrderAcrossPaginationAndResolvesTargets() {
        val page1 = samplePageOneHits()
        val appended = page1 + samplePageTwoHits()
        val firstGrouped = groupTagHitsByModule(page1)
        val secondGrouped = groupTagHitsByModule(appended)

        assertEquals(listOf("m1", "m2"), firstGrouped.map { it.module })
        assertEquals(listOf("m1", "m2", "m3"), secondGrouped.map { it.module })

        val m1 = secondGrouped.first()
        assertEquals("…matched p1…", m1.primaryExcerpt)
        assertEquals(listOf(SearchTextSpan(1, 8)), m1.primaryExcerptSpans)
        assertEquals(listOf("t1", "t2"), m1.matchedTags)
        assertEquals(listOf("o1", "o2"), m1.locations.map { it.occurrence })
        assertEquals(2, m1.paragraphs.size)
        assertTrue(m1.hasMissingParagraph)
        assertFalse(secondGrouped[1].hasMissingParagraph)
        assertTrue(secondGrouped[1].locations.isEmpty())

        val resolvedCross = m1.resolveHit(location = m1.locations[0], paragraph = m1.paragraphs[0])
        assertEquals("o1", resolvedCross.occurrence)
        assertEquals("p1", resolvedCross.paragraph)
        assertEquals(listOf("c1"), resolvedCross.path)
    }

    private fun samplePageOneHits(): List<TagHit> =
        listOf(
            TagHit(
                "m1",
                null,
                "o1",
                "c1",
                listOf("c1"),
                "leading preview",
                false,
                matchedTags = listOf("t1"),
            ),
            TagHit(
                "m1",
                "p1",
                "o2",
                "c2",
                listOf("c1", "c2"),
                "…matched p1…",
                false,
                excerptSpans = listOf(SearchTextSpan(1, 8)),
                matchedTags = listOf("t1"),
            ),
            TagHit("m2", null, null, null, emptyList(), "orphan note", false),
        )

    private fun samplePageTwoHits(): List<TagHit> =
        listOf(
            TagHit(
                "m1",
                "p-lost",
                "o1",
                "c1",
                listOf("c1"),
                null,
                true,
                matchedTags = listOf("t2"),
            ),
            TagHit("m3", null, "o3", "c1", listOf("c1"), "new third module", false),
        )
}

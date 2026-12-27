package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RelationFocusTest {
    private val min = LayoutPoint(0.0, 0.0)
    private val max = LayoutPoint(600.0, 400.0)

    private fun focus(
        points: Map<String, LayoutPoint>,
        hidden: Set<String> = emptySet(),
    ): RelationFocus {
        val scene = interactionScene()
        val center = RelationEnd("a", "original", "canvas")
        val nodes = points.map { (id, point) -> scene.nodes.first().copy(id = id, point = point) }
        val links =
            points.keys
                .filterNot { it == "a" }
                .flatMap { id ->
                    val other = center.copy(occurrence = id)
                    listOf(
                        WorkspaceLink("out$id", center, other),
                        WorkspaceLink("in$id", other, center),
                    )
                }
        val current =
            scene.copy(
                nodes = nodes.filterNot { it.id in hidden },
                workspaceLinks = links,
                relations =
                    links.map {
                        NamedLink(it.id, LayoutEdge(it.from.occurrence, it.to.occurrence))
                    },
            )
        val rows = RelationExplorer(current).neighbors(RelationCursor(center))
        return RelationFocus(current, "a", rows, points)
    }

    @Test
    fun mergesOppositeLinksByTargetAndGroupsNearestFirst() {
        val state =
            focus(
                mapOf(
                    "a" to min,
                    "far" to LayoutPoint(900.0, 20.0),
                    "near" to LayoutPoint(650.0, 60.0),
                )
            )
        val hint = state.hints(min, max, false).single()
        assertEquals(FocusSide.RIGHT, hint.side)
        assertEquals(listOf("near", "far"), hint.targets.map { it.id })
        assertEquals(4, state.links.size)
        assertTrue(state.hints(min, LayoutPoint(1200.0, 400.0), false).isEmpty())
    }

    @Test
    fun hiddenAndPartiallyVisibleCardsNeverInventDirections() {
        val state =
            focus(
                mapOf(
                    "a" to min,
                    "hidden" to LayoutPoint(800.0, 0.0),
                    "partial" to LayoutPoint(-100.0, 30.0),
                ),
                setOf("hidden"),
            )
        assertTrue(state.hints(min, max, false).isEmpty())
        assertEquals(setOf("a", "partial"), state.highlighted)
        assertEquals(2, state.links.size)
    }

    @Test
    fun fourDirectionsAreBoundedAndCompactModeKeepsNearestGroups() {
        val state =
            focus(
                mapOf(
                    "a" to min,
                    "right" to LayoutPoint(1300.0, 0.0),
                    "left" to LayoutPoint(-900.0, 10.0),
                    "top" to LayoutPoint(220.0, -190.0),
                    "bottom" to LayoutPoint(220.0, 460.0),
                )
            )
        assertEquals(
            FocusSide.entries.toSet(),
            state.hints(min, max, false).map { it.side }.toSet(),
        )
        assertEquals(
            listOf(FocusSide.TOP, FocusSide.BOTTOM),
            state.hints(min, max, true).map { it.side },
        )
        assertTrue(state.hints(max, min, false).isEmpty())
    }
}

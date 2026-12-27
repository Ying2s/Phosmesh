package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CanvasToolsTest {
    @Test
    fun defaultShelvesLeadWithCreationAndLinkWithoutChangingStoredOrders() {
        val defaults = CanvasTools.decode(null, null)
        val primary = listOf(CanvasTool.NEW, CanvasTool.LINK)
        assertEquals(primary, defaults.mindmap.take(2))
        assertEquals(primary, defaults.timeline.take(2))
        assertEquals(primary, defaults.multitrackTimeline.take(2))
        val saved = CanvasTools.decode("NEW,CHILD,LINK", "LINK,NEW")
        assertEquals(listOf(CanvasTool.NEW, CanvasTool.CHILD, CanvasTool.LINK), saved.mindmap)
        assertEquals(primary.reversed(), saved.timeline)
    }

    @Test
    fun toolbarRoundtripKeepsIndependentOrdersAndDoesNotRestoreAnActiveTool() {
        val mindmap = listOf(CanvasTool.RESIZE, CanvasTool.NEW, CanvasTool.CHILD)
        val timeline = listOf(CanvasTool.LINK, CanvasTool.NEW)
        val restored =
            CanvasTools.decode(
                mindmap.joinToString(",") { it.name },
                timeline.joinToString(",") { it.name },
            )
        assertEquals(mindmap, restored.list(Narrative.MINDMAP))
        assertEquals(timeline, restored.list(Narrative.TIMELINE))
        assertEquals(null, WorkspaceScreen().activeTool)
        assertFalse(CanvasTool.CHILD in CanvasTools().timeline)
    }

    @Test
    fun invalidConfigurationFailsWithoutSilentlyDroppingToolsAndEmptyListsStayEmpty() {
        assertFailsWith<IllegalArgumentException> { CanvasTools.decode("NEW,NEW", null) }
        assertFailsWith<IllegalArgumentException> { CanvasTools.decode("unknown", null) }
        assertFailsWith<IllegalArgumentException> { CanvasTools.decode(null, "CHILD") }
        assertFailsWith<IllegalArgumentException> { CanvasTools.decode(null, "ARRANGE") }
        assertEquals(listOf(CanvasTool.ARRANGE), CanvasTools.decode("ARRANGE", null).mindmap)
        assertEquals(emptyList(), CanvasTools.decode("", " ".trim()).mindmap)
        assertTrue(CanvasTool.CHILD in CanvasTools().list(Narrative.TIMELINE, multitrack = true))
        val multitrackRestored = CanvasTools.decode(null, null, "NEW,CHILD,LINK")
        assertEquals(
            listOf(CanvasTool.NEW, CanvasTool.CHILD, CanvasTool.LINK),
            multitrackRestored.list(Narrative.TIMELINE, multitrack = true),
        )
    }
}

package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class RelationExplorerTest {
    private val here = RelationEnd("a", "original", "canvas")
    private val copy = RelationEnd("shared", "original", "other")
    private val same = RelationEnd("b", "original", "canvas")
    private val target = RelationEnd("peer", "twin", "other")
    private val remote = WorkspaceLink("remote", copy, target)
    private val local = WorkspaceLink("local", here, same)
    private val reverse = WorkspaceLink("return", target, copy)
    private val scene =
        interactionScene().let {
            it.copy(
                canvases = it.canvases + CanvasInfo("other", "乙", Narrative.MINDMAP, null),
                modules = it.modules + ("twin" to ModuleInfo("twin", "原点", "#abcdef")),
                workspaceLinks = listOf(local, remote, reverse),
            )
        }
    private val model = RelationExplorer(scene)

    @Test
    fun scopeUsesExactOccurrenceWhileWorkspaceUsesModuleAndPreservesBothDirections() {
        val all = model.neighbors(RelationCursor(here))
        assertEquals(listOf("local", "remote", "return"), all.map { it.link.id })
        assertEquals(same, all.first().other)
        assertEquals("其他画布 · 乙", all[1].source)
        assertEquals(listOf(local), model.neighbors(RelationCursor(here, true)).map { it.link })
        assertFalse(model.neighbors(RelationCursor(same, true)).single().outgoing)
        assertEquals(
            listOf(reverse),
            model.neighbors(RelationCursor(here, direction = LinkDirection.IN)).map { it.link },
        )
        assertEquals(
            listOf(reverse),
            model.neighbors(RelationCursor(target, direction = LinkDirection.OUT)).map { it.link },
        )
        assertTrue(model.neighbors(RelationCursor(target)).none { it.link == local })
    }

    @Test
    fun hiddenAndMissingTargetsStayInListWithoutGuessingAVisibleCopy() {
        val missing = RelationEnd("missing", "lost", "canvas")
        val other =
            scene.copy(
                nodes = scene.nodes.take(1),
                workspaceLinks = listOf(local, WorkspaceLink("lost", here, missing)),
            )
        val rows = RelationExplorer(other).neighbors(RelationCursor(here))
        assertTrue(rows.all { it.source.startsWith("折叠分支") })
        val lost = rows.single { it.other == missing }
        assertEquals("缺失模块", lost.title)
        assertFalse(lost.canLocate)
        assertTrue(rows.single { it.other == same }.canLocate)
    }

    @Test
    fun staleAndBlockedNavigationCannotDispatchAndValidNavigationOnlyLocates() = runTest {
        val calls = mutableListOf<WorkspaceCommand>()
        val repository =
            object : WorkspaceRepository {
                override suspend fun attach(treeUri: String, create: Boolean) = Unit

                override fun close() = Unit

                override suspend fun execute(
                    operation: String,
                    view: String?,
                    command: WorkspaceCommand,
                ): WorkspaceReply {
                    assertEquals(scene.token, view)
                    calls += command
                    return WorkspaceReply.Loaded(
                        scene.copy(
                            token = "located",
                            canvas = target.canvas,
                            nodes =
                                listOf(
                                    scene.nodes
                                        .first()
                                        .copy(id = target.occurrence, module = target.module)
                                ),
                        )
                    )
                }
            }
        val controller = WorkspaceController(repository, this)
        val row = model.neighbors(RelationCursor(here)).single { it.link == remote }
        val screen = WorkspaceScreen(scene = scene, selectedNode = here.occurrence)
        controller.mutable.value = screen.copy(reconciliationBlocked = true)
        controller.locateNeighbor(scene.token, row)
        controller.mutable.value = screen
        controller.locateNeighbor("old", row)
        controller.locateNeighbor(scene.token, row.copy(other = here))
        advanceUntilIdle()
        assertTrue(calls.isEmpty())
        controller.locateNeighbor(scene.token, row)
        advanceUntilIdle()
        assertEquals(
            listOf<WorkspaceCommand>(WorkspaceCommand.Tags(TagAction.Locate("twin", "peer", null))),
            calls,
        )
        assertEquals("peer", controller.state.value.selectedNode)
        assertEquals("peer", controller.state.value.searchFocusTarget?.second)
        controller.close()
    }
}

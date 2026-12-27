package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class CanvasSwitchTest {
    private val source =
        interactionScene().let {
            it.copy(
                graphSchema = SHARED_GRAPH_SCHEMA,
                canvases = it.canvases + CanvasInfo("other", "导图", Narrative.MINDMAP, null),
            )
        }
    private val selected =
        WorkspaceScreen(
            scene = source,
            interaction = CanvasInteraction(boxSelection = setOf("a", "b")),
        )
    private val calls = mutableListOf<Pair<String?, WorkspaceCommand>>()
    private val repository =
        object : WorkspaceRepository {
            override suspend fun attach(treeUri: String, create: Boolean) = Unit

            override fun close() = Unit

            override suspend fun execute(
                operation: String,
                view: String?,
                command: WorkspaceCommand,
            ): WorkspaceReply {
                calls += view to command
                return when (command) {
                    is WorkspaceCommand.Navigate ->
                        WorkspaceReply.Loaded(
                            if (command.canvas == "canvas") source
                            else
                                source.copy(
                                    canvas = command.canvas,
                                    token = "target",
                                    nodes = emptyList(),
                                )
                        )
                    is WorkspaceCommand.Graph -> WorkspaceReply.Committed(operation, "graph", false)
                    is WorkspaceCommand.Load ->
                        WorkspaceReply.Loaded(
                            source.copy(canvas = command.canvas, token = "reload")
                        )
                    is WorkspaceCommand.UpgradeRelations ->
                        WorkspaceReply.Loaded(
                            source.copy(graphSchema = SEMANTIC_GRAPH_SCHEMA, token = "upgrade")
                        )
                    is WorkspaceCommand.Points -> WorkspaceReply.Linked("found", null)
                    else -> error("unexpected $command")
                }
            }
        }

    @Test
    fun referencePreviewIsReadOnlyAndCommitsOnDestinationToken() = runTest {
        val controller = WorkspaceController(repository, this)
        controller.mutable.value = selected
        controller.referenceSelectionTo("view", "other")
        advanceUntilIdle()
        assertEquals("canvas", controller.state.value.previousCanvas?.id)
        controller.canvasTap(emptyList(), LayoutPoint(700.0, 200.0))
        val pending = assertNotNull(controller.state.value.interaction.placement)
        assertEquals(source.nodes, pending.sourceNodes)
        assertEquals(1, calls.size)
        controller.confirmGroupReference(pending)
        advanceUntilIdle()
        val command = calls.single { it.second is WorkspaceCommand.Graph }
        assertEquals("target", command.first)
        val action =
            (command.second as WorkspaceCommand.Graph).edits.single() as GraphAction.ReferenceGroup
        assertEquals("other", action.canvas)
        assertEquals(setOf("a", "b"), action.placements.keys)
        assertEquals(2, action.placements.values.map { it.id }.distinct().size)
        assertNull(controller.state.value.interaction.placement)
        controller.switchPreviousCanvas("reload")
        advanceUntilIdle()
        assertEquals("other", controller.state.value.previousCanvas?.id)
        controller.switchPreviousCanvas("view")
        advanceUntilIdle()
        assertEquals("other", controller.state.value.scene?.canvas)
    }

    @Test
    fun staleLockedAndCancelledSelectionsNeverWrite() = runTest {
        val controller = WorkspaceController(repository, this)
        controller.mutable.value =
            selected.copy(viewingKeys = setOf(checkNotNull(source.copy(canvas = "other").viewKey)))
        assertTrue(controller.state.value.isCanvasViewing("other"))
        assertTrue(!controller.state.value.isCanvasViewing("canvas"))
        controller.referenceSelectionTo("view", "other")
        controller.mutable.value = selected
        controller.referenceSelectionTo("stale", "other")
        controller.referenceSelectionTo("view", "missing")
        advanceUntilIdle()
        assertTrue(calls.isEmpty())
        controller.referenceSelectionTo("view", "other")
        advanceUntilIdle()
        controller.canvasTap(emptyList(), LayoutPoint(700.0, 200.0))
        val canceled = assertNotNull(controller.state.value.interaction.placement)
        controller.cancelGroupMove()
        controller.confirmGroupReference(canceled)
        advanceUntilIdle()
        assertNull(controller.state.value.interaction.boxSelection)
        assertEquals(1, calls.size)
    }

    @Test
    fun presetNeedsConsentAndUsesUpgradedSnapshot() = runTest {
        val controller = WorkspaceController(repository, this)
        controller.mutable.value = WorkspaceScreen(scene = source, activeTool = CanvasTool.LINK)
        val preset = RelationPreset(PresetKind.WEAK)
        controller.selectRelationPreset("view", preset)
        advanceUntilIdle()
        assertTrue(calls.isEmpty())
        controller.selectRelationPreset("view", preset, true)
        advanceUntilIdle()
        assertEquals(WorkspaceCommand.UpgradeRelations("canvas", true), calls.single().second)
        for (id in listOf("a", "b")) controller.chooseCanvasHit(CanvasHit(HitKind.NODE, id, id))
        advanceUntilIdle()
        assertEquals("upgrade", calls.last().first)
        assertEquals(
            WorkspaceCommand.Points(PointAction.Link("a", "b", preset)),
            calls.last().second,
        )
    }

    @Test
    fun labelsAreIndexedByDisplayAndGroupByOrderedEndpoints() {
        val first = NamedLink("one", LayoutEdge("a", "b"))
        val info =
            SharedRelationInfo(
                "r",
                "m",
                "n",
                "canvas",
                "导师",
                listOf("one"),
                RelationPreset(PresetKind.DIRECTED),
            )
        val scene =
            source.copy(
                relations =
                    listOf(
                        first,
                        first.copy(id = "two"),
                        first.copy(id = "back", edge = LayoutEdge("b", "a")),
                    ),
                sharedRelations =
                    mapOf(
                        "r" to info,
                        "s" to info.copy(id = "s", name = null, displays = listOf("two")),
                    ),
            )
        assertEquals(listOf("导师", "指向", null), scene.associationDisplays().values.map { it.label })
        assertEquals(listOf(2, 1), scene.associationGroups().map { it.size })
    }
}

package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class SharedRelationsTest {
    private val link = NamedLink("edge", LayoutEdge("a", "b"))
    private val info =
        SharedRelationInfo("edge", "original", "original", "deleted", "参考", emptyList())
    private val scene =
        interactionScene().copy(graphSchema = MULTITRACK_GRAPH_SCHEMA, relations = listOf(link))
    private val hit = CanvasHit(HitKind.RELATION, "a", "b", "edge")
    private val screen = WorkspaceScreen(scene = scene, interaction = CanvasInteraction(edge = hit))

    @Test
    fun explicitUpgradeOnlyWritesWithNewTokenAndRejectsStaleOrViewingSelection() = runTest {
        val repository = Repository()
        val controller = WorkspaceController(repository, this)
        controller.mutable.value = screen
        val selection = checkNotNull(screen.selectedAssociation())
        controller.renameAssociation(selection, "参考", false)
        advanceUntilIdle()
        controller.mutable.value = screen.copy(viewingKeys = setOf(checkNotNull(scene.viewKey)))
        controller.renameAssociation(selection, "参考", true)
        advanceUntilIdle()
        assertTrue(repository.calls.isEmpty())
        controller.mutable.value = screen
        controller.renameAssociation(selection, "参考", true)
        advanceUntilIdle()
        assertEquals(listOf("view", "new", "new"), repository.calls.map { it.first })
        assertIs<WorkspaceCommand.UpgradeRelations>(repository.calls.first().second)
        val edit = assertIs<WorkspaceCommand.Graph>(repository.calls[1].second)
        assertEquals(GraphAction.RenameRelation("edge", "参考"), edit.edits.single())
        controller.renameAssociation(selection, "过期", true)
        advanceUntilIdle()
        assertEquals(3, repository.calls.size)
    }

    @Test
    fun hiddenRelationsUseExactLocationsAndExcludeDuplicates() {
        val center = RelationEnd("a", "original", "canvas")
        val shared = scene.copy(sharedRelations = mapOf(info.id to info), relations = emptyList())
        assertEquals(listOf(info), shared.availableRelations(center))
        assertEquals(listOf("b"), shared.displayTargets(center, info).map { it.id })
        assertTrue(
            shared.copy(unsupportedCoordinates = setOf("b")).displayTargets(center, info).isEmpty()
        )
        val shown = WorkspaceLink("new", center, center.copy(occurrence = "b"), info.id)
        assertTrue(
            shared.copy(workspaceLinks = listOf(shown)).displayTargets(center, info).isEmpty()
        )
    }

    private inner class Repository : WorkspaceRepository {
        val calls = mutableListOf<Pair<String?, WorkspaceCommand>>()

        override suspend fun attach(treeUri: String, create: Boolean) = Unit

        override fun close() = Unit

        override suspend fun execute(
            operation: String,
            view: String?,
            command: WorkspaceCommand,
        ): WorkspaceReply {
            calls += view to command
            return when (command) {
                is WorkspaceCommand.UpgradeRelations,
                is WorkspaceCommand.Load ->
                    WorkspaceReply.Loaded(
                        scene.copy(
                            token = "new",
                            graphSchema = SHARED_GRAPH_SCHEMA,
                            sharedRelations =
                                mapOf(info.id to info.copy(displays = listOf(link.id))),
                        )
                    )
                is WorkspaceCommand.Graph -> WorkspaceReply.Committed(operation, "graph", false)
                else -> error("Unexpected command $command")
            }
        }
    }
}

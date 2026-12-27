package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class LineToolsTest {
    @Test
    fun editCandidatesExcludeAutomaticParentAndUpgradePrecedesFirstCurveWrite() = runTest {
        val repository = LineRepository()
        val controller = WorkspaceController(repository, this)
        val scene = repository.scene
        controller.mutable.value = WorkspaceScreen(scene = scene, activeTool = CanvasTool.LINK)
        controller.selectLineMode(LineMode.CURVE)
        val point = LayoutPoint(280.0, 80.0)
        val positions = scene.nodes.associate { it.id to it.point }
        val parent = CanvasHit(HitKind.PARENT, "a", "b")
        val association = CanvasHit(HitKind.RELATION, "a", "b", "edge")
        val opposite = CanvasHit(HitKind.RELATION, "b", "a", "reverse")
        assertEquals(listOf(parent), scene.canvasHits(point, positions, 1.0))
        val hits = scene.canvasHits(point, positions, 36.0)
        assertTrue(parent in hits)
        val covered = hits + CanvasHit(HitKind.NODE, "cover", "cover")
        assertTrue(controller.lineToolTap(covered, point, positions, 1.0))
        assertTrue(controller.state.value.interaction.candidates.isEmpty())
        assertTrue(controller.lineToolTap(hits, point, positions, 1.0))
        assertEquals(listOf(association, opposite), controller.state.value.interaction.candidates)
        controller.chooseCanvasHit(association)
        controller.cancelLineUpgrade()
        advanceUntilIdle()
        assertTrue(repository.calls.isEmpty())
        controller.lineToolTap(hits, point, positions, 1.0)
        controller.chooseCanvasHit(association)
        controller.confirmLineUpgrade()
        advanceUntilIdle()
        assertIs<WorkspaceCommand.UpgradeLines>(repository.calls[0].second)
        assertEquals(scene.token, repository.calls[0].first)
        assertIs<WorkspaceCommand.Graph>(repository.calls[1].second)
        assertEquals("upgraded", repository.calls[1].first)
        assertEquals(scene.parents, repository.scene.parents)
        val control = repository.scene.relations[0].curvePoints.single()
        assertTrue(control.ratio in 0.48..0.52)
        val path =
            checkNotNull(
                AssociationRoutes(scene.routeShapes(positions), scene.relations)
                    .path(scene.relations.first())
            )
        val nearest = path.nearestPoint(point)
        assertEquals(nearest.y - point.y, control.perpendicularOffset, 1e-9)
        controller.selectLineMode(LineMode.FREE)
        assertTrue(controller.lineToolTap(hits, point, positions, 1.0))
        assertNull(controller.state.value.interaction.lines.freeStart)
        val blank = LayoutPoint(280.0, 300.0)
        assertTrue(controller.lineToolTap(emptyList(), blank, positions, 1.0))
        assertEquals(blank, controller.state.value.interaction.lines.freeStart)
        controller.close()
    }

    @Test
    fun draggingMaintainsControlOrderAndFreeEndpointsStayInCanvasCoordinates() {
        val source = interactionScene()
        val positions = source.nodes.associate { it.id to it.point }
        val line = FreeLineInfo("free", LayoutPoint(40.0, 90.0), LayoutPoint(600.0, 190.0))
        val scene =
            source.copy(
                graphSchema = LINE_GRAPH_SCHEMA,
                relations =
                    listOf(
                        NamedLink(
                            "edge",
                            LayoutEdge("a", "b"),
                            listOf(
                                AssociationCurvePoint(0.2, 0.0),
                                AssociationCurvePoint(0.4, 20.0),
                                AssociationCurvePoint(0.6, 0.0),
                            ),
                        )
                    ),
                freeLines = listOf(line),
            )
        val curve =
            assertIs<CanvasLineEdit.SetCurve>(
                scene.lineDragEdit(
                    LineHandle.Curve("edge", 1),
                    LayoutPoint(650.0, 180.0),
                    positions,
                )
            )
        assertTrue(curve.points[1].ratio in 0.2..<0.6)
        assertEquals(100.0, curve.points[1].perpendicularOffset)
        val shifted = positions.mapValues { (_, point) -> LayoutPoint(point.x + 200.0, point.y) }
        assertTrue(scene.canvasHits(line.start, positions, 1.0).none { it.kind == HitKind.FREE })
        assertEquals(
            scene.lineHandlePositions(line.hit(), positions),
            scene.lineHandlePositions(line.hit(), shifted),
        )
        val handle = LineHandle.Free(line.id, LineEnd.END)
        assertNull(scene.lineDragEdit(handle, line.start, positions))
        val moved =
            assertIs<CanvasLineEdit.MoveFree>(
                scene.lineDragEdit(handle, LayoutPoint(12.0, 34.0), shifted)
            )
        assertEquals(line.start, line.withPreview(moved).start)
        assertEquals(LayoutPoint(12.0, 34.0), line.withPreview(moved).end)
    }

    @Test
    fun reversalKeepsTheIdentityAndWorldPositionsOfCurveControls() {
        val link =
            NamedLink(
                "edge",
                LayoutEdge("a", "b"),
                listOf(
                    AssociationCurvePoint(0.25, 32.0),
                    AssociationCurvePoint(0.6, -20.0),
                ),
            )
        val edits = link.endpointEdits("canvas", LayoutEdge("b", "a"))
        assertEquals(GraphAction.RemoveRelation("edge"), edits.first())
        assertEquals(GraphAction.Relation("edge", "b", "a"), edits[1])
        val curve =
            assertIs<CanvasLineEdit.SetCurve>(assertIs<GraphAction.Line>(edits.last()).action)
        assertEquals("edge", curve.edge)
        val from = LayoutPoint(-50.0, 75.0)
        val to = LayoutPoint(240.0, 380.0)
        val original = link.curvePoints.map(AssociationFrame(from, to)::project)
        val reversed = curve.points.map(AssociationFrame(to, from)::project).reversed()
        assertEquals(original.size, reversed.size)
        original.zip(reversed).forEach { (before, after) ->
            assertEquals(before.x, after.x, 1e-9)
            assertEquals(before.y, after.y, 1e-9)
        }
    }

    @Test
    fun selectionRejectsDuplicateAndStaleReversalAndRetainsEdgeForEditing() = runTest {
        val repository = LineRepository()
        val controller = WorkspaceController(repository, this)
        val hit = CanvasHit(HitKind.RELATION, "a", "b", "edge")
        val screen =
            WorkspaceScreen(scene = repository.scene, interaction = CanvasInteraction(edge = hit))
        controller.mutable.value = screen
        val selection = checkNotNull(screen.selectedAssociation())
        controller.reverseAssociation(selection)
        advanceUntilIdle()
        assertEquals("已有反向关联，原连线保持不变", controller.state.value.notice)
        controller.cancelCanvasAction()
        controller.reverseAssociation(selection)
        advanceUntilIdle()
        assertTrue(repository.calls.isEmpty())
        assertNull(
            screen
                .copy(interaction = CanvasInteraction(edge = hit.copy(kind = HitKind.PARENT)))
                .selectedAssociation()
        )
        controller.mutable.value = screen
        controller.editAssociationCurve(selection)
        assertTrue(controller.state.value.editingCurve)
        assertEquals(hit, controller.state.value.interaction.edge)
        assertNull(controller.state.value.selectedAssociation())
        controller.close()
    }

    @Test
    fun restoringStraightLineClearsOnlyTheSelectedControls() = runTest {
        val repository = LineRepository()
        val links =
            repository.scene.relations.map {
                it.copy(curvePoints = listOf(AssociationCurvePoint(0.5, 18.0)))
            }
        repository.scene = repository.scene.copy(graphSchema = LINE_GRAPH_SCHEMA, relations = links)
        val controller = WorkspaceController(repository, this)
        val hit = CanvasHit(HitKind.RELATION, "a", "b", "edge")
        controller.mutable.value =
            WorkspaceScreen(scene = repository.scene, interaction = CanvasInteraction(edge = hit))
        controller.straightenAssociation(checkNotNull(controller.state.value.selectedAssociation()))
        advanceUntilIdle()
        assertEquals(
            links.first().copy(curvePoints = emptyList()),
            repository.scene.relations.first(),
        )
        assertEquals(links.last(), repository.scene.relations.last())
        assertEquals(hit, controller.state.value.interaction.edge)
        controller.close()
    }

    @Test
    fun reconnectKeepsRelativeControlsAndRejectsInvalidTargets() = runTest {
        val repository = LineRepository()
        val link =
            repository.scene.relations
                .first()
                .copy(curvePoints = listOf(AssociationCurvePoint(0.3, 12.0)))
        val edits = link.endpointEdits("canvas", LayoutEdge("c", "b"))
        assertEquals(
            listOf(
                GraphAction.RemoveRelation("edge"),
                GraphAction.Relation("edge", "c", "b"),
                GraphAction.Line(CanvasLineEdit.SetCurve("canvas", "edge", link.curvePoints)),
            ),
            edits,
        )
        val scene =
            repository.scene.copy(
                nodes =
                    repository.scene.nodes +
                        repository.scene.nodes
                            .first()
                            .copy(id = "c", point = LayoutPoint(0.0, 200.0)),
                relations = listOf(link, NamedLink("other", LayoutEdge("c", "b"))),
                graphSchema = LINE_GRAPH_SCHEMA,
            )
        val controller = WorkspaceController(repository, this)
        val hit = CanvasHit(HitKind.RELATION, "a", "b", "edge")
        val screen = WorkspaceScreen(scene = scene, interaction = CanvasInteraction(edge = hit))
        controller.mutable.value = screen
        val selection = checkNotNull(screen.selectedAssociation())
        controller.reconnectAssociation(selection, true, "c")
        advanceUntilIdle()
        assertEquals("已有同向关联，原连线保持不变", controller.state.value.notice)
        controller.reconnectAssociation(selection, false, "a")
        controller.reconnectAssociation(selection, true, "missing")
        advanceUntilIdle()
        controller.mutable.value = screen.copy(scene = scene.copy(token = "changed"))
        controller.reconnectAssociation(selection, false, "c")
        advanceUntilIdle()
        assertTrue(repository.calls.isEmpty())
        controller.close()
    }

    @Test
    fun endpointHandlesFollowTheRenderedCurveAndRequireAnEditableSelection() {
        val source = LineRepository().scene
        val link =
            source.relations.first().copy(curvePoints = listOf(AssociationCurvePoint(0.3, 120.0)))
        val scene = source.copy(relations = listOf(link), graphSchema = LINE_GRAPH_SCHEMA)
        val hit = CanvasHit(HitKind.RELATION, "a", "b", "edge")
        val screen = WorkspaceScreen(scene = scene, interaction = CanvasInteraction(edge = hit))
        val points = scene.nodes.associate { it.id to it.point }
        val handles = checkNotNull(screen.associationEndpoints(points))
        val shapes = scene.nodes.map { ShapeGeometry(it.point, it.displayGeometry) }
        val path = checkNotNull(associationPath(shapes.first(), shapes.last(), link.curvePoints))
        assertEquals(LineEnd.START, handles.hit(path.vertices.first(), 1.0))
        assertEquals(LineEnd.END, handles.hit(path.vertices.last(), 1.0))
        assertNull(handles.hit(path.vertices.first(), 1000.0))
        assertNull(screen.associationEndpoints(points - "b"))
        assertNull(screen.copy(busy = true).associationEndpoints(points))
        assertNull(screen.copy(activeTool = CanvasTool.DELETE).associationEndpoints(points))
        assertNull(screen.copy(interaction = CanvasInteraction()).associationEndpoints(points))
    }

    @Test
    fun dragTargetsRejectBlankOverlapsAndDuplicatesInTheChosenDirection() {
        val source = LineRepository().scene
        val c = source.nodes.first().copy(id = "c")
        val scene =
            source.copy(
                nodes = source.nodes + c,
                relations = source.relations + NamedLink("other", LayoutEdge("c", "b")),
            )
        val points = scene.nodes.associate { it.id to it.point } + ("c" to LayoutPoint(0.0, 400.0))
        val hit = CanvasHit(HitKind.RELATION, "a", "b", "edge")
        val target = ShapeGeometry(points.getValue("c"), c.displayGeometry).center
        val ends = ReconnectTargets(scene, points, hit, LineEnd.END)
        assertEquals("c", ends.at(target)?.first)
        assertNull(ends.at(LayoutPoint(-200.0, -200.0)))
        scene.nodes.take(2).forEach {
            assertNull(ends.at(ShapeGeometry(it.point, it.displayGeometry).center))
        }
        assertNull(ReconnectTargets(scene, points, hit, LineEnd.START).at(target))
        val overlap = points + ("a" to points.getValue("c"))
        assertNull(ReconnectTargets(scene, overlap, hit, LineEnd.END).at(target))
    }

    private class LineRepository : WorkspaceRepository {
        val calls = mutableListOf<Pair<String?, WorkspaceCommand>>()
        var scene =
            interactionScene()
                .copy(
                    graphSchema = 3,
                    parents = listOf(LayoutEdge("a", "b")),
                    relations =
                        listOf(
                            NamedLink("edge", LayoutEdge("a", "b")),
                            NamedLink("reverse", LayoutEdge("b", "a")),
                        ),
                )

        override suspend fun attach(treeUri: String, create: Boolean) = Unit

        override fun close() = Unit

        override suspend fun execute(
            operation: String,
            view: String?,
            command: WorkspaceCommand,
        ): WorkspaceReply {
            calls += view to command
            return when (command) {
                is WorkspaceCommand.UpgradeLines -> {
                    scene = scene.copy(graphSchema = LINE_GRAPH_SCHEMA, token = "upgraded")
                    WorkspaceReply.Loaded(scene)
                }
                is WorkspaceCommand.Graph -> {
                    val action = command.edits.single() as GraphAction.Line
                    val curve = action.action as CanvasLineEdit.SetCurve
                    scene =
                        scene.copy(
                            relations =
                                scene.relations.map {
                                    if (it.id == curve.edge) it.copy(curvePoints = curve.points)
                                    else it
                                }
                        )
                    WorkspaceReply.Committed(operation, "graph", false)
                }
                is WorkspaceCommand.Load -> WorkspaceReply.Loaded(scene.copy(token = operation))
                else -> error("Unexpected command $command")
            }
        }
    }
}

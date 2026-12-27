package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceControllerTest {
    private class Repository : WorkspaceRepository {
        data class Call(val view: String?, val command: WorkspaceCommand, val operation: String)

        val calls = mutableListOf<Call>()
        var scene =
            Scene(
                "initial",
                "workspace",
                true,
                listOf(CanvasInfo("canvas", "主题", Narrative.MINDMAP, null)),
                mapOf("module" to ModuleInfo("module", "共享内容", "#8bb8a8")),
                "canvas",
                listOf("canvas"),
                listOf(
                    NodeInfo(
                        "node",
                        "module",
                        null,
                        LayoutPoint(10.0, 20.0),
                        false,
                        false,
                        false,
                        null,
                        null,
                        "0",
                        0,
                        null,
                    )
                ),
                emptyList(),
                emptyList(),
                emptyList(),
                emptySet(),
                emptySet(),
            )
        var failLoad = false
        var failGraph = false
        var conflict = false
        var recycleConflict = false
        var staleRecycle = false
        var recycleReviews = 0
        var failRecycleCommit = false
        var invalidateNextLoad = false
        var historyReply: WorkspaceReply.HistoryResult? = null
        var actionReviews = 0
        var createdModules = 0
        private var preparedCounter = 0

        override suspend fun attach(treeUri: String, create: Boolean) = Unit

        override fun close() = Unit

        override suspend fun execute(
            operation: String,
            view: String?,
            command: WorkspaceCommand,
        ): WorkspaceReply {
            calls.add(Call(view, command, operation))
            return when (command) {
                is WorkspaceCommand.Recycle -> actionReply(operation, command.action)
                WorkspaceCommand.Recover -> recoveryReply()
                WorkspaceCommand.ReviewRecycle -> recycleReviewReply()
                is WorkspaceCommand.ResolveRecycle -> recycleResolutionReply(operation)
                is WorkspaceCommand.Graph -> graphReply(operation, command)
                is WorkspaceCommand.History ->
                    historyReply
                        ?: WorkspaceReply.HistoryResult(
                            WorkspaceReply.Committed(operation, "graph", false),
                            null,
                        )
                is WorkspaceCommand.Points -> pointReply(operation, command.action)
                else -> documentOrLoadReply(operation, command)
            }
        }

        private fun documentOrLoadReply(
            operation: String,
            command: WorkspaceCommand,
        ): WorkspaceReply =
            when (command) {
                is WorkspaceCommand.Load,
                is WorkspaceCommand.Navigate,
                is WorkspaceCommand.ShowCommittedLayout,
                is WorkspaceCommand.RebindDocuments -> loadReply(operation)
                is WorkspaceCommand.BeginEdit ->
                    WorkspaceReply.Editing(
                        Editor("original-edit", command.module, "共享内容", "#8bb8a8", "原正文")
                    )
                is WorkspaceCommand.SaveEdit ->
                    if (conflict)
                        WorkspaceReply.Reviewed(
                            ConflictReview("review", "edit", command.body, "外部正文", null, null)
                        )
                    else WorkspaceReply.Committed(operation, "document", false)
                is WorkspaceCommand.CreateModule -> {
                    createdModules++
                    WorkspaceReply.Committed(operation, "document", false)
                }
                is WorkspaceCommand.Resolve ->
                    WorkspaceReply.Committed(operation, "document", false)
                else -> error("Unexpected request: $command")
            }

        private fun loadReply(operation: String): WorkspaceReply.Loaded {
            val inv = invalidateNextLoad
            invalidateNextLoad = false
            if (failLoad) throw WorkspaceFailure(FailureKind.STORAGE, "读取失败")
            scene = scene.copy(token = operation, history = scene.history.copy(invalidated = inv))
            return WorkspaceReply.Loaded(scene)
        }

        private fun pointReply(operation: String, action: PointAction): WorkspaceReply =
            when (action) {
                is PointAction.Prepare -> {
                    preparedCounter++
                    WorkspaceReply.PointPrepared(
                        PreparedPoint(
                            "prep-$preparedCounter",
                            "m-$preparedCounter",
                            "occ-$preparedCounter",
                            "#8bb8a8",
                        )
                    )
                }
                is PointAction.Place -> {
                    val existing = scene.nodes.any { it.id == "occ-$preparedCounter" }
                    if (!existing) {
                        scene =
                            scene.copy(
                                nodes =
                                    scene.nodes +
                                        NodeInfo(
                                            "occ-$preparedCounter",
                                            "m-$preparedCounter",
                                            null,
                                            LayoutPoint(0.0, 0.0),
                                            false,
                                            false,
                                            false,
                                            null,
                                            null,
                                            "0",
                                            0,
                                            null,
                                        )
                            )
                    }
                    WorkspaceReply.Committed(operation, "graph", false)
                }
                else -> WorkspaceReply.Committed(operation, "graph", false)
            }

        var trashEntriesCount = 1

        private fun actionReply(operation: String, action: RecycleAction): WorkspaceReply {
            val impact =
                RecycleImpact(
                    false,
                    "node",
                    listOf(RecycleModule("module", "共享内容")),
                    listOf("node"),
                    emptyList(),
                    emptyList(),
                    listOf("module"),
                    null,
                    emptyList(),
                )
            return when (action) {
                RecycleAction.ListEntries -> trashListReply(impact)
                is RecycleAction.PurgeTrash -> {
                    val count = trashEntriesCount
                    trashEntriesCount = 0
                    WorkspaceReply.TrashPurged(
                        TrashPurgeReceipt(
                            purgedEntries = count,
                            deletedArchives = count,
                            skippedArchives = emptyList(),
                            freedBytes = 256 * count,
                        )
                    )
                }
                is RecycleAction.Commit -> {
                    if (failRecycleCommit) throw WorkspaceFailure(FailureKind.STORAGE, "提交后读取失败")
                    if (recycleConflict) WorkspaceReply.PendingConflict("recycle")
                    else WorkspaceReply.Committed(operation, "recycle", false)
                }
                else -> {
                    actionReviews++
                    WorkspaceReply.RecyclePrepared(
                        RecycleActionPreview(
                            "action-$actionReviews",
                            action is RecycleAction.PreviewRestoration,
                            impact,
                            emptyList(),
                        )
                    )
                }
            }
        }

        private fun trashListReply(impact: RecycleImpact): WorkspaceReply {
            if (trashEntriesCount == 0) {
                return WorkspaceReply.TrashLoaded(TrashListing("trash-empty", emptyList()))
            }
            val root = RestoreRoot("node", "canvas", null, Narrative.MINDMAP)
            val entry = TrashEntry("entry-1", false, impact, listOf(root), null)
            return WorkspaceReply.TrashLoaded(TrashListing("trash-1", listOf(entry)))
        }

        private fun recoveryReply(): WorkspaceReply =
            if (recycleConflict) WorkspaceReply.PendingConflict("recycle")
            else WorkspaceReply.NoPending

        private fun recycleReviewReply(): WorkspaceReply {
            recycleReviews += 1
            return WorkspaceReply.RecycleReviewed(
                RecycleReview(
                    "recycle-$recycleReviews",
                    false,
                    listOf(
                        RecycleResourceReview(
                            "note.md",
                            "before",
                            null,
                            "external-$recycleReviews",
                        )
                    ),
                    null,
                    null,
                )
            )
        }

        private fun recycleResolutionReply(operation: String): WorkspaceReply {
            if (staleRecycle) {
                staleRecycle = false
                return WorkspaceReply.PendingConflict("recycle")
            } else {
                recycleConflict = false
                return WorkspaceReply.Committed(operation, "recycle", false)
            }
        }

        private fun graphReply(operation: String, command: WorkspaceCommand.Graph): WorkspaceReply {
            if (failGraph) throw WorkspaceFailure(FailureKind.PENDING, "外部图变化")
            command.edits
                .filterIsInstance<GraphAction.Layout>()
                .flatMap { it.nodes }
                .forEach { changed ->
                    scene =
                        scene.copy(
                            nodes =
                                scene.nodes.map {
                                    if (it.id == changed.id)
                                        it.copy(
                                            point = changed.point,
                                            pinned = changed.pinned,
                                        )
                                    else it
                                }
                        )
                }
            return WorkspaceReply.Committed(operation, "graph", false)
        }
    }

    @Test
    fun activeRecycleRequiresConfirmationAndKeepsViewedTokenWhileLayoutIsPaused() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.previewRemoval("node", false)
        advanceUntilIdle()
        val viewed = controller.state.value.scene!!.token
        controller.visible(true)
        advanceTimeBy(500)
        runCurrent()
        assertTrue(repository.calls.none { it.command is WorkspaceCommand.Graph })
        assertTrue(
            repository.calls.none {
                (it.command as? WorkspaceCommand.Recycle)?.action is RecycleAction.Commit
            }
        )
        assertEquals("action-1", controller.state.value.recycleAction!!.token)
        controller.commitRecycleAction()
        advanceUntilIdle()
        val submit =
            repository.calls.single {
                (it.command as? WorkspaceCommand.Recycle)?.action is RecycleAction.Commit
            }
        assertEquals(viewed, submit.view)
        assertEquals(
            "action-1",
            ((submit.command as WorkspaceCommand.Recycle).action as RecycleAction.Commit).review,
        )
        assertNull(controller.state.value.recycleAction)
        assertTrue(!controller.state.value.recyclePending)
        assertEquals("已移入回收站", controller.state.value.notice)
        controller.close()
    }

    @Test
    fun recycleListPinsChoicesAndDirtyDraftPreventsAnyActiveRecycleRequest() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.edit("module", "node")
        advanceUntilIdle()
        controller.draft("草稿", "#8bb8a8", "未保存")
        val count = repository.calls.size
        controller.previewRemoval("module", true)
        controller.openTrash()
        advanceUntilIdle()
        assertEquals(count, repository.calls.size)
        assertEquals("未保存", controller.state.value.draft!!.body)
        controller.closeEditor()
        controller.openTrash()
        advanceUntilIdle()
        val choices = listOf(RestoreDestination("node", "other-canvas", "parent"))
        controller.previewRestoration("entry-1", choices, "notes/restored.md")
        advanceUntilIdle()
        val command =
            (repository.calls.last().command as WorkspaceCommand.Recycle).action
                as RecycleAction.PreviewRestoration
        assertEquals("trash-1", command.trash)
        assertEquals(choices, command.placements)
        assertEquals("notes/restored.md", command.contentPath)
        controller.closeRecycleAction()
        assertNotNull(controller.state.value.trash)
        assertNull(controller.state.value.recycleAction)
        controller.purgeTrash()
        advanceUntilIdle()
        val purgeCommand =
            repository.calls
                .mapNotNull {
                    (it.command as? WorkspaceCommand.Recycle)?.action as? RecycleAction.PurgeTrash
                }
                .single()
        assertEquals("trash-1", purgeCommand.trash)
        assertTrue(controller.state.value.trash!!.entries.isEmpty())
        assertEquals("已永久清空回收站（清理 1 条记录）", controller.state.value.notice)

        // Purging an already empty trash fails closed without issuing PurgeTrash.
        val callsBeforeEmpty = repository.calls.size
        controller.purgeTrash()
        advanceUntilIdle()
        assertEquals(callsBeforeEmpty, repository.calls.size)
        assertEquals(FailureKind.INPUT, controller.state.value.error?.kind)

        controller.closeTrash()
        assertNull(controller.state.value.trash)
        controller.close()
    }

    @Test
    fun activeRecycleFailureKeepsLayoutPausedAndRecoveryClearsStalePreviewsAfterReload() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.previewRemoval("node", false)
        advanceUntilIdle()
        repository.failRecycleCommit = true
        controller.commitRecycleAction()
        advanceUntilIdle()
        assertTrue(controller.state.value.recyclePending)
        controller.closeRecycleAction()
        controller.visible(true)
        advanceTimeBy(500)
        runCurrent()
        assertTrue(repository.calls.none { it.command is WorkspaceCommand.Graph })
        controller.recover()
        advanceUntilIdle()
        assertTrue(!controller.state.value.recyclePending)
        assertNull(controller.state.value.recycleAction)
        assertNull(controller.state.value.trash)
        controller.close()
    }

    @Test
    fun recycleChoiceRequiresCurrentReviewAndPausesLayoutUntilRecoveryCompletes() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.visible(true)
        advanceTimeBy(32)
        runCurrent()
        repository.recycleConflict = true
        controller.recover()
        advanceUntilIdle()
        assertEquals("recycle-1", controller.state.value.recycleReview!!.token)
        assertTrue(controller.state.value.recyclePending)
        assertTrue(repository.calls.none { it.command is WorkspaceCommand.ResolveRecycle })
        controller.closeRecycleReview()
        advanceTimeBy(500)
        runCurrent()
        assertTrue(repository.calls.none { it.command is WorkspaceCommand.Graph })
        controller.reviewRecycleAgain()
        advanceUntilIdle()
        repository.staleRecycle = true
        controller.resolveRecycle(true)
        advanceUntilIdle()
        assertEquals("recycle-3", controller.state.value.recycleReview!!.token)
        assertTrue(controller.state.value.recyclePending)
        controller.resolveRecycle(false)
        advanceUntilIdle()
        val choices =
            repository.calls.map { it.command }.filterIsInstance<WorkspaceCommand.ResolveRecycle>()
        assertEquals(listOf("recycle-2", "recycle-3"), choices.map { it.review })
        assertEquals(listOf(true, false), choices.map { it.completeOriginal })
        assertNull(controller.state.value.recycleReview)
        assertTrue(!controller.state.value.recyclePending)
        assertEquals(WorkspaceCommand.Navigate("canvas"), repository.calls.last().command)
        controller.close()
    }

    @Test
    fun failedReloadAfterRecycleReceiptKeepsLayoutPausedUntilCheckedRecovery() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        val previous = controller.state.value.scene
        repository.recycleConflict = true
        controller.recover()
        advanceUntilIdle()
        repository.failLoad = true
        controller.resolveRecycle(false)
        advanceUntilIdle()
        assertEquals(previous, controller.state.value.scene)
        assertEquals(FailureKind.STORAGE, controller.state.value.error!!.kind)
        assertTrue(controller.state.value.recyclePending)
        assertNotNull(controller.state.value.recycleReview)
        controller.closeRecycleReview()
        controller.visible(true)
        advanceTimeBy(500)
        runCurrent()
        assertTrue(repository.calls.none { it.command is WorkspaceCommand.Graph })
        repository.failLoad = false
        controller.recover()
        advanceUntilIdle()
        assertTrue(!controller.state.value.recyclePending)
        assertNull(controller.state.value.recycleReview)
        assertEquals("canvas", controller.state.value.scene!!.canvas)
        controller.close()
    }

    @Test
    fun pendingRecoveryCannotDiscardAnUnsavedEditorDraft() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.edit("module", "node")
        advanceUntilIdle()
        controller.draft("标题", "#ffffff", "未保存正文")
        val before = controller.state.value.draft
        val recoveries = repository.calls.count { it.command == WorkspaceCommand.Recover }
        repository.recycleConflict = true
        controller.recover()
        advanceUntilIdle()
        assertEquals(FailureKind.INPUT, controller.state.value.error!!.kind)
        assertEquals(before, controller.state.value.draft)
        assertEquals(recoveries, repository.calls.count { it.command == WorkspaceCommand.Recover })
        assertNull(controller.state.value.recycleReview)
        controller.close()
    }

    @Test
    fun openingMindmapStaysFreeLayoutAndEditGestureOrBackgroundCancelsArrangeBeforeAnyWrite() =
        runTest {
            val repository = Repository()
            repository.scene =
                repository.scene.copy(
                    nodes =
                        listOf(
                            repository.scene.nodes
                                .single()
                                .copy(id = "a", point = LayoutPoint(0.0, 0.0)),
                            repository.scene.nodes
                                .single()
                                .copy(id = "b", point = LayoutPoint(20.0, 0.0)),
                        )
                )
            val controller =
                WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
            controller.attach("tree", false)
            advanceUntilIdle()
            controller.visible(true)
            advanceTimeBy(200)
            runCurrent()
            assertTrue(repository.calls.none { it.command is WorkspaceCommand.Graph })
            assertNull(controller.state.value.layoutStatus)

            controller.arrangeCanvas()
            assertEquals(LayoutStatus.RUNNING, controller.state.value.layoutStatus)
            controller.edit("module", "a")
            advanceUntilIdle()
            assertNotNull(controller.state.value.editor)
            assertTrue(repository.calls.none { it.command is WorkspaceCommand.Graph })

            controller.closeEditor()
            controller.arrangeCanvas()
            controller.canvasGesture(true)
            controller.visible(false)
            controller.canvasGesture(false)
            advanceUntilIdle()
            assertTrue(repository.calls.none { it.command is WorkspaceCommand.Graph })
        }

    @Test
    fun dragUsesDisplayedTokenAndCancelsOldFramesWithoutOverwritingPin() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        val displayed = controller.state.value.scene!!.token
        controller.visible(true)
        advanceTimeBy(32)
        runCurrent()
        val point = LayoutPoint(320.0, -45.0)
        controller.drag("node", point)
        advanceUntilIdle()
        val graphCalls = repository.calls.filter { it.command is WorkspaceCommand.Graph }
        assertEquals(1, graphCalls.size)
        assertEquals(displayed, graphCalls.single().view)
        assertEquals(point, controller.state.value.scene!!.nodes.single().point)
        assertFalse(controller.state.value.scene!!.nodes.single().pinned)
    }

    @Test
    fun lockedNodeDoesNotMoveOrCreateAHistoryWrite() = runTest {
        val repository = Repository()
        repository.scene =
            repository.scene.copy(nodes = repository.scene.nodes.map { it.copy(pinned = true) })
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        val before = controller.state.value.scene!!.nodes.single().point
        controller.drag("node", LayoutPoint(999.0, 999.0))
        advanceUntilIdle()
        assertEquals(before, controller.state.value.scene!!.nodes.single().point)
        assertTrue(repository.calls.none { it.command is WorkspaceCommand.Graph })
        controller.close()
    }

    @Test
    fun failedScanKeepsSceneAndFailedLinkReportsAlreadySavedModule() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        val original = controller.state.value.scene
        repository.failLoad = true
        controller.refresh()
        advanceUntilIdle()
        assertEquals(original, controller.state.value.scene)
        assertEquals(FailureKind.STORAGE, controller.state.value.error!!.kind)
        repository.failLoad = false
        repository.failGraph = true
        controller.addModule("新模块", "#ffffff", "内容", null, null, "0")
        advanceUntilIdle()
        assertTrue(controller.state.value.notice!!.contains("模块已保存，但画布关联未完成"))
        assertEquals(FailureKind.PENDING, controller.state.value.error!!.kind)
        assertEquals(1, repository.calls.count { it.command is WorkspaceCommand.CreateModule })
        assertTrue(repository.calls.any { it.command is WorkspaceCommand.RebindDocuments })
    }

    @Test
    fun conflictRetainsDraftAndOriginalEditTokenUntilExplicitChoice() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.edit("module", "node")
        advanceUntilIdle()
        controller.draft("新标题", "#ffffff", "我的草稿")
        repository.conflict = true
        controller.saveEditor()
        advanceUntilIdle()
        assertEquals(
            "original-edit",
            (repository.calls.last().command as WorkspaceCommand.SaveEdit).edit,
        )
        assertEquals("我的草稿", controller.state.value.draft!!.body)
        assertNotNull(controller.state.value.review)
        assertTrue(repository.calls.none { it.command is WorkspaceCommand.Resolve })
        controller.resolve(true)
        advanceUntilIdle()
        val resolution =
            repository.calls.single { it.command is WorkspaceCommand.Resolve }.command
                as WorkspaceCommand.Resolve
        assertEquals("review", resolution.review)
        assertTrue(resolution.local)
        assertNull(controller.state.value.review)
    }

    @Test
    fun explicitArrangeSkipsPinnedNodes() = runTest {
        val repository = arrangeRepository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.arrangeCanvas()
        advanceUntilIdle()
        val arrangeCall = repository.calls.last { it.command is WorkspaceCommand.Graph }
        val layoutEdit =
            (arrangeCall.command as WorkspaceCommand.Graph).edits.single() as GraphAction.Layout
        assertTrue(layoutEdit.nodes.none { it.id == "pin" })
        assertTrue(layoutEdit.nodes.any { it.id == "free" })
        val display = repository.calls.last()
        assertEquals(WorkspaceCommand.ShowCommittedLayout(arrangeCall.operation), display.command)
        assertEquals(arrangeCall.view, display.view)
        assertEquals(LayoutStatus.SETTLED, controller.state.value.layoutStatus)
        assertEquals("已完成自动整理", controller.state.value.notice)
    }

    @Test
    fun failedCommittedLayoutProjectionKeepsPriorSceneAndBlocksFurtherLayout() = runTest {
        val repository = arrangeRepository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        val before = controller.state.value.scene
        repository.failLoad = true
        controller.arrangeCanvas()
        advanceUntilIdle()
        val failed = controller.state.value
        assertEquals(before, failed.scene)
        assertTrue(failed.reconciliationBlocked)
        assertFalse(failed.busy)
        assertNull(failed.layoutStatus)
        assertEquals("读取失败", failed.error?.message)
        assertEquals(1, repository.calls.count { it.command is WorkspaceCommand.Graph })
        controller.arrangeCanvas()
        advanceUntilIdle()
        assertEquals(1, repository.calls.count { it.command is WorkspaceCommand.Graph })
        repository.failLoad = false
        controller.refresh()
        advanceUntilIdle()
        assertFalse(controller.state.value.reconciliationBlocked)
        assertEquals(repository.scene, controller.state.value.scene)
    }

    private fun arrangeRepository(): Repository {
        val repository = Repository()
        val circle = NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0)
        val base = repository.scene.nodes.single()
        repository.scene =
            repository.scene.copy(
                graphSchema = 2,
                nodes =
                    listOf(
                        base.copy(
                            id = "pin",
                            point = LayoutPoint(0.0, 0.0),
                            pinned = true,
                            geometry = circle,
                        ),
                        base.copy(
                            id = "free",
                            point = LayoutPoint(40.0, 0.0),
                            pinned = false,
                            geometry = circle,
                        ),
                    ),
            )
        return repository
    }

    @Test
    fun resizeSkipsNoopAndCommitsSingleCollisionStep() = runTest {
        val repository = Repository()
        val circle = NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0)
        val base = repository.scene.nodes.single()
        repository.scene =
            repository.scene.copy(
                graphSchema = 2,
                nodes =
                    listOf(
                        base.copy(
                            id = "pin",
                            point = LayoutPoint(0.0, 0.0),
                            pinned = true,
                            geometry = circle,
                        ),
                        base.copy(
                            id = "free",
                            point = LayoutPoint(170.0, 0.0),
                            pinned = false,
                            geometry = circle,
                        ),
                    ),
            )
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        val callsBeforeNoop = repository.calls.size
        controller.resizeNode("pin", circle)
        advanceUntilIdle()
        assertEquals(callsBeforeNoop, repository.calls.size)
        controller.resizeNode("pin", NodeGeometry(NodeShape.CAPSULE, 280.0, 120.0))
        advanceUntilIdle()
        val resizeCall =
            repository.calls.last { it.command is WorkspaceCommand.Graph }.command
                as WorkspaceCommand.Graph
        assertEquals(2, resizeCall.edits.size)
        assertIs<GraphAction.Resize>(resizeCall.edits[0])
        assertIs<GraphAction.Layout>(resizeCall.edits[1])
    }

    @Test
    fun pointCreationPushesNeighborsInSinglePlaceCommand() = runTest {
        val repository = Repository()
        val circle = NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0)
        val base = repository.scene.nodes.single()
        repository.scene =
            repository.scene.copy(
                graphSchema = 2,
                nodes =
                    listOf(
                        base.copy(
                            id = "free",
                            point = LayoutPoint(0.0, 0.0),
                            pinned = false,
                            geometry = circle,
                        )
                    ),
            )
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.activateTool(CanvasTool.NEW)
        controller.canvasTap(emptyList(), LayoutPoint(90.0, 80.0))
        advanceUntilIdle()
        val place =
            repository.calls
                .map { it.command }
                .filterIsInstance<WorkspaceCommand.Points>()
                .map { it.action }
                .filterIsInstance<PointAction.Place>()
                .single()
        assertTrue(place.layout.any { it.id == "free" })
    }

    @Test
    fun blockedPointCreationRejectsBeforeCreatingEmptyModuleFile() = runTest {
        val repository = Repository()
        val rect = NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 200.0, 200.0)
        val base = repository.scene.nodes.single()
        val coords =
            listOf(
                "n" to LayoutPoint(0.0, -140.0),
                "s" to LayoutPoint(0.0, 140.0),
                "w" to LayoutPoint(-140.0, 0.0),
                "e" to LayoutPoint(140.0, 0.0),
                "nw" to LayoutPoint(-120.0, -120.0),
                "ne" to LayoutPoint(120.0, -120.0),
                "sw" to LayoutPoint(-120.0, 120.0),
                "se" to LayoutPoint(120.0, 120.0),
            )
        repository.scene =
            repository.scene.copy(
                graphSchema = 2,
                nodes =
                    coords.map { (id, pt) ->
                        base.copy(id = id, point = pt, pinned = true, geometry = rect)
                    },
            )
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.activateTool(CanvasTool.NEW)
        val modulesBefore = repository.createdModules
        controller.canvasTap(emptyList(), LayoutPoint(100.0, 100.0))
        advanceUntilIdle()
        assertEquals(modulesBefore, repository.createdModules)
        assertNotNull(controller.state.value.notice)
    }

    @Test
    fun timelineDragReordersSameGroup() = runTest {
        val repository = Repository()
        val circle = NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0)
        val base = repository.scene.nodes.single()
        repository.scene =
            repository.scene.copy(
                graphSchema = 2,
                canvases = listOf(CanvasInfo("canvas", "时间线", Narrative.TIMELINE, null)),
                nodes =
                    listOf(
                        base.copy(
                            id = "e1",
                            point = LayoutPoint(-80.0, 0.0),
                            event = EventFields("2026-01-01", "09:00"),
                            order = "0",
                            geometry = circle,
                        ),
                        base.copy(
                            id = "e2",
                            point = LayoutPoint(-80.0, 188.0),
                            event = EventFields("2026-01-01", "09:00"),
                            order = "1",
                            geometry = circle,
                        ),
                    ),
            )
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.drag("e1", LayoutPoint(-80.0, 210.0))
        advanceUntilIdle()
        val reorder =
            (repository.calls.last { it.command is WorkspaceCommand.Graph }.command
                    as WorkspaceCommand.Graph)
                .edits
                .single() as GraphAction.ReorderTimelineGroup
        assertEquals(listOf("e2", "e1"), reorder.occurrences)
    }

    @Test
    fun historyTracksCrossCanvasInvalidationAndBlockedState() = runTest {
        val repository = Repository()
        repository.scene =
            repository.scene.copy(
                canvases =
                    listOf(
                        CanvasInfo("canvas", "时间线", Narrative.TIMELINE, null),
                        CanvasInfo("other", "导图", Narrative.MINDMAP, null),
                    )
            )
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        repository.historyReply =
            WorkspaceReply.HistoryResult(WorkspaceReply.Committed("hist", "graph", false), "other")
        controller.canvasHistory(redo = false)
        advanceUntilIdle()
        assertEquals(
            "other",
            repository.calls
                .filter { it.command is WorkspaceCommand.Load }
                .last()
                .let { (it.command as WorkspaceCommand.Load).canvas },
        )
        assertTrue(controller.state.value.notice!!.contains("切换"))
        repository.invalidateNextLoad = true
        controller.refresh()
        advanceUntilIdle()
        assertTrue(controller.state.value.notice!!.contains("停用"))
        controller.mutable.value = controller.state.value.copy(reconciliationBlocked = true)
        controller.canvasHistory(redo = false)
        advanceUntilIdle()
        assertEquals(FailureKind.INPUT, controller.state.value.error!!.kind)
    }
}

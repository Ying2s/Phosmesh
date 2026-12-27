package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceDraftTest {
    private class Repository : WorkspaceRepository, WorkspaceDraftRepository {
        val baseline = Editor("original", "module", "Name", "#123456", "baseline\n")
        var candidates = emptyList<RecoverableDraft>()
        val saved = mutableListOf<Editor>()
        var stored: Editor? = null
        var failWrite = false
        var failClear = false
        var failRead = false
        var failRestore = false
        var failCommit = false
        var conflict = false
        var restores = 0
        var edits = 0
        var clears = 0
        var ack: CompletableDeferred<Unit>? = null
        var canvasScenes: Map<String?, Scene>? = null
        val scene =
            Scene(
                "view",
                "workspace",
                true,
                emptyList(),
                emptyMap(),
                null,
                emptyList(),
                emptyList(),
                emptyList(),
                emptyList(),
                emptyList(),
                emptySet(),
                emptySet(),
            )

        override suspend fun attach(treeUri: String, create: Boolean) = Unit

        override fun close() = Unit

        override suspend fun execute(
            operation: String,
            view: String?,
            command: WorkspaceCommand,
        ): WorkspaceReply =
            when (command) {
                WorkspaceCommand.Recover -> WorkspaceReply.NoPending
                is WorkspaceCommand.Load ->
                    WorkspaceReply.Loaded(canvasScenes?.get(command.canvas) ?: scene)
                is WorkspaceCommand.BeginEdit -> {
                    edits++
                    WorkspaceReply.Editing(baseline)
                }
                is WorkspaceCommand.SaveEdit -> {
                    check(command.edit == baseline.token)
                    if (failCommit) throw storage()
                    if (conflict)
                        WorkspaceReply.Reviewed(
                            ConflictReview("review", "edit", command.body, "external", null, null)
                        )
                    else WorkspaceReply.Committed(operation, "document", false)
                }
                is WorkspaceCommand.Recycle ->
                    when (command.action) {
                        is RecycleAction.Commit ->
                            WorkspaceReply.Committed(operation, "recycle", false)
                        else ->
                            WorkspaceReply.RecyclePrepared(
                                RecycleActionPreview(
                                    "review",
                                    false,
                                    RecycleImpact(
                                        false,
                                        "node",
                                        emptyList(),
                                        listOf("node"),
                                        emptyList(),
                                        emptyList(),
                                        emptyList(),
                                        null,
                                        emptyList(),
                                    ),
                                    emptyList(),
                                )
                            )
                    }
                else -> error("Unexpected draft test command: $command")
            }

        override suspend fun draftCandidates(): List<RecoverableDraft> {
            if (failRead) throw storage()
            return candidates
        }

        override suspend fun previewDraft(candidate: RecoverableDraft.Ready): DraftPreview =
            DraftPreview(candidate, "module", "note.md", "local", "#unfinished", "unsaved\n", 0)

        override suspend fun restoreDraft(candidate: RecoverableDraft.Ready): RecoveredDraft {
            restores++
            if (failRestore) throw storage()
            candidates = candidates - candidate
            stored = baseline.copy(title = "local", color = "#unfinished", body = "unsaved\n")
            return RecoveredDraft(baseline, checkNotNull(stored))
        }

        override suspend fun persistDraft(operation: String, draft: Editor) {
            saved.add(draft)
            ack?.await()
            if (failWrite) throw storage()
            stored = draft
        }

        override suspend fun clearDraft() {
            clears++
            if (failClear) throw storage()
            stored = null
        }

        override suspend fun discardDraft(candidate: RecoverableDraft) {
            candidates = candidates - candidate
        }

        private fun storage() = WorkspaceFailure(FailureKind.STORAGE, "sync failed; retained")
    }

    @Test
    fun latestRawKeystrokesAreDebouncedAndOnlyDurableAcknowledgementShowsSaved() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        controller.edit("module", null)
        advanceUntilIdle()
        repository.ack = CompletableDeferred()
        controller.draft("first", "#unfinished", "first")
        advanceTimeBy(100)
        runCurrent()
        controller.draft("", "#unfinished", "last\u0000\r\n")
        advanceTimeBy(180)
        runCurrent()
        assertEquals(1, repository.saved.size)
        assertEquals("last\u0000\r\n", repository.saved.single().body)
        assertTrue(controller.state.value.draftSaving)
        assertFalse(controller.state.value.draftSaved)
        assertNull(repository.stored)
        repository.ack!!.complete(Unit)
        advanceUntilIdle()
        assertTrue(controller.state.value.draftSaved)
        assertFalse(controller.state.value.draftSaving)
        assertEquals(repository.baseline, controller.state.value.editor)
        controller.close()
    }

    @Test
    fun failedCheckpointRetainsInputAndRetryDoesNotReplaceTheOriginalSession() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        controller.edit("module", null)
        advanceUntilIdle()
        repository.failWrite = true
        controller.draft("local", "invalid", "unsaved")
        advanceUntilIdle()
        assertEquals(FailureKind.STORAGE, controller.state.value.draftError?.kind)
        assertEquals("unsaved", controller.state.value.draft?.body)
        assertFalse(controller.state.value.draftSaved)
        repository.failWrite = false
        controller.retryDraftSave()
        advanceUntilIdle()
        assertNull(controller.state.value.draftError)
        assertEquals("unsaved", repository.stored?.body)
        assertEquals(1, repository.edits)
        controller.close()
    }

    @Test
    fun revertedInputClearsOnlyAfterResourceAcknowledgementAndCloseFailureKeepsEditor() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        controller.edit("module", null)
        advanceUntilIdle()
        controller.draft("local", "#123456", "changed")
        advanceUntilIdle()
        repository.failClear = true
        controller.closeEditor()
        advanceUntilIdle()
        assertNotNull(controller.state.value.editor)
        assertEquals("changed", repository.stored?.body)
        repository.failClear = false
        controller.draft("Name", "#123456", "baseline\n")
        advanceUntilIdle()
        assertNull(repository.stored)
        assertFalse(controller.state.value.draftSaved)
        assertFalse(controller.state.value.dirty)
        controller.closeEditor()
        advanceUntilIdle()
        assertNull(controller.state.value.editor)
        controller.close()
    }

    @Test
    fun processReopenRequiresPreviewThenRestoresRawFieldsAndOriginalBaseline() = runTest {
        val repository = Repository()
        val candidate = RecoverableDraft.Ready("workspace", DraftCopy.SAVED, "guard", "tree")
        repository.candidates = listOf(candidate)
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        controller.edit("module", null)
        advanceUntilIdle()
        assertEquals(0, repository.edits)
        assertEquals(FailureKind.INPUT, controller.state.value.error?.kind)
        controller.openDraftRecovery()
        controller.previewDraft(candidate)
        advanceUntilIdle()
        val preview = checkNotNull(controller.state.value.draftPreview)
        assertEquals("#unfinished", preview.color)
        controller.closeDraftPreview()
        assertNull(controller.state.value.draftPreview)
        controller.previewDraft(candidate)
        advanceUntilIdle()
        controller.restoreDraft(checkNotNull(controller.state.value.draftPreview))
        advanceUntilIdle()
        assertEquals(repository.baseline, controller.state.value.editor)
        assertEquals("#unfinished", controller.state.value.draft?.color)
        assertEquals("unsaved\n", controller.state.value.draft?.body)
        assertTrue(controller.state.value.draftSaved)
        assertFalse(controller.state.value.draftRecoveryOpen)
        assertTrue(controller.state.value.draftCandidates.isEmpty())
        controller.close()
    }

    @Test
    fun failedRestoreAndExplicitDiscardRetainOtherCopiesAndNeverBeginANewEditor() = runTest {
        val repository = Repository()
        val candidate = RecoverableDraft.Ready("workspace", DraftCopy.INTERRUPTED, "new", "tree")
        val damaged = RecoverableDraft.Damaged("other", DraftCopy.SAVED, "old", "truncated")
        repository.candidates = listOf(candidate, damaged)
        repository.failRestore = true
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        advanceUntilIdle()
        controller.previewDraft(candidate)
        advanceUntilIdle()
        controller.restoreDraft(checkNotNull(controller.state.value.draftPreview))
        advanceUntilIdle()
        assertNull(controller.state.value.editor)
        assertNotNull(controller.state.value.draftPreview)
        assertEquals(listOf(candidate, damaged), repository.candidates)
        assertEquals(0, repository.edits)
        controller.closeDraftRecovery()
        assertFalse(controller.state.value.draftRecoveryOpen)
        controller.discardDraft(damaged)
        advanceUntilIdle()
        assertEquals(listOf(candidate), controller.state.value.draftCandidates)
        controller.close()
    }

    @Test
    fun failedCommitAndConflictRetainRecoveryCopyButReceiptAllowsClear() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        controller.edit("module", null)
        advanceUntilIdle()
        controller.draft("local", "#123456", "unsaved")
        advanceUntilIdle()
        val stored = repository.stored
        val clears = repository.clears
        repository.failCommit = true
        controller.saveEditor()
        advanceUntilIdle()
        assertEquals(stored, repository.stored)
        assertEquals(clears, repository.clears)
        repository.failCommit = false
        repository.conflict = true
        controller.saveEditor()
        advanceUntilIdle()
        assertEquals(stored, repository.stored)
        assertNotNull(controller.state.value.review)
        repository.conflict = false
        controller.closeReview()
        controller.saveEditor()
        advanceUntilIdle()
        assertNull(repository.stored)
        assertFalse(controller.state.value.dirty)
        controller.close()
    }

    @Test
    fun unreadableInventoryBlocksNewEditorsAndDirtyInputBlocksRestoreAndNavigation() = runTest {
        val repository = Repository()
        repository.failRead = true
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.edit("module", null)
        advanceUntilIdle()
        assertFalse(controller.state.value.draftStorageChecked)
        assertEquals(0, repository.edits)
        repository.failRead = false
        controller.refreshDrafts()
        controller.attach("tree", false)
        controller.edit("module", null)
        advanceUntilIdle()
        controller.draft("local", "#123456", "unsaved")
        advanceUntilIdle()
        val candidate = RecoverableDraft.Ready("other", DraftCopy.SAVED, "g", "other-tree")
        val preview = repository.previewDraft(candidate)
        controller.restoreDraft(preview)
        controller.navigate(null)
        advanceUntilIdle()
        assertEquals(0, repository.restores)
        assertEquals("unsaved", controller.state.value.draft?.body)
        controller.close()
    }

    @Test
    fun revertedInputCannotReappearAfterARecycleReceiptClosesTheEditor() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        controller.edit("module", null)
        advanceUntilIdle()
        controller.draft("local", "#123456", "obsolete input")
        advanceUntilIdle()
        assertEquals("obsolete input", repository.stored?.body)
        controller.draft("Name", "#123456", "baseline\n")
        assertFalse(controller.state.value.dirty)
        controller.previewRemoval("node", false)
        runCurrent()
        controller.commitRecycleAction()
        runCurrent()
        assertNull(repository.stored)
        assertNull(controller.state.value.editor)
        assertFalse(controller.state.value.draftSaving)
        advanceUntilIdle()
        assertNull(repository.stored)
        controller.close()
    }

    @Test
    fun cancellationOfAnUnacknowledgedCheckpointCannotMarkANewerRevisionSaved() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        controller.edit("module", null)
        advanceUntilIdle()
        repository.ack = CompletableDeferred()
        controller.draft("local", "#123456", "first")
        advanceTimeBy(180)
        runCurrent()
        controller.draft("local", "#123456", "second")
        advanceTimeBy(180)
        runCurrent()
        assertEquals(listOf("first", "second"), repository.saved.map { it.body })
        assertFalse(controller.state.value.draftSaved)
        repository.ack!!.complete(Unit)
        advanceUntilIdle()
        assertEquals("second", repository.stored?.body)
        assertTrue(controller.state.value.draftSaved)
        controller.close()
    }

    @Test
    fun restoringDraftReturnsToInterruptedCanvasAndStaysThereOnExit() = runTest {
        val repository = Repository()
        val diary = CanvasInfo("diary", "日记", Narrative.TIMELINE, null)
        val other = CanvasInfo("other", "其他", Narrative.MINDMAP, null)
        val node =
            NodeInfo(
                id = "occ-1",
                module = "module",
                parent = null,
                point = LayoutPoint(0.0, 0.0),
                pinned = false,
                collapsed = false,
                hiddenEntrance = false,
                event = EventFields("2026-12-06", null),
                segment = "seg",
                order = "0",
                hiddenDescendants = 0,
                subcanvas = null,
            )
        val homeScene = repository.scene.copy(canvases = listOf(other, diary), canvas = null)
        val otherScene = homeScene.copy(canvas = "other", nodes = emptyList())
        val diaryScene = homeScene.copy(canvas = "diary", nodes = listOf(node))
        repository.canvasScenes =
            mapOf(null to homeScene, "other" to otherScene, "diary" to diaryScene)
        val candidate = RecoverableDraft.Ready("workspace", DraftCopy.SAVED, "g1", "tree")
        repository.candidates = listOf(candidate)
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        advanceUntilIdle()
        val preview = repository.previewDraft(candidate)
        controller.restoreDraft(preview, preferredCanvas = "diary", preferredOccurrence = "occ-1")
        advanceUntilIdle()
        assertEquals("diary", controller.state.value.scene?.canvas)
        assertEquals("occ-1", controller.state.value.occurrence)
        assertEquals("unsaved\n", controller.state.value.draft?.body)
        controller.saveEditor()
        advanceUntilIdle()
        assertEquals("diary", controller.state.value.scene?.canvas)
        controller.closeEditor()
        advanceUntilIdle()
        assertEquals("diary", controller.state.value.scene?.canvas)
        assertNull(controller.state.value.editor)
        controller.close()
    }

    @Test
    fun restoringDraftWithoutHintLocatesModuleCanvasAutomatically() = runTest {
        val repository = Repository()
        val diary = CanvasInfo("diary", "日记", Narrative.TIMELINE, null)
        val other = CanvasInfo("other", "其他", Narrative.MINDMAP, null)
        val node =
            NodeInfo(
                id = "occ-1",
                module = "module",
                parent = null,
                point = LayoutPoint(0.0, 0.0),
                pinned = false,
                collapsed = false,
                hiddenEntrance = false,
                event = null,
                segment = null,
                order = "0",
                hiddenDescendants = 0,
                subcanvas = null,
            )
        val homeScene = repository.scene.copy(canvases = listOf(other, diary), canvas = null)
        val otherScene = homeScene.copy(canvas = "other", nodes = emptyList())
        val diaryScene = homeScene.copy(canvas = "diary", nodes = listOf(node))
        repository.canvasScenes =
            mapOf(null to homeScene, "other" to otherScene, "diary" to diaryScene)
        val candidate = RecoverableDraft.Ready("workspace", DraftCopy.SAVED, "g2", "tree")
        repository.candidates = listOf(candidate)
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        advanceUntilIdle()
        controller.restoreDraft(repository.previewDraft(candidate))
        advanceUntilIdle()
        assertEquals("diary", controller.state.value.scene?.canvas)
        assertEquals("occ-1", controller.state.value.occurrence)
        controller.close()
    }
}

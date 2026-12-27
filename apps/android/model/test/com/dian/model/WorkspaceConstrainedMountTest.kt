package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceConstrainedMountTest {
    private class ConstrainedFakeRepo(private val constrained: Boolean = true) :
        WorkspaceRepository, ConstrainedWorkspaceRepository, WorkspaceDraftRepository {
        val attachedExpectedCalls = mutableListOf<Pair<String, String>>()
        var recovers = 0
        var clears = 0
        var pendingConflict = false
        var failMountWith: WorkspaceFailure? = null
        var candidates = emptyList<RecoverableDraft>()
        val baseline = Editor("edit-1", "m1", "标题", "#123456", "原正文\n")
        val scene =
            Scene(
                token = "scene-token",
                workspace = "ws-a",
                graphPresent = true,
                canvases = listOf(CanvasInfo("c1", "主画布", Narrative.MINDMAP, null)),
                modules = mapOf("m1" to ModuleInfo("m1", "标题", "#123456")),
                canvas = null,
                breadcrumbs = emptyList(),
                nodes = emptyList(),
                parents = emptyList(),
                relations = emptyList(),
                timechain = emptyList(),
                missingModules = emptySet(),
                unreferenced = emptySet(),
            )

        override suspend fun attach(treeUri: String, create: Boolean) = Unit

        override suspend fun attachExpected(treeUri: String, expectedWorkspace: String) {
            attachedExpectedCalls.add(treeUri to expectedWorkspace)
            failMountWith?.let { throw it }
        }

        override fun close() = Unit

        override suspend fun execute(
            operation: String,
            view: String?,
            command: WorkspaceCommand,
        ): WorkspaceReply =
            when (command) {
                WorkspaceCommand.Recover -> {
                    recovers++
                    if (pendingConflict) WorkspaceReply.PendingConflict("graph")
                    else WorkspaceReply.NoPending
                }
                WorkspaceCommand.ReviewGraph ->
                    WorkspaceReply.Reviewed(
                        ConflictReview("rev-1", "graph", "local", "ext", "本地", "外部")
                    )
                is WorkspaceCommand.Load -> WorkspaceReply.Loaded(scene.copy(token = operation))
                is WorkspaceCommand.BeginEdit -> WorkspaceReply.Editing(baseline)
                else -> error("unexpected command: $command")
            }

        override suspend fun draftCandidates(): List<RecoverableDraft> = candidates

        override suspend fun previewDraft(candidate: RecoverableDraft.Ready): DraftPreview =
            DraftPreview(candidate, "m1", "m1.md", "本地", "#123456", "草稿正文\n", 0)

        override suspend fun restoreDraft(candidate: RecoverableDraft.Ready): RecoveredDraft {
            check(constrained)
            val updated = baseline.copy(title = "本地", body = "草稿正文\n")
            candidates = candidates - candidate
            return RecoveredDraft(baseline, updated)
        }

        override suspend fun persistDraft(operation: String, draft: Editor) = Unit

        override suspend fun clearDraft() {
            clears++
        }

        override suspend fun discardDraft(candidate: RecoverableDraft) {
            candidates = candidates - candidate
        }
    }

    private class UnconstrainedOnlyRepo : WorkspaceRepository {
        override suspend fun attach(treeUri: String, create: Boolean) = Unit

        override suspend fun execute(
            operation: String,
            view: String?,
            command: WorkspaceCommand,
        ): WorkspaceReply = error("must not execute commands without constrained support")

        override fun close() = Unit
    }

    @Test
    fun constrainedMountSuccessRunsOnceRefreshesDraftsAndSkipsClearDraft() = runTest {
        val repo = ConstrainedFakeRepo()
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        advanceUntilIdle()
        controller.attachExpected("tree://ws-a", "ws-a")
        advanceUntilIdle()
        assertEquals(listOf("tree://ws-a" to "ws-a"), repo.attachedExpectedCalls)
        assertEquals(1, repo.recovers)
        assertEquals(0, repo.clears)
        val state = controller.state.value
        assertTrue(state.attached)
        assertEquals("tree://ws-a", state.treeUri)
        assertEquals("ws-a", state.scene?.workspace)
        assertTrue(state.draftStorageChecked)
        controller.close()
    }

    @Test
    fun constrainedMountRetainsConflictVisibilityWhenRecoveryReturnsPendingConflict() = runTest {
        val repo = ConstrainedFakeRepo().apply { pendingConflict = true }
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        advanceUntilIdle()
        controller.attachExpected("tree://ws-a", "ws-a")
        advanceUntilIdle()
        val state = controller.state.value
        assertTrue(state.attached)
        assertNotNull(state.review)
        assertEquals("rev-1", state.review.token)
        assertTrue(state.draftStorageChecked)
        controller.close()
    }

    @Test
    fun typedFailuresAbortBeforeRecoverAndPreserveExistingHandleSceneDraftsAndReason() = runTest {
        val repo = ConstrainedFakeRepo()
        val draft = RecoverableDraft.Ready("ws-a", DraftCopy.SAVED, "g1", "tree://ws-a")
        repo.candidates = listOf(draft)
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree://ws-a", false)
        advanceUntilIdle()
        controller.edit("m1", null)
        advanceUntilIdle()
        val beforeScene = controller.state.value.scene
        val beforeEditor = controller.state.value.editor
        val clearsBefore = repo.clears
        val recoversBefore = repo.recovers

        val failureCases =
            listOf(
                WorkspaceFailureReason.WORKSPACE_MISMATCH to "该目录已不再是上次打开的工作区，请重新选择",
                WorkspaceFailureReason.MANIFEST_CHANGED to "工作区清单在校验期间发生变化，请重新打开",
                WorkspaceFailureReason.MISSING_WORKSPACE to "工作区清单缺失或恢复未完成，请手动选择工作区",
                WorkspaceFailureReason.PERMISSION_DENIED to "工作区目录授权已失效",
                WorkspaceFailureReason.INVALID_WORKSPACE_ID to "工作区身份格式无效",
                WorkspaceFailureReason.GENERAL to "短暂读取异常",
            )
        for ((reason, msg) in failureCases) {
            repo.failMountWith = WorkspaceFailure(FailureKind.STORAGE, msg, reason = reason)
            controller.attachExpected("tree://ws-b", "ws-a")
            advanceUntilIdle()
            val state = controller.state.value
            assertEquals("tree://ws-a", state.treeUri)
            assertEquals(beforeScene, state.scene)
            assertEquals(beforeEditor, state.editor)
            assertEquals(listOf(draft), state.draftCandidates)
            assertEquals(recoversBefore, repo.recovers)
            assertEquals(clearsBefore, repo.clears)
            assertEquals(reason, state.error?.reason)
            assertEquals(msg, state.error?.message)
        }
        controller.close()
    }

    @Test
    fun restoreDraftEnforcesConstrainedIdentityAndPreservesDraftOnMismatch() = runTest {
        val repo = ConstrainedFakeRepo()
        val candidate = RecoverableDraft.Ready("ws-a", DraftCopy.SAVED, "g1", "tree://ws-a")
        repo.candidates = listOf(candidate)
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        advanceUntilIdle()
        controller.previewDraft(candidate)
        advanceUntilIdle()
        val preview = checkNotNull(controller.state.value.draftPreview)
        repo.failMountWith =
            WorkspaceFailure(
                FailureKind.STORAGE,
                "工作区身份不一致",
                reason = WorkspaceFailureReason.WORKSPACE_MISMATCH,
            )
        controller.restoreDraft(preview)
        advanceUntilIdle()
        assertEquals(listOf("tree://ws-a" to "ws-a"), repo.attachedExpectedCalls)
        assertEquals(0, repo.recovers)
        assertEquals(listOf(candidate), controller.state.value.draftCandidates)
        assertNull(controller.state.value.editor)
        assertEquals(
            WorkspaceFailureReason.WORKSPACE_MISMATCH,
            controller.state.value.error?.reason,
        )
        controller.close()
    }

    @Test
    fun unconstrainedRepositoryRejectsAttachExpectedWithProtocolError() = runTest {
        val controller =
            WorkspaceController(
                UnconstrainedOnlyRepo(),
                this,
                StandardTestDispatcher(testScheduler),
            )
        controller.attachExpected("tree://ws-a", "ws-a")
        advanceUntilIdle()
        assertEquals(FailureKind.PROTOCOL, controller.state.value.error?.kind)
        assertFalse(controller.state.value.attached)
        controller.close()
    }
}

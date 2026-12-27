package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceGrantTest {
    private class Repository : WorkspaceRepository, WorkspaceGrantRepository {
        var mounts = 0
        var grants = 0
        var edits = 0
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

        override suspend fun attach(treeUri: String, create: Boolean) {
            mounts++
        }

        override fun close() = Unit

        override suspend fun reauthorize(treeUri: String) {
            grants++
            if (treeUri != "original") throw WorkspaceFailure(FailureKind.INPUT, "wrong directory")
        }

        override suspend fun execute(
            operation: String,
            view: String?,
            command: WorkspaceCommand,
        ): WorkspaceReply =
            when (command) {
                WorkspaceCommand.Recover -> WorkspaceReply.NoPending
                is WorkspaceCommand.Load -> WorkspaceReply.Loaded(scene)
                is WorkspaceCommand.BeginEdit -> {
                    edits++
                    WorkspaceReply.Editing(
                        Editor("original-edit", "module", "Name", "#123456", "Common baseline")
                    )
                }
                else -> error("unexpected command $command")
            }
    }

    @Test
    fun wrongDirectoryAndSuccessfulReauthorizationBothPreserveTheOriginalDirtySession() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("original", false)
        controller.edit("module", "node")
        advanceUntilIdle()
        controller.draft("Name", "#123456", "Unsaved")
        val editor = controller.state.value.editor
        controller.reauthorize("different")
        advanceUntilIdle()
        assertEquals(FailureKind.INPUT, controller.state.value.error?.kind)
        assertEquals("original", controller.state.value.treeUri)
        assertTrue(controller.state.value.reauthorizationNeeded)
        assertEquals(editor, controller.state.value.editor)
        assertEquals("Unsaved", controller.state.value.draft?.body)
        controller.reauthorize("original")
        advanceUntilIdle()
        assertEquals("目录授权已恢复，未保存修改已保留", controller.state.value.notice)
        assertFalse(controller.state.value.reauthorizationNeeded)
        assertEquals(editor, controller.state.value.editor)
        assertEquals("Unsaved", controller.state.value.draft?.body)
        assertEquals(1, repository.mounts)
        assertEquals(1, repository.edits)
        controller.close()
    }

    @Test
    fun reauthorizationWithoutAnOpenWorkspaceDoesNotCallTheResourceExecutor() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.reauthorize("original")
        advanceUntilIdle()
        assertEquals(0, repository.grants)
        assertEquals(0, repository.mounts)
        assertFalse(controller.state.value.attached)
        assertEquals(FailureKind.CLOSED, controller.state.value.error?.kind)
        controller.close()
    }
}

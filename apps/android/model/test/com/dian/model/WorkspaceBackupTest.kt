package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
class WorkspaceBackupTest {
    private class Repository : WorkspaceRepository, WorkspaceBackupRepository {
        var exports = 0
        var restores = 0
        var graphWrites = 0
        var fail = false
        var attached: String? = null
        val receipt = WorkspaceBackupReceipt("workspace", 7, 1024, 4096, "a".repeat(64))
        val scene =
            Scene(
                "view",
                "workspace",
                true,
                listOf(CanvasInfo("canvas", "画布", Narrative.MINDMAP, null)),
                mapOf("module" to ModuleInfo("module", "正文", "#123456")),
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

        override suspend fun attach(treeUri: String, create: Boolean) {
            attached = treeUri
        }

        override fun close() = Unit

        override suspend fun execute(
            operation: String,
            view: String?,
            command: WorkspaceCommand,
        ): WorkspaceReply =
            when (command) {
                WorkspaceCommand.Recover -> WorkspaceReply.NoPending
                is WorkspaceCommand.Load -> WorkspaceReply.Loaded(scene)
                is WorkspaceCommand.BeginEdit ->
                    WorkspaceReply.Editing(Editor("edit", "module", "正文", "#123456", "原正文"))
                is WorkspaceCommand.Graph -> {
                    graphWrites++
                    WorkspaceReply.Committed(operation, "graph", false)
                }
                else -> error("unexpected command: $command")
            }

        override suspend fun inspectBackup(): BackupPreflight =
            if (fail) throw WorkspaceFailure(FailureKind.STORAGE, "预算检查失败")
            else
                BackupPreflight(
                    workspace = "workspace",
                    entries = 7,
                    sourceBytes = 1024,
                    limitBytes = 67_108_864,
                    managedAssetCount = 0,
                    managedAssetBytes = 0,
                    externalVideoCount = 0,
                    overLimitReason = null,
                )

        override suspend fun exportBackup(destination: String): WorkspaceBackupReceipt {
            exports++
            if (fail) throw WorkspaceFailure(FailureKind.STORAGE, "档案读回失败")
            return receipt
        }

        override suspend fun restoreBackup(
            archive: String,
            parent: String,
            folder: String,
        ): BackupResult {
            restores++
            if (fail) throw WorkspaceFailure(FailureKind.STORAGE, "恢复中断")
            return BackupResult(receipt, "$parent/$folder")
        }
    }

    @Test
    fun backupPanelPausesLayoutAndOnlyDisplaysVerifiedReceipts() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("original", false)
        advanceUntilIdle()
        controller.openBackup()
        advanceUntilIdle()
        controller.visible(true)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(0, repository.graphWrites)
        assertTrue(controller.state.value.backupOpen)
        controller.exportBackup("output")
        advanceUntilIdle()
        assertEquals(repository.receipt, controller.state.value.backupResult!!.receipt)
        repository.fail = true
        controller.exportBackup("second")
        advanceUntilIdle()
        assertNull(controller.state.value.backupResult)
        assertEquals(FailureKind.STORAGE, controller.state.value.error!!.kind)
        assertTrue(controller.state.value.backupOpen)
        assertEquals("original", repository.attached)
        controller.close()
    }

    @Test
    fun unsavedDraftBlocksBackupAndRestoreWithoutLosingContent() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("original", false)
        advanceUntilIdle()
        controller.edit("module", "node")
        advanceUntilIdle()
        controller.draft("草稿", "#123456", "未保存正文")
        controller.openBackup()
        controller.exportBackup("output")
        controller.restoreBackup("archive", "parent", "folder")
        advanceUntilIdle()
        assertEquals(0, repository.exports)
        assertEquals(0, repository.restores)
        assertFalse(controller.state.value.backupOpen)
        assertEquals("未保存正文", controller.state.value.draft!!.body)
        assertEquals(FailureKind.INPUT, controller.state.value.error!!.kind)
        controller.close()
    }

    @Test
    fun restorationCanRunWithoutAnOpenWorkspaceAndDoesNotSwitchUntilExplicitlyOpened() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.openBackup()
        controller.restoreBackup("archive", "parent", "new")
        advanceUntilIdle()
        assertNull(controller.state.value.scene)
        assertNull(repository.attached)
        assertFalse(controller.state.value.attached)
        val result = assertNotNull(controller.state.value.backupResult)
        assertEquals("parent/new", result.restoredTree)
        controller.attach(requireNotNull(result.restoredTree), false)
        advanceUntilIdle()
        assertEquals("parent/new", repository.attached)
        assertTrue(controller.state.value.attached)
        controller.close()
    }
}

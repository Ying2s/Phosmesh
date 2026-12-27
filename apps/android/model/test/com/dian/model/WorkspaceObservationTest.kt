package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceObservationTest {
    private class Repository : WorkspaceRepository, WorkspaceObservationRepository {
        override val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val scene =
            Scene(
                "original",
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
        var observations = 0
        var reply: WorkspaceReply = WorkspaceReply.Loaded(scene.copy(token = "observed"))
        var failure: WorkspaceFailure? = null
        var latency = 0L
        var editView: String? = null
        var navigationView: String? = null

        override suspend fun attach(treeUri: String, create: Boolean) = Unit

        override fun close() = Unit

        override suspend fun execute(
            operation: String,
            view: String?,
            command: WorkspaceCommand,
        ): WorkspaceReply =
            when (command) {
                WorkspaceCommand.Recover -> WorkspaceReply.NoPending
                is WorkspaceCommand.Load -> WorkspaceReply.Loaded(scene)
                is WorkspaceCommand.Navigate -> {
                    navigationView = view
                    WorkspaceReply.Loaded(scene.copy(token = "navigated", canvas = command.canvas))
                }
                is WorkspaceCommand.BeginEdit -> {
                    editView = view
                    WorkspaceReply.Editing(Editor("baseline", "module", "Old", "#123456", "Common"))
                }
                is WorkspaceCommand.Observe -> {
                    observations++
                    delay(latency)
                    failure?.let { throw it }
                    reply
                }
                else -> error("unexpected $command")
            }
    }

    @Test
    fun navigationUsesTheAdmittedViewAndKeepsReconciliationBlockedUntilRefresh() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        repository.reply = WorkspaceReply.ExternalGraphChanged
        controller.foreground(true)
        advanceTimeBy(500)
        runCurrent()
        assertTrue(controller.state.value.reconciliationBlocked)

        controller.navigate("canvas")
        runCurrent()
        assertEquals("original", repository.navigationView)
        assertEquals("navigated", controller.state.value.scene?.token)
        assertEquals("canvas", controller.state.value.scene?.canvas)
        assertTrue(controller.state.value.reconciliationBlocked)
        assertEquals(1, repository.observations)

        controller.refresh()
        runCurrent()
        assertEquals("original", controller.state.value.scene?.token)
        assertFalse(controller.state.value.reconciliationBlocked)
        controller.close()
    }

    @Test
    fun notificationAndCompensationScansKeepTheDraftAndStopInBackground() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        controller.edit("module", "node")
        advanceUntilIdle()
        controller.draft("Local", "#123456", "Unsaved")
        controller.foreground(true)
        advanceTimeBy(500)
        runCurrent()
        assertEquals("observed", controller.state.value.scene?.token)
        assertEquals("Common", controller.state.value.editor?.body)
        assertEquals("Unsaved", controller.state.value.draft?.body)
        assertEquals(1, repository.observations)
        repository.reply = WorkspaceReply.ExternalGraphChanged
        repository.changes.emit(Unit)
        advanceTimeBy(500)
        runCurrent()
        assertTrue(controller.state.value.reconciliationBlocked)
        assertEquals("observed", controller.state.value.scene?.token)
        repository.reply = WorkspaceReply.Unchanged
        advanceTimeBy(60_000)
        runCurrent()
        assertFalse(controller.state.value.reconciliationBlocked)
        assertEquals(3, repository.observations)
        controller.foreground(false)
        runCurrent()
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(3, repository.observations)
        controller.close()
    }

    @Test
    fun failedObservationRetainsPriorSceneAndCanRecoverWithoutResettingTheEditor() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        controller.edit("module", "node")
        advanceUntilIdle()
        repository.failure = WorkspaceFailure(FailureKind.STORAGE, "Permission lost")
        controller.foreground(true)
        advanceTimeBy(500)
        runCurrent()
        assertEquals("original", controller.state.value.scene?.token)
        assertEquals(FailureKind.STORAGE, controller.state.value.error?.kind)
        assertTrue(controller.state.value.reconciliationBlocked)
        repository.failure = null
        repository.changes.emit(Unit)
        advanceTimeBy(500)
        runCurrent()
        assertEquals("observed", controller.state.value.scene?.token)
        assertEquals("baseline", controller.state.value.editor?.token)
        assertFalse(controller.state.value.reconciliationBlocked)
        controller.foreground(false)
        controller.close()
    }

    @Test
    fun resumeWithoutStopReconcilesMissedChangesWithoutReplacingTheDraftBaseline() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        controller.edit("module", "node")
        advanceUntilIdle()
        controller.draft("Local", "#123456", "Unsaved")
        controller.foreground(true)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(1, repository.observations)
        // No change notification and no foreground(false)/foreground(true) pair arrive.
        repository.reply = WorkspaceReply.Loaded(repository.scene.copy(token = "resumed"))
        controller.resumeObservation()
        advanceTimeBy(500)
        runCurrent()
        assertEquals(2, repository.observations)
        assertEquals("resumed", controller.state.value.scene?.token)
        assertEquals("baseline", controller.state.value.editor?.token)
        assertEquals("Common", controller.state.value.editor?.body)
        assertEquals("Unsaved", controller.state.value.draft?.body)
        controller.foreground(false)
        controller.resumeObservation()
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(2, repository.observations)
        controller.close()
    }

    @Test
    fun slowForegroundObservationLeavesBrowsingAvailableAndSerializesRepositoryActions() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        repository.latency = 1000
        controller.foreground(true)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(1, repository.observations)
        assertFalse(controller.state.value.busy)

        controller.edit("module", "node")
        runCurrent()
        assertNull(repository.editView)
        assertTrue(controller.state.value.busy)
        advanceTimeBy(1000)
        runCurrent()
        assertEquals("observed", repository.editView)
        assertEquals("baseline", controller.state.value.editor?.token)
        controller.foreground(false)
        controller.close()
    }

    @Test
    fun stoppingTheActivityDuringReadStillPublishesItsAdmittedViewToken() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        advanceUntilIdle()
        repository.latency = 1000
        controller.foreground(true)
        advanceTimeBy(500)
        runCurrent()
        controller.foreground(false)
        advanceTimeBy(1000)
        runCurrent()
        assertEquals("observed", controller.state.value.scene?.token)
        assertFalse(controller.state.value.busy)
        controller.close()
    }
}

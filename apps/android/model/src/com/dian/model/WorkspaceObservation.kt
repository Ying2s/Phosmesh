package com.dian.model

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Foreground-only hints plus compensation scans; edit sessions keep their common baseline. */
internal class WorkspaceObservation(
    private val owner: WorkspaceController,
    private val scope: CoroutineScope,
) {
    private var active = false
    private var worker: Job? = null
    var scanning = false
        private set

    fun foreground(value: Boolean) {
        if (active == value) return
        active = value
        restart()
    }

    fun restart(initial: Boolean = true) {
        worker?.cancel()
        worker = null
        val repository = owner.repository as? WorkspaceObservationRepository ?: return
        if (!active || !owner.mutable.value.attached) return
        worker = scope.launch {
            val compensation = flow {
                if (initial) emit(Unit)
                while (true) {
                    delay(COMPENSATION_MILLIS)
                    emit(Unit)
                }
            }
            try {
                merge(repository.changes, compensation).conflate().collect {
                    delay(COALESCE_MILLIS)
                    owner.actions.withLock {
                        // Finish an admitted read/publication if the Activity stops during JNI.
                        // Dropping its new view token would leave Kotlin holding an invalid token.
                        withContext(NonCancellable) { reconcile() }
                    }
                }
            } catch (failure: WorkspaceFailure) {
                owner.mutable.update { it.copy(error = failure, reconciliationBlocked = true) }
            }
        }
    }

    private suspend fun reconcile() {
        val old = owner.mutable.value
        val scene = old.scene ?: return
        if (old.backupOpen || old.recycleOverlay || old.review != null) return
        // The action mutex serializes writes while read-only canvas interactions stay available.
        scanning = true
        try {
            when (val reply = owner.request(WorkspaceCommand.Observe(scene.canvas))) {
                WorkspaceReply.Unchanged -> recovered()
                WorkspaceReply.ExternalGraphChanged -> {
                    owner.layout.stop()
                    owner.cancelCanvasAction()
                    owner.mutable.update {
                        it.copy(
                            reconciliationBlocked = true,
                            notice = "检测到外部图谱变化，当前画面和未保存修改已保留。请刷新画布后再操作。",
                        )
                    }
                }
                is WorkspaceReply.Loaded -> {
                    owner.layout.stop()
                    owner.cancelCanvasAction()
                    owner.mutable.update {
                        it.copy(
                            scene = reply.scene,
                            layoutStatus = null,
                            search = null,
                        )
                    }
                    recovered()
                    if (reply.scene.history.invalidated) {
                        owner.mutable.update { it.copy(notice = HISTORY_INVALIDATED_NOTICE) }
                    }
                    if (old.search != null) owner.refreshTagSearch()
                }
                else -> throw WorkspaceFailure(FailureKind.PROTOCOL, "前台核对没有返回受检快照")
            }
        } catch (failure: WorkspaceFailure) {
            owner.layout.stop()
            owner.mutable.update { it.copy(error = failure, reconciliationBlocked = true) }
        } finally {
            scanning = false
        }
    }

    private fun recovered() {
        owner.mutable.update {
            it.copy(
                error = if (it.reconciliationBlocked) null else it.error,
                notice = if (it.reconciliationBlocked) null else it.notice,
                reconciliationBlocked = false,
            )
        }
    }

    fun close() {
        active = false
        worker?.cancel()
        worker = null
    }

    private companion object {
        const val COALESCE_MILLIS = 400L
        const val COMPENSATION_MILLIS = 60_000L
    }
}

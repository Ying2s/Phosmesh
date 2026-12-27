package com.dian.model

import kotlinx.coroutines.flow.update

data class WorkspaceBackupReceipt(
    val workspace: String,
    val entries: Int,
    val sourceBytes: Long,
    val archiveBytes: Long,
    val sha256: String,
)

data class BackupResult(val receipt: WorkspaceBackupReceipt, val restoredTree: String?)

interface WorkspaceBackupRepository {
    suspend fun inspectBackup(): BackupPreflight

    suspend fun exportBackup(destination: String): WorkspaceBackupReceipt

    suspend fun restoreBackup(archive: String, parent: String, folder: String): BackupResult
}

private fun WorkspaceController.backupRepository(): WorkspaceBackupRepository =
    repository as? WorkspaceBackupRepository
        ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "当前资源适配没有备份能力")

private fun WorkspaceController.requireSavedBackupDraft() {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或明确放弃草稿，再进行备份或恢复")
}

fun WorkspaceController.openBackup() = work {
    requireSavedBackupDraft()
    mutable.update { it.copy(backupOpen = true, backupPreflight = null) }
    if (mutable.value.attached) {
        val preflight = backupRepository().inspectBackup()
        mutable.update { it.copy(backupPreflight = preflight) }
    }
}

fun WorkspaceController.refreshBackupPreflight() = work {
    requireSavedBackupDraft()
    if (!mutable.value.attached) throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    val preflight = backupRepository().inspectBackup()
    mutable.update { it.copy(backupPreflight = preflight) }
}

fun WorkspaceController.closeBackup() {
    mutable.update { it.copy(backupOpen = false, backupPreflight = null) }
}

fun WorkspaceController.backupSelectionFailed(message: String) {
    mutable.update { it.copy(error = WorkspaceFailure(FailureKind.STORAGE, message)) }
}

fun WorkspaceController.exportBackup(destination: String) = work {
    requireSavedBackupDraft()
    mutable.update { it.copy(backupResult = null) }
    val receipt = backupRepository().exportBackup(destination)
    mutable.update { it.copy(backupResult = BackupResult(receipt, null), notice = "完整备份已写入并读回核验") }
}

fun WorkspaceController.restoreBackup(archive: String, parent: String, folder: String) = work {
    requireSavedBackupDraft()
    mutable.update { it.copy(backupResult = null) }
    val result = backupRepository().restoreBackup(archive, parent, folder)
    mutable.update { it.copy(backupResult = result, notice = "恢复目录已逐项核验，可以打开") }
}

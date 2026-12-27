package com.dian.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dian.model.BackupPreflight
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.attach
import com.dian.model.closeBackup
import com.dian.model.formatSizeMb
import com.dian.model.refreshBackupPreflight
import com.dian.model.restoreBackup

private val BACKUP_TWO_PANE_WIDTH = 720.dp
private const val EXPORT_PANE_WEIGHT = 0.9f
private const val RESTORE_PANE_WEIGHT = 1.1f

private class RestoreFormState(
    val archive: String?,
    val parent: String?,
    val folder: String,
    val onFolderChange: (String) -> Unit,
    val onRestore: () -> Unit,
)

@Composable
internal fun BackupPanel(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    onManualOpen: (String) -> Unit = {},
) {
    var archive by rememberSaveable { mutableStateOf<String?>(null) }
    var parent by rememberSaveable { mutableStateOf<String?>(null) }
    var folder by rememberSaveable { mutableStateOf("光脉恢复") }
    val pick = rememberBackupPickers(controller, { archive = it }, { parent = it })
    val restoreForm =
        RestoreFormState(archive, parent, folder, { folder = it }) {
            controller.restoreBackup(requireNotNull(archive), requireNotNull(parent), folder)
        }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(adaptivePagePadding(maxWidth)),
            verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
        ) {
            PageHeaderBar(
                title = "完整工作区备份与恢复",
                backLabel = "关闭备份与恢复",
                onBack = controller::closeBackup,
                backEnabled = !screen.busy,
            )
            Text(
                "包含正文、图谱、标签、回收站、历史与待恢复日志，保留原始字节及空目录。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            BackupPanes(screen, pick, restoreForm, controller, Modifier.weight(1f), onManualOpen)
        }
    }
}

@Composable
private fun BackupPanes(
    screen: WorkspaceScreen,
    pick: BackupPickers,
    restoreForm: RestoreFormState,
    controller: WorkspaceController,
    modifier: Modifier = Modifier,
    onManualOpen: (String) -> Unit = {},
) {
    BoxWithConstraints(modifier.verticalScroll(rememberScrollState())) {
        if (maxWidth >= BACKUP_TWO_PANE_WIDTH) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AppSpace.medium),
            ) {
                Column(
                    Modifier.weight(EXPORT_PANE_WEIGHT),
                    verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
                ) {
                    ExportSection(screen, controller, pick)
                    BackupResult(screen, controller, onManualOpen)
                }
                Column(
                    Modifier.weight(RESTORE_PANE_WEIGHT),
                    verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
                ) {
                    RestoreSection(screen, pick, restoreForm)
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpace.medium)) {
                ExportSection(screen, controller, pick)
                RestoreSection(screen, pick, restoreForm)
                BackupResult(screen, controller, onManualOpen)
            }
        }
    }
}

@Composable
private fun ExportSection(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    pick: BackupPickers,
) {
    val preflight = screen.backupPreflight
    val blocked = preflight?.overLimitReason != null
    SectionCard(
        title = "导出完整备份",
        subtitle = "导出请选择 Phosmesh 恢复目录，并新建备份文件。",
    ) {
        BackupPreflightSummary(
            preflight,
            !screen.busy && screen.attached,
            controller::refreshBackupPreflight,
        )
        ExpressiveButton(
            onClick = pick.export,
            enabled = !screen.busy && screen.attached && !blocked,
        ) {
            Icon(AppIcons.Backup, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(AppSpace.tiny))
            Text("导出完整备份…")
        }
    }
}

@Composable
private fun BackupPreflightSummary(
    preflight: BackupPreflight?,
    canRefresh: Boolean,
    onRefresh: () -> Unit,
) {
    if (preflight == null) return
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color =
            if (preflight.overLimitReason != null) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(AppSpace.small),
            verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        ) {
            val usedSize = formatSizeMb(preflight.sourceBytes)
            val limitSize = formatSizeMb(preflight.limitBytes)
            Text(
                "预算预检 · ${preflight.entries} 项 · $usedSize / $limitSize",
                style = MaterialTheme.typography.labelLarge,
            )
            Text(
                "受控媒体 ${preflight.managedAssetCount} 项（${formatSizeMb(preflight.managedAssetBytes)}）· " +
                    "外部视频引用 ${preflight.externalVideoCount} 项",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            preflight.overLimitReason?.let { reason ->
                Text(
                    "超出导出预算：$reason",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            OutlinedButton(onClick = onRefresh, enabled = canRefresh) { Text("刷新预算") }
        }
    }
}

@Composable
private fun RestoreSection(
    screen: WorkspaceScreen,
    pick: BackupPickers,
    form: RestoreFormState,
) {
    SectionCard(
        title = "恢复到新工作区",
        subtitle = "恢复只创建新工作区，不覆盖原内容。",
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
            verticalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            OutlinedButton(onClick = pick.input, enabled = !screen.busy) { Text("选择备份文件…") }
            if (form.archive != null) StatusPill("备份文件已选择", AppIcons.Check)
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
            verticalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            OutlinedButton(onClick = pick.parent, enabled = !screen.busy) { Text("选择恢复父目录…") }
            if (form.parent != null) StatusPill("恢复父目录已选择", AppIcons.Check)
        }
        OutlinedTextField(
            form.folder,
            form.onFolderChange,
            label = { Text("新工作区目录名") },
            enabled = !screen.busy,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        ExpressiveButton(
            onClick = form.onRestore,
            enabled =
                !screen.busy &&
                    form.archive != null &&
                    form.parent != null &&
                    form.folder.isNotBlank(),
        ) {
            Text("校验并恢复到新目录")
        }
    }
}

@Composable
private fun BackupResult(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    onManualOpen: (String) -> Unit,
) {
    val result = screen.backupResult ?: return
    val receipt = result.receipt
    SectionCard("核验回执") {
        val sourceSize = formatSizeMb(receipt.sourceBytes)
        val archiveSize = formatSizeMb(receipt.archiveBytes)
        Text(
            "已核验 ${receipt.entries} 项，原始内容 $sourceSize，档案 $archiveSize。",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            "校验和 ${receipt.sha256}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        result.restoredTree?.let { tree ->
            ExpressiveButton(
                onClick = {
                    onManualOpen(tree)
                    controller.attach(tree, false)
                },
                enabled = !screen.busy,
            ) {
                Text("打开恢复工作区")
            }
        }
    }
}

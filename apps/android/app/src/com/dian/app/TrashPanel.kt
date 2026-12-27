package com.dian.app

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dian.model.TrashEntry
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.closeTrash
import com.dian.model.openTrash
import com.dian.model.purgeTrash

@Composable
internal fun TrashPanel(screen: WorkspaceScreen, controller: WorkspaceController) {
    val listing = screen.trash ?: return
    var selected by remember(listing.token) { mutableStateOf<TrashEntry?>(null) }
    var confirmPurge by remember(listing.token) { mutableStateOf(false) }
    val entry = selected
    if (entry != null) {
        RestoreOptions(entry, screen, controller) { selected = null }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(adaptivePagePadding(maxWidth)),
            verticalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            PageHeaderBar("回收站与恢复记录", "关闭回收站", controller::closeTrash, !screen.busy)
            TrashToolbarRow(
                hasEntries = listing.entries.isNotEmpty(),
                enabled = !screen.busy,
                onRefresh = controller::openTrash,
                onRequestPurge = { confirmPurge = true },
            )
            if (listing.entries.isEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Text("回收站为空。", Modifier.padding(AppSpace.large))
                }
            }
            LazyColumn(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
            ) {
                items(listing.entries, key = { it.id }) { item ->
                    TrashEntryCard(item, !screen.busy) { selected = item }
                }
            }
        }
    }
    PurgeTrashConfirmDialog(
        visible = confirmPurge,
        entryCount = listing.entries.size,
        enabled = !screen.busy,
        onDismiss = { confirmPurge = false },
        onConfirm = {
            confirmPurge = false
            controller.purgeTrash()
        },
    )
}

@Composable
private fun TrashToolbarRow(
    hasEntries: Boolean,
    enabled: Boolean,
    onRefresh: () -> Unit,
    onRequestPurge: () -> Unit,
) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        OutlinedButton(onClick = onRefresh, enabled = enabled) {
            Icon(AppIcons.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(AppSpace.tiny))
            Text("刷新回收列表")
        }
        if (hasEntries) {
            FilledTonalButton(
                onClick = onRequestPurge,
                enabled = enabled,
                colors =
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
            ) {
                Icon(AppIcons.Trash, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(AppSpace.tiny))
                Text("清空回收站")
            }
        }
    }
}

@Composable
private fun PurgeTrashConfirmDialog(
    visible: Boolean,
    entryCount: Int,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    if (!visible) return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("永久清空回收站？") },
        text = {
            Text(
                "将永久清除 $entryCount 条归档，无法恢复。位置归档不包含正文删除权限，清空后仍可引用原模块。要彻底删除原模块，请在「引用已有」中选中它并选择「删除模块」。"
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = enabled) {
                Text("确认永久清空", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun TrashEntryCard(item: TrashEntry, enabled: Boolean, onRestore: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors =
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            Modifier.padding(AppSpace.medium),
            verticalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (item.impact.relationOnly) item.impact.relationName ?: "普通关联"
                    else item.impact.modules.joinToString("、") { it.title }.ifEmpty { "缺失正文的分支" },
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
                StatusPill(
                    text = if (item.restored) "已恢复 · 归档保留" else "待恢复",
                    containerColor =
                        if (item.restored) MaterialTheme.colorScheme.surfaceContainerHighest
                        else MaterialTheme.colorScheme.primaryContainer,
                    contentColor =
                        if (item.restored) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Text(
                if (item.impact.relationOnly) "关联 · ${item.impact.relationships.size} 处展示"
                else if (item.impact.contentTarget != null)
                    "模块正文 · ${item.impact.occurrences.size} 个位置 · ${item.impact.archivedRelations} 条关系"
                else "仅位置 · ${item.impact.occurrences.size} 个位置 · 正文仍可引用",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!item.restored) {
                ExpressiveButton(onClick = onRestore, enabled = enabled && !item.restored) {
                    Text("选择恢复位置")
                }
            }
        }
    }
}

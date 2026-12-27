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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dian.model.MediaKind
import com.dian.model.OrphanAssetCandidate
import com.dian.model.OrphanAssetReview
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.closeOrphanReview
import com.dian.model.commitOrphanCleanup
import com.dian.model.formatSizeMb

@Composable
internal fun OrphanMediaPanel(screen: WorkspaceScreen, controller: WorkspaceController) {
    val review = screen.orphanReview ?: return
    var selected by
        rememberSaveable(review.token) { mutableStateOf(review.candidates.map { it.path }) }
    var confirmOpen by remember(review.token) { mutableStateOf(false) }
    val selectedSet = selected.toSet()
    val canDelete = !screen.busy && review.deletionSupported && review.blockedReason == null
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(adaptivePagePadding(maxWidth)),
            verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
        ) {
            PageHeaderBar(
                title = "闲置媒体清理",
                backLabel = "关闭闲置媒体清理",
                onBack = controller::closeOrphanReview,
                backEnabled = !screen.busy,
            )
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
            ) {
                OrphanReviewBanners(review)
                OrphanCandidateSection(
                    review = review,
                    selectedSet = selectedSet,
                    canToggle = canDelete,
                    onToggleAll = { all ->
                        selected = if (all) review.candidates.map { it.path } else emptyList()
                    },
                    onToggleItem = { path ->
                        selected = if (path in selectedSet) selected - path else selected + path
                    },
                )
            }
            if (review.candidates.isNotEmpty()) {
                OrphanCleanupFooter(
                    selectedCount = selectedSet.size,
                    selectedBytes =
                        review.candidates.filter { it.path in selectedSet }.sumOf { it.bytes },
                    enabled = canDelete && selectedSet.isNotEmpty(),
                    onRequestConfirm = { confirmOpen = true },
                )
            }
        }
    }
    if (confirmOpen) {
        val chosenBytes = review.candidates.filter { it.path in selectedSet }.sumOf { it.bytes }
        OrphanConfirmDialog(
            count = selectedSet.size,
            bytes = chosenBytes,
            onDismiss = { confirmOpen = false },
            onConfirm = {
                confirmOpen = false
                controller.commitOrphanCleanup(selected)
            },
        )
    }
}

@Composable
private fun OrphanReviewBanners(review: OrphanAssetReview) {
    Text(
        "仅列出未被任何笔记、引用定义、回收站归档、待恢复日志或未同步本地草稿引用的受控媒体。",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (!review.deletionSupported) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        ) {
            Text(
                "当前工作区目录不支持受保护原子删改，仅供只读审查候选项；删除按钮已禁用。",
                Modifier.padding(AppSpace.medium),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    review.blockedReason?.let { reason ->
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ) {
            Text(
                "无法确认完整引用，已安全阻止清理：$reason",
                Modifier.padding(AppSpace.medium),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    if (review.truncated) {
        StatusPill("清单已达单次审查上限，仅展示部分结果", AppIcons.Warning)
    }
}

@Composable
private fun OrphanCandidateSection(
    review: OrphanAssetReview,
    selectedSet: Set<String>,
    canToggle: Boolean,
    onToggleAll: (Boolean) -> Unit,
    onToggleItem: (String) -> Unit,
) {
    if (review.candidates.isEmpty() && review.blockedReason == null) {
        SectionCard("当前没有闲置媒体文件", subtitle = "所有受控图片、语音、外部视频引用与封面都正在被引用。") {}
        return
    }
    if (review.candidates.isEmpty()) return
    SectionCard(
        title = "候选文件 · ${review.candidates.size} 项（共 ${formatSizeMb(review.totalBytes)}）",
        subtitle = "清理后不可从回收站恢复，提交前将再次全量核验。",
    ) {
        if (canToggle) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
                verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
            ) {
                OutlinedButton(onClick = { onToggleAll(true) }) { Text("全选") }
                OutlinedButton(onClick = { onToggleAll(false) }) { Text("全不选") }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(AppSpace.small)) {
            review.candidates.forEach { item ->
                OrphanCandidateRow(
                    candidate = item,
                    checked = item.path in selectedSet,
                    canToggle = canToggle,
                    onToggle = { onToggleItem(item.path) },
                )
            }
        }
    }
}

@Composable
private fun OrphanCandidateRow(
    candidate: OrphanAssetCandidate,
    checked: Boolean,
    canToggle: Boolean,
    onToggle: () -> Unit,
) {
    val kindLabel =
        when (candidate.kind) {
            MediaKind.IMAGE -> "图片"
            MediaKind.AUDIO -> "语音"
            MediaKind.VIDEO -> "视频引用"
            MediaKind.PDF -> "PDF 原文"
            MediaKind.VIDEO_POSTER -> "视频封面"
            null -> "受控媒体"
        }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(AppSpace.small),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            Checkbox(checked = checked, onCheckedChange = { onToggle() }, enabled = canToggle)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(candidate.path, style = MaterialTheme.typography.bodyMedium)
                Text(
                    "$kindLabel · ${formatSizeMb(candidate.bytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun OrphanCleanupFooter(
    selectedCount: Int,
    selectedBytes: Long,
    enabled: Boolean,
    onRequestConfirm: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            "已选 $selectedCount 项（${formatSizeMb(selectedBytes)}）",
            style = MaterialTheme.typography.bodyMedium,
        )
        ExpressiveButton(onClick = onRequestConfirm, enabled = enabled) {
            Icon(AppIcons.Sweep, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(AppSpace.tiny))
            Text("清理所选媒体")
        }
    }
}

@Composable
private fun OrphanConfirmDialog(
    count: Int,
    bytes: Long,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("确认清理 $count 个闲置媒体？") },
        text = {
            Text("将永久删除所选 $count 个文件（共 ${formatSizeMb(bytes)}）。提交时将再次扫描全部笔记、草稿与回收站。")
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("确认清理所选媒体") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

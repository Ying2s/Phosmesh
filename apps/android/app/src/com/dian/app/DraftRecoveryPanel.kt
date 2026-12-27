package com.dian.app

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.dian.model.DraftCopy
import com.dian.model.DraftPreview
import com.dian.model.RecoverableDraft
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.closeDraftPreview
import com.dian.model.closeDraftRecovery
import com.dian.model.discardDraft
import com.dian.model.previewDraft
import com.dian.model.refreshDrafts
import com.dian.model.restoreDraft
import com.dian.model.retryDraftSave

private const val PREVIEW_LIMIT = 8000

@Composable
internal fun DraftSaveStatus(screen: WorkspaceScreen, controller: WorkspaceController) {
    val failure = screen.draftError
    if (screen.documentDirty) {
        when {
            failure != null -> {
                Row(horizontalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                    StatusPill(
                        "恢复草稿保存失败：${failure.message}。请保留当前编辑。",
                        AppIcons.Warning,
                        MaterialTheme.colorScheme.errorContainer,
                        MaterialTheme.colorScheme.onErrorContainer,
                    )
                    TextButton(onClick = controller::retryDraftSave, enabled = !screen.busy) {
                        Text("重试保存恢复草稿")
                    }
                }
            }
            screen.draftSaving -> StatusPill("恢复草稿保存中…")
            screen.draftSaved -> StatusPill("恢复草稿已保存；笔记文件尚未保存", AppIcons.Recovery)
        }
    }
}

@Composable
internal fun DraftRecoveryPanel(screen: WorkspaceScreen, controller: WorkspaceController) {
    if (!screen.draftRecoveryOpen) return
    val context = LocalContext.current
    var discard by remember { mutableStateOf<RecoverableDraft?>(null) }
    val preview = screen.draftPreview
    AlertDialog(
        onDismissRequest = controller::closeDraftRecovery,
        title = { Text(if (preview == null) "恢复未保存编辑" else "恢复草稿预览") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpace.small),
            ) {
                screen.error?.let {
                    Text(
                        it.message ?: "草稿操作未完成，原副本已保留",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (preview == null) DraftCandidateList(screen, controller) { discard = it }
                else DraftPreviewContent(preview)
            }
        },
        confirmButton = {
            if (preview != null) {
                TextButton(
                    onClick = {
                        val hint =
                            DraftCanvasContextStore.read(
                                context,
                                preview.candidate.workspace,
                                preview.module,
                            )
                        controller.restoreDraft(preview, hint?.canvasId, hint?.occurrenceId)
                    },
                    enabled = !screen.busy && !screen.dirty,
                ) {
                    Text(if (preview.otherCopies > 0) "恢复此份并放弃另一份" else "恢复这份编辑")
                }
            } else TextButton(onClick = controller::closeDraftRecovery) { Text("稍后处理") }
        },
        dismissButton = {
            if (preview != null) {
                TextButton(onClick = controller::closeDraftPreview, enabled = !screen.busy) {
                    Text("返回副本列表")
                }
            }
        },
    )
    discard?.let { candidate ->
        DraftDiscardConfirmation(candidate, screen.busy, controller) { discard = null }
    }
}

@Composable
private fun DraftCandidateList(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    discard: (RecoverableDraft) -> Unit,
) {
    Text("请选择副本查看。恢复仍使用原编辑基线，保存时会核对外部修改。")
    screen.draftCandidates.forEach { candidate ->
        DraftCandidateRow(candidate, screen.busy, controller) { discard(candidate) }
    }
    if (screen.draftCandidates.isEmpty()) Text("没有待恢复草稿")
    TextButton(onClick = controller::refreshDrafts, enabled = !screen.busy) { Text("重新检查草稿") }
}

@Composable
private fun DraftPreviewContent(preview: DraftPreview) {
    val context = LocalContext.current
    Text(preview.title, style = MaterialTheme.typography.titleMedium)
    Text("原文件：${preview.target}", style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(AppSpace.small)) {
        ColorSwatchDot(preview.color)
        Text("颜色：${preview.color}", style = MaterialTheme.typography.bodySmall)
    }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Text(preview.body.take(PREVIEW_LIMIT), Modifier.fillMaxWidth().padding(AppSpace.small))
    }
    if (preview.body.length > PREVIEW_LIMIT) Text("此处显示正文开头，可复制完整正文。")
    TextButton(
        onClick = {
            context
                .getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("Phosmesh恢复草稿正文", preview.body))
        }
    ) {
        Text("复制完整草稿正文")
    }
    if (preview.otherCopies > 0) Text("另有一份恢复副本。恢复此份会明确放弃另一份；笔记文件保持原样。")
}

@Composable
private fun DraftDiscardConfirmation(
    candidate: RecoverableDraft,
    busy: Boolean,
    controller: WorkspaceController,
    close: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("放弃这份恢复草稿？") },
        text = { Text("只删除所选副本，不修改笔记文件。另一份副本会保留。") },
        confirmButton = {
            TextButton(
                onClick = {
                    controller.discardDraft(candidate)
                    close()
                },
                enabled = !busy,
            ) {
                Text("确认放弃此份草稿")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("保留草稿") } },
    )
}

@Composable
private fun DraftCandidateRow(
    candidate: RecoverableDraft,
    busy: Boolean,
    controller: WorkspaceController,
    discard: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier.padding(AppSpace.small),
            verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        ) {
            Text(
                if (candidate.copy == DraftCopy.SAVED) "已同步副本" else "中断写入副本",
                style = MaterialTheme.typography.titleSmall,
            )
            when (candidate) {
                is RecoverableDraft.Ready -> {
                    Text(candidate.treeUri, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                        TextButton(
                            onClick = { controller.previewDraft(candidate) },
                            enabled = !busy,
                        ) {
                            Text("查看这份草稿")
                        }
                        TextButton(onClick = discard, enabled = !busy) { Text("放弃此份草稿…") }
                    }
                }
                is RecoverableDraft.Damaged -> {
                    Text("副本损坏，已保留：${candidate.problem}", color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = discard, enabled = !busy) { Text("放弃此份草稿…") }
                }
            }
        }
    }
}

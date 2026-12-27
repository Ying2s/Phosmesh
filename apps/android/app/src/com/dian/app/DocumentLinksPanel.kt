package com.dian.app

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.dian.model.MediaKind
import com.dian.model.NoteLink
import com.dian.model.NoteLinkTarget
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.followModuleLink
import com.dian.model.readVideoDescriptor
import kotlinx.coroutines.launch

private const val LINKS_PER_PAGE = 10
private const val UNAVAILABLE_BORDER_ALPHA = 0.35f

@Composable
internal fun CopyReference(reference: String?, label: String, enabled: Boolean) {
    val context = LocalContext.current
    OutlinedButton(
        onClick = {
            context
                .getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("Phosmesh模块链接", requireNotNull(reference)))
        },
        enabled = enabled && !reference.isNullOrBlank(),
    ) {
        Icon(AppIcons.Link, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(AppSpace.tiny))
        Text(label)
    }
}

@Composable
internal fun DocumentLinksPanel(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
) {
    val editor = screen.editor ?: return
    var expanded by rememberSaveable(editor.module) { mutableStateOf(false) }
    var page by rememberSaveable(editor.token) { mutableIntStateOf(0) }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        CopyReference(editor.reference, "复制模块Markdown链接", !screen.busy)
        if (editor.links.isNotEmpty()) {
            FilledTonalButton(onClick = { expanded = !expanded }) {
                Text("文中链接 · ${editor.links.size}")
            }
        }
    }
    if (editor.links.isNotEmpty() && expanded) {
        Column(verticalArrangement = Arrangement.spacedBy(AppSpace.tiny)) {
            editor.links.drop(page * LINKS_PER_PAGE).take(LINKS_PER_PAGE).forEach { link ->
                NoteLinkRow(
                    link = link,
                    editorToken = editor.token,
                    moduleId = editor.module,
                    enabled = !screen.busy && !screen.dirty,
                    controller = controller,
                    dialog = dialog,
                )
            }
            if (editor.links.size > LINKS_PER_PAGE) {
                Row(horizontalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                    TextButton(onClick = { page-- }, enabled = page > 0) { Text("上一页链接") }
                    TextButton(
                        onClick = { page++ },
                        enabled = (page + 1) * LINKS_PER_PAGE < editor.links.size,
                    ) {
                        Text("下一页链接")
                    }
                }
            }
            if (screen.dirty) {
                Text(
                    "先保存或放弃草稿，再打开正文链接。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun NoteLinkRow(
    link: NoteLink,
    editorToken: String,
    moduleId: String,
    enabled: Boolean,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
) {
    val context = LocalContext.current
    val mediaHost = LocalMediaHost.current
    val scope = rememberCoroutineScope()
    val study = LocalStudyReader.current
    val target = link.target
    if (target is NoteLinkTarget.Unavailable) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
            border =
                BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.error.copy(alpha = UNAVAILABLE_BORDER_ALPHA),
                ),
        ) {
            Text(
                "${link.label}：${target.reason}",
                Modifier.padding(AppSpace.small),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        return
    }
    TextButton(
        enabled = enabled,
        onClick = {
            when (target) {
                is NoteLinkTarget.Pdf ->
                    study.openPaper(link.label, target, editorToken = editorToken)
                is NoteLinkTarget.Module -> controller.followModuleLink(target)
                is NoteLinkTarget.External -> openExternal(context, target.url, dialog)
                is NoteLinkTarget.Media ->
                    handleMediaLinkClick(target, link.label, moduleId, mediaHost, scope, dialog)
                is NoteLinkTarget.Unavailable -> dialog(DialogRequest.Error(target.reason))
            }
        },
    ) {
        val actionLabel =
            when (target) {
                is NoteLinkTarget.Media -> mediaLinkActionLabel(target.mediaKind, link.label)
                else -> "打开链接 · ${link.label.ifBlank { "模块链接" }}"
            }
        Text(actionLabel)
    }
}

private fun mediaLinkActionLabel(kind: MediaKind, label: String): String =
    when (kind) {
        MediaKind.PDF -> "阅读 PDF · $label"
        MediaKind.AUDIO -> "播放语音 · ${label.ifBlank { "语音片段" }}"
        MediaKind.VIDEO -> "打开视频 · ${label.ifBlank { "外部视频" }}"
        MediaKind.IMAGE,
        MediaKind.VIDEO_POSTER -> "图片附件 · ${label.ifBlank { "受控图片" }}"
    }

private fun handleMediaLinkClick(
    target: NoteLinkTarget.Media,
    label: String,
    moduleId: String,
    mediaHost: AppMediaHost,
    scope: kotlinx.coroutines.CoroutineScope,
    dialog: (DialogRequest) -> Unit,
) {
    when (target.mediaKind) {
        MediaKind.PDF -> dialog(DialogRequest.Error("PDF 来源缺少页码"))
        MediaKind.AUDIO -> mediaHost.toggleAudio(target.target, label.ifBlank { "语音片段" })
        MediaKind.VIDEO ->
            scope.launch {
                mediaHost.controller
                    .readVideoDescriptor(target.target)
                    .onSuccess { descriptor -> mediaHost.openVideo(target.target, descriptor) }
                    .onFailure { dialog(DialogRequest.Error(it.message ?: "无法读取视频引用")) }
            }
        MediaKind.IMAGE,
        MediaKind.VIDEO_POSTER -> {
            if (mediaHost.resolveAssetFile(target.target) == null) {
                dialog(DialogRequest.Error("未找到图片文件：${target.target}"))
            } else {
                mediaHost.openImage(
                    assetPath = target.target,
                    title = label.ifBlank { "图片" },
                    moduleId = moduleId,
                )
            }
        }
    }
}

internal fun openExternal(context: Context, url: String, dialog: (DialogRequest) -> Unit) {
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, url.toUri().normalizeScheme())
                .addCategory(Intent.CATEGORY_BROWSABLE)
        )
    } catch (failure: ActivityNotFoundException) {
        dialog(DialogRequest.Error("无法打开链接：${failure.message}"))
    } catch (failure: SecurityException) {
        dialog(DialogRequest.Error("无法打开链接：${failure.message}"))
    }
}

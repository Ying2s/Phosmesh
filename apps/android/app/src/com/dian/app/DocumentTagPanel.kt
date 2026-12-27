package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import com.dian.model.Editor
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.markParagraphs
import com.dian.model.setDocumentTag

private const val TAG_PAGE = 10

@Composable
internal fun DocumentTagPanel(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
) {
    val editor = screen.editor ?: return
    var expanded by
        rememberSaveable(editor.module) { mutableStateOf(screen.locatedParagraph != null) }
    var paragraph by rememberSaveable(editor.module) { mutableStateOf(screen.locatedParagraph) }
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(screen.locatedParagraph, editor.token) {
        screen.locatedParagraph?.let {
            paragraph = it
            expanded = true
            withFrameNanos {}
            requester.bringIntoView()
        }
    }
    OutlinedButton(onClick = { expanded = !expanded }) {
        Icon(AppIcons.Tag, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(AppSpace.tiny))
        Text("标签与段落 · ${editor.tags.size} 个模块标签")
    }
    if (expanded) {
        DocumentTagExpanded(
            editor = editor,
            paragraph = paragraph,
            onParagraph = { paragraph = it },
            requester = requester,
            screen = screen,
            controller = controller,
            dialog = dialog,
        )
    }
}

@Composable
private fun DocumentTagExpanded(
    editor: Editor,
    paragraph: String?,
    onParagraph: (String?) -> Unit,
    requester: BringIntoViewRequester,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
) {
    val enabled = !screen.busy && !screen.dirty
    Column(verticalArrangement = Arrangement.spacedBy(AppSpace.small)) {
        if (screen.dirty) {
            Text(
                "保存正文后再更新段落标签。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
            verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        ) {
            OutlinedButton(onClick = { dialog(DialogRequest.Tag(null)) }, enabled = enabled) {
                Text("新建标签…")
            }
            TextButton(onClick = { onParagraph(null) }, enabled = !screen.busy) {
                Text("选择整个模块")
            }
        }
        ParagraphPicker(editor, screen.locatedParagraph, paragraph, !screen.busy, onParagraph)
        val selected = editor.paragraphs.singleOrNull { it.id == paragraph }
        if (paragraph != null) CopyReference(selected?.reference, "复制段落Markdown链接", enabled)
        Text(
            if (paragraph == null) "标签目标：整个模块"
            else if (selected?.missing == false) "标签目标：已选择段落" else "段落目标已丢失，不会自动迁移",
            modifier = Modifier.bringIntoViewRequester(requester),
            style = MaterialTheme.typography.titleSmall,
        )
        val attached = if (paragraph == null) editor.tags else selected?.tags.orEmpty()
        AttachedTags(
            screen,
            controller,
            paragraph,
            attached,
            paragraph == null || selected?.missing == false,
            dialog,
        )
        if (editor.paragraphs.isEmpty()) {
            OutlinedButton(
                onClick = controller::markParagraphs,
                enabled = enabled && editor.body.isNotBlank(),
            ) {
                Text("为正文段落建立稳定标记")
            }
        }
    }
}

@Composable
private fun AttachedTags(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    paragraph: String?,
    attached: Set<String>,
    live: Boolean,
    dialog: (DialogRequest) -> Unit,
) {
    val tags = screen.scene?.tags.orEmpty()
    var query by rememberSaveable { mutableStateOf("") }
    var page by rememberSaveable { mutableIntStateOf(0) }
    val matched = tags.filter { it.title.contains(query, ignoreCase = true) }
    OutlinedTextField(
        query,
        {
            query = it
            page = 0
        },
        label = { Text("筛选标签") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    matched.drop(page * TAG_PAGE).take(TAG_PAGE).forEach { tag ->
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
            verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = tag.id in attached,
                onClick = { controller.setDocumentTag(paragraph, tag.id, tag.id !in attached) },
                enabled = !screen.busy && !screen.dirty && (live || tag.id in attached),
                leadingIcon = { ColorSwatchDot(tag.color, size = 12.dp) },
                border = BorderStroke(1.dp, Color(tag.color.toColorInt())),
                label = { Text(tag.title) },
            )
            TextButton(
                onClick = { dialog(DialogRequest.Tag(tag)) },
                enabled = !screen.busy && !screen.dirty,
            ) {
                Text("编辑 ${tag.title}")
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(AppSpace.small)) {
        TextButton(onClick = { page-- }, enabled = page > 0) { Text("上一页标签") }
        TextButton(onClick = { page++ }, enabled = (page + 1) * TAG_PAGE < matched.size) {
            Text("下一页标签")
        }
    }
    val known = tags.map { it.id }.toSet()
    (attached - known).forEach { id ->
        TextButton(
            onClick = { controller.setDocumentTag(paragraph, id, false) },
            enabled = !screen.busy && !screen.dirty,
        ) {
            Text("移除缺定义标签 $id")
        }
    }
}

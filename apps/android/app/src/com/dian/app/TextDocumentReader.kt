package com.dian.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.text.Html
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dian.model.StudyCardPlacement
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.addTextExcerpt
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_TEXT_BYTES = 2 * 1024 * 1024
private const val MAX_TEXT_CHARS = 500_000

private data class TextSource(val name: String, val body: String)

private suspend fun readSource(context: Context, uri: Uri): TextSource =
    withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val name =
            resolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
                ?.take(120)
                ?.replace('\n', ' ')
                ?.replace('\r', ' ') ?: "原文"
        val bytes =
            resolver.openInputStream(uri)?.use { stream ->
                val buffer = ByteArray(MAX_TEXT_BYTES + 1)
                var size = 0
                while (size < buffer.size) {
                    val count = stream.read(buffer, size, buffer.size - size)
                    if (count < 0) break
                    if (count == 0) throw IOException("文档读取中断")
                    size += count
                }
                require(size <= MAX_TEXT_BYTES) { "请选取 2 MiB 以内的文档" }
                ByteBuffer.wrap(buffer, 0, size)
            } ?: throw IOException("无法打开文档")
        val raw =
            try {
                Charsets.UTF_8.newDecoder().decode(bytes).toString().removePrefix("\uFEFF")
            } catch (failure: java.nio.charset.CharacterCodingException) {
                throw IOException("请使用 UTF-8 编码的文档", failure)
            }
        require(!raw.contains('\u0000')) { "文档含有无效文字" }
        val body =
            if (resolver.getType(uri) == "text/html" || name.endsWith(".html", true)) {
                Html.fromHtml(raw, Html.FROM_HTML_MODE_COMPACT).toString()
            } else raw
        require(body.isNotBlank() && body.length <= MAX_TEXT_CHARS) { "文档为空或超过 50 万字" }
        TextSource(name, body)
    }

@Composable
internal fun rememberTextDocumentPicker(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalMediaHost.current
    val scene = screen.scene
    var destination by remember { mutableStateOf<StudyCardPlacement?>(null) }
    var source by remember { mutableStateOf<TextSource?>(null) }
    val pick =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null)
                scope.launch {
                    paperOperation(host.onDialogError) { source = readSource(context, uri) }
                }
        }
    val target = destination
    val doc = source
    if (doc != null && target != null) {
        TextDocumentReader(doc, screen, { source = null }) { text ->
            controller.addTextExcerpt(doc.name, text, target)
        }
    }
    return {
        if (scene?.canvas != null) {
            val placement = buildQuickNodePlacement(controller, screen, scene)
            destination =
                StudyCardPlacement(
                    scene.workspace,
                    requireNotNull(scene.canvas),
                    placement.event,
                    placement.track,
                    placement.schedule,
                    null,
                )
            pick.launch(arrayOf("text/plain", "text/html"))
        }
    }
}

@Composable
private fun TextDocumentReader(
    doc: TextSource,
    screen: WorkspaceScreen,
    close: () -> Unit,
    submit: (String) -> Unit,
) {
    var value by remember(doc) { mutableStateOf(TextFieldValue(doc.body)) }
    var thought by remember(doc) { mutableStateOf("") }
    val selection = value.selection
    AlertDialog(
        onDismissRequest = close,
        title = { Text(doc.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            TextSourceFields(value, { value = it }, thought, { thought = it }, screen)
        },
        confirmButton = {
            TextButton(
                enabled =
                    !screen.busy &&
                        !selection.collapsed &&
                        doc.body.substring(selection.min, selection.max).isNotBlank(),
                onClick = {
                    val excerpt = doc.body.substring(selection.min, selection.max)
                    val first = doc.body.take(selection.min).count { it == '\n' } + 1
                    val last = first + excerpt.dropLast(1).count { it == '\n' }
                    val lines = if (last == first) "第 ${first} 行" else "第 ${first}–${last} 行"
                    val note = if (thought.isBlank()) "" else "\n\n$thought"
                    submit(excerpt.prependIndent("> ") + "\n\n$lines" + note)
                },
            ) {
                Text("加入当前画布")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("关闭原文") } },
    )
}

@Composable
private fun TextSourceSearch(value: TextFieldValue, onChange: (TextFieldValue) -> Unit) {
    var query by remember(value.text) { mutableStateOf("") }
    var missing by remember(value.text) { mutableStateOf(false) }
    Row {
        OutlinedTextField(
            query,
            {
                query = it
                missing = false
            },
            modifier = Modifier.weight(1f),
            singleLine = true,
            label = { Text(if (missing) "未找到" else "搜索原文") },
            isError = missing,
        )
        TextButton(
            enabled = query.isNotBlank(),
            onClick = {
                val next = value.text.indexOf(query, value.selection.max, true)
                val index = if (next < 0) value.text.indexOf(query, ignoreCase = true) else next
                missing = index < 0
                if (index >= 0)
                    onChange(value.copy(selection = TextRange(index, index + query.length)))
            },
        ) {
            Text("下一处")
        }
    }
}

@Composable
private fun TextSourceFields(
    value: TextFieldValue,
    changeValue: (TextFieldValue) -> Unit,
    thought: String,
    changeThought: (String) -> Unit,
    screen: WorkspaceScreen,
) {
    val selection = value.selection
    Column {
        TextSourceSearch(value, changeValue)
        OutlinedTextField(
            value,
            changeValue,
            modifier = Modifier.fillMaxWidth().weight(1f, false),
            readOnly = true,
            textStyle = MaterialTheme.typography.bodyLarge,
        )
        if (!selection.collapsed || thought.isNotEmpty())
            OutlinedTextField(
                thought,
                changeThought,
                label = { Text("我的想法（可选）") },
                maxLines = 2,
                modifier = Modifier.fillMaxWidth().heightIn(max = 104.dp),
            )
        (screen.error?.message ?: screen.notice)?.let {
            Text(it, style = MaterialTheme.typography.labelSmall)
        }
    }
}

package com.dian.app

import android.content.ClipboardManager
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.dian.model.ModuleInfo
import com.dian.model.QuickBodyCodec

private val SWITCHER_LIST_HEIGHT = 320.dp
private val FORMAT_ICON_BUTTON_SIZE = 34.dp
private val FORMAT_ICON_SIZE = 18.dp
private const val MAX_EDITOR_HISTORY = 50
private const val TODO_PREFIX_LEN = 6

internal enum class EditorDisplayMode(val label: String) {
    EDIT("编辑"),
    SPLIT("分栏"),
    PREVIEW("预览"),
}

internal class EditorTextHistory(initial: TextFieldValue) {
    private val undoStack = mutableStateListOf<TextFieldValue>()
    private val redoStack = mutableStateListOf<TextFieldValue>()
    private var current = initial

    val canUndo: Boolean
        get() = undoStack.isNotEmpty()

    val canRedo: Boolean
        get() = redoStack.isNotEmpty()

    fun record(next: TextFieldValue) {
        if (next.text == current.text) {
            current = next
            return
        }
        undoStack.add(current)
        if (undoStack.size > MAX_EDITOR_HISTORY) undoStack.removeAt(0)
        redoStack.clear()
        current = next
    }

    fun syncExternal(next: TextFieldValue) {
        current = next
    }

    fun undo(): TextFieldValue? {
        val previous = undoStack.removeLastOrNull() ?: return null
        redoStack.add(current)
        current = previous
        return previous
    }

    fun redo(): TextFieldValue? {
        val next = redoStack.removeLastOrNull() ?: return null
        undoStack.add(current)
        current = next
        return next
    }
}

private class FormatAction(
    val label: String,
    val icon: ImageVector,
    val apply: (TextFieldValue) -> TextFieldValue,
)

internal enum class InlineMarkdownStyle(
    val label: String,
    val icon: ImageVector,
    private val open: String,
    private val close: String = open,
) {
    BOLD("加粗", EditorIcons.FormatBold, "**"),
    ITALIC("斜体", EditorIcons.FormatItalic, "*"),
    UNDERLINE("下划线", EditorIcons.FormatUnderline, "<u>", "</u>"),
    STRIKETHROUGH("删除线", EditorIcons.FormatStrikethrough, "~~"),
    CODE("代码", EditorIcons.FormatCode, "`");

    fun apply(value: TextFieldValue): TextFieldValue = wrapSelection(value, open, close)
}

private fun shortFormatDotLabel(label: String): String =
    when (label) {
        "撤销正文输入" -> "撤销"
        "重做正文输入" -> "重做"
        "下划线" -> "下划"
        "删除线" -> "删除"
        "代码块" -> "码块"
        "粘贴内链" -> "链接"
        else -> label
    }

@Composable
internal fun CompactToolIconButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    var peekTick by remember { mutableIntStateOf(0) }
    val tint =
        if (enabled) MaterialTheme.colorScheme.onSurface
        else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        onClick = {
            peekTick++
            onClick()
        },
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier =
            Modifier.defaultMinSize(
                    minWidth = FORMAT_ICON_BUTTON_SIZE,
                    minHeight = FORMAT_ICON_BUTTON_SIZE,
                )
                .semantics { contentDescription = label },
    ) {
        Box(Modifier.padding(horizontal = AppSpace.small), contentAlignment = Alignment.Center) {
            DotMatrixMorphContent(
                icon = icon,
                shortLabel = shortFormatDotLabel(label),
                peekTick = peekTick,
                tint = tint,
                iconSize = FORMAT_ICON_SIZE,
            )
        }
    }
}

@Composable
internal fun MarkdownFormatBar(
    value: TextFieldValue,
    history: EditorTextHistory,
    enabled: Boolean,
    onApply: (TextFieldValue) -> Unit,
) {
    val context = LocalContext.current
    val actions = remember { buildFormatActions() }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompactToolIconButton(
            icon = CanvasIcons.Undo,
            label = "撤销正文输入",
            enabled = enabled && history.canUndo,
            onClick = { history.undo()?.let(onApply) },
        )
        CompactToolIconButton(
            icon = CanvasIcons.Redo,
            label = "重做正文输入",
            enabled = enabled && history.canRedo,
            onClick = { history.redo()?.let(onApply) },
        )
        actions.forEach { action ->
            CompactToolIconButton(
                icon = action.icon,
                label = action.label,
                enabled = enabled,
                onClick = { onApply(action.apply(value)) },
            )
        }
        PasteLinkChip(value, enabled, context, onApply)
    }
}

@Composable
private fun PasteLinkChip(
    value: TextFieldValue,
    enabled: Boolean,
    context: android.content.Context,
    onApply: (TextFieldValue) -> Unit,
) {
    CompactToolIconButton(
        icon = AppIcons.Tag,
        label = "粘贴内链",
        enabled = enabled,
        onClick = {
            val clip =
                context
                    .getSystemService(ClipboardManager::class.java)
                    ?.primaryClip
                    ?.getItemAt(0)
                    ?.coerceToText(context)
                    ?.toString()
                    .orEmpty()
            if (clip.isNotEmpty()) onApply(insertSnippet(value, clip))
        },
    )
}

private fun buildFormatActions(): List<FormatAction> =
    listOf(
        FormatAction("H1", EditorIcons.FormatHeading) { prefixLine(it, "# ") },
        FormatAction("H2", EditorIcons.FormatHeading) { prefixLine(it, "## ") },
        FormatAction("列表", EditorIcons.FormatList) { prefixLine(it, "- ") },
        FormatAction("待办", EditorIcons.FormatTodo) { prefixLine(it, "- [ ] ") },
        FormatAction("引用", EditorIcons.FormatQuote) { prefixLine(it, "> ") },
    ) +
        InlineMarkdownStyle.entries.map { FormatAction(it.label, it.icon, it::apply) } +
        listOf(
            FormatAction("代码块", EditorIcons.FormatCode) {
                wrapSelection(it, "\n```\n", "\n```\n")
            },
            FormatAction("外链", AppIcons.Link) { insertSnippet(it, "[链接说明](https://)") },
        )

private fun prefixLine(value: TextFieldValue, prefix: String): TextFieldValue {
    val text = value.text
    val cursor = value.selection.min.coerceIn(0, text.length)
    val lineStart =
        text.lastIndexOf('\n', (cursor - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
    val updated = text.substring(0, lineStart) + prefix + text.substring(lineStart)
    val nextCursor = (cursor + prefix.length).coerceIn(0, updated.length)
    return TextFieldValue(updated, TextRange(nextCursor))
}

internal fun wrapSelection(value: TextFieldValue, open: String, close: String): TextFieldValue {
    val (text, start, end) =
        QuickBodyCodec.wrapInlineSyntax(
            value.text,
            value.selection.start,
            value.selection.end,
            open,
            close,
        )
    return TextFieldValue(text, TextRange(start, end))
}

internal fun toggleTodoLine(source: String, lineIndex: Int): String {
    val lines = source.split('\n').toMutableList()
    val line = lines.getOrNull(lineIndex) ?: return source
    val trimmed = line.trimStart()
    val indent = line.substring(0, line.length - trimmed.length)
    val replacement =
        when {
            trimmed.startsWith("- [ ] ") -> "- [x] " + trimmed.drop(TODO_PREFIX_LEN)
            trimmed.startsWith("- [x] ", ignoreCase = true) ->
                "- [ ] " + trimmed.drop(TODO_PREFIX_LEN)
            trimmed.startsWith("* [ ] ") -> "* [x] " + trimmed.drop(TODO_PREFIX_LEN)
            trimmed.startsWith("* [x] ", ignoreCase = true) ->
                "* [ ] " + trimmed.drop(TODO_PREFIX_LEN)
            else -> null
        }
    return if (replacement == null) source
    else {
        lines[lineIndex] = indent + replacement
        lines.joinToString("\n")
    }
}

internal fun insertSnippet(value: TextFieldValue, snippet: String): TextFieldValue {
    val text = value.text
    val min = value.selection.min.coerceIn(0, text.length)
    val max = value.selection.max.coerceIn(min, text.length)
    val updated = text.substring(0, min) + snippet + text.substring(max)
    return TextFieldValue(updated, TextRange(min + snippet.length))
}

@Composable
internal fun ModuleSwitcherDialog(
    modules: List<ModuleInfo>,
    currentId: String,
    onSelect: (String) -> Unit,
    onClose: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered =
        remember(modules, query) {
            modules
                .filter { it.title.contains(query, ignoreCase = true) }
                .sortedWith(compareBy<ModuleInfo>({ it.title.isBlank() }, { it.title }, { it.id }))
        }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("切换共享模块 (${modules.size})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("筛选模块") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = SWITCHER_LIST_HEIGHT),
                    verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
                ) {
                    items(filtered, key = { it.id }) { module ->
                        ModuleSwitcherRow(module, module.id == currentId) {
                            onSelect(module.id)
                            onClose()
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}

@Composable
private fun ModuleSwitcherRow(module: ModuleInfo, active: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        enabled = !active,
        shape = MaterialTheme.shapes.medium,
        color =
            if (active) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            Modifier.fillMaxWidth()
                .padding(PaddingValues(horizontal = AppSpace.medium, vertical = AppSpace.small)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ColorSwatchDot(module.color, size = 14.dp)
            Spacer(Modifier.width(AppSpace.small))
            Text(
                module.title.ifBlank { "未命名点" },
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (active) Text("当前", style = MaterialTheme.typography.labelSmall)
        }
    }
}

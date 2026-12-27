package com.dian.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.dian.model.Editor
import com.dian.model.QuickBodyCodec
import com.dian.model.QuickBodyEditability
import com.dian.model.QuickSegmentPatch

private const val HANDLE_ALPHA = 0.42f
private val HANDLE_WIDTH = 36.dp
private val HANDLE_HEIGHT = 4.dp
private val DRAG_TRIGGER_DP = 48.dp
private const val FLING_TRIGGER_VEL = 500f

@Composable
internal fun SheetDragHandleBar(
    description: String,
    hint: String?,
    enabled: Boolean,
    upwardTrigger: Boolean,
    onDragOffset: (Float) -> Unit,
    onTrigger: () -> Unit,
) {
    val thresholdPx = with(LocalDensity.current) { DRAG_TRIGGER_DP.toPx() }
    var accumulated by remember(upwardTrigger) { mutableFloatStateOf(0f) }
    Box(
        Modifier.fillMaxWidth()
            .semantics { contentDescription = description }
            .clickable(enabled = enabled) { onTrigger() }
            .draggable(
                orientation = Orientation.Vertical,
                enabled = enabled,
                state =
                    rememberDraggableState { delta ->
                        val next = accumulated + delta
                        accumulated =
                            if (upwardTrigger) next.coerceAtMost(0f) else next.coerceAtLeast(0f)
                        onDragOffset(accumulated)
                    },
                onDragStopped = { velocity ->
                    val triggered =
                        if (upwardTrigger) {
                            accumulated <= -thresholdPx || velocity < -FLING_TRIGGER_VEL
                        } else {
                            accumulated >= thresholdPx || velocity > FLING_TRIGGER_VEL
                        }
                    accumulated = 0f
                    onDragOffset(0f)
                    if (triggered) onTrigger()
                },
            )
            .padding(top = 6.dp, bottom = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Surface(
                modifier = Modifier.width(HANDLE_WIDTH).height(HANDLE_HEIGHT),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = HANDLE_ALPHA),
            ) {}
            if (hint != null) {
                Text(
                    hint,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun QuickEditTitleAndColor(
    titleField: SyncedTextState,
    colorField: SyncedTextState,
    busy: Boolean,
    fieldsReadOnly: Boolean,
    titleFocus: FocusRequester,
    onDraftChanged: () -> Unit,
) {
    var pickingColor by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = titleField.value.value,
            onValueChange = { if (titleField.edit(it)) onDraftChanged() },
            label = { Text("标题") },
            singleLine = true,
            readOnly = fieldsReadOnly,
            modifier = Modifier.weight(1f).focusRequester(titleFocus),
        )
        ColorPickerRow(colorField.value.value.text, "调色", !busy) { pickingColor = true }
    }
    if (pickingColor) {
        ColorPicker(colorField.value.value.text, { pickingColor = false }) { chosen ->
            if (colorField.edit(TextFieldValue(chosen, TextRange(chosen.length)))) onDraftChanged()
            pickingColor = false
        }
    }
}

private const val QUICK_BODY_MIN_LINES = 4
private const val QUICK_BODY_MAX_LINES = 12

@Composable
internal fun QuickEditBodySection(
    draft: Editor,
    quickBody: QuickBodyEditability,
    bodyField: SyncedTextState,
    busy: Boolean,
    fieldsReadOnly: Boolean,
    bodyFocus: FocusRequester,
    onUpdateBody: (String) -> Unit,
    onExpandFull: () -> Unit,
) {
    when (quickBody) {
        QuickBodyEditability.FullBody -> {
            QuickEditMarkdownBody(draft, bodyField, busy, fieldsReadOnly, bodyFocus, onUpdateBody)
        }
        is QuickBodyEditability.MarkedSegments ->
            QuickEditMarkedSegmentsBody(draft, quickBody, fieldsReadOnly, bodyFocus, onUpdateBody)
        is QuickBodyEditability.Unsupported ->
            QuickEditUnsupportedBody(quickBody.reason, busy, onExpandFull)
    }
}

@Composable
private fun QuickEditMarkdownBody(
    draft: Editor,
    bodyField: SyncedTextState,
    busy: Boolean,
    fieldsReadOnly: Boolean,
    bodyFocus: FocusRequester,
    onUpdateBody: (String) -> Unit,
) {
    var preview by remember(draft.module) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    TextButton(
        onClick = {
            preview = !preview
            if (preview) {
                focus.clearFocus()
                keyboard?.hide()
            }
        }
    ) {
        Text(if (preview) "编辑正文" else "预览正文")
    }
    if (preview) {
        MarkdownPreviewPane(
            markdown = bodyField.value.value.text,
            notePath = draft.targetPath,
            onToggleTodo =
                if (busy) null
                else
                    { line ->
                        val current = bodyField.value.value
                        val updated = current.copy(text = toggleTodoLine(current.text, line))
                        if (bodyField.edit(updated)) onUpdateBody(updated.text)
                    },
        )
    } else {
        OutlinedTextField(
            value = bodyField.value.value,
            onValueChange = { updated ->
                if (bodyField.edit(updated)) onUpdateBody(updated.text)
            },
            label = { Text("正文") },
            placeholder = { Text("输入内容，支持待办与 Markdown…") },
            minLines = QUICK_BODY_MIN_LINES,
            maxLines = QUICK_BODY_MAX_LINES,
            readOnly = fieldsReadOnly,
            modifier = Modifier.fillMaxWidth().focusRequester(bodyFocus),
        )
        AttachedMediaPreviewStrip(draft.body, draft.targetPath)
    }
}

@Composable
private fun QuickEditMarkedSegmentsBody(
    draft: Editor,
    quickBody: QuickBodyEditability.MarkedSegments,
    fieldsReadOnly: Boolean,
    bodyFocus: FocusRequester,
    onUpdateBody: (String) -> Unit,
) {
    var segmentError by remember(draft.module) { mutableStateOf<String?>(null) }
    val activePatches =
        remember(draft.body, quickBody) {
            QuickBodyCodec.extractSegments(draft.body, quickBody)
                ?: quickBody.segments.map { QuickSegmentPatch(it.id, it.text) }
        }
    var localTexts by
        remember(draft.module, quickBody) { mutableStateOf(activePatches.map { it.text }) }
    LaunchedEffect(activePatches) {
        val updated = activePatches.map { it.text }
        if (updated != localTexts) localTexts = updated
    }
    segmentError?.let {
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    quickBody.segments.forEachIndexed { index, segment ->
        val mod =
            if (index == 0) Modifier.fillMaxWidth().focusRequester(bodyFocus)
            else Modifier.fillMaxWidth()
        OutlinedTextField(
            value = localTexts.getOrElse(index) { segment.text },
            onValueChange = { nextText ->
                val nextList = localTexts.toMutableList().apply { set(index, nextText) }
                localTexts = nextList
                val patches =
                    quickBody.segments.mapIndexed { i, seg ->
                        QuickSegmentPatch(seg.id, nextList[i])
                    }
                QuickBodyCodec.reassemble(quickBody, patches)
                    .onSuccess { merged ->
                        segmentError = null
                        onUpdateBody(merged)
                    }
                    .onFailure { err -> segmentError = err.message }
            },
            label = { Text("区块 ${index + 1}") },
            minLines = 2,
            maxLines = 6,
            readOnly = fieldsReadOnly,
            modifier = mod,
        )
    }
    AttachedMediaPreviewStrip(draft.body, draft.targetPath)
}

@Composable
private fun QuickEditUnsupportedBody(reason: String, busy: Boolean, onExpandFull: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(AppSpace.small),
            verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        ) {
            Text(
                reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onExpandFull, enabled = !busy) { Text("在完整编辑器中处理正文 ↗") }
        }
    }
}

@Composable
internal fun QuickEditFormatAndMediaStrip(
    draft: Editor,
    bodyField: SyncedTextState,
    busy: Boolean,
    onBodyUpdated: (String) -> Unit,
) {
    val mediaHost = LocalMediaHost.current
    val mediaEnabled = !busy && draft.quickBody !is QuickBodyEditability.Unsupported
    val insertMedia: (String) -> Unit = { markdown ->
        val cur = bodyField.value.value
        QuickBodyCodec.insertMediaMarkdown(cur.text, draft.quickBody, cur.selection.start, markdown)
            .onSuccess { merged ->
                val ready =
                    if (
                        draft.quickBody == QuickBodyEditability.FullBody && !merged.endsWith('\n')
                    ) {
                        "$merged\n"
                    } else {
                        merged
                    }
                if (draft.quickBody == QuickBodyEditability.FullBody) {
                    bodyField.edit(TextFieldValue(ready, TextRange(ready.length)))
                }
                onBodyUpdated(ready)
            }
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (draft.quickBody == QuickBodyEditability.FullBody) {
            CompactToolIconButton(
                icon = EditorIcons.FormatTodo,
                label = "待办",
                enabled = !busy,
                onClick = {
                    val current = bodyField.value.value
                    val (next, cursor) =
                        QuickBodyCodec.insertTodoLine(current.text, current.selection.start)
                    if (bodyField.edit(TextFieldValue(next, TextRange(cursor)))) onBodyUpdated(next)
                },
            )
            InlineSyntaxChip(InlineMarkdownStyle.BOLD, bodyField, busy, onBodyUpdated)
            InlineSyntaxChip(InlineMarkdownStyle.CODE, bodyField, busy, onBodyUpdated)
        }
        MediaAttachChips(draft.token, mediaEnabled, mediaHost, insertMedia)
        if (draft.quickBody == QuickBodyEditability.FullBody) {
            listOf(
                    InlineMarkdownStyle.ITALIC,
                    InlineMarkdownStyle.UNDERLINE,
                    InlineMarkdownStyle.STRIKETHROUGH,
                )
                .forEach { format -> InlineSyntaxChip(format, bodyField, busy, onBodyUpdated) }
        }
    }
}

@Composable
private fun InlineSyntaxChip(
    format: InlineMarkdownStyle,
    bodyField: SyncedTextState,
    busy: Boolean,
    onBodyUpdated: (String) -> Unit,
) {
    CompactToolIconButton(
        icon = format.icon,
        label = format.label,
        enabled = !busy,
        onClick = {
            val updated = format.apply(bodyField.value.value)
            if (bodyField.edit(updated)) onBodyUpdated(updated.text)
        },
    )
}

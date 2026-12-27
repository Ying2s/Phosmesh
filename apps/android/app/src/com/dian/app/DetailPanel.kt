package com.dian.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.dian.model.Editor
import com.dian.model.NodeInfo
import com.dian.model.QuickBodyCodec
import com.dian.model.QuickBodyEditability
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.closeEditor
import com.dian.model.edit
import com.dian.model.returnToSearchResults

private val DETAIL_TWO_PANE_WIDTH = 780.dp
private val DETAIL_SPLIT_WITH_INSPECTOR_WIDTH = 1040.dp
private val COMPACT_WIDTH_BREAKPOINT = 600.dp
private val SWATCH_BUTTON_SIZE = 42.dp
private val SWATCH_INNER_SIZE = 22.dp
private const val EDITOR_PANE_WEIGHT = 1.3f
private const val INSPECTOR_PANE_WEIGHT = 0.95f
private const val WIDE_EDITOR_LINES = 14
private const val NARROW_EDITOR_LINES = 10
private const val FOCUS_BORDER_ALPHA = 0.45f

@Composable
internal fun DetailPanel(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    navigation: AppNavigation,
) {
    val draft = screen.draft ?: return
    val node = screen.scene?.nodes?.singleOrNull { it.id == screen.occurrence }
    var switcherOpen by remember { mutableStateOf(false) }
    var focusWriting by rememberSaveable(draft.module) { mutableStateOf(false) }
    val modules =
        remember(screen.scene?.modules) {
            screen.scene?.modules?.values?.sortedBy { it.title }.orEmpty()
        }
    val leave = rememberDetailSaveAndExit(screen, draft, controller, navigation)
    BackHandler {
        if (screen.error != null && navigation.lastDetailSaveAttempt == draft) {
            navigation.back(screen, controller)
        } else {
            leave { controller.closeEditor() }
        }
    }
    val callbacks =
        DetailTopCallbacks(
            back = { leave { controller.closeEditor() } },
            openSwitcher = { switcherOpen = true },
            onToggleFocus = { focusWriting = !focusWriting },
            returnToSearch =
                if (screen.searchReturn != null) {
                    { leave(controller::returnToSearchResults) }
                } else null,
        )
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= COMPACT_WIDTH_BREAKPOINT
        val verticalPad = if (wide) AppSpace.medium else AppSpace.tiny
        Column(
            Modifier.fillMaxSize()
                .padding(horizontal = adaptivePagePadding(maxWidth), vertical = verticalPad),
            verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        ) {
            DetailCompactHeader(screen, modules.size, focusWriting, callbacks)
            DetailBody(screen, draft, node, focusWriting, controller) { navigation.dialog = it }
        }
    }
    if (switcherOpen) {
        ModuleSwitcherDialog(
            modules = modules,
            currentId = draft.module,
            onSelect = { leave { controller.edit(it, null) } },
            onClose = { switcherOpen = false },
        )
    }
}

@Composable
private fun DetailBody(
    screen: WorkspaceScreen,
    draft: Editor,
    node: NodeInfo?,
    focusWriting: Boolean,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
) {
    val editorScroll = key(draft.module) { rememberScrollState() }
    val inspectorScroll = key(draft.module) { rememberScrollState() }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val twoPane = maxWidth >= DETAIL_TWO_PANE_WIDTH
        val supportsSplit =
            twoPane && (focusWriting || maxWidth >= DETAIL_SPLIT_WITH_INSPECTOR_WIDTH)
        if (twoPane && !focusWriting) {
            Row(
                Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(AppSpace.large),
            ) {
                Column(
                    Modifier.weight(EDITOR_PANE_WEIGHT)
                        .fillMaxHeight()
                        .verticalScroll(editorScroll),
                    verticalArrangement = Arrangement.spacedBy(AppSpace.small),
                ) {
                    EditorPaneContent(screen, draft, supportsSplit, WIDE_EDITOR_LINES, controller)
                    Spacer(Modifier.height(AppSpace.large))
                }
                Column(
                    Modifier.weight(INSPECTOR_PANE_WEIGHT)
                        .fillMaxHeight()
                        .verticalScroll(inspectorScroll),
                    verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
                ) {
                    InspectorPaneContent(screen, node, controller, dialog)
                    Spacer(Modifier.height(AppSpace.large))
                }
            }
        } else {
            Column(
                Modifier.fillMaxSize().verticalScroll(editorScroll),
                verticalArrangement = Arrangement.spacedBy(AppSpace.small),
            ) {
                EditorPaneContent(
                    screen,
                    draft,
                    supportsSplit,
                    if (twoPane || focusWriting) WIDE_EDITOR_LINES else NARROW_EDITOR_LINES,
                    controller,
                )
                if (!focusWriting) InspectorPaneContent(screen, node, controller, dialog)
                Spacer(Modifier.height(AppSpace.medium))
            }
        }
    }
}

@Composable
private fun EditorPaneContent(
    screen: WorkspaceScreen,
    draft: Editor,
    supportsSplit: Boolean,
    minLines: Int,
    controller: WorkspaceController,
) {
    if (screen.draftError != null) {
        DraftSaveStatus(screen, controller)
    }
    EditorFields(
        draft,
        screen.busy || screen.quickDocumentRefreshPending,
        !screen.busy && screen.quickDocumentRefreshPending,
        supportsSplit,
        minLines,
        controller,
    )
}

@Composable
private fun EditorFields(
    draft: Editor,
    busy: Boolean,
    fieldsReadOnly: Boolean,
    supportsSplit: Boolean,
    minLines: Int,
    controller: WorkspaceController,
) {
    var mode by rememberSaveable(draft.module) { mutableStateOf(EditorDisplayMode.EDIT) }
    val activeMode =
        if (!supportsSplit && mode == EditorDisplayMode.SPLIT) EditorDisplayMode.EDIT else mode
    val titleField = rememberSyncedField(draft.module, draft.token, draft.title)
    val colorField = rememberSyncedField(draft.module, draft.token, draft.color)
    val bodyField = rememberSyncedField(draft.module, draft.token, draft.body)
    val history = remember(draft.module) { EditorTextHistory(bodyField.value.value) }
    LaunchedEffect(draft.body) { history.syncExternal(bodyField.value.value) }
    val pushDraft = {
        controller.draft(
            titleField.value.value.text,
            colorField.value.value.text,
            bodyField.value.value.text,
        )
    }
    TitleAndColorFields(titleField, colorField, busy, fieldsReadOnly, pushDraft)
    EditorModeHeader(bodyField.value.value.text, supportsSplit, activeMode) { mode = it }
    MarkdownBodyArea(
        mode = activeMode,
        draft = draft,
        bodyValue = bodyField.value.value,
        busy = busy,
        fieldsReadOnly = fieldsReadOnly,
        minLines = minLines,
        onEdit = { updated ->
            history.record(updated)
            if (bodyField.edit(updated)) pushDraft()
        },
        onToggleTodo = { lineIndex ->
            val currentBody = bodyField.value.value.text
            val toggled = toggleTodoLine(currentBody, lineIndex)
            if (toggled != currentBody) {
                controller.draft(titleField.value.value.text, colorField.value.value.text, toggled)
            }
        },
    )
    if (activeMode != EditorDisplayMode.PREVIEW) {
        DetailEditorToolbars(draft.token, busy, bodyField, history, pushDraft)
    }
}

@Composable
private fun DetailEditorToolbars(
    editToken: String,
    busy: Boolean,
    bodyField: SyncedTextState,
    history: EditorTextHistory,
    pushDraft: () -> Unit,
) {
    val mediaHost = LocalMediaHost.current
    val insertMedia: (String) -> Unit = { markdown ->
        val current = bodyField.value.value
        QuickBodyCodec.insertMediaMarkdown(
                current.text,
                QuickBodyEditability.FullBody,
                current.selection.start,
                markdown,
            )
            .onSuccess { merged ->
                val ready = if (merged.endsWith('\n')) merged else "$merged\n"
                val updated = TextFieldValue(ready, TextRange(ready.length))
                history.record(updated)
                if (bodyField.edit(updated)) pushDraft()
            }
    }
    MarkdownFormatBar(value = bodyField.value.value, history = history, enabled = !busy) { formatted
        ->
        history.record(formatted)
        if (bodyField.edit(formatted)) pushDraft()
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MediaAttachChips(editToken, !busy, mediaHost, insertMedia)
    }
    VoiceRecordingBar(mediaHost)
}

@Composable
private fun TitleAndColorFields(
    titleField: SyncedTextState,
    colorField: SyncedTextState,
    busy: Boolean,
    fieldsReadOnly: Boolean,
    onDraftChanged: () -> Unit,
) {
    var pickingColor by remember { mutableStateOf(false) }
    val fieldColors =
        OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            unfocusedBorderColor = Color.Transparent,
            focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = FOCUS_BORDER_ALPHA),
        )
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = titleField.value.value,
            onValueChange = { updated -> if (titleField.edit(updated)) onDraftChanged() },
            placeholder = { Text("标题") },
            readOnly = fieldsReadOnly,
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            colors = fieldColors,
            textStyle = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        Surface(
            onClick = { pickingColor = true },
            enabled = !busy,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.size(SWATCH_BUTTON_SIZE).semantics { contentDescription = "调色盘" },
        ) {
            Box(contentAlignment = Alignment.Center) {
                ColorSwatchDot(colorField.value.value.text, size = SWATCH_INNER_SIZE)
            }
        }
    }
    if (pickingColor) {
        ColorPicker(colorField.value.value.text, { pickingColor = false }) { chosen ->
            if (colorField.edit(TextFieldValue(chosen, TextRange(chosen.length)))) {
                onDraftChanged()
            }
            pickingColor = false
        }
    }
}

internal class SyncedTextState(
    val value: androidx.compose.runtime.MutableState<TextFieldValue>,
    private val pending: ArrayDeque<String>,
) {
    fun sync(external: String) {
        val index = pending.indexOfFirst { it == external }
        if (index >= 0) {
            repeat(index + 1) { pending.removeFirst() }
        } else if (pending.isEmpty() && value.value.text != external) {
            value.value = TextFieldValue(external, TextRange(external.length))
        }
    }

    fun edit(updated: TextFieldValue): Boolean {
        val changed = updated.text != value.value.text
        if (changed) pending.addLast(updated.text)
        value.value = updated
        return changed
    }
}

@Composable
internal fun rememberSyncedField(module: String, token: String, external: String): SyncedTextState {
    val state = remember(module) { mutableStateOf(TextFieldValue(external)) }
    val pending = remember(module) { ArrayDeque<String>() }
    val synced = remember(module) { SyncedTextState(state, pending) }
    val lastToken = remember(module) { mutableStateOf(token) }
    if (lastToken.value != token) {
        lastToken.value = token
        if (state.value.text != external && external !in pending) {
            pending.clear()
        }
    }
    synced.sync(external)
    return synced
}

@Composable
private fun EditorModeHeader(
    body: String,
    supportsSplit: Boolean,
    activeMode: EditorDisplayMode,
    onSelect: (EditorDisplayMode) -> Unit,
) {
    val modes =
        if (supportsSplit) EditorDisplayMode.entries
        else listOf(EditorDisplayMode.EDIT, EditorDisplayMode.PREVIEW)
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny)) {
            modes.forEach { item ->
                FilterChip(
                    selected = activeMode == item,
                    onClick = { onSelect(item) },
                    label = { Text(item.label) },
                )
            }
        }
        Text(
            "${body.length} 字 · ${if (body.isEmpty()) 0 else body.lines().size} 行",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MarkdownBodyArea(
    mode: EditorDisplayMode,
    draft: Editor,
    bodyValue: TextFieldValue,
    busy: Boolean,
    fieldsReadOnly: Boolean,
    minLines: Int,
    onEdit: (TextFieldValue) -> Unit,
    onToggleTodo: (Int) -> Unit,
) {
    val fieldColors =
        OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            unfocusedBorderColor = Color.Transparent,
            focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = FOCUS_BORDER_ALPHA),
        )
    when (mode) {
        EditorDisplayMode.EDIT -> {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                OutlinedTextField(
                    value = bodyValue,
                    onValueChange = onEdit,
                    placeholder = { Text("写点什么… 支持 Markdown 与待办") },
                    minLines = minLines,
                    readOnly = fieldsReadOnly,
                    shape = MaterialTheme.shapes.large,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
                AttachedMediaPreviewStrip(draft.body, draft.targetPath)
            }
        }
        EditorDisplayMode.PREVIEW ->
            MarkdownPreviewPane(
                markdown = draft.body,
                notePath = draft.targetPath,
                onToggleTodo = if (busy) null else onToggleTodo,
            )
        EditorDisplayMode.SPLIT -> {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AppSpace.medium),
                verticalAlignment = Alignment.Top,
            ) {
                OutlinedTextField(
                    value = bodyValue,
                    onValueChange = onEdit,
                    placeholder = { Text("正文") },
                    minLines = minLines,
                    readOnly = fieldsReadOnly,
                    shape = MaterialTheme.shapes.large,
                    colors = fieldColors,
                    modifier = Modifier.weight(1f),
                )
                MarkdownPreviewPane(
                    markdown = draft.body,
                    modifier = Modifier.weight(1f),
                    notePath = draft.targetPath,
                    onToggleTodo = if (busy) null else onToggleTodo,
                )
            }
        }
    }
}

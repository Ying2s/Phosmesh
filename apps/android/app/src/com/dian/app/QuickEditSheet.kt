package com.dian.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.dian.model.Editor
import com.dian.model.NodeInfo
import com.dian.model.QuickBodyEditability
import com.dian.model.QuickOccurrenceEdits
import com.dian.model.Scene
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.autoSaveQuickEdit
import com.dian.model.expandToFullEditor
import com.dian.model.saveQuickEdit
import com.dian.model.stageQuickOccurrenceEdits
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private const val SCRIM_ALPHA = 0.30f
private const val SHEET_ENTER_MIN_SCALE = 0.96f
private const val SHEET_DRAG_FADE_DP = 240f
private val SHEET_SLIDE_DISTANCE = 180.dp
private val SHEET_CORNER = 28.dp
private val SHEET_MAX_WIDTH = 560.dp
private const val FOCUS_REQUEST_ATTEMPTS = 2

private class QuickSheetHosts(
    val controller: WorkspaceController,
    val titleField: SyncedTextState,
    val colorField: SyncedTextState,
    val bodyField: SyncedTextState,
    val titleFocus: FocusRequester,
    val bodyFocus: FocusRequester,
)

@Composable
internal fun QuickEditSheetOverlay(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    maxSheetHeight: Dp,
    onDiscardConfirmed: () -> Unit,
) {
    val editor = screen.editor ?: return
    val draft = screen.draft ?: return
    val node = screen.scene?.nodes?.find { it.id == screen.occurrence }
    val hosts =
        QuickSheetHosts(
            controller = controller,
            titleField = rememberSyncedField(draft.module, draft.token, draft.title),
            colorField = rememberSyncedField(draft.module, draft.token, draft.color),
            bodyField = rememberSyncedField(draft.module, draft.token, draft.body),
            titleFocus = remember { FocusRequester() },
            bodyFocus = remember { FocusRequester() },
        )
    QuickEditSheetSession(
        screen = screen,
        editor = editor,
        draft = draft,
        node = node,
        hosts = hosts,
        maxSheetHeight = maxSheetHeight,
        onDiscardConfirmed = onDiscardConfirmed,
    )
}

@Composable
private fun QuickEditSheetSession(
    screen: WorkspaceScreen,
    editor: Editor,
    draft: Editor,
    node: NodeInfo?,
    hosts: QuickSheetHosts,
    maxSheetHeight: Dp,
    onDiscardConfirmed: () -> Unit,
) {
    val focusParking = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var confirmDiscard by remember(editor.module) { mutableStateOf(false) }
    var lastAutoSaveAttempt by
        remember(editor.module) { mutableStateOf<Pair<Editor, QuickOccurrenceEdits?>?>(null) }
    val currentAttempt = draft to screen.quickOccurrenceEdits
    QuickEditAutoSaveEffect(screen, currentAttempt, lastAutoSaveAttempt, hosts.controller) {
        lastAutoSaveAttempt = it
    }
    val releaseKeyboard = {
        runCatching { focusParking.requestFocus() }
        keyboard?.hide()
        Unit
    }
    val requestDismiss = {
        val latest = hosts.controller.state.value
        val latestAttempt = latest.draft?.let { it to latest.quickOccurrenceEdits }
        when {
            latest.busy -> Unit
            latest.editorSaveAvailable &&
                latest.error != null &&
                lastAutoSaveAttempt == latestAttempt -> confirmDiscard = true
            latest.editorSaveAvailable -> {
                releaseKeyboard()
                lastAutoSaveAttempt = latestAttempt
                hosts.controller.saveQuickEdit()
            }
            else -> {
                releaseKeyboard()
                onDiscardConfirmed()
            }
        }
    }
    QuickEditFocusEffect(editor.module, draft.title, hosts.titleFocus, hosts.bodyFocus)
    BackHandler(enabled = !confirmDiscard) { requestDismiss() }
    QuickEditSheetFrame(
        screen,
        draft,
        editor,
        node,
        hosts,
        focusParking,
        maxSheetHeight,
        screen.busy,
        screen.editorSaveAvailable && !screen.busy,
        onSave = {
            releaseKeyboard()
            lastAutoSaveAttempt = currentAttempt
            hosts.controller.saveQuickEdit()
        },
        onDismiss = requestDismiss,
    )
    QuickEditDiscardDialog(confirmDiscard, { confirmDiscard = false }) {
        confirmDiscard = false
        releaseKeyboard()
        onDiscardConfirmed()
    }
}

@Composable
private fun QuickEditAutoSaveEffect(
    screen: WorkspaceScreen,
    currentAttempt: Pair<Editor, QuickOccurrenceEdits?>,
    lastAutoSaveAttempt: Pair<Editor, QuickOccurrenceEdits?>?,
    controller: WorkspaceController,
    onAttempted: (Pair<Editor, QuickOccurrenceEdits?>) -> Unit,
) {
    LaunchedEffect(
        currentAttempt,
        screen.editorSaveAvailable,
        screen.busy,
        screen.review,
        screen.error,
    ) {
        if (!screen.editorSaveAvailable || screen.busy || screen.review != null) {
            return@LaunchedEffect
        }
        if (screen.error != null || lastAutoSaveAttempt == currentAttempt) return@LaunchedEffect
        delay(AUTO_SAVE_DEBOUNCE_MS)
        onAttempted(currentAttempt)
        controller.autoSaveQuickEdit()
    }
}

@Composable
private fun QuickEditFocusEffect(
    token: String,
    initialTitle: String,
    titleFocus: FocusRequester,
    bodyFocus: FocusRequester,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(token) {
        val target = if (initialTitle.isEmpty()) titleFocus else bodyFocus
        repeat(FOCUS_REQUEST_ATTEMPTS) {
            try {
                target.requestFocus()
            } catch (_: IllegalStateException) {
                // Retry focus request on next frame if sheet layout is still attaching.
            }
            withFrameNanos {}
            keyboard?.show()
        }
    }
}

@Composable
private fun rememberQuickSheetEnterProgress(token: String): Float {
    val enterProgress = remember(token) { Animatable(0f) }
    LaunchedEffect(token) {
        enterProgress.snapTo(0f)
        enterProgress.animateTo(
            1f,
            spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow),
        )
    }
    return enterProgress.value
}

@Composable
private fun QuickEditSheetFrame(
    screen: WorkspaceScreen,
    draft: Editor,
    editor: Editor,
    node: NodeInfo?,
    hosts: QuickSheetHosts,
    focusParking: FocusRequester,
    maxSheetHeight: Dp,
    busy: Boolean,
    canSave: Boolean,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    var dragDownOffset by remember(editor.module) { mutableFloatStateOf(0f) }
    val p = rememberQuickSheetEnterProgress(editor.module)
    val smoothDragDown by
        animateFloatAsState(
            targetValue = dragDownOffset.coerceAtLeast(0f),
            animationSpec = spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMedium),
            label = "quickSheetDragDown",
        )
    val slidePx = with(LocalDensity.current) { SHEET_SLIDE_DISTANCE.toPx() }
    val fadeRangePx = with(LocalDensity.current) { SHEET_DRAG_FADE_DP.dp.toPx() }
    val dragFade = (1f - smoothDragDown / fadeRangePx).coerceIn(0f, 1f)
    val dismiss by rememberUpdatedState(onDismiss)
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.size(1.dp).focusRequester(focusParking).focusable().clearAndSetSemantics {})
        Box(
            Modifier.fillMaxSize()
                .background(Color.Black.copy(alpha = SCRIM_ALPHA * p * dragFade))
                .pointerInput(Unit) { detectTapGestures(onTap = { dismiss() }) }
        )
        Surface(
            modifier =
                Modifier.align(Alignment.BottomCenter)
                    .widthIn(max = SHEET_MAX_WIDTH)
                    .fillMaxWidth()
                    .heightIn(max = maxSheetHeight)
                    .imePadding()
                    .navigationBarsPadding()
                    .offset { IntOffset(0, smoothDragDown.roundToInt()) }
                    .graphicsLayer {
                        val scale = SHEET_ENTER_MIN_SCALE + (1f - SHEET_ENTER_MIN_SCALE) * p
                        translationY = (1f - p) * slidePx
                        scaleX = scale
                        scaleY = scale
                        alpha = p.coerceIn(0f, 1f)
                    }
                    .blockBoardTouch(),
            shape = RoundedCornerShape(topStart = SHEET_CORNER, topEnd = SHEET_CORNER),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 12.dp,
        ) {
            QuickEditSheetSurfaceContent(
                screen = screen,
                draft = draft,
                editor = editor,
                node = node,
                hosts = hosts,
                busy = busy,
                canSave = canSave,
                onDragDown = { dragDownOffset = it },
                onSave = onSave,
                onDismiss = onDismiss,
            )
        }
    }
}

@Composable
private fun QuickEditSheetSurfaceContent(
    screen: WorkspaceScreen,
    draft: Editor,
    editor: Editor,
    node: NodeInfo?,
    hosts: QuickSheetHosts,
    busy: Boolean,
    canSave: Boolean,
    onDragDown: (Float) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val actionsBlocked = busy || screen.quickDocumentRefreshPending
    val fieldsReadOnly = !busy && screen.quickDocumentRefreshPending
    Column(Modifier.fillMaxWidth()) {
        SheetDragHandleBar(
            description = "下拉收起快捷编辑",
            hint = null,
            enabled = !busy,
            upwardTrigger = false,
            onDragOffset = onDragDown,
            onTrigger = onDismiss,
        )
        QuickEditSheetHeader(
            screen = screen,
            controller = hosts.controller,
            canSave = canSave,
            enabled = !busy,
            onExpand = { hosts.controller.expandToFullEditor() },
            onSave = onSave,
            onClose = onDismiss,
        )
        QuickEditSheetScrollBody(
            draft = draft,
            editor = editor,
            node = node,
            scene = screen.scene,
            hosts = hosts,
            occurrenceEdits = screen.quickOccurrenceEdits,
            busy = actionsBlocked,
            fieldsReadOnly = fieldsReadOnly,
            modifier = Modifier.weight(1f, fill = false),
        )
        Box(
            Modifier.fillMaxWidth().padding(horizontal = AppSpace.medium, vertical = AppSpace.tiny)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpace.tiny)) {
                VoiceRecordingBar(LocalMediaHost.current)
                QuickEditFormatAndMediaStrip(
                    draft = draft,
                    bodyField = hosts.bodyField,
                    busy = actionsBlocked,
                    onBodyUpdated = { updatedBody ->
                        hosts.controller.draft(
                            hosts.titleField.value.value.text,
                            hosts.colorField.value.value.text,
                            updatedBody,
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun QuickEditSheetHeader(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    canSave: Boolean,
    enabled: Boolean,
    onExpand: () -> Unit,
    onSave: () -> Unit,
    onClose: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = AppSpace.medium, vertical = AppSpace.tiny),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("快捷编辑", style = MaterialTheme.typography.titleMedium, maxLines = 1)
            DetailAutoSaveIndicator(screen)
        }
        TextButton(
            onClick = onExpand,
            enabled = enabled,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            modifier = Modifier.semantics { contentDescription = "编辑" },
        ) {
            Text("展开完整编辑器 ↗", maxLines = 1)
        }
        FilledTonalButton(
            onClick = onSave,
            enabled = canSave,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Text("保存")
        }
        TextButton(
            onClick = onClose,
            enabled = enabled,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Text("收起")
        }
    }
    if (screen.draftError != null) {
        Box(Modifier.padding(horizontal = AppSpace.medium)) { DraftSaveStatus(screen, controller) }
    }
}

@Composable
private fun QuickEditSheetScrollBody(
    draft: Editor,
    editor: Editor,
    node: NodeInfo?,
    scene: Scene?,
    hosts: QuickSheetHosts,
    occurrenceEdits: QuickOccurrenceEdits?,
    busy: Boolean,
    fieldsReadOnly: Boolean,
    modifier: Modifier = Modifier,
) {
    val pushDraft = {
        hosts.controller.draft(
            hosts.titleField.value.value.text,
            hosts.colorField.value.value.text,
            hosts.bodyField.value.value.text,
        )
    }
    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = AppSpace.medium, vertical = AppSpace.tiny),
        verticalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        QuickEditTitleAndColor(
            titleField = hosts.titleField,
            colorField = hosts.colorField,
            busy = busy,
            fieldsReadOnly = fieldsReadOnly,
            titleFocus = hosts.titleFocus,
            onDraftChanged = pushDraft,
        )
        QuickEditBodySection(
            draft = draft,
            quickBody = editor.quickBody,
            bodyField = hosts.bodyField,
            busy = busy,
            fieldsReadOnly = fieldsReadOnly,
            bodyFocus = hosts.bodyFocus,
            onUpdateBody = { updatedBody ->
                hosts.controller.draft(
                    hosts.titleField.value.value.text,
                    hosts.colorField.value.value.text,
                    updatedBody,
                )
            },
            onExpandFull = { hosts.controller.expandToFullEditor() },
        )
        if (editor.quickBody != QuickBodyEditability.FullBody) {
            AttachedMediaPreviewStrip(draft.body, draft.targetPath)
        }
        if (node != null && scene != null) {
            val occurrence =
                QuickOccurrenceDraft(node, occurrenceEdits) { change ->
                    hosts.controller.stageQuickOccurrenceEdits(node.id, change)
                }
            QuickEditOccurrenceSection(node, scene, occurrence, busy)
        }
    }
}

@Composable
private fun QuickEditDiscardDialog(visible: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    if (!visible) return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("放弃未保存修改？") },
        text = { Text("当前尚未提交的标题、正文或属性更改将被丢弃，已保存文件保持原样。") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("放弃") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("继续编辑") } },
    )
}

package com.dian.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.dian.data.PaperReadingPositions
import com.dian.model.StudyCardInput
import com.dian.model.StudyCardParent
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

private const val RESUME_SAVE_DEBOUNCE_MS = 450L
private val PAPER_LOADER_SIZE = 32.dp

internal enum class PaperTool {
    BROWSE,
    TEXT,
    IMAGE,
}

internal data class PaperDraftSelection(val page: Int, val area: PaperSelection)

internal class PaperReaderState {
    var tool by mutableStateOf(PaperTool.BROWSE)
        private set

    var selection by mutableStateOf<PaperDraftSelection?>(null)
        private set

    var textRange by mutableStateOf<PaperTextRange?>(null)
        private set

    var showCitation by mutableStateOf(true)
        private set

    var text by mutableStateOf("")
    var error by mutableStateOf<String?>(null)
    var recognizing by mutableStateOf(false)
    var forceOcr by mutableIntStateOf(0)
    var submitting by mutableStateOf(false)
    var attachToSelectedNode by mutableStateOf(false)
    var jumpDialogOpen by mutableStateOf(false)
    val search = PaperSearchState()

    fun changeTool(tool: PaperTool) {
        this.tool = tool
        clearSelection()
    }

    fun select(page: Int, area: PaperSelection) {
        forceOcr = 0
        selection = PaperDraftSelection(page, area)
        textRange = null
        showCitation = false
        text = ""
        error = null
    }

    fun selectTextRange(range: PaperTextRange) {
        textRange = range
        selection = null
        showCitation = false
        text = range.text
        error = null
    }

    fun clearSelection() {
        forceOcr = 0
        selection = null
        textRange = null
        text = ""
        error = null
    }

    fun canSubmit(screen: WorkspaceScreen): Boolean =
        !screen.busy && !screen.dirty && screen.scene?.canvas != null && screen.editor == null
}

@Composable
internal fun PaperReaderPanel(
    paper: PaperLocation,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    split: Boolean,
    canSplit: Boolean,
) {
    val context = LocalContext.current
    val host = LocalMediaHost.current
    val file = remember(host, paper.target.path) { host.resolveAssetFile(paper.target.path) }
    val positions = remember(context) { PaperReadingPositions(context) }
    val submit = studyCardSubmit(screen, controller)
    val workspaceId = screen.scene?.workspace
    key(paper, file) {
        val state = paper.viewState
        var document by remember { mutableStateOf<PaperDocument?>(null) }
        LaunchedEffect(file, workspaceId, paper.allowResume) {
            state.search.bindFile(file)
            if (file != null) {
                paperOperation({ state.error = it }) {
                    val savedPage =
                        if (paper.allowResume && !workspaceId.isNullOrBlank()) {
                            runCatching { positions.read(workspaceId, paper.target.path) }
                                .getOrNull()
                        } else null
                    val loaded = openPaperDocument(file, paper.target.page, savedPage)
                    if (loaded.openingNumber != paper.viewport.page) {
                        paper.viewport.list.requestScrollToItem(loaded.openingNumber - 1)
                    }
                    document = loaded
                }
            }
        }
        val loaded = document
        Box(Modifier.fillMaxSize()) {
            if (file != null && loaded != null) {
                PaperDocumentReader(
                    file = file,
                    document = loaded,
                    paper = paper,
                    state = state,
                    screen = screen,
                    positions = positions,
                    split = split,
                    canSplit = canSplit,
                    submit = submit,
                )
            } else {
                PaperLoadingFallback(paper, state, file != null)
            }
        }
    }
}

@Composable
private fun BoxScope.PaperLoadingFallback(
    paper: PaperLocation,
    state: PaperReaderState,
    filePresent: Boolean,
) {
    val loading = filePresent && state.error == null
    val status = state.error ?: if (!filePresent) "工作区中找不到 PDF 原文" else "正在打开 PDF"
    Column(
        Modifier.align(Alignment.Center),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        if (loading) {
            MatrixMorphLoader(color = MaterialTheme.colorScheme.primary, size = PAPER_LOADER_SIZE)
        }
        Text(status)
    }
    PaperReaderControls(
        paper,
        state,
        paper.target.page,
        0,
        Modifier.align(Alignment.BottomCenter),
        navigate = {},
    )
}

private class PaperSelectionSession(
    private val file: File,
    private val paper: PaperLocation,
    private val state: PaperReaderState,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val latestScreen: () -> WorkspaceScreen,
    private val latestSubmit: () -> (StudyCardInput, StudyCardDropTarget?) -> Unit,
) {
    private var requestId = 0
    private var selectionJob: Job? = null

    fun selectAt(page: Int, point: PaperTextPoint) {
        val anchor = PaperTextAnchor(point)
        launchRange(page, anchor, anchor, clearOnEmpty = true)
    }

    fun adjustHandle(page: Int, isStart: Boolean, point: PaperTextPoint) {
        val current = state.textRange?.takeIf { it.page == page } ?: return
        val nextStart = if (isStart) PaperTextAnchor(point) else current.start
        val nextStop = if (isStart) current.stop else PaperTextAnchor(point)
        launchRange(page, nextStart, nextStop, clearOnEmpty = false)
    }

    fun clear() {
        selectionJob?.cancel()
        state.clearSelection()
    }

    fun commit(drop: StudyCardDropTarget?) {
        val screen = latestScreen()
        if (!isSelectionReadyToSubmit(state, screen) || state.submitting) return
        val target =
            if (drop == null && state.attachToSelectedNode) {
                val parent = resolveSelectedParent(screen) ?: return
                StudyCardDropTarget(parent = StudyCardParent.Selected(parent))
            } else drop
        val activeRange = state.textRange
        val activeBox = state.selection
        val imageMode = state.tool == PaperTool.IMAGE
        val boxText = state.text
        scope.launch {
            if (state.submitting) return@launch
            state.submitting = true
            try {
                paperOperation({ state.error = it }) {
                    val input =
                        when {
                            activeRange != null -> activeRange.excerpt(paper.name, paper.target)
                            activeBox != null ->
                                paperExcerpt(file, paper, activeBox, imageMode, boxText)
                            else -> return@paperOperation
                        }
                    if (state.canSubmit(latestScreen())) {
                        latestSubmit().invoke(input, target)
                        state.clearSelection()
                    }
                }
            } finally {
                state.submitting = false
            }
        }
    }

    fun viewportCallbacks(
        reader: StudyReader,
        split: Boolean,
        canSubmitSelection: Boolean,
        attachHint: Boolean,
    ): PaperViewportCallbacks =
        PaperViewportCallbacks(
            split = split,
            canSubmitSelection = canSubmitSelection,
            attachHint = attachHint,
            onLongPressText = ::selectAt,
            onAdjustTextHandle = ::adjustHandle,
            onClearSelection = ::clear,
            onSubmitSelection = { root ->
                if (root == null) commit(null) else reader.board?.excerptDrop(root)?.let(::commit)
            },
        )

    private fun resolveSelectedParent(screen: WorkspaceScreen): String? {
        val valid =
            screen.selectedNode?.takeIf { id -> screen.scene?.nodes?.any { it.id == id } == true }
        if (valid == null) state.error = "请先在画布选中父节点，或关闭挂载开关"
        return valid
    }

    private fun launchRange(
        page: Int,
        start: PaperTextAnchor,
        stop: PaperTextAnchor,
        clearOnEmpty: Boolean,
    ) {
        selectionJob?.cancel()
        requestId += 1
        val token = requestId
        selectionJob = scope.launch {
            paperOperation({ if (token == requestId) state.error = it }) {
                val range = selectPaperTextRange(file, page, start, stop)
                if (token != requestId) return@paperOperation
                if (range != null) state.selectTextRange(range)
                else if (clearOnEmpty) state.clearSelection()
            }
        }
    }
}

@Composable
private fun PaperDocumentReader(
    file: File,
    document: PaperDocument,
    paper: PaperLocation,
    state: PaperReaderState,
    screen: WorkspaceScreen,
    positions: PaperReadingPositions,
    split: Boolean,
    canSplit: Boolean,
    submit: (StudyCardInput, StudyCardDropTarget?) -> Unit,
) {
    val viewport = paper.viewport
    val reader = LocalStudyReader.current
    val scope = rememberCoroutineScope()
    val latestScreen by rememberUpdatedState(screen)
    val latestSubmit by rememberUpdatedState(submit)
    var controlsHeight by remember { mutableIntStateOf(0) }
    val session =
        remember(file, paper, state, scope) {
            PaperSelectionSession(file, paper, state, scope, { latestScreen }, { latestSubmit })
        }
    PaperRecognitionEffects(file, state, document.pages)
    PaperReadingPositionSaveEffect(screen.scene?.workspace, paper.target.path, viewport, positions)
    val canSubmitSelection = isSelectionReadyToSubmit(state, screen)
    val selectedParentTitle = resolveSelectedParentTitle(screen)
    val navigateToPage: (Int) -> Unit = { number ->
        state.changeTool(PaperTool.BROWSE)
        scope.launch { viewport.list.scrollToItem((number - 1).coerceIn(0, document.pages - 1)) }
    }
    val topActions =
        PaperTopActions(
            selectedParentTitle = selectedParentTitle,
            canAddSelection = canSubmitSelection,
            split = split,
            canSplit = canSplit,
            totalPages = document.pages,
            onAddSelection = { session.commit(null) },
            onOpenJumpDialog = { state.jumpDialogOpen = true },
            onToggleSplit = { reader.fullPaper = !reader.fullPaper },
            onSearchSubmit = {
                state.search.runSearch(file, viewport.page, document.pages, scope, navigateToPage)
            },
            onSearchStep = { fwd ->
                state.search.step(file, viewport.page, document.pages, fwd, scope, navigateToPage)
            },
        )
    val viewportCallbacks =
        session.viewportCallbacks(
            reader = reader,
            split = split,
            canSubmitSelection = canSubmitSelection,
            attachHint = state.attachToSelectedNode && selectedParentTitle != null,
        )
    Box(Modifier.fillMaxSize()) {
        PaperViewport(file, document, paper, state, viewport, controlsHeight, viewportCallbacks)
        PaperTopOverlay(state, state.search, topActions, Modifier.align(Alignment.TopEnd))
        PaperReaderControls(
            paper,
            state,
            viewport.page,
            document.pages,
            Modifier.align(Alignment.BottomCenter).onSizeChanged { controlsHeight = it.height },
            navigate = navigateToPage,
        ) {
            PaperReaderNotice(paper, state)
        }
    }
}

@Composable
private fun PaperReadingPositionSaveEffect(
    workspace: String?,
    path: String,
    viewport: PaperViewportState,
    positions: PaperReadingPositions,
) {
    LaunchedEffect(workspace, path, viewport) {
        if (workspace.isNullOrBlank()) return@LaunchedEffect
        snapshotFlow { viewport.page to viewport.list.isScrollInProgress }
            .distinctUntilChanged()
            .collectLatest { (page, scrolling) ->
                if (!scrolling && page > 0) {
                    delay(RESUME_SAVE_DEBOUNCE_MS)
                    runCatching { positions.save(workspace, path, page) }
                }
            }
    }
}

internal fun isSelectionReadyToSubmit(state: PaperReaderState, screen: WorkspaceScreen): Boolean {
    val activeRegion = state.selection?.area?.region()
    return when {
        state.recognizing || state.submitting || !state.canSubmit(screen) -> false
        state.textRange != null -> state.textRange?.text?.isNotBlank() == true
        activeRegion == null -> false
        else ->
            (state.tool == PaperTool.IMAGE || state.text.isNotBlank()) &&
                activeRegion.right > activeRegion.left
    }
}

private fun resolveSelectedParentTitle(screen: WorkspaceScreen): String? =
    screen.scene?.let { scene ->
        screen.selectedNode?.let { id ->
            scene.nodes
                .find { it.id == id }
                ?.let { node ->
                    scene.modules[node.module]?.title?.ifBlank { "未命名节点" } ?: "当前节点"
                }
        }
    }

@Composable
private fun PaperReaderNotice(paper: PaperLocation, state: PaperReaderState) {
    val report =
        state.error
            ?: "正在识别选区…".takeIf { state.recognizing }
            ?: "正在识别全文 · ${state.search.indexedPages} 页".takeIf { state.search.indexing }
            ?: "这条摘录未保存页内位置"
                .takeIf {
                    state.showCitation && paper.excerpt && paper.target.region == null
                }
    report?.let {
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color =
                if (state.error != null) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurface,
        )
    }
}

internal suspend fun paperExcerpt(
    file: File,
    paper: PaperLocation,
    selected: PaperDraftSelection,
    imageMode: Boolean,
    text: String,
): StudyCardInput.Excerpt {
    val region = requireNotNull(selected.area.region())
    val bitmap = if (imageMode) renderPaperPage(file, selected.page).bitmap else null
    try {
        return StudyCardInput.Excerpt(
            paper.name,
            paper.target.copy(page = selected.page, region = null),
            if (imageMode) "" else text,
            bitmap?.let { cropPaperPage(it, selected.area) },
            region,
            bitmap?.let {
                (region.right - region.left).toDouble() * it.width /
                    ((region.bottom - region.top).toDouble() * it.height)
            },
        )
    } finally {
        bitmap?.recycle()
    }
}

internal suspend fun paperOperation(onError: (String) -> Unit, action: suspend () -> Unit) {
    try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: IOException) {
        onError(failure.localizedMessage ?: "无法读取 PDF")
    } catch (failure: SecurityException) {
        onError(failure.localizedMessage ?: "PDF 受保护或授权失效")
    } catch (failure: IllegalArgumentException) {
        onError(failure.localizedMessage ?: "PDF 格式无效")
    } catch (failure: IllegalStateException) {
        onError(failure.localizedMessage ?: "无法处理 PDF")
    }
}

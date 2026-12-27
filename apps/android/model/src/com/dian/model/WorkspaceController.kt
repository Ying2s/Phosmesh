package com.dian.model

import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class WorkspaceScreen(
    val interaction: CanvasInteraction = CanvasInteraction(),
    val pendingPoints: List<PendingPoint> = emptyList(),
    val creatingPoint: PendingPoint? = null,
    val creationFailure: String? = null,
    val selectedNode: String? = null,
    val activeTool: CanvasTool? = null,
    val attached: Boolean = false,
    val treeUri: String? = null,
    val reauthorizationNeeded: Boolean = false,
    val backupOpen: Boolean = false,
    val backupPreflight: BackupPreflight? = null,
    val backupResult: BackupResult? = null,
    val orphanReview: OrphanAssetReview? = null,
    val orphanCleanupReceipt: OrphanCleanupReceipt? = null,
    val cloudOpen: Boolean = false,
    val searchOpen: Boolean = false,
    val search: TagSearchPage? = null,
    val tagFilter: TagFilter = TagFilter(),
    val locatedParagraph: String? = null,
    val searchReturn: SearchReturnState? = null,
    val searchFocusTarget: Pair<Long, String>? = null,
    val searchRestoreScroll: Int? = null,
    val searchRestoreAnchor: SearchRestoreAnchor? = null,
    val reconciliationBlocked: Boolean = false,
    val scene: Scene? = null,
    val editor: Editor? = null,
    val draft: Editor? = null,
    val draftCandidates: List<RecoverableDraft> = emptyList(),
    val draftPreview: DraftPreview? = null,
    val draftRecoveryOpen: Boolean = false,
    val draftStorageChecked: Boolean = false,
    val draftSaving: Boolean = false,
    val draftSaved: Boolean = false,
    val draftError: WorkspaceFailure? = null,
    val occurrence: String? = null,
    val editorPresentation: EditorPresentation = EditorPresentation.FULL_SCREEN,
    val quickOccurrenceEdits: QuickOccurrenceEdits? = null,
    val quickDocumentRefreshPending: Boolean = false,
    val review: ConflictReview? = null,
    val recycleReview: RecycleReview? = null,
    val recyclePending: Boolean = false,
    val trash: TrashListing? = null,
    val canvasDeletion: CanvasDeletionReview? = null,
    val recycleAction: RecycleActionPreview? = null,
    val busy: Boolean = false,
    val error: WorkspaceFailure? = null,
    val notice: String? = null,
    val layoutStatus: LayoutStatus? = null,
    val timelineFocus: TimelineFocusState? = null,
    val diaryChoice: DiaryTarget? = null,
    internal val previousCanvasId: String? = null,
    internal val viewingKeys: Set<String> = emptySet(),
) {
    val viewing: Boolean
        get() = scene?.viewKey?.let { it in viewingKeys } == true

    val documentDirty: Boolean
        get() = editor != draft

    val dirty: Boolean
        get() = documentDirty || (editor != null && quickOccurrenceEdits != null)

    val editorSaveAvailable: Boolean
        get() = dirty || quickDocumentRefreshPending

    val recycleOverlay: Boolean
        get() =
            canvasDeletion != null ||
                recycleReview != null ||
                recycleAction != null ||
                trash != null ||
                recyclePending
}

/** One immutable screen state. Actions retain their original Rust admission token. */
class WorkspaceController(
    internal val repository: WorkspaceRepository,
    private val scope: CoroutineScope,
    physicsDispatcher: CoroutineDispatcher = Dispatchers.Default,
    internal val todayProvider: () -> LocalDate = { LocalDate.now() },
) {
    internal val mutable = MutableStateFlow(WorkspaceScreen())
    val state = mutable.asStateFlow()
    internal val actions = Mutex()
    internal val creation = CanvasCreation(this)
    internal val layout = WorkspaceLayout(this, scope, physicsDispatcher)
    internal val observation = WorkspaceObservation(this, scope)
    internal val drafts = WorkspaceDrafts(this, scope)
    internal var recycleNavigation: RecycleNavigationContext? = null
    internal var committedRecycleReview: String? = null
    internal var focusRequestSeq = 0L
    internal val diarySelections = mutableMapOf<DiaryTarget, String>()
    internal var searchFocusSeq = 0L

    internal suspend fun request(
        command: WorkspaceCommand,
        token: String? = mutable.value.scene?.token,
    ): WorkspaceReply {
        mutable.value.checkViewAccess(command)
        return repository.execute(newIdentity(), token, command)
    }

    fun visible(value: Boolean) {
        layout.visible(value)
    }

    fun foreground(value: Boolean) {
        if (!value) cancelCanvasAction()
        observation.foreground(value)
    }

    /** A visible Activity can resume without a stop/start cycle. Reconcile missed notifications. */
    fun resumeObservation() {
        observation.restart()
    }

    fun dismissMessage() {
        mutable.update { it.copy(error = null, notice = null) }
    }

    fun draft(title: String, color: String, body: String) {
        if (mutable.value.quickDocumentRefreshPending && !mutable.value.busy) return
        mutable.update {
            it.copy(draft = it.draft?.copy(title = title, color = color, body = body))
        }
        drafts.changed()
    }

    internal fun work(block: suspend () -> Unit) {
        layout.stop()
        scope.launch {
            if (observation.scanning) mutable.update { it.copy(busy = true) }
            actions.withLock {
                layout.stop()
                mutable.update { it.copy(busy = true, error = null, notice = null) }
                try {
                    block()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: WorkspaceFailure) {
                    mutable.update { it.copy(error = failure) }
                } finally {
                    mutable.update { it.copy(busy = false) }
                }
            }
        }
    }

    internal suspend fun load(canvas: String?, rebind: Boolean = false) {
        val scene =
            fetchScene(
                if (rebind) WorkspaceCommand.RebindDocuments(canvas)
                else WorkspaceCommand.Load(canvas)
            )
        if (applyLoadedScene(scene)) refreshTagSearch()
    }

    internal suspend fun committed(reply: WorkspaceReply): Boolean =
        when (reply) {
            is WorkspaceReply.Committed -> true
            is WorkspaceReply.PendingConflict -> {
                val review =
                    request(
                        when (reply.target) {
                            "graph" -> WorkspaceCommand.ReviewGraph
                            "document" -> WorkspaceCommand.ReviewDocument
                            "recycle" -> WorkspaceCommand.ReviewRecycle
                            else -> throw WorkspaceFailure(FailureKind.PROTOCOL, "未知待处理事务类型")
                        }
                    )
                acceptReview(review)
                false
            }
            is WorkspaceReply.Reviewed -> {
                acceptReview(reply)
                false
            }
            is WorkspaceReply.RecycleReviewed -> {
                acceptReview(reply)
                false
            }
            else -> throw WorkspaceFailure(FailureKind.PROTOCOL, "保存没有返回事务回执")
        }

    internal fun acceptReview(reply: WorkspaceReply) {
        if (reply is WorkspaceReply.RecycleReviewed) {
            committedRecycleReview = null
            mutable.update {
                it.copy(recycleReview = reply.review, review = null, recyclePending = true)
            }
            return
        }
        val review =
            (reply as? WorkspaceReply.Reviewed)?.review
                ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "没有返回冲突预览")
        mutable.update { it.copy(review = review, recycleReview = null) }
    }

    fun close() {
        drafts.cancel()
        observation.close()
        layout.stop()
        repository.close()
    }
}

internal data class RecycleNavigationContext(
    val workspace: String,
    val canvas: String?,
    val breadcrumbs: List<String>,
    val activeTool: CanvasTool?,
)

internal fun newIdentity(): String = UUID.randomUUID().toString()

internal const val HISTORY_INVALIDATED_NOTICE = "检测到外部或颜色变更，受影响的旧画布历史已停用"

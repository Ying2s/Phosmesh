package com.dian.model

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

internal class WorkspaceDrafts(
    private val controller: WorkspaceController,
    private val scope: CoroutineScope,
) {
    private val repository = controller.repository as? WorkspaceDraftRepository
    private var pending: Job? = null
    private var revision = 0L

    init {
        if (repository != null) controller.work { refresh() }
    }

    suspend fun refresh() {
        val resource = repository ?: return
        val candidates = resource.draftCandidates()
        controller.mutable.update {
            it.copy(draftCandidates = candidates, draftStorageChecked = true)
        }
    }

    fun changed() {
        val resource = repository ?: return
        pending?.cancel()
        revision += 1
        val expected = revision
        val edit = controller.mutable.value.editor?.token ?: return
        controller.mutable.update {
            it.copy(draftSaving = true, draftSaved = false, draftError = null)
        }
        pending = scope.launch {
            delay(CHECKPOINT_DELAY)
            controller.actions.withLock {
                val state = controller.mutable.value
                if (revision != expected || state.editor?.token != edit) return@withLock
                try {
                    if (state.documentDirty)
                        resource.persistDraft(newIdentity(), requireNotNull(state.draft))
                    else resource.clearDraft()
                    if (revision == expected)
                        controller.mutable.update {
                            it.copy(
                                draftSaving = false,
                                draftSaved = state.documentDirty,
                                draftError = null,
                            )
                        }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: WorkspaceFailure) {
                    if (revision == expected)
                        controller.mutable.update {
                            it.copy(draftSaving = false, draftSaved = false, draftError = failure)
                        }
                    try {
                        refresh()
                    } catch (inventoryFailure: WorkspaceFailure) {
                        controller.mutable.update {
                            it.copy(draftStorageChecked = false, draftError = inventoryFailure)
                        }
                    }
                }
            }
        }
    }

    suspend fun clear() {
        cancel()
        repository?.clearDraft()
        controller.mutable.update {
            it.copy(draftSaving = false, draftSaved = false, draftError = null)
        }
        refresh()
    }

    fun requireEditable() {
        if (repository == null) return
        val state = controller.mutable.value
        if (!state.draftStorageChecked)
            throw WorkspaceFailure(FailureKind.STORAGE, "恢复草稿尚未核验，请重新检查")
        if (state.draftCandidates.any { it.workspace == state.scene?.workspace }) {
            throw WorkspaceFailure(FailureKind.INPUT, "请先恢复或明确放弃这个工作区的旧草稿")
        }
    }

    fun cancel() {
        pending?.cancel()
        revision += 1
    }

    private companion object {
        const val CHECKPOINT_DELAY = 180L
    }
}

fun WorkspaceController.refreshDrafts() = work { drafts.refresh() }

fun WorkspaceController.retryDraftSave() {
    drafts.changed()
}

fun WorkspaceController.openDraftRecovery() {
    mutable.update { it.copy(draftRecoveryOpen = true) }
}

fun WorkspaceController.closeDraftRecovery() {
    mutable.update { it.copy(draftRecoveryOpen = false, draftPreview = null) }
}

fun WorkspaceController.previewDraft(candidate: RecoverableDraft.Ready) = work {
    val resource =
        repository as? WorkspaceDraftRepository
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "资源适配不支持恢复草稿")
    val preview = resource.previewDraft(candidate)
    mutable.update { it.copy(draftPreview = preview, draftRecoveryOpen = true) }
}

fun WorkspaceController.closeDraftPreview() {
    mutable.update { it.copy(draftPreview = null) }
}

fun WorkspaceController.restoreDraft(
    preview: DraftPreview,
    preferredCanvas: String? = null,
    preferredOccurrence: String? = null,
) = work {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或明确放弃当前编辑")
    val resource =
        repository as? WorkspaceDraftRepository
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "资源适配不支持恢复草稿")
    val previousCanvas =
        mutable.value.scene?.takeIf { it.workspace == preview.candidate.workspace }?.canvas
    drafts.cancel()
    if (repository is ConstrainedWorkspaceRepository) {
        bindConstrainedWorkspace(preview.candidate.treeUri, preview.candidate.workspace)
    } else {
        bindWorkspace(preview.candidate.treeUri, false)
    }
    val mounted =
        mutable.value.scene ?: throw WorkspaceFailure(FailureKind.PENDING, "请先处理工作区待恢复操作，草稿已保留")
    val targetCanvas =
        resolveDraftReturnCanvas(mounted, preview.module, preferredCanvas, previousCanvas)
    if (targetCanvas != null && mutable.value.scene?.canvas != targetCanvas) {
        load(targetCanvas)
    }
    val restored = resource.restoreDraft(preview.candidate)
    val activeNodes = mutable.value.scene?.nodes.orEmpty()
    val matchedOccurrence =
        activeNodes
            .firstOrNull {
                it.id == preferredOccurrence && it.module == restored.editor.module
            }
            ?.id ?: activeNodes.singleOrNull { it.module == restored.editor.module }?.id
    mutable.update {
        it.copy(
            editor = restored.editor,
            draft = restored.local,
            occurrence = matchedOccurrence,
            selectedNode = matchedOccurrence,
            editorPresentation = EditorPresentation.FULL_SCREEN,
            locatedParagraph = null,
            timelineFocus = null,
            draftPreview = null,
            draftRecoveryOpen = false,
            draftSaving = false,
            draftSaved = true,
            draftError = null,
            notice = "未保存编辑已恢复，仍使用原编辑基线",
        )
    }
    drafts.refresh()
}

private suspend fun WorkspaceController.resolveDraftReturnCanvas(
    scene: Scene,
    moduleId: String,
    preferredCanvas: String?,
    previousCanvas: String?,
): String? {
    val validIds = scene.canvases.mapTo(HashSet()) { it.id }
    val direct = listOfNotNull(preferredCanvas, previousCanvas).firstOrNull { it in validIds }
    val resolved =
        when {
            direct != null -> direct
            moduleId in scene.unreferenced || scene.canvases.isEmpty() -> null
            else -> scanCanvasesForModule(scene.canvases, moduleId)
        }
    return resolved
}

private suspend fun WorkspaceController.scanCanvasesForModule(
    canvases: List<CanvasInfo>,
    moduleId: String,
): String? {
    var matched: String? = null
    for (canvas in canvases) {
        val loaded = fetchScene(WorkspaceCommand.Load(canvas.id))
        if (loaded.nodes.any { it.module == moduleId }) {
            applyLoadedScene(loaded)
            matched = canvas.id
            break
        }
    }
    if (matched == null) {
        // Keep Kotlin's displayed scene token synchronized with Rust after scanning canvases.
        load(null)
    }
    return matched
}

fun WorkspaceController.discardDraft(candidate: RecoverableDraft) = work {
    val resource =
        repository as? WorkspaceDraftRepository
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "资源适配不支持恢复草稿")
    resource.discardDraft(candidate)
    mutable.update { it.copy(draftPreview = null, notice = "所选草稿已放弃，笔记文件保持原样") }
    drafts.refresh()
}

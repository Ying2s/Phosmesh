package com.dian.model

enum class DraftCopy {
    SAVED,
    INTERRUPTED,
}

sealed interface RecoverableDraft {
    val workspace: String
    val copy: DraftCopy
    val guard: String

    data class Ready(
        override val workspace: String,
        override val copy: DraftCopy,
        override val guard: String,
        val treeUri: String,
    ) : RecoverableDraft

    data class Damaged(
        override val workspace: String,
        override val copy: DraftCopy,
        override val guard: String,
        val problem: String,
    ) : RecoverableDraft
}

data class DraftPreview(
    val candidate: RecoverableDraft.Ready,
    val module: String,
    val target: String,
    val title: String,
    val color: String,
    val body: String,
    val otherCopies: Int,
)

data class RecoveredDraft(val editor: Editor, val local: Editor)

/** Opaque Rust evidence and platform resources; the model never parses draft records. */
interface WorkspaceDraftRepository {
    suspend fun draftCandidates(): List<RecoverableDraft>

    suspend fun previewDraft(candidate: RecoverableDraft.Ready): DraftPreview

    suspend fun restoreDraft(candidate: RecoverableDraft.Ready): RecoveredDraft

    suspend fun persistDraft(operation: String, draft: Editor)

    suspend fun clearDraft()

    suspend fun discardDraft(candidate: RecoverableDraft)
}

package com.dian.model

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update

private fun WorkspaceController.mediaRepository(): WorkspaceMediaRepository =
    repository as? WorkspaceMediaRepository
        ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "当前资源执行器不支持受控媒体操作")

private suspend fun WorkspaceController.collectDraftsForMediaAudit(): Pair<List<String>, Boolean> =
    (repository as? WorkspaceMediaRepository)?.collectWorkspaceDrafts()
        ?: (emptyList<String>() to false)

fun WorkspaceController.publishMedia(
    request: MediaUploadRequest,
    onInserted: (String) -> Unit,
    onFinished: () -> Unit = {},
) = work {
    try {
        val activeDraft =
            mutable.value.draft ?: throw WorkspaceFailure(FailureKind.INPUT, "没有打开的编辑会话")
        if (activeDraft.token != request.editToken) {
            throw WorkspaceFailure(FailureKind.STALE_SESSION, "编辑会话已变化，媒体未插入")
        }
        val published = mediaRepository().publishMedia(newIdentity(), request)
        val notice =
            when (request.kind) {
                MediaKind.AUDIO -> "语音已写入受控目录并插入正文"
                else -> "图片已写入受控目录并插入正文"
            }
        onInserted(published.markdown)
        mutable.update { it.copy(notice = notice) }
    } finally {
        onFinished()
    }
}

fun WorkspaceController.publishVideoLink(
    editToken: String,
    payload: VideoLinkPayload,
    onInserted: (String) -> Unit,
) = work {
    val activeDraft = mutable.value.draft ?: throw WorkspaceFailure(FailureKind.INPUT, "没有打开的编辑会话")
    if (activeDraft.token != editToken) {
        throw WorkspaceFailure(FailureKind.STALE_SESSION, "编辑会话已变化，视频链接未插入")
    }
    val published = mediaRepository().publishVideoLink(newIdentity(), editToken, payload)
    onInserted(published.markdown)
    mutable.update { it.copy(notice = "已添加外部视频引用，原视频文件保留在系统相册或文稿中") }
}

fun WorkspaceController.rebindVideoLink(assetPath: String, payload: VideoLinkPayload) = work {
    mediaRepository().rebindVideoLink(newIdentity(), assetPath, payload)
    mutable.update { it.copy(notice = "视频引用已更新为新文件") }
}

fun WorkspaceController.reviewOrphanAssets() = work {
    if (!mutable.value.attached) throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或明确放弃草稿，再审查闲置媒体")
    val (drafts, unverified) = collectDraftsForMediaAudit()
    val reply =
        request(WorkspaceCommand.ReviewOrphans(drafts, unverified), token = null)
            as? WorkspaceReply.OrphanReviewed
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "未返回媒体清理审查结果")
    mutable.update {
        it.copy(
            orphanReview = reply.review,
            orphanCleanupReceipt = null,
            notice =
                if (reply.review.blockedReason == null && reply.review.candidates.isEmpty()) {
                    "当前工作区没有闲置媒体文件"
                } else {
                    null
                },
        )
    }
}

fun WorkspaceController.commitOrphanCleanup(selected: List<String>) = work {
    val review =
        mutable.value.orphanReview ?: throw WorkspaceFailure(FailureKind.INPUT, "没有待确认的媒体清理审查")
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或明确放弃草稿，再执行媒体清理")
    val (drafts, unverified) = collectDraftsForMediaAudit()
    val reply =
        request(
            WorkspaceCommand.CommitOrphanCleanup(review.token, selected, drafts, unverified),
            token = null,
        )
            as? WorkspaceReply.OrphanCleaned
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "未返回媒体清理回执")
    mutable.update {
        it.copy(
            orphanReview = null,
            orphanCleanupReceipt = reply.receipt,
            notice =
                "已安全删除 ${reply.receipt.deleted.size} 个闲置媒体，释放 ${formatSizeMb(reply.receipt.freedBytes)}",
        )
    }
}

suspend fun WorkspaceController.readVideoDescriptor(assetPath: String): Result<VideoDescriptor> =
    runCatching {
        mediaRepository().readVideoDescriptor(assetPath)
    }
    .onFailure { if (it is CancellationException) throw it }

fun WorkspaceController.closeOrphanReview() {
    mutable.update { it.copy(orphanReview = null, orphanCleanupReceipt = null) }
}

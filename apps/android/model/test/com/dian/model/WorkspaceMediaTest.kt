package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceMediaTest {
    private class MediaFakeRepo :
        WorkspaceRepository, WorkspaceMediaRepository, WorkspaceBackupRepository {
        var attached: String? = null
        var lastUpload: MediaUploadRequest? = null
        var lastVideoPublish: VideoLinkPayload? = null
        var lastVideoRebind: Pair<String, VideoLinkPayload>? = null
        var draftsForAudit: Pair<List<String>, Boolean> = emptyList<String>() to false
        var reviewToReturn =
            OrphanAssetReview(
                token = "rev-1",
                candidates =
                    listOf(
                        OrphanAssetCandidate(
                            path = "assets/images/orphan.webp",
                            kind = MediaKind.IMAGE,
                            bytes = 256L,
                            sha256 = "a".repeat(64),
                        )
                    ),
                totalBytes = 256L,
                deletionSupported = true,
                blockedReason = null,
                truncated = false,
            )
        var cleanupReceipt =
            OrphanCleanupReceipt(
                deleted = listOf("assets/images/orphan.webp"),
                skipped = emptyList(),
                freedBytes = 256L,
            )
        var preflight =
            BackupPreflight(
                workspace = "ws-1",
                entries = 5,
                sourceBytes = 4096L,
                limitBytes = 67_108_864L,
                managedAssetCount = 2,
                managedAssetBytes = 2048L,
                externalVideoCount = 1,
                overLimitReason = null,
            )
        val scene =
            Scene(
                token = "view-1",
                workspace = "ws-1",
                graphPresent = true,
                canvases = listOf(CanvasInfo("c-1", "Main", Narrative.MINDMAP, null)),
                modules = mapOf("m-1" to ModuleInfo("m-1", "Note", "#123456")),
                canvas = "c-1",
                breadcrumbs = listOf("c-1"),
                nodes = emptyList(),
                parents = emptyList(),
                relations = emptyList(),
                timechain = emptyList(),
                missingModules = emptySet(),
                unreferenced = emptySet(),
            )

        override suspend fun attach(treeUri: String, create: Boolean) {
            attached = treeUri
        }

        override fun close() = Unit

        override suspend fun execute(
            operation: String,
            view: String?,
            command: WorkspaceCommand,
        ): WorkspaceReply =
            when (command) {
                WorkspaceCommand.Recover -> WorkspaceReply.NoPending
                is WorkspaceCommand.Load -> WorkspaceReply.Loaded(scene)
                is WorkspaceCommand.BeginEdit ->
                    WorkspaceReply.Editing(
                        Editor(
                            token = "edit-1",
                            module = "m-1",
                            title = "Note",
                            color = "#123456",
                            body = "Body line",
                            targetPath = "sub/note.md",
                        )
                    )
                is WorkspaceCommand.ReviewOrphans -> WorkspaceReply.OrphanReviewed(reviewToReturn)
                is WorkspaceCommand.CommitOrphanCleanup -> {
                    if (!reviewToReturn.deletionSupported || reviewToReturn.blockedReason != null) {
                        throw WorkspaceFailure(FailureKind.PROTOCOL, "deletion blocked")
                    }
                    WorkspaceReply.OrphanCleaned(cleanupReceipt)
                }
                else -> error("unexpected command: $command")
            }

        override suspend fun publishMedia(
            operation: String,
            request: MediaUploadRequest,
        ): PublishedMediaResult {
            lastUpload = request
            return PublishedMediaResult(
                assetPath = "assets/images/new.webp",
                kind = request.kind,
                relativeTarget = "../assets/images/new.webp",
                markdown = "![${request.label}](../assets/images/new.webp)",
                bytes = request.bytes.size.toLong(),
                sha256 = "b".repeat(64),
            )
        }

        override suspend fun publishVideoLink(
            operation: String,
            editToken: String,
            payload: VideoLinkPayload,
        ): PublishedVideoResult {
            lastVideoPublish = payload
            val desc =
                VideoDescriptor(
                    schema = 1,
                    uri = payload.uri,
                    displayName = payload.displayName,
                    mimeType = payload.mimeType,
                    durationMs = payload.durationMs,
                    poster = "assets/video-posters/p.webp",
                )
            return PublishedVideoResult(
                assetPath = "assets/videos/v.video.json",
                posterPath = desc.poster,
                relativeTarget = "../assets/videos/v.video.json",
                markdown = "[🎬 ${payload.displayName}](../assets/videos/v.video.json)",
                descriptor = desc,
            )
        }

        override suspend fun rebindVideoLink(
            operation: String,
            assetPath: String,
            payload: VideoLinkPayload,
        ): VideoDescriptor {
            lastVideoRebind = assetPath to payload
            return VideoDescriptor(
                schema = 1,
                uri = payload.uri,
                displayName = payload.displayName,
                mimeType = payload.mimeType,
                durationMs = payload.durationMs,
                poster = "assets/video-posters/p.webp",
            )
        }

        override suspend fun readVideoDescriptor(assetPath: String): VideoDescriptor =
            VideoDescriptor(1, "content://v/1", "v.mp4", "video/mp4", 1000L, null)

        override suspend fun collectWorkspaceDrafts(): Pair<List<String>, Boolean> = draftsForAudit

        override suspend fun inspectBackup(): BackupPreflight = preflight

        override suspend fun exportBackup(destination: String): WorkspaceBackupReceipt =
            WorkspaceBackupReceipt("ws-1", 5, 4096L, 8192L, "c".repeat(64))

        override suspend fun restoreBackup(
            archive: String,
            parent: String,
            folder: String,
        ): BackupResult = error("unused")
    }

    @Test
    fun quickBodyCodecInsertsMediaCleanlyInFullAndMarkedModes() {
        val full =
            QuickBodyCodec.insertMediaMarkdown(
                    body = "Hello",
                    quickBody = QuickBodyEditability.FullBody,
                    cursorIndex = 5,
                    markdown = "![img](assets/images/1.webp)",
                )
                .getOrThrow()
        assertEquals("Hello\n![img](assets/images/1.webp)", full)

        val plan =
            QuickBodyEditability.MarkedSegments(
                segments =
                    listOf(
                        QuickBodySegment("b1", "<!-- dian:block:b1 -->\n", "First"),
                        QuickBodySegment("b2", "\n\n<!-- dian:block:b2 -->\n", "Second"),
                    ),
                suffix = "\n",
            )
        val marked = "<!-- dian:block:b1 -->\nFirst\n\n<!-- dian:block:b2 -->\nSecond\n"
        val updated =
            QuickBodyCodec.insertMediaMarkdown(
                    body = marked,
                    quickBody = plan,
                    cursorIndex = 0,
                    markdown = "[🎙 00:05](assets/audio/2.m4a)",
                )
                .getOrThrow()
        assertTrue(updated.contains("<!-- dian:block:b1 -->"))
        assertTrue(updated.contains("<!-- dian:block:b2 -->"))
        assertTrue(updated.endsWith("[🎙 00:05](assets/audio/2.m4a)\n"))

        val unsupported =
            QuickBodyCodec.insertMediaMarkdown(
                body = marked,
                quickBody = QuickBodyEditability.Unsupported("表格区块"),
                cursorIndex = 0,
                markdown = "![x](y)",
            )
        assertTrue(unsupported.isFailure)
    }

    @Test
    fun publishMediaVideoAndRebindEnforceSessionTokenAndUpdateNotices() = runTest {
        val repo = MediaFakeRepo()
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.attach("content://dian/ws", false)
        advanceUntilIdle()
        controller.edit("m-1", null)
        advanceUntilIdle()

        var inserted = ""
        var finishedCalls = 0
        controller.publishMedia(
            MediaUploadRequest(
                editToken = "stale-token",
                kind = MediaKind.IMAGE,
                extension = "webp",
                label = "图片",
                bytes = byteArrayOf(1, 2),
            ),
            onInserted = { inserted = it },
            onFinished = { finishedCalls += 1 },
        )
        advanceUntilIdle()
        assertEquals(FailureKind.STALE_SESSION, controller.state.value.error?.kind)
        assertEquals(1, finishedCalls)
        assertNull(repo.lastUpload)

        controller.publishMedia(
            MediaUploadRequest(
                editToken = "edit-1",
                kind = MediaKind.IMAGE,
                extension = "webp",
                label = "图片",
                bytes = byteArrayOf(1, 2),
            ),
            onInserted = { inserted = it },
            onFinished = { finishedCalls += 1 },
        )
        advanceUntilIdle()
        assertEquals("![图片](../assets/images/new.webp)", inserted)
        assertEquals(2, finishedCalls)
        assertNotNull(repo.lastUpload)
        controller.close()
    }

    @Test
    fun publishVideoAndRebindEnforceSessionTokenAndUpdateNotices() = runTest {
        val repo = MediaFakeRepo()
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.attach("content://dian/ws", false)
        advanceUntilIdle()
        controller.edit("m-1", null)
        advanceUntilIdle()

        var videoMd = ""
        controller.publishVideoLink(
            editToken = "stale-token",
            payload =
                VideoLinkPayload(
                    uri = "content://media/video/10",
                    displayName = "clip.mp4",
                    mimeType = "video/mp4",
                    durationMs = 4000L,
                ),
        ) {
            videoMd = it
        }
        advanceUntilIdle()
        assertEquals(FailureKind.STALE_SESSION, controller.state.value.error?.kind)
        assertNull(repo.lastVideoPublish)

        controller.publishVideoLink(
            editToken = "edit-1",
            payload =
                VideoLinkPayload(
                    uri = "content://media/video/10",
                    displayName = "clip.mp4",
                    mimeType = "video/mp4",
                    durationMs = 4000L,
                    posterExtension = "webp",
                    posterBytes = byteArrayOf(3, 4),
                ),
        ) {
            videoMd = it
        }
        advanceUntilIdle()
        assertTrue(videoMd.contains("v.video.json"))
        assertNotNull(repo.lastVideoPublish)

        controller.rebindVideoLink(
            "assets/videos/v.video.json",
            VideoLinkPayload("content://media/video/99", "new.mp4", "video/mp4", 5000L),
        )
        advanceUntilIdle()
        assertEquals("assets/videos/v.video.json", repo.lastVideoRebind?.first)
        controller.close()
    }

    @Test
    fun orphanAuditAndBackupPreflightExposeBlockedAndReadOnlyStatesClearly() = runTest {
        val repo = MediaFakeRepo()
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.attach("content://dian/ws", false)
        advanceUntilIdle()

        // Guarded cleanup succeeds after confirmation.
        controller.reviewOrphanAssets()
        advanceUntilIdle()
        val review = assertNotNull(controller.state.value.orphanReview)
        assertTrue(review.deletionSupported)
        controller.commitOrphanCleanup(listOf("assets/images/orphan.webp"))
        advanceUntilIdle()
        assertNull(controller.state.value.orphanReview)
        assertEquals(256L, controller.state.value.orphanCleanupReceipt?.freedBytes)
        assertEquals(
            "已安全删除 1 个闲置媒体，释放 < 0.01 MB",
            controller.state.value.notice,
        )

        // Read-only provider refuses commit cleanly.
        repo.reviewToReturn = repo.reviewToReturn.copy(deletionSupported = false)
        controller.reviewOrphanAssets()
        advanceUntilIdle()
        assertFalse(controller.state.value.orphanReview!!.deletionSupported)
        controller.commitOrphanCleanup(listOf("assets/images/orphan.webp"))
        advanceUntilIdle()
        assertEquals(FailureKind.PROTOCOL, controller.state.value.error?.kind)
        controller.closeOrphanReview()
        assertNull(controller.state.value.orphanReview)

        // Backup preflight shows budget & over-limit warning.
        controller.openBackup()
        advanceUntilIdle()
        assertEquals(2, controller.state.value.backupPreflight?.managedAssetCount)
        assertEquals(1, controller.state.value.backupPreflight?.externalVideoCount)
        repo.preflight = repo.preflight.copy(overLimitReason = "超出 64 MiB")
        controller.refreshBackupPreflight()
        advanceUntilIdle()
        assertEquals("超出 64 MiB", controller.state.value.backupPreflight?.overLimitReason)
        controller.closeBackup()
        assertNull(controller.state.value.backupPreflight)
        controller.close()
    }

    @Test
    fun standaloneMediaTargetParserMatchesCommonMarkAndProtectsLegacyPercent() {
        assertNull(
            parseStandaloneMediaTarget("![inline](assets/images/picture&amp;name.webp)", "note.md")
        )
        assertNull(
            parseStandaloneMediaTarget("![inline](assets/images/photo name.webp)", "note.md")
        )
        assertNull(
            parseStandaloneMediaTarget("![inline](assets/images/a.webp \"title\")", "note.md")
        )
        assertNull(
            parseStandaloneMediaTarget(
                "![inline](<assets/images/picture&amp;name.webp>)",
                "note.md",
            )
        )

        assertEquals(
            ParsedMediaTarget(MediaKind.IMAGE, "inline", "assets/images/photo name.webp", null),
            parseStandaloneMediaTarget("![inline](<assets/images/photo name.webp>)", "note.md"),
        )
        assertEquals(
            ParsedMediaTarget(
                MediaKind.IMAGE,
                "inline",
                "assets/images/my photo.webp",
                "assets/images/my%20photo.webp",
            ),
            parseStandaloneMediaTarget("![inline](assets/images/my%20photo.webp)", "note.md"),
        )
        assertEquals(
            ParsedMediaTarget(MediaKind.IMAGE, "inline", "assets/images/picture&name.webp", null),
            parseStandaloneMediaTarget("![inline](assets/images/picture&name.webp)", "note.md"),
        )
        assertEquals(
            ParsedMediaTarget(
                MediaKind.AUDIO,
                "voice",
                "assets/audio/v 1.m4a",
                "assets/audio/v%201.m4a",
            ),
            parseStandaloneMediaTarget("[voice](../assets/audio/v%201.m4a?t=1#s)", "sub/note.md"),
        )
        assertEquals(
            ParsedMediaTarget(MediaKind.VIDEO, "clip", "assets/videos/c.video.json", null),
            parseStandaloneMediaTarget("[clip](assets/videos/c.video.json)", "note.md"),
        )

        assertNull(parseStandaloneMediaTarget("![sep](assets%2Fimages%2Fx.webp)", "note.md"))
        assertNull(parseStandaloneMediaTarget("![dotdot](assets/images/%2e%2e/x.webp)", "note.md"))
        assertNull(parseStandaloneMediaTarget("![badpct](assets/images/%ZZ.webp)", "note.md"))
        assertNull(parseStandaloneMediaTarget("![trail](assets/images/bad%20)", "note.md"))
        assertNull(resolveRelativeMediaAssetPath("note.md", "assets/images/photo name.webp"))
        assertEquals(
            "assets/images/my photo.webp",
            resolveRelativeMediaAssetPath("note.md", "assets/images/my%20photo.webp"),
        )
    }

    @Test
    fun formatSizeMbUsesBinaryMegabytesWithSubThresholdLabel() {
        assertEquals("0.00 MB", formatSizeMb(0L))
        assertEquals("< 0.01 MB", formatSizeMb(1L))
        assertEquals("< 0.01 MB", formatSizeMb(10_485L))
        assertEquals("0.01 MB", formatSizeMb(10_486L))
        assertEquals("1.00 MB", formatSizeMb(1_048_576L))
        assertEquals("1.50 MB", formatSizeMb(1_572_864L))
        assertEquals("64.00 MB", formatSizeMb(67_108_864L))
    }
}

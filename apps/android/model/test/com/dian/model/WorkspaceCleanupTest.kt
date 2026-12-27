package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceCleanupTest {
    private class CleanupFakeRepo : WorkspaceRepository {
        val editors = LinkedHashMap<String, Editor>()
        val occurrencesByModule = LinkedHashMap<String, List<String>>()
        val savedBodies = ArrayList<Pair<String, String>>()
        val committedRecycles = ArrayList<String>()
        var scene =
            Scene(
                token = "v-1",
                workspace = "ws-1",
                graphPresent = true,
                canvases = listOf(CanvasInfo("c-1", "Main", Narrative.MINDMAP, null)),
                modules = emptyMap(),
                canvas = "c-1",
                breadcrumbs = listOf("c-1"),
                nodes = emptyList(),
                parents = emptyList(),
                relations = emptyList(),
                timechain = emptyList(),
                missingModules = emptySet(),
                unreferenced = emptySet(),
            )

        override suspend fun attach(treeUri: String, create: Boolean) = Unit

        override fun close() = Unit

        override suspend fun execute(
            operation: String,
            view: String?,
            command: WorkspaceCommand,
        ): WorkspaceReply =
            when (command) {
                WorkspaceCommand.Recover -> WorkspaceReply.NoPending
                is WorkspaceCommand.Load -> WorkspaceReply.Loaded(scene)
                is WorkspaceCommand.Previews -> WorkspaceReply.Previews(emptyMap())
                is WorkspaceCommand.BeginEdit -> {
                    val ed = checkNotNull(editors[command.module])
                    WorkspaceReply.Editing(ed)
                }
                is WorkspaceCommand.SaveEdit -> {
                    val mod = editors.values.first { it.token == command.edit }
                    editors[mod.module] = mod.copy(body = command.body)
                    savedBodies.add(mod.module to command.body)
                    WorkspaceReply.Committed(operation, "document", false)
                }
                is WorkspaceCommand.Recycle -> handleRecycle(operation, command.action)
                else -> error("Unexpected command $command")
            }

        private fun handleRecycle(operation: String, action: RecycleAction): WorkspaceReply =
            when (action) {
                is RecycleAction.PreviewRemoval -> {
                    val occs = occurrencesByModule[action.id].orEmpty()
                    WorkspaceReply.RecyclePrepared(
                        RecycleActionPreview(
                            token = "rec-${action.id}",
                            restoration = false,
                            impact =
                                RecycleImpact(
                                    global = action.global,
                                    target = action.id,
                                    modules = listOf(RecycleModule(action.id, "")),
                                    occurrences = occs,
                                    canvases = emptyList(),
                                    relationships = emptyList(),
                                    sharedModules = emptyList(),
                                    contentTarget = null,
                                    missingModules = emptyList(),
                                ),
                            contentPaths = emptyList(),
                        )
                    )
                }
                is RecycleAction.Commit -> {
                    committedRecycles.add(action.review)
                    WorkspaceReply.Committed(operation, "recycle", false)
                }
                else -> error("Unexpected recycle action $action")
            }
    }

    @Test
    fun removesStandaloneImageAudioVideoWhilePreservingFencedCodeAndText() {
        val body =
            listOf(
                    "第一段文字",
                    "",
                    "![照片](assets/images/a.webp)",
                    "```markdown",
                    "![示例代码](assets/images/a.webp)",
                    "```",
                    "[语音](assets/audio/v.m4a)",
                    "[视频](assets/videos/c.video.json)",
                    "结尾文字",
                )
                .joinToString("\n")
        val afterImg = removeMediaReferenceFromBody(body, "assets/images/a.webp", null)
        assertEquals(1, afterImg.removedCount)
        assertTrue("![示例代码](assets/images/a.webp)" in afterImg.updatedBody)
        assertTrue("第一段文字" in afterImg.updatedBody)
        assertTrue("结尾文字" in afterImg.updatedBody)

        val afterAudio =
            removeMediaReferenceFromBody(afterImg.updatedBody, "assets/audio/v.m4a", null)
        assertEquals(1, afterAudio.removedCount)
        assertTrue("assets/audio/v.m4a" !in afterAudio.updatedBody)

        val afterVideo =
            removeMediaReferenceFromBody(
                afterAudio.updatedBody,
                "assets/videos/c.video.json",
                null,
            )
        assertEquals(1, afterVideo.removedCount)
        assertTrue("assets/videos/c.video.json" !in afterVideo.updatedBody)
    }

    @Test
    fun failsClosedWhenNoStandaloneMediaLineMatches() {
        val body = "行内引用 ![图](assets/images/inline.webp) 保持不动"
        val res = removeMediaReferenceFromBody(body, "assets/images/inline.webp", null)
        assertEquals(0, res.removedCount)
        assertEquals(body, res.updatedBody)
    }

    @Test
    fun removeMediaReferenceSavesUpdatedBodyAndRejectsDirtyState() = runTest {
        val repo = CleanupFakeRepo()
        repo.editors["m-1"] =
            Editor(
                token = "ed-1",
                module = "m-1",
                title = "日记",
                color = "#112233",
                body = "正文\n\n![图](assets/images/a.webp)\n",
            )
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.attach("content://test/ws", false)
        advanceUntilIdle()

        var callbackRan = false
        controller.removeMediaReference("m-1", "assets/images/a.webp") { callbackRan = true }
        advanceUntilIdle()

        assertTrue(callbackRan)
        assertEquals(1, repo.savedBodies.size)
        assertEquals("正文", repo.savedBodies.first().second)

        controller.edit("m-1", null)
        advanceUntilIdle()
        controller.draft("日记", "#112233", "未保存改动")
        controller.removeMediaReference("m-1", "assets/images/a.webp")
        advanceUntilIdle()
        assertNotNull(controller.state.value.error)
        controller.close()
    }

    @Test
    fun recycleBlankUnplacedModulesSkipsNonBlankAndPlacedModules() = runTest {
        val repo = CleanupFakeRepo()
        repo.editors["blank-1"] = Editor("e1", "blank-1", "", "#111111", "")
        repo.editors["titled-2"] = Editor("e2", "titled-2", "有标题", "#111111", "")
        repo.editors["body-3"] = Editor("e3", "body-3", "", "#111111", "有内容")
        repo.editors["placed-4"] = Editor("e4", "placed-4", "", "#111111", "")
        repo.occurrencesByModule["placed-4"] = listOf("occ-4")

        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.attach("content://test/ws", false)
        advanceUntilIdle()

        controller.recycleBlankUnplacedModules(listOf("blank-1", "titled-2", "body-3", "placed-4"))
        advanceUntilIdle()

        assertEquals(listOf("rec-blank-1"), repo.committedRecycles)
        assertTrue(controller.state.value.notice.orEmpty().contains("1 个空白未放置模块"))
        controller.close()
    }
}

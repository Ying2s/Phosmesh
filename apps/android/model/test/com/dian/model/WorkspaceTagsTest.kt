package com.dian.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceTagsTest {
    private class Repository : WorkspaceRepository {
        val commands = mutableListOf<TagAction>()
        var stalePage = false
        var missingTarget = false
        var failQuery = false
        var scene =
            Scene(
                "view",
                "workspace",
                true,
                emptyList(),
                emptyMap(),
                "canvas",
                emptyList(),
                emptyList(),
                emptyList(),
                emptyList(),
                emptyList(),
                emptySet(),
                emptySet(),
            )
        val hit = TagHit("module", "paragraph", "node", "canvas", listOf("canvas"), "Text", false)
        var page =
            TagSearchPage(
                "search",
                emptyList(),
                listOf(hit),
                2,
                1,
                mapOf("node" to setOf("tag")),
                emptySet(),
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
                is WorkspaceCommand.BeginEdit ->
                    WorkspaceReply.Editing(Editor("edit", "module", "Title", "#123456", "Text"))
                is WorkspaceCommand.Tags -> tags(command.action)
                else -> error("unexpected $command")
            }

        private fun tags(action: TagAction): WorkspaceReply {
            commands.add(action)
            return when (action) {
                is TagAction.Query -> {
                    if (failQuery)
                        throw WorkspaceFailure(FailureKind.INPUT, "query budget exceeded")
                    WorkspaceReply.TagResults(page)
                }
                is TagAction.Page ->
                    WorkspaceReply.TagResults(
                        page.copy(token = if (stalePage) "other" else page.token, next = null)
                    )
                is TagAction.Locate ->
                    WorkspaceReply.Loaded(scene.copy(token = "focused", temporaryFocus = "node"))
                is TagAction.EditTarget -> {
                    if (missingTarget)
                        throw WorkspaceFailure(FailureKind.INPUT, "Target disappeared")
                    WorkspaceReply.Editing(Editor("target", "module", "Title", "#123456", "Text"))
                }
                else -> error("unexpected $action")
            }
        }
    }

    @Test
    fun refreshingASceneRebuildsSearchAndDoesNotRetainOldHighlightsOnQueryFailure() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        controller.openTagResults()
        advanceUntilIdle()
        assertEquals(setOf("tag"), controller.state.value.search?.highlights?.get("node"))
        repository.scene = repository.scene.copy(token = "changed-documents")
        repository.page =
            repository.page.copy(
                token = "fresh",
                hits = emptyList(),
                highlights = emptyMap(),
                total = 0,
                next = null,
            )
        controller.refresh()
        advanceUntilIdle()
        assertEquals("fresh", controller.state.value.search?.token)
        assertTrue(controller.state.value.search?.highlights?.isEmpty() == true)
        repository.failQuery = true
        controller.refresh()
        advanceUntilIdle()
        assertNull(controller.state.value.search)
        assertEquals(FailureKind.INPUT, controller.state.value.error?.kind)
        assertEquals("changed-documents", controller.state.value.scene?.token)
        controller.close()
    }

    @Test
    fun scopeFiltersAndPaginationRetainOneCheckedSnapshot() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        controller.openTagResults()
        advanceUntilIdle()
        controller.applyTagSearch("needle", workspace = false, union = true, toggle = "tag")
        advanceUntilIdle()
        assertEquals(
            TagAction.Query("canvas", setOf("tag"), true, "needle"),
            repository.commands.last(),
        )
        val old = controller.state.value.search
        repository.stalePage = true
        controller.moreTagResults()
        advanceUntilIdle()
        assertEquals(FailureKind.STALE_SESSION, controller.state.value.error?.kind)
        assertEquals(old, controller.state.value.search)
        repository.stalePage = false
        controller.moreTagResults()
        advanceUntilIdle()
        assertEquals(2, controller.state.value.search?.hits?.size)
        assertNull(controller.state.value.search?.next)
        controller.close()
    }

    @Test
    fun dirtyDraftBlocksQueriesAndTagEditsWithoutDiscardingText() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        controller.edit("module", "node")
        advanceUntilIdle()
        controller.draft("Title", "#123456", "Unsaved")
        controller.openTagResults()
        controller.setDocumentTag(null, "tag", true)
        controller.followModuleLink(NoteLinkTarget.Module("module", "paragraph"))
        advanceUntilIdle()
        assertTrue(repository.commands.isEmpty())
        assertEquals("Unsaved", controller.state.value.draft?.body)
        assertEquals(FailureKind.INPUT, controller.state.value.error?.kind)
        assertFalse(controller.state.value.searchOpen)
        controller.close()
    }

    @Test
    fun disappearingTargetDoesNotLeaveAnUnrelatedEditorOverTheLocatedScene() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        controller.edit("module", "old-node")
        advanceUntilIdle()
        repository.missingTarget = true
        controller.openTagHitEditor(repository.hit)
        advanceUntilIdle()
        assertEquals("node", controller.state.value.scene?.temporaryFocus)
        assertEquals(FailureKind.INPUT, controller.state.value.error?.kind)
        assertNull(controller.state.value.editor)
        assertNull(controller.state.value.occurrence)
        repository.missingTarget = false
        controller.openTagHitEditor(repository.hit.copy(missing = true))
        advanceUntilIdle()
        assertEquals(TagAction.EditTarget("module", null), repository.commands.last())
        assertEquals("paragraph", controller.state.value.locatedParagraph)
        assertEquals("node", controller.state.value.occurrence)
        controller.close()
    }

    @Test
    fun locateTagHitFocusesCanvasAndReturnRestoresOrRequeriesWhenStale() = runTest {
        val repository = Repository()
        val controller =
            WorkspaceController(repository, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        controller.openTagResults()
        advanceUntilIdle()
        controller.applyTagSearch("needle", workspace = false, union = true, toggle = "tag")
        advanceUntilIdle()
        assertTrue(controller.state.value.searchOpen)

        controller.locateTagHit(repository.hit, scrollIndex = 3)
        advanceUntilIdle()
        val afterLocate = controller.state.value
        assertFalse(afterLocate.searchOpen)
        assertNull(afterLocate.editor)
        assertEquals("node", afterLocate.selectedNode)
        assertEquals("node", afterLocate.searchFocusTarget?.second)
        assertEquals(3, afterLocate.searchReturn?.scrollIndex)
        assertFalse(repository.commands.any { it is TagAction.EditTarget })

        // Reusable token path returns cleanly without requerying when search snapshot matches.
        val queriesBeforeReuse = repository.commands.count { it is TagAction.Query }
        controller.returnToSearchResults()
        advanceUntilIdle()
        assertTrue(controller.state.value.searchOpen)
        assertEquals(3, controller.state.value.searchRestoreScroll)
        assertEquals(queriesBeforeReuse, repository.commands.count { it is TagAction.Query })

        // Stale/invalidated search snapshot requeries with original filter and informs user.
        controller.locateTagHit(repository.hit, scrollIndex = 1)
        advanceUntilIdle()
        controller.mutable.value.let {
            controller.mutable.update { screen ->
                screen.copy(
                    search =
                        screen.search?.copy(
                            token = "different-token",
                            hits = emptyList(),
                            total = 0,
                            next = null,
                        )
                )
            }
        }
        repository.page =
            repository.page.copy(token = "rebuilt", hits = emptyList(), total = 0, next = null)
        controller.returnToSearchResults()
        advanceUntilIdle()
        assertTrue(controller.state.value.searchOpen)
        assertEquals("rebuilt", controller.state.value.search?.token)
        assertEquals("检索结果已更新，原命中项已变化", controller.state.value.notice)
        controller.close()
    }

    @Test
    fun returningAfterTokenInvalidationPagesPastSameModuleUntilTargetParagraphFound() = runTest {
        val firstHit =
            TagHit("m1", "p1", "n1", "canvas", listOf("canvas"), "First paragraph", false)
        val secondHit =
            TagHit("m1", "p2", "n1", "canvas", listOf("canvas"), "Target paragraph", false)
        var pageTwoHits = listOf(secondHit)
        val repo =
            object : WorkspaceRepository {
                val commands = mutableListOf<TagAction>()
                var token = "tok-1"
                val scene =
                    Scene(
                        "view",
                        "ws",
                        true,
                        emptyList(),
                        emptyMap(),
                        "canvas",
                        emptyList(),
                        emptyList(),
                        emptyList(),
                        emptyList(),
                        emptyList(),
                        emptySet(),
                        emptySet(),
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
                        is WorkspaceCommand.Tags -> {
                            commands.add(command.action)
                            when (command.action) {
                                is TagAction.Query ->
                                    WorkspaceReply.TagResults(
                                        TagSearchPage(
                                            token = token,
                                            cloud = emptyList(),
                                            hits = listOf(firstHit),
                                            total = 1 + pageTwoHits.size,
                                            next = if (pageTwoHits.isNotEmpty()) 1 else null,
                                            highlights = emptyMap(),
                                            missingModules = emptySet(),
                                        )
                                    )
                                is TagAction.Page ->
                                    WorkspaceReply.TagResults(
                                        TagSearchPage(
                                            token = token,
                                            cloud = emptyList(),
                                            hits = pageTwoHits,
                                            total = 1 + pageTwoHits.size,
                                            next = null,
                                            highlights = emptyMap(),
                                            missingModules = emptySet(),
                                        )
                                    )
                                is TagAction.Locate ->
                                    WorkspaceReply.Loaded(
                                        scene.copy(token = "focused", temporaryFocus = "n1")
                                    )
                                else -> error("unexpected ${command.action}")
                            }
                        }
                        else -> error("unexpected $command")
                    }
            }
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.attach("tree", false)
        controller.openTagResults()
        advanceUntilIdle()
        controller.moreTagResults()
        advanceUntilIdle()
        assertEquals(2, controller.state.value.search?.hits?.size)

        // Focus target paragraph (p2) on page 2, then invalidate snapshot token.
        controller.locateTagHit(secondHit, scrollIndex = 0)
        advanceUntilIdle()
        repo.token = "tok-2"
        controller.mutable.update {
            it.copy(search = it.search?.copy(token = "stale-tok"))
        }

        controller.returnToSearchResults()
        advanceUntilIdle()
        val afterRetain = controller.state.value
        assertEquals(2, afterRetain.search?.hits?.size)
        assertTrue(afterRetain.search?.hits?.any { it.paragraph == "p2" } == true)
        assertEquals(SearchRestoreAnchor("m1", "n1", "p2"), afterRetain.searchRestoreAnchor)
        assertEquals("检索结果已按最新内容更新", afterRetain.notice)

        // When p2 disappears while p1 of same module stays on page 1, must report change!
        controller.locateTagHit(secondHit, scrollIndex = 0)
        advanceUntilIdle()
        repo.token = "tok-3"
        pageTwoHits = listOf(TagHit("m1", "p3", "n1", "canvas", listOf("canvas"), "Other", false))
        controller.mutable.update {
            it.copy(search = it.search?.copy(token = "stale-tok-2"))
        }
        controller.returnToSearchResults()
        advanceUntilIdle()
        assertEquals("检索结果已更新，原命中项已变化", controller.state.value.notice)
        controller.close()
    }
}

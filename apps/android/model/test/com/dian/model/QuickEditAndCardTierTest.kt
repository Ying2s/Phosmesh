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
class QuickEditAndCardTierTest {
    private class FakeQuickRepo(initialPlan: QuickBodyEditability = QuickBodyEditability.FullBody) :
        WorkspaceRepository {
        var plan: QuickBodyEditability = initialPlan
        var failGraph = false
        var failReload = false
        var conflictDocSave = false
        var stageDocumentConflict = false
        var onSaveEdit: (() -> Unit)? = null
        val sentCommands = mutableListOf<WorkspaceCommand>()

        private val occ =
            NodeInfo(
                id = "occ-1",
                module = "mod-1",
                parent = null,
                point = LayoutPoint(0.0, 0.0),
                pinned = false,
                collapsed = false,
                hiddenEntrance = false,
                event = EventFields("2026-11-24", null),
                segment = "s1",
                order = "0",
                hiddenDescendants = 0,
                subcanvas = null,
                geometry = NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0),
                track = "tr-1",
                derivedTrack = "tr-1",
                schedule = ScheduleStatus.NORMAL,
            )

        private var scene =
            Scene(
                token = "sc-1",
                workspace = "ws-1",
                graphPresent = true,
                canvases =
                    listOf(
                        CanvasInfo(
                            "c-1",
                            "时间线",
                            Narrative.TIMELINE,
                            null,
                            TimelineDirection.VERTICAL,
                        )
                    ),
                modules = mapOf("mod-1" to ModuleInfo("mod-1", "原始标题", "#3B6E8C")),
                canvas = "c-1",
                breadcrumbs = listOf("c-1"),
                nodes = listOf(occ),
                parents = emptyList(),
                relations = emptyList(),
                timechain = emptyList(),
                missingModules = emptySet(),
                unreferenced = emptySet(),
                graphSchema = 3,
                tracks =
                    listOf(
                        TrackInfo("tr-1", "c-1", "主轨", "#3B6E8C", 0.0),
                        TrackInfo("tr-2", "c-1", "副轨", "#3B6E8C", 900.0),
                    ),
            )

        private var bodyText = "原始正文"
        private var conflictingSave: WorkspaceCommand.SaveEdit? = null

        override suspend fun attach(treeUri: String, create: Boolean) = Unit

        override fun close() = Unit

        override suspend fun execute(
            operation: String,
            view: String?,
            command: WorkspaceCommand,
        ): WorkspaceReply {
            sentCommands.add(command)
            return when (command) {
                WorkspaceCommand.Recover -> WorkspaceReply.NoPending
                is WorkspaceCommand.Load,
                is WorkspaceCommand.RebindDocuments -> {
                    if (failReload) throw WorkspaceFailure(FailureKind.STORAGE, "模拟读取失败")
                    scene = scene.copy(token = "sc-$operation")
                    WorkspaceReply.Loaded(scene)
                }
                is WorkspaceCommand.BeginEdit -> {
                    val mod = scene.modules.getValue(command.module)
                    WorkspaceReply.Editing(
                        Editor(
                            token = "ed-$operation",
                            module = command.module,
                            title = mod.title,
                            color = mod.color,
                            body = bodyText,
                            quickBody = plan,
                        )
                    )
                }
                is WorkspaceCommand.SaveEdit -> {
                    onSaveEdit?.invoke()
                    if (conflictDocSave) {
                        conflictingSave = command
                        if (stageDocumentConflict) WorkspaceReply.PendingConflict("document")
                        else conflictReview(operation, "edit")
                    } else {
                        commitDocument(operation, command)
                    }
                }
                WorkspaceCommand.ReviewDocument -> conflictReview(operation, "document")
                is WorkspaceCommand.Resolve -> {
                    check(command.local)
                    val pending = checkNotNull(conflictingSave)
                    conflictingSave = null
                    commitDocument(operation, pending)
                }
                is WorkspaceCommand.Graph -> {
                    if (failGraph) {
                        throw WorkspaceFailure(FailureKind.INPUT, "模拟尺寸冲突")
                    }
                    WorkspaceReply.Committed(operation, "graph", false)
                }
                else -> studyCommand(command, operation)
            }
        }

        private fun studyCommand(command: WorkspaceCommand, operation: String): WorkspaceReply =
            when (command) {
                is WorkspaceCommand.PrepareVideoNote ->
                    WorkspaceReply.CardContent("视频", command.thought)
                is WorkspaceCommand.PreparePaperCard ->
                    WorkspaceReply.CardContent("摘录", command.text)
                is WorkspaceCommand.CreateModule ->
                    WorkspaceReply.Committed(operation, "document", false)
                else -> error("Unexpected command: $command")
            }

        private fun conflictReview(operation: String, target: String) =
            WorkspaceReply.Reviewed(
                ConflictReview(
                    "rev-$operation",
                    target,
                    checkNotNull(conflictingSave).body,
                    "外部新版正文",
                    null,
                    null,
                )
            )

        private fun commitDocument(
            operation: String,
            command: WorkspaceCommand.SaveEdit,
        ): WorkspaceReply {
            bodyText = command.body
            scene =
                scene.copy(
                    modules =
                        scene.modules +
                            ("mod-1" to ModuleInfo("mod-1", command.title, command.color))
                )
            return WorkspaceReply.Committed(operation, "document", false)
        }

        fun setInitialBody(body: String) {
            bodyText = body
        }
    }

    @Test
    fun videoNoteInheritsSourceOrUsesExplicitTrackAndRejectsStaleSource() = runTest {
        val repo = FakeQuickRepo()
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.attach("ws-1", false)
        advanceUntilIdle()
        val note =
            WorkspaceCommand.PrepareVideoNote(
                "assets/videos/v.video.json",
                "content://v",
                1234,
                null,
                "笔记",
            )
        val target =
            StudyCardPlacement("ws-1", "c-1", EventFields("2026-11-24", null), "tr-2", null, null)
        controller.addVideoNote(
            note,
            target.copy(parent = StudyCardParent.Video("occ-1", "gone")),
        ) {
            error("stale")
        }
        advanceUntilIdle()
        assertTrue(repo.sentCommands.none { it is WorkspaceCommand.PrepareVideoNote })
        controller.addVideoNote(
            note,
            target.copy(parent = StudyCardParent.Video("occ-1", "mod-1")),
        ) {}
        advanceUntilIdle()
        val child =
            repo.sentCommands
                .filterIsInstance<WorkspaceCommand.Graph>()
                .single()
                .edits
                .filterIsInstance<GraphAction.AddFreeChild>()
                .single()
                .node
        assertEquals("occ-1", child.parent)
        assertNull(child.track)
        assertNull(child.event)
        controller.addVideoNote(note, target) {}
        advanceUntilIdle()
        val event =
            repo.sentCommands
                .filterIsInstance<WorkspaceCommand.Graph>()
                .last()
                .edits
                .filterIsInstance<GraphAction.AddNode>()
                .single()
        assertEquals("tr-2", event.track)
        assertNull(event.parent)
    }

    @Test
    fun studyExcerptUsesTheSelectedParentAndRejectsAStaleSelectionBeforeWriting() = runTest {
        val repo = FakeQuickRepo()
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.attach("ws-1", false)
        advanceUntilIdle()
        val input =
            StudyCardInput.Excerpt(
                "论文",
                NoteLinkTarget.Pdf("assets/papers/sample.pdf", 1),
                "正文",
                null,
                PaperRegion(100, 100, 900, 900),
                null,
            )
        val placement =
            StudyCardPlacement(
                "ws-1",
                "c-1",
                EventFields("2026-11-24", null),
                "tr-1",
                null,
                null,
                parent = StudyCardParent.Selected("occ-1"),
            )
        controller.createStudyCard(input, placement)
        advanceUntilIdle()
        assertEquals(FailureKind.STALE_SESSION, controller.state.value.error?.kind)
        assertTrue(repo.sentCommands.none { it is WorkspaceCommand.PreparePaperCard })

        controller.selectNode("occ-1")
        controller.createStudyCard(input, placement)
        advanceUntilIdle()
        val graph = repo.sentCommands.filterIsInstance<WorkspaceCommand.Graph>().single()
        val child = graph.edits.filterIsInstance<GraphAction.AddFreeChild>().single().node
        assertEquals("occ-1", child.parent)
        assertNull(child.event)
        assertNull(child.track)
        assertNull(controller.state.value.error)
    }

    @Test
    fun studyExcerptDropUsesTheHitParentWithoutSelectionAndRejectsAMissingTarget() = runTest {
        val repo = FakeQuickRepo()
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.attach("ws-1", false)
        advanceUntilIdle()
        assertNull(controller.state.value.selectedNode)
        val input =
            StudyCardInput.Excerpt(
                "论文",
                NoteLinkTarget.Pdf("assets/papers/sample.pdf", 1),
                "正文",
                byteArrayOf(),
                PaperRegion(100, 100, 900, 900),
                1.0,
            )
        val placement =
            StudyCardPlacement(
                "ws-1",
                "c-1",
                EventFields("2026-11-24", null),
                "tr-1",
                null,
                null,
                parent = StudyCardParent.Drop("missing"),
            )
        controller.createStudyCard(input, placement)
        advanceUntilIdle()
        assertEquals(FailureKind.STALE_SESSION, controller.state.value.error?.kind)
        assertTrue(repo.sentCommands.none { it is WorkspaceCommand.PreparePaperCard })

        val text =
            StudyCardInput.Excerpt(input.name, input.paper, input.text, null, input.region, null)
        controller.createStudyCard(text, placement.copy(parent = StudyCardParent.Drop("occ-1")))
        advanceUntilIdle()
        val graph = repo.sentCommands.filterIsInstance<WorkspaceCommand.Graph>().single()
        val child = graph.edits.filterIsInstance<GraphAction.AddFreeChild>().single().node
        assertEquals("occ-1", child.parent)
        assertNull(child.event)
        assertNull(child.track)
        assertNull(controller.state.value.error)
    }

    @Test
    fun cardTierClassifiesDimensionsWithFontScaleAndIsZoomIndependent() {
        val smallCircle = NodeGeometry(NodeShape.CIRCLE, 96.0, 96.0)
        val mediumCircle = NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0)
        val mediumRect = NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 160.0, 160.0)
        val largeCircle = NodeGeometry(NodeShape.CIRCLE, 240.0, 240.0)
        val largeRect = NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 240.0, 240.0)
        val largeCapsule = NodeGeometry(NodeShape.CAPSULE, 260.0, 220.0)

        assertEquals(CardDisplayTier.SMALL, CardTierLayout.classify(smallCircle, 1.0f))
        assertEquals(CardDisplayTier.MEDIUM, CardTierLayout.classify(mediumCircle, 1.0f))
        assertEquals(CardDisplayTier.MEDIUM, CardTierLayout.classify(mediumRect, 1.0f))
        assertEquals(CardDisplayTier.LARGE, CardTierLayout.classify(largeCircle, 1.0f))
        assertEquals(CardDisplayTier.LARGE, CardTierLayout.classify(largeRect, 1.0f))
        assertEquals(CardDisplayTier.LARGE, CardTierLayout.classify(largeCapsule, 1.0f))

        // Large accessibility font scaling downgrades card tier cleanly.
        assertEquals(CardDisplayTier.SMALL, CardTierLayout.classify(mediumRect, 1.5f))
        assertEquals(CardDisplayTier.MEDIUM, CardTierLayout.classify(largeCircle, 1.5f))

        val rectLines =
            CardTierLayout.estimateBodyLines(
                largeRect,
                hasEvent = false,
                hasMedia = false,
                hasStatus = false,
            )
        val capsuleLines =
            CardTierLayout.estimateBodyLines(
                NodeGeometry(NodeShape.CAPSULE, 240.0, 240.0),
                hasEvent = false,
                hasMedia = false,
                hasStatus = false,
            )
        assertTrue(rectLines >= 10)
        assertTrue(capsuleLines >= 7)
        assertTrue(CardTierLayout.estimateBodyLines(largeRect, true, true, true) < rectLines)
    }

    @Test
    fun quickBodyCodecPreservesMarkersAndRejectsSmugglingAndBadIds() {
        val seg1 = QuickBodySegment("b1", "<!-- dian:block:b1 -->\n", "第一段")
        val seg2 = QuickBodySegment("b2", "\n\n<!-- dian:block:b2 -->\n", "第二段")
        val plan = QuickBodyEditability.MarkedSegments(listOf(seg1, seg2), "\n")
        val rebuilt =
            QuickBodyCodec.reassemble(
                    plan,
                    listOf(QuickSegmentPatch("b1", "修改一\n保留"), QuickSegmentPatch("b2", "修改二")),
                )
                .getOrThrow()
        assertEquals(
            "<!-- dian:block:b1 -->\n修改一\n保留\n\n<!-- dian:block:b2 -->\n修改二\n",
            rebuilt,
        )
        val extracted = QuickBodyCodec.extractSegments(rebuilt, plan)
        assertEquals(
            listOf(QuickSegmentPatch("b1", "修改一\n保留"), QuickSegmentPatch("b2", "修改二")),
            extracted,
        )

        assertTrue(
            QuickBodyCodec.reassemble(
                    plan,
                    listOf(
                        QuickSegmentPatch("b1", "<!-- dian:block:b9 -->\n偷渡"),
                        QuickSegmentPatch("b2", "二"),
                    ),
                )
                .isFailure
        )
        assertTrue(
            QuickBodyCodec.reassemble(
                    plan,
                    listOf(QuickSegmentPatch("wrong", "一"), QuickSegmentPatch("b2", "二")),
                )
                .isFailure
        )

        assertEquals("文本\n- [ ] 后" to 9, QuickBodyCodec.insertTodoLine("文本后", 2))
        assertEquals(
            Triple("hi **w**", 5, 6),
            QuickBodyCodec.wrapInlineSyntax("hi w", 3, 4, "**", "**"),
        )
    }

    @Test
    fun quickEditToFullEditorPreservesTokenAndDraft() = runTest {
        val repo = FakeQuickRepo()
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.attach("ws-1", false)
        advanceUntilIdle()

        controller.quickEdit("mod-1", "occ-1")
        advanceUntilIdle()
        val started = controller.state.value
        assertEquals(EditorPresentation.QUICK_SHEET, started.editorPresentation)
        assertEquals("occ-1", started.occurrence)
        val token = started.editor?.token

        controller.draft("草稿标题", "#112233", "未保存快捷正文")
        controller.stageQuickOccurrenceEdits("occ-1") {
            copy(schedule = ScheduleStatus.TODO_INCOMPLETE)
        }
        controller.stageQuickOccurrenceEdits("foreign") {
            copy(schedule = ScheduleStatus.TODO_COMPLETE)
        }
        controller.expandToFullEditor()
        val expanded = controller.state.value
        assertEquals(EditorPresentation.FULL_SCREEN, expanded.editorPresentation)
        assertEquals(token, expanded.editor?.token)
        assertEquals("草稿标题", expanded.draft?.title)
        assertEquals("未保存快捷正文", expanded.draft?.body)
        assertEquals("occ-1", expanded.occurrence)
        assertEquals(ScheduleStatus.TODO_INCOMPLETE, expanded.quickOccurrenceEdits?.schedule)
        controller.saveEditor()
        advanceUntilIdle()
        val commandsAfterSave = repo.sentCommands.dropWhile { it !is WorkspaceCommand.SaveEdit }
        assertTrue(commandsAfterSave[1] is WorkspaceCommand.RebindDocuments)
        assertEquals(
            listOf(GraphAction.SetSchedule("occ-1", ScheduleStatus.TODO_INCOMPLETE)),
            repo.sentCommands.filterIsInstance<WorkspaceCommand.Graph>().single().edits,
        )
        assertNull(controller.state.value.quickOccurrenceEdits)
        assertFalse(controller.state.value.dirty)
        assertEquals(EditorPresentation.FULL_SCREEN, controller.state.value.editorPresentation)
    }

    @Test
    fun saveQuickEditHandlesMarkedSegmentsUnsupportedBodyAndSplitFailure() = runTest {
        val seg1 = QuickBodySegment("b1", "<!-- dian:block:b1 -->\n", "one")
        val seg2 = QuickBodySegment("b2", "\n\n<!-- dian:block:b2 -->\n", "two")
        val markedPlan = QuickBodyEditability.MarkedSegments(listOf(seg1, seg2), "\n")
        val repo = FakeQuickRepo(markedPlan)
        repo.setInitialBody("<!-- dian:block:b1 -->\none\n\n<!-- dian:block:b2 -->\ntwo\n")
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.attach("ws-1", false)
        advanceUntilIdle()

        // Marked segments save passes quickSegments and succeeds.
        controller.quickEdit("mod-1", "occ-1")
        advanceUntilIdle()
        val editedBody =
            QuickBodyCodec.reassemble(
                    markedPlan,
                    listOf(QuickSegmentPatch("b1", "ONE"), QuickSegmentPatch("b2", "two")),
                )
                .getOrThrow()
        controller.draft("新标题", "#3B6E8C", editedBody)
        controller.saveQuickEdit()
        advanceUntilIdle()
        assertNull(controller.state.value.editor)
        val saveCmd = repo.sentCommands.filterIsInstance<WorkspaceCommand.SaveEdit>().single()
        assertEquals(
            listOf(QuickSegmentPatch("b1", "ONE"), QuickSegmentPatch("b2", "two")),
            saveCmd.quickSegments,
        )

        // Unsupported body allows title save when body unchanged, rejects body mutation.
        repo.plan = QuickBodyEditability.Unsupported("存在嵌套标记")
        repo.setInitialBody("complex body")
        controller.quickEdit("mod-1", "occ-1")
        advanceUntilIdle()
        controller.draft("改标题", "#3B6E8C", "tampered body")
        controller.saveQuickEdit()
        advanceUntilIdle()
        assertEquals(FailureKind.INPUT, controller.state.value.error?.kind)
        assertNotNull(controller.state.value.editor)

        // Split failure: doc save succeeds, occurrence update fails -> keeps sheet open & updates
        // doc baseline.
        repo.failGraph = true
        controller.draft("只改标题", "#3B6E8C", "complex body")
        controller.stageQuickOccurrenceEdits("occ-1") {
            copy(schedule = ScheduleStatus.TODO_INCOMPLETE)
        }
        controller.saveQuickEdit()
        advanceUntilIdle()
        assertEquals("模拟尺寸冲突", controller.state.value.error?.message)
        assertEquals(EditorPresentation.QUICK_SHEET, controller.state.value.editorPresentation)
        assertEquals("只改标题", controller.state.value.editor?.title)
        assertFalse(controller.state.value.documentDirty)
        assertTrue(controller.state.value.dirty)
        assertEquals(
            ScheduleStatus.TODO_INCOMPLETE,
            controller.state.value.quickOccurrenceEdits?.schedule,
        )
    }

    @Test
    fun resolvingQuickDocumentConflictKeepsStagedOccurrenceEdits() = runTest {
        for (pending in listOf(false, true)) {
            val repo = FakeQuickRepo()
            val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
            controller.attach("ws-1", false)
            advanceUntilIdle()
            controller.quickEdit("mod-1", "occ-1")
            advanceUntilIdle()
            controller.stageQuickOccurrenceEdits("occ-1") {
                copy(schedule = ScheduleStatus.TODO_INCOMPLETE)
            }
            repo.conflictDocSave = true
            repo.stageDocumentConflict = pending
            controller.draft("冲突标题", "#3B6E8C", "正文修改")
            controller.saveQuickEdit()
            advanceUntilIdle()
            assertEquals(if (pending) "document" else "edit", controller.state.value.review?.target)
            assertEquals("冲突标题", controller.state.value.draft?.title)

            controller.resolve(local = true)
            advanceUntilIdle()
            assertNull(controller.state.value.review)
            assertEquals("冲突标题", controller.state.value.editor?.title)
            assertFalse(controller.state.value.documentDirty)
            assertEquals(
                ScheduleStatus.TODO_INCOMPLETE,
                controller.state.value.quickOccurrenceEdits?.schedule,
            )
            assertTrue(repo.sentCommands.none { it is WorkspaceCommand.Graph })
        }
    }

    @Test
    fun quickSaveRetriesAfterDocumentReceiptWithoutWritingTheDocumentAgain() = runTest {
        val repo = FakeQuickRepo()
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.attach("ws-1", false)
        advanceUntilIdle()
        controller.quickEdit("mod-1", "occ-1")
        advanceUntilIdle()
        controller.draft("草稿标题", "#112233", "新的正文")
        controller.stageQuickOccurrenceEdits("occ-1") {
            copy(schedule = ScheduleStatus.TODO_INCOMPLETE)
        }

        repo.failReload = true
        controller.saveQuickEdit()
        advanceUntilIdle()
        assertTrue(controller.state.value.quickDocumentRefreshPending)
        assertFalse(controller.state.value.documentDirty)
        assertTrue(repo.sentCommands.none { it is WorkspaceCommand.Graph })

        repo.failReload = false
        repo.failGraph = true
        controller.saveQuickEdit()
        advanceUntilIdle()
        assertFalse(controller.state.value.quickDocumentRefreshPending)
        assertEquals("草稿标题", controller.state.value.editor?.title)
        assertNotNull(controller.state.value.quickOccurrenceEdits)

        repo.failGraph = false
        controller.saveQuickEdit()
        advanceUntilIdle()
        assertEquals(1, repo.sentCommands.count { it is WorkspaceCommand.SaveEdit })
        assertEquals(2, repo.sentCommands.count { it is WorkspaceCommand.Graph })
        assertNull(controller.state.value.editor)
        assertNull(controller.state.value.quickOccurrenceEdits)
    }

    @Test
    fun autoSaveQuickEditPersistsAndRefreshesSessionWithoutClosingSheet() = runTest {
        val repo = FakeQuickRepo()
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.attach("ws-1", false)
        advanceUntilIdle()

        controller.quickEdit("mod-1", "occ-1")
        advanceUntilIdle()
        val initialToken = controller.state.value.editor?.token
        controller.draft("自动保存标题", "#3B6E8C", "自动保存正文")
        controller.stageQuickOccurrenceEdits("occ-1") {
            copy(schedule = ScheduleStatus.TODO_INCOMPLETE)
        }
        controller.autoSaveQuickEdit()
        advanceUntilIdle()

        val saved = controller.state.value
        assertEquals(EditorPresentation.QUICK_SHEET, saved.editorPresentation)
        assertEquals("occ-1", saved.occurrence)
        assertEquals("自动保存标题", saved.editor?.title)
        assertEquals("自动保存正文", saved.editor?.body)
        assertFalse(saved.dirty)
        assertNull(saved.quickOccurrenceEdits)
        assertTrue(saved.editor?.token != null && saved.editor.token != initialToken)
        assertEquals(1, repo.sentCommands.count { it is WorkspaceCommand.SaveEdit })
        assertEquals(1, repo.sentCommands.count { it is WorkspaceCommand.Graph })
    }

    @Test
    fun concurrentTypingDuringAutoSaveIsPreservedAcrossTokenRefresh() = runTest {
        val repo = FakeQuickRepo()
        val controller = WorkspaceController(repo, this, StandardTestDispatcher(testScheduler))
        controller.attach("ws-1", false)
        advanceUntilIdle()

        // Full-screen editor preserves typing performed while saveEditor is in-flight.
        controller.edit("mod-1", "occ-1")
        advanceUntilIdle()
        controller.draft("原始标题", "#3B6E8C", "第一句")
        repo.onSaveEdit = {
            repo.onSaveEdit = null
            controller.draft("原始标题", "#3B6E8C", "第一句，继续输入")
        }
        controller.saveEditor()
        advanceUntilIdle()
        val afterFull = controller.state.value
        assertEquals("第一句", afterFull.editor?.body)
        assertEquals("第一句，继续输入", afterFull.draft?.body)
        assertEquals(afterFull.editor?.token, afterFull.draft?.token)
        assertTrue(afterFull.documentDirty)

        // Subsequent save persists the preserved delta cleanly.
        controller.saveEditor()
        advanceUntilIdle()
        assertEquals("第一句，继续输入", controller.state.value.editor?.body)
        assertFalse(controller.state.value.documentDirty)
        controller.closeEditor()
        advanceUntilIdle()

        // Quick-edit sheet auto-save also preserves typing performed while saving.
        controller.quickEdit("mod-1", "occ-1")
        advanceUntilIdle()
        controller.draft("原始标题", "#3B6E8C", "快捷首句")
        repo.onSaveEdit = {
            repo.onSaveEdit = null
            controller.draft("原始标题", "#3B6E8C", "快捷首句+追加")
        }
        controller.autoSaveQuickEdit()
        advanceUntilIdle()
        val afterQuick = controller.state.value
        assertEquals("快捷首句", afterQuick.editor?.body)
        assertEquals("快捷首句+追加", afterQuick.draft?.body)
        assertEquals(afterQuick.editor?.token, afterQuick.draft?.token)
        assertFalse(afterQuick.quickDocumentRefreshPending)
        assertTrue(afterQuick.documentDirty)
    }
}

package com.dian.devicecheck

import android.content.Context
import android.graphics.PointF
import org.json.JSONObject

private const val MIN_TOOLBAR_TARGET_DP = 48f
private const val BOUNDS_TOLERANCE_PX = 2
private const val PULL_UP_DISTANCE_DP = 96f
private const val EXPECTED_MARKED_BLOCKS = 3
private const val SMALL_SIZE = 96.0
private const val MEDIUM_SIZE = 160.0
private const val LARGE_SIZE = 240.0
private const val ZOOM_RADIUS = 100f
private const val ZOOM_OUT_FACTOR = 0.72f
private const val ZOOM_IN_FACTOR = 1.38f

internal class QuickEditCardChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val gestures: Gestures,
    private val context: Context,
    private val log: ProbeLog,
    private val module: String,
    private val owner: String,
) {
    fun run() {
        log.check("narrow portrait toolbar scrolls cleanly to unclipped customize button") {
            verifyToolbarScrollAndBounds()
        }
        log.check(
            "tap card stays read-only then pull-up quick edit auto-saves and hands off to full editor"
        ) {
            verifyTapPullUpAutoSaveAndHandoff()
        }
        log.check("marked blocks edited in quick sheet preserve verbatim marker comments on disk") {
            verifyMarkedBlockPreservationViaQuickEdit()
        }
        log.check("small medium and large cards switch tiers by geometry independently of zoom") {
            verifyThreeTierCards()
        }
    }

    private fun verifyToolbarScrollAndBounds() {
        ui.scrollTo("添加工具")
        val density = context.resources.displayMetrics.density
        val minPx = (MIN_TOOLBAR_TARGET_DP * density).toInt() - BOUNDS_TOLERANCE_PX
        val screenWidth = context.resources.displayMetrics.widthPixels
        val bounds = ui.bounds("添加工具")
        check(bounds.width() >= minPx && bounds.height() >= minPx) {
            "Expected unclipped >=48dp customize button, got $bounds (minPx=$minPx)"
        }
        check(bounds.right <= screenWidth) {
            "Customize button clipped off screen: $bounds vs width=$screenWidth"
        }
    }

    private fun verifyTapPullUpAutoSaveAndHandoff() {
        clearOpenDetails()
        val beforeGraph = facts.graphSource()
        val beforeNote = facts.note(module).readText()
        val density = context.resources.displayMetrics.density

        ui.click("RootShared")
        ui.awaitText("上拉展开快捷编辑")
        ui.awaitText("编辑")
        check(ui.find(DETAIL_BACK) == null)
        check(
            facts.graphSource() == beforeGraph &&
                facts.note(module).readText() == beforeNote &&
                facts.quiet()
        )

        val handle = ui.bounds("上拉展开快捷编辑")
        gestures.move(
            PointF(handle.exactCenterX(), handle.exactCenterY()),
            PointF(handle.exactCenterX(), handle.exactCenterY() - PULL_UP_DISTANCE_DP * density),
        )
        ui.awaitText("快捷编辑")
        ui.awaitText("展开完整编辑器 ↗")
        check(ui.find("画布操作区") != null) { "Canvas disappeared behind QuickEditSheet" }

        editAndPreviewQuickDraft(beforeNote.substringAfter("\n---\n").trimEnd())

        awaitCondition("quick edit auto-saved draft while keeping sheet open") {
            val text = facts.note(module).readText()
            facts.quiet() &&
                ui.find("快捷编辑") != null &&
                ui.find("已自动保存") != null &&
                text.contains("QuickDraftTitle") &&
                text.contains("待办事项")
        }
        check(ui.find("圆角矩形") == null && ui.find("胶囊") == null)
        check(facts.graphSource() == beforeGraph)

        ui.click("展开完整编辑器 ↗")
        ui.awaitText(DETAIL_BACK)
        awaitCondition("full editor preserved quick edit content") {
            val editables = ui.nodes().filter { it.isEditable }
            editables.any { it.text?.toString() == "QuickDraftTitle" } &&
                editables.any { it.text?.toString()?.contains("待办事项") == true }
        }
        ui.fill(1, "# 大纲标题\n\n- [ ] 待办事项\n\n> 摘录内容\n\nFullHandoffLine")
        awaitCondition("handoff edits saved to note file") {
            val text = facts.note(module).readText()
            facts.quiet() && text.contains("QuickDraftTitle") && text.contains("FullHandoffLine")
        }
        ui.dismissOptionalNotice()
        ui.scrollTo("此处的结构与显示")
        ui.scrollTo("大")
        ui.click("大")
        facts.awaitGraph("full editor updated card geometry to large") {
            val node = it.getJSONObject("occurrences").getJSONObject(owner)
            node.getDouble("width") == LARGE_SIZE && node.getDouble("height") == LARGE_SIZE
        }
        ui.click("返回画布")
        ui.awaitText("画布操作区")
    }

    private fun editAndPreviewQuickDraft(originalBody: String) {
        ui.scrollTo("正文", scrollClass = "android.widget.ScrollView")
        ui.fill(0, "# 大纲标题\n\n- [ ] 待办事项\n\n> *摘录内容*", currentText = originalBody)
        ui.scrollTo("标题", backwards = true, scrollClass = "android.widget.ScrollView")
        ui.fill(0, "QuickDraftTitle", currentText = "RootShared")
        awaitCondition("title saved before scrolling back to the preview toggle") {
            facts.quiet() &&
                ui.find("已自动保存") != null &&
                facts.note(module).readText().contains("QuickDraftTitle")
        }
        ui.scrollTo("标题", backwards = true, scrollClass = "android.widget.ScrollView")
        ui.scrollTo("预览正文", scrollClass = "android.widget.ScrollView")
        ui.click("预览正文")
        ui.scrollTo("摘录内容", scrollClass = "android.widget.ScrollView")
        ui.awaitText("摘录内容")
        ui.scrollTo("编辑正文", backwards = true, scrollClass = "android.widget.ScrollView")
        ui.click("编辑正文")
    }

    private fun verifyMarkedBlockPreservationViaQuickEdit() {
        val density = context.resources.displayMetrics.density
        ui.click("QuickDraftTitle")
        ui.awaitText("编辑")
        ui.click("编辑")
        ui.awaitText(DETAIL_BACK)
        ui.scrollTo("此处的结构与显示")
        ui.click(ui.texts().single { it.startsWith("标签与段落 · ") })
        ui.scrollTo("为正文段落建立稳定标记")
        ui.click("为正文段落建立稳定标记")
        awaitCondition("paragraph markers persisted to disk") {
            facts.quiet() && facts.note(module).readText().contains("<!-- dian:block:")
        }
        val markersBefore =
            facts.note(module).readText().lines().filter { it.contains("<!-- dian:block:") }
        check(markersBefore.size >= EXPECTED_MARKED_BLOCKS) {
            "Expected >=$EXPECTED_MARKED_BLOCKS markers, got $markersBefore"
        }
        ui.click("返回画布")
        ui.awaitText("画布操作区")

        ui.click("QuickDraftTitle")
        ui.awaitText("上拉展开快捷编辑")
        val handle = ui.bounds("上拉展开快捷编辑")
        gestures.move(
            PointF(handle.exactCenterX(), handle.exactCenterY()),
            PointF(handle.exactCenterX(), handle.exactCenterY() - PULL_UP_DISTANCE_DP * density),
        )
        ui.awaitText("快捷编辑")
        ui.awaitText("区块 1")
        ui.fill(0, "# ***区块更新标题*** <u>下划线</u> ~~删除线~~", currentText = "# 大纲标题")
        ui.click("收起")
        awaitCondition("quick edit saved segment while preserving verbatim markers") {
            val saved = facts.note(module).readText()
            val markersAfter = saved.lines().filter { it.contains("<!-- dian:block:") }
            facts.quiet() &&
                ui.find("快捷编辑") == null &&
                saved.contains("***区块更新标题*** <u>下划线</u> ~~删除线~~") &&
                saved.contains("FullHandoffLine") &&
                markersAfter == markersBefore
        }
    }

    private fun verifyThreeTierCards() {
        clearOpenDetails()
        resizeQuickCard("小", SMALL_SIZE)
        awaitCondition("small tier hides body excerpt and structured blocks") {
            val texts = ui.texts()
            ui.find("QuickDraftTitle") != null &&
                texts.none {
                    it.contains("区块更新标题") || it.contains("待办事项") || it.contains("摘录内容")
                }
        }

        resizeQuickCard("中", MEDIUM_SIZE)
        awaitCondition("medium tier renders Markdown without raw underline and strike markers") {
            ui.texts().any { it == "区块更新标题 下划线 删除线" }
        }

        resizeQuickCard("大", LARGE_SIZE)
        awaitCondition("large tier renders structured markdown blocks") {
            val texts = ui.texts()
            texts.any { it.contains("区块更新标题") } &&
                texts.any { it.contains("待办事项") } &&
                texts.any { it.contains("摘录内容") }
        }

        val bounds = ui.canvasNodeBounds("QuickDraftTitle")
        val center = PointF(bounds.exactCenterX(), bounds.exactCenterY())
        gestures.zoom(center, ZOOM_RADIUS, ZOOM_OUT_FACTOR)
        awaitCondition("large tier stays structured after zooming out") {
            ui.texts().any { it.contains("待办事项") } && ui.texts().any { it.contains("摘录内容") }
        }
        gestures.zoom(center, ZOOM_RADIUS, ZOOM_IN_FACTOR)
        awaitCondition("large tier stays structured after zooming in") {
            ui.texts().any { it.contains("待办事项") } && ui.texts().any { it.contains("摘录内容") }
        }
        gestures.capture(facts, "p7-quick-edit-cards")
    }

    private fun resizeQuickCard(sizeLabel: String, targetSize: Double) {
        ui.click("QuickDraftTitle")
        ui.click("编辑")
        ui.awaitText(DETAIL_BACK)
        ui.scrollTo(sizeLabel)
        ui.click(sizeLabel)
        facts.awaitGraph("card resized to $targetSize") { graph: JSONObject ->
            val node = graph.getJSONObject("occurrences").getJSONObject(owner)
            kotlin.math.abs(node.getDouble("width") - targetSize) < 1.0
        }
        ui.click("返回画布")
        ui.awaitText("画布操作区")
        clearOpenDetails()
    }

    private fun clearOpenDetails() {
        while (ui.find("收起") != null || ui.find("颜色") != null) {
            if (ui.find("收起") == null) {
                ui.scrollTo("收起", backwards = true)
            }
            ui.click("收起")
        }
        awaitCondition("quick details sheet dismissed") {
            ui.find("收起") == null && ui.find("颜色") == null
        }
    }
}

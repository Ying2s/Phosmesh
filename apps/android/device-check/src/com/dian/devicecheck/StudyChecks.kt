package com.dian.devicecheck

import android.content.Context
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONObject

internal class StudyChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val gestures: Gestures,
    private val context: Context,
    private val log: ProbeLog,
) {
    private val canvas = facts.canvas("DeviceQuick")
    private val paper = File(facts.root, "Study.pdf")
    private lateinit var paperOccurrence: String
    private val textRegions = mutableListOf<List<Int>>()
    private lateinit var imageRegion: List<Int>
    private val wide = context.resources.configuration.screenWidthDp >= SPLIT_WIDTH_DP
    private val finalCards = FINAL_CARDS + if (wide) 1 else 0

    fun run(folder: String, area: String) {
        if (!paper.exists()) writePaper(paper)
        openFixture(ui, folder, "DeviceQuick")
        ui.click("DeviceQuick")
        log.check("PDF picker imports a portable paper and opens its reader") {
            importPaper(folder)
        }
        verifyPaperDetail(ui, gestures, PAGE_SIZE, ::stablePaperBounds, log)
        log.check("PDF fills the pane and supports pinch, scroll, and a page jump") {
            browsePaper(ui, gestures, ::stablePaperBounds)
        }
        verifyPaperSearchAndResume(ui, paper.name, ::stablePaperBounds, log)
        log.check(
            "three text excerpts contain only the selected column and retain their source page",
            ::textExcerpts,
        )
        if (wide) {
            ui.returnToViewportOrigin()
            directTextDrag()
        }
        log.check(
            "figure region retains image bytes and a backlink, and wide drops join the target module",
            ::imageExcerpt,
        )
        if (wide) ui.returnToViewportOrigin()
        verifyPaperEditorRouting(ui, gestures, context, log)
        verifyOfflinePaperSearch(ui, log)
        ui.click("关闭原文")
        ui.dismissOptionalNotice()
        if (ui.toolSelected("新建点")) ui.click("新建点")
        log.check(
            "paste a module card and open its title without leaving the source canvas",
            ::linkCard,
        )
        ui.returnToCanvasList()
        lateinit var restored: File
        log.check(
            "paper backup restores exact files and excerpt cards reopen their saved regions"
        ) {
            restored = BackupChecks(ui, facts, context, area, log).studyRoundTrip()
            ui.revealCanvas("DeviceQuick")
            ui.click("DeviceQuick")
            ui.click("PDF 原文 · Study.pdf · 第 2 页")
            expectSourceHighlight(TEXT_PAGE, textRegions)
            ui.click("关闭原文")
            val figure = ui.bounds("PDF 摘图")
            gestures.tap(PointF(figure.exactCenterX(), figure.exactCenterY()))
            expectSourceHighlight(IMAGE_PAGE, listOf(imageRegion))
            ui.click("关闭原文")
            ui.returnToCanvasList()
        }
        log.check("home menu cancels or confirms permanent deletion exactly once") {
            deleteCanvas(restored)
        }
    }

    private fun importPaper(folder: String) {
        ui.scrollTo("新建点")
        ui.click("新建点")
        ui.click("论文与链接")
        ui.click("导入 PDF")
        ui.click("Show roots")
        ui.click("Phosmesh")
        ui.click(folder)
        ui.scrollTo(paper.name)
        ui.click(paper.name)
        ui.awaitText("PDF 页面")
        val saved = File(facts.root, "assets/papers").listFiles().orEmpty().single()
        check(saved.readBytes().contentEquals(paper.readBytes()))
        paperOccurrence = facts.nodes(canvas).single().getString("id")
    }

    private fun deleteCanvas(restored: File) {
        ui.revealCanvas("DeviceQuick")
        ui.click("画布菜单 · DeviceQuick")
        ui.click("删除画布")
        ui.awaitText("永久删除「DeviceQuick」？")
        ui.click("取消")
        ui.awaitText("DeviceQuick")
        ui.click("画布菜单 · DeviceQuick")
        ui.click("删除画布")
        ui.click("永久删除")
        ui.awaitText("画布已永久删除")
        check(ui.find("DeviceQuick") == null)
        val savedGraph = JSONObject(File(restored, ".dian/graph.json").readText())
        check(!savedGraph.getJSONObject("canvases").has(canvas))
        check(!File(restored, ".dian/pending.jsonl").exists())
        check(!File(restored, ".dian/trash-index.json").exists())
        val sourceModules = facts.nodes(canvas).map { it.getString("module") }
        check(sourceModules.size == finalCards)
        val surviving =
            savedGraph.getJSONObject("occurrences").objects().map { it.getString("module") }.toSet()
        sourceModules.forEach { module ->
            check(facts.note(module).isFile)
            check(File(restored, "$module.md").exists() == (module in surviving))
        }
    }

    private fun directTextDrag() {
        val baseline = rowBaseline(TEXT_SAMPLES.first().rows.first)
        val word =
            stablePaperBounds().pdfPoint(LEFT_MARGIN + TYPE_SIZE * 2, baseline - ROW_ASCENT / 2)
        val drag = PaperTextDragProbe(canvas, word, paper.name, paperOccurrence)
        val body = verifyDirectPaperTextDrag(ui, facts, gestures, drag, log)
        textRegions.add(savedRegion(body, TEXT_PAGE))
    }

    private fun textExcerpts() {
        ui.click("选择文字")
        emptyTextSelection()
        val original = facts.nodes(canvas).size
        for ((index, sample) in TEXT_SAMPLES.withIndex()) {
            val (start, end) = sample.corners(stablePaperBounds())
            gestures.move(start, end)
            awaitCondition("source text selected") {
                ui.find("加入当前画布")?.let(::nearestClickable)?.isEnabled == true
            }
            val previous = facts.nodes(canvas).map { it.getString("module") }.toSet()
            if (wide && index == 0) {
                val handle = ui.bounds("拖到画布")
                gestures.move(
                    PointF(handle.exactCenterX(), handle.exactCenterY()),
                    blankCanvasSpot(),
                )
            } else ui.click("加入当前画布")
            facts.awaitGraph("excerpt linked") { facts.nodes(canvas).size == original + index + 1 }
            val node = facts.nodes(canvas).single { it.getString("module") !in previous }
            check(node.isNull("parent"))
            check(node.getString("shape") == "rounded_rectangle")
            val body = facts.note(node.getString("module")).readText().substringAfter("\n---\n")
            textRegions.add(savedRegion(body, TEXT_PAGE))
            check(body.substringBefore("\n\n") == sample.expectedQuote()) {
                "Unexpected contents for PDF selection $sample: ${body.substringBefore("\n\n")}"
            }
            check(ui.texts().any { it.startsWith("第 2 / ") })
            ui.dismissOptionalNotice()
        }
    }

    private fun emptyTextSelection() {
        val bounds = stablePaperBounds()
        val graph = facts.graphSource()
        gestures.move(
            bounds.pdfPoint(GUTTER_LEFT, rowBaseline(TEXT_SAMPLES.first().rows.first) - ROW_ASCENT),
            bounds.pdfPoint(GUTTER, rowBaseline(TEXT_SAMPLES.first().rows.last) + ROW_DESCENT),
        )
        ui.awaitText("选区没有文字，可以切换到框选摘图")
        check(ui.find("加入当前画布")?.let(::nearestClickable)?.isEnabled != true)
        check(facts.quiet() && facts.graphSource() == graph)
    }

    private fun stablePaperBounds(): Rect {
        ui.dismissOptionalNotice()
        var bounds = ui.bounds("PDF 页面")
        var lastChange = SystemClock.uptimeMillis()
        awaitCondition("PDF page bounds stabilize") {
            val current = ui.find("PDF 页面") ?: return@awaitCondition false
            val latest = Rect().also(current::getBoundsInScreen)
            if (latest != bounds) {
                bounds = latest
                lastChange = SystemClock.uptimeMillis()
            }
            !bounds.isEmpty && SystemClock.uptimeMillis() - lastChange >= PAPER_LAYOUT_SETTLE_MS
        }
        return bounds
    }

    private fun imageExcerpt() {
        val previous = facts.nodes(canvas).map { it.getString("module") }.toSet()
        ui.click("下一页")
        ui.awaitText("第 3 / 3 页")
        ui.click("框选摘图")
        val bounds = stablePaperBounds()
        gestures.move(bounds.at(FIGURE_LEFT, FIGURE_TOP), bounds.at(FIGURE_RIGHT, FIGURE_BOTTOM))
        if (wide) {
            val handle = ui.bounds("拖到画布")
            val parent = ui.canvasNodeBounds(paper.name)
            gestures.move(
                PointF(handle.exactCenterX(), handle.exactCenterY()),
                PointF(parent.exactCenterX(), parent.exactCenterY()),
            )
        } else ui.click("加入当前画布")
        facts.awaitGraph("figure placed") { facts.nodes(canvas).size == previous.size + 1 }
        val node = facts.nodes(canvas).single { it.getString("module") !in previous }
        if (wide) check(node.getString("parent") == paperOccurrence)
        check(node.getString("shape") == "rounded_rectangle")
        val body = facts.note(node.getString("module")).readText()
        check(body.contains("![摘图](assets/images/"))
        imageRegion = savedRegion(body, IMAGE_PAGE)
        check(File(facts.root, "assets/images").listFiles().orEmpty().any { it.length() > 0 })
        ui.dismissOptionalNotice()
    }

    private fun expectSourceHighlight(page: Int, regions: List<List<Int>>) {
        val paperBounds = stablePaperBounds()
        val highlight = ui.bounds("原文摘录位置")
        check(ui.texts().any { it.startsWith("第 $page / ") })
        val visible = listOf(highlight.left, highlight.top, highlight.right, highlight.bottom)
        check(
            regions.any { region ->
                val start = paperBounds.at(region[0] / REGION_UNITS, region[1] / REGION_UNITS)
                val end = paperBounds.at(region[2] / REGION_UNITS, region[3] / REGION_UNITS)
                val expected = listOf(start.x, start.y, end.x, end.y)
                expected.zip(visible).all { (x, y) ->
                    abs(x.roundToInt() - y) <= HIGHLIGHT_TOLERANCE_PX
                }
            }
        ) {
            "PDF highlight on page $page does not match the saved region: $highlight"
        }
        check(ui.find("加入当前画布")?.let(::nearestClickable)?.isEnabled != true)
    }

    private fun linkCard() {
        val module = facts.nodes(facts.canvas("DeviceMindmap")).first().getString("module")
        val blank = blankCanvasSpot()
        gestures.move(blank, blank, longPress = true)
        ui.awaitText("粘贴链接卡")
        ui.fill(0, "[Target](phosmesh://module/$module)")
        ui.click("创建链接卡")
        facts.awaitGraph("link placed") { facts.nodes(canvas).size == finalCards }
        ui.dismissOptionalNotice()
        ui.openStudyCardTitle("Target")
        ui.awaitText(DETAIL_BACK)
        ui.click("返回画布")
        ui.awaitText("画布操作区")
    }

    private fun blankCanvasSpot(): PointF {
        val board = ui.bounds("画布操作区")
        val cards =
            ui.nodes()
                .filter { it.contentDescription?.startsWith(paper.name) == true }
                .map {
                    Rect().also { bounds ->
                        it.getBoundsInScreen(bounds)
                        bounds.inset(-CARD_MARGIN, -CARD_MARGIN)
                    }
                }
        return BLANK_ROWS.asSequence()
            .flatMap { y -> BLANK_COLUMNS.asSequence().map { x -> board.at(x, y) } }
            .first { point -> cards.none { it.contains(point.x.toInt(), point.y.toInt()) } }
    }
}

private const val PINCH_Y = 0.30f
private const val PINCH_RADIUS = 0.18f
private const val PINCH_SCALE = 1.33f
private const val MIN_ZOOM_GROWTH = 1.1f
private const val SCROLL_X = 0.45f
private const val SCROLL_FROM = 0.70f
private const val SCROLL_TO = 0.15f
private const val OPEN_QUICK_EDITOR_DP = 96f

private fun Rect.at(x: Float, y: Float) = PointF(left + x * width(), top + y * height())

private fun verifyPaperEditorRouting(
    ui: UiDriver,
    gestures: Gestures,
    context: Context,
    log: ProbeLog,
) {
    if (context.resources.configuration.screenWidthDp < SPLIT_WIDTH_DP) return
    val density = context.resources.displayMetrics.density
    log.check("PDF yields to both editor entries and restores the reading position") {
        if (ui.toolSelected("新建点")) ui.click("新建点")
        ui.click("上一页")
        ui.awaitText("第 2 / 3 页")
        val page = ui.bounds("PDF 页面")
        val center = PointF(page.exactCenterX(), page.top + page.height() * PINCH_Y)
        gestures.zoom(center, page.width() * PINCH_RADIUS, PINCH_SCALE)
        awaitCondition("PDF page zoomed before editing") {
            ui.find("PDF 页面")?.let { node ->
                Rect().also(node::getBoundsInScreen).height() > page.height() * MIN_ZOOM_GROWTH
            } == true
        }
        val zoomedHeight = ui.bounds("PDF 页面").height()

        ui.click("Study.pdf · 第 3 页")
        ui.click("编辑")
        ui.awaitText(DETAIL_BACK)
        check(ui.find("PDF 阅读区") == null)
        ui.scrollTo("文中链接 · 1")
        ui.click("文中链接 · 1")
        ui.scrollTo("打开链接 · Study.pdf")
        ui.click("打开链接 · Study.pdf")
        ui.awaitText("PDF 页面")
        ui.click("关闭原文")
        ui.awaitText(DETAIL_BACK)
        ui.click("返回画布")
        verifyResumedPaper(ui, zoomedHeight)

        ui.click("Study.pdf · 第 3 页")
        val handle = ui.bounds("上拉展开快捷编辑")
        val start = PointF(handle.exactCenterX(), handle.exactCenterY())
        gestures.move(start, PointF(start.x, start.y - OPEN_QUICK_EDITOR_DP * density))
        ui.awaitText("快捷编辑")
        ui.click("展开完整编辑器 ↗")
        ui.awaitText(DETAIL_BACK)
        check(ui.find("PDF 阅读区") == null)
        ui.click("返回画布")
        verifyResumedPaper(ui, zoomedHeight)
    }
}

private fun verifyResumedPaper(ui: UiDriver, zoomedHeight: Int) {
    ui.awaitText("第 2 / 3 页")
    check(abs(ui.bounds("PDF 页面").height() - zoomedHeight) <= HIGHLIGHT_TOLERANCE_PX)
}

private fun browsePaper(ui: UiDriver, gestures: Gestures, stablePaperBounds: () -> Rect) {
    val page = stablePaperBounds()
    val pane = ui.bounds("PDF 阅读区")
    check(abs(page.left - pane.left) <= HIGHLIGHT_TOLERANCE_PX)
    check(abs(page.right - pane.right) <= HIGHLIGHT_TOLERANCE_PX)
    val pinchCenter = page.at(0.5f, PINCH_Y)
    val pinchRadius = pane.width() * PINCH_RADIUS
    gestures.zoom(pinchCenter, pinchRadius, PINCH_SCALE)
    awaitCondition("PDF zoom enlarges the page") {
        ui.find("PDF 页面")?.let { node ->
            val bounds = Rect().also(node::getBoundsInScreen)
            bounds.height() > page.height() * MIN_ZOOM_GROWTH
        } == true
    }
    gestures.zoom(pinchCenter, pinchRadius, 1f / PINCH_SCALE)
    repeat(2) {
        if (ui.find("第 1 / 3 页") != null) {
            gestures.move(pane.at(SCROLL_X, SCROLL_FROM), pane.at(SCROLL_X, SCROLL_TO))
        }
    }
    val laterPages = listOf("第 2 / 3 页", "第 3 / 3 页")
    awaitCondition("continuous PDF scrolling leaves the first page") {
        laterPages.any { ui.find(it) != null }
    }
    ui.click(laterPages.first { ui.find(it) != null })
    ui.awaitText("跳转页码")
    ui.fill(0, "2")
    ui.click("跳转")
    ui.awaitText("第 2 / 3 页")
    ui.awaitText("PDF 页面")
}

private val TEXT_SAMPLES =
    listOf(
        TextExcerptSample(4..6),
        TextExcerptSample(9..10, rightColumn = true),
        TextExcerptSample(14..15, reverse = true),
    )
private const val TEXT_PAGE = 2
private const val IMAGE_PAGE = 3
private const val REGION_UNITS = 10_000f
private const val HIGHLIGHT_TOLERANCE_PX = 4
private val REGION_TITLE = Regex("""#page=(\d+) "phosmesh-pdf-region-v1:(\d+),(\d+),(\d+),(\d+)"""")

private fun savedRegion(body: String, page: Int): List<Int> {
    val match = checkNotNull(REGION_TITLE.find(body)) { "Missing PDF region" }
    check(match.groupValues[1].toInt() == page)
    return match.groupValues.drop(2).map(String::toInt)
}

private const val GUTTER_LEFT = 291f
private const val GUTTER = 305f
private const val COLUMN_EDGE_MARGIN = 22f
private const val ROW_ASCENT = 17f
private const val ROW_DESCENT = 4f
private const val PAPER_LAYOUT_SETTLE_MS = 350L
private const val FIGURE_LEFT = 0.50f
private const val FIGURE_TOP = 0.06f
private const val FIGURE_RIGHT = 0.92f
private const val FIGURE_BOTTOM = 0.44f
private val BLANK_COLUMNS = listOf(0.16f, 0.85f, 0.35f, 0.65f)
private val BLANK_ROWS = listOf(0.46f, 0.27f, 0.70f)
private const val CARD_MARGIN = 36
private const val SPLIT_WIDTH_DP = 600
private const val FINAL_CARDS = 6
private val PAGE_SIZE = android.util.Size(600, 800)
private val FIGURE = android.graphics.RectF(315f, 70f, 520f, 240f)
private const val CAPTION_BASELINE = 265f
private const val LEFT_MARGIN = 54f
private const val RIGHT_COLUMN = 320f
private const val TOP_MARGIN = 40f
private const val LINE_HEIGHT = 22f
private const val LINES_PER_PAGE = 30
private const val PAGES = 3
private const val TYPE_SIZE = 14f

private data class TextExcerptSample(
    val rows: IntRange,
    val rightColumn: Boolean = false,
    val reverse: Boolean = false,
) {
    fun corners(bounds: Rect): Pair<PointF, PointF> {
        val left = if (rightColumn) GUTTER else COLUMN_EDGE_MARGIN
        val right = if (rightColumn) PAGE_SIZE.width - COLUMN_EDGE_MARGIN else GUTTER
        val start = bounds.pdfPoint(left, rowBaseline(rows.first) - ROW_ASCENT)
        val end = bounds.pdfPoint(right, rowBaseline(rows.last) + ROW_DESCENT)
        return if (reverse) end to start else start to end
    }

    fun expectedQuote(): String =
        rows.joinToString("\n") { row ->
            "> " + paperLine(TEXT_PAGE, row, rightColumn).replace(".", "\\.")
        }
}

private fun Rect.pdfPoint(x: Float, y: Float) =
    PointF(left + x * width() / PAGE_SIZE.width, top + y * height() / PAGE_SIZE.height)

private fun rowBaseline(row: Int): Float = TOP_MARGIN + row * LINE_HEIGHT

private fun paperLine(page: Int, row: Int, rightColumn: Boolean): String =
    when {
        rightColumn -> "Right column sample $row."
        row in TEXT_SAMPLES.last().rows -> "双栏摘录 $row 保留原字。"
        else -> "Paragraph $row on page $page. Left column."
    }

private fun writePaper(file: File) {
    val doc = PdfDocument()
    try {
        for (number in 1..PAGES) {
            val page =
                doc.startPage(
                    PdfDocument.PageInfo.Builder(PAGE_SIZE.width, PAGE_SIZE.height, number).create()
                )
            val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = TYPE_SIZE }
            for (i in 1..LINES_PER_PAGE) {
                page.canvas.drawText(
                    paperLine(number, i, rightColumn = false),
                    LEFT_MARGIN,
                    rowBaseline(i),
                    ink,
                )
                page.canvas.drawText(
                    paperLine(number, i, rightColumn = true),
                    RIGHT_COLUMN,
                    rowBaseline(i),
                    ink,
                )
            }
            if (number == 1) drawPaperDetailMark(page.canvas, ink)
            if (number == PAGES) {
                ink.color = android.graphics.Color.BLUE
                page.canvas.drawRect(FIGURE, ink)
                drawScannedLabel(page.canvas, FIGURE)
                page.canvas.drawText(
                    "Figure 1. Diagram and legend",
                    FIGURE.left,
                    CAPTION_BASELINE,
                    ink,
                )
            }
            doc.finishPage(page)
        }
        file.outputStream().use(doc::writeTo)
    } finally {
        doc.close()
    }
}

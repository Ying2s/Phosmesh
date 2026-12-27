package com.dian.devicecheck

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.os.SystemClock
import android.util.Size
import kotlin.math.abs
import kotlin.math.roundToInt

private const val FIT_TOLERANCE_PX = 4
private const val DETAIL_MARK_X = 300f
private const val DETAIL_MARK_Y = 240f
private const val DETAIL_MARK_HALF = 12f
private const val DETAIL_CHANNEL_HIGH = 200
private const val DETAIL_CHANNEL_LOW = 60
private const val DETAIL_PINCH_RADIUS = 0.11f
private const val DETAIL_ZOOM = 3f
private const val DETAIL_PAN = 0.10f
private const val READING_POSITION_SETTLE_MS = 500L

internal fun drawPaperDetailMark(canvas: Canvas, paint: Paint) {
    val previous = paint.color
    paint.color = Color.MAGENTA
    canvas.drawRect(
        DETAIL_MARK_X - DETAIL_MARK_HALF,
        DETAIL_MARK_Y - DETAIL_MARK_HALF,
        DETAIL_MARK_X + DETAIL_MARK_HALF,
        DETAIL_MARK_Y + DETAIL_MARK_HALF,
        paint,
    )
    paint.color = previous
}

internal fun verifyPaperDetail(
    ui: UiDriver,
    gestures: Gestures,
    pageSize: Size,
    stablePaperBounds: () -> Rect,
    log: ProbeLog,
) =
    log.check("high zoom redraws the visible PDF region and keeps its page coordinates") {
        ui.dismissOptionalNotice()
        val page = stablePaperBounds()
        val pane = ui.bounds("PDF 阅读区")
        val marker =
            PointF(
                page.left + DETAIL_MARK_X * page.width() / pageSize.width,
                page.top + DETAIL_MARK_Y * page.height() / pageSize.height,
            )
        val radius = pane.width() * DETAIL_PINCH_RADIUS
        check(!ui.hasPaperDetail())
        gestures.zoom(marker, radius, DETAIL_ZOOM)
        awaitCondition("sharp PDF region displays the original vector mark at the pinch anchor") {
            ui.hasPaperDetail() && gestures.hasDetailMark(marker)
        }
        val panned = PointF(marker.x + pane.width() * DETAIL_PAN, marker.y)
        gestures.zoom(marker, radius, 1f, endCenter = panned)
        awaitCondition("sharp PDF region follows horizontal pan") {
            ui.hasPaperDetail() && gestures.hasDetailMark(panned)
        }
        gestures.zoom(panned, radius * DETAIL_ZOOM, 1f / DETAIL_ZOOM)
        awaitCondition("fit-scale PDF returns to its whole-page preview") {
            !ui.hasPaperDetail() &&
                abs(ui.bounds("PDF 页面").width() - pane.width()) <= FIT_TOLERANCE_PX
        }
    }

private fun UiDriver.hasPaperDetail(): Boolean =
    find("PDF 页面")?.stateDescription?.toString() == "可见区域已高清重绘"

private fun Gestures.hasDetailMark(at: PointF): Boolean {
    val screenshot = screenshot()
    try {
        val color = screenshot.getPixel(at.x.roundToInt(), at.y.roundToInt())
        return Color.red(color) > DETAIL_CHANNEL_HIGH &&
            Color.blue(color) > DETAIL_CHANNEL_HIGH &&
            Color.green(color) < DETAIL_CHANNEL_LOW
    } finally {
        screenshot.recycle()
    }
}

internal fun verifyPaperSearchAndResume(
    ui: UiDriver,
    paperTitle: String,
    stablePaperBounds: () -> Rect,
    log: ProbeLog,
) =
    log.check("PDF search jumps to the matching page and reopening resumes there") {
        ui.click("搜索 PDF")
        ui.awaitText("PDF 搜索词")
        ui.fill(0, "Paragraph 4 on page 1")
        ui.click("下一处匹配")
        ui.awaitText("第 1 / 3 页")
        ui.awaitText("1/1")
        ui.fill(0, "Paragraph 4 on page 3", currentText = "Paragraph 4 on page 1")
        ui.click("下一处匹配")
        ui.awaitText("第 3 / 3 页")
        ui.awaitText("1/1")
        ui.click("关闭搜索")
        stablePaperBounds()
        SystemClock.sleep(READING_POSITION_SETTLE_MS)
        ui.click("关闭原文")
        if (ui.toolSelected("新建点")) ui.click("新建点")
        ui.openStudyCardTitle(paperTitle)
        ui.awaitText("第 3 / 3 页")
        ui.click("上一页")
        ui.awaitText("第 2 / 3 页")
    }

internal fun UiDriver.openStudyCardTitle(title: String) {
    clickMatching("linked card title $title") {
        nodes().filter { node ->
            val label = node.actionList.any { it.label?.toString() == "打开卡片链接" }
            node.isVisibleToUser && node.text?.toString() == title && label
        }
    }
}

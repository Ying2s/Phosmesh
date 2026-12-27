package com.dian.devicecheck

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF

private const val SCAN_TIMEOUT_MS = 60_000L
private const val LABEL_WIDTH = 600
private const val LABEL_HEIGHT = 200
private const val LABEL_SIZE = 60f

internal fun drawScannedLabel(canvas: Canvas, bounds: RectF) {
    val raster = Bitmap.createBitmap(LABEL_WIDTH, LABEL_HEIGHT, Bitmap.Config.ARGB_8888)
    raster.eraseColor(Color.WHITE)
    val ink =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = LABEL_SIZE
            textAlign = Paint.Align.CENTER
        }
    Canvas(raster).drawText("光脉日记  Sunrise", LABEL_WIDTH / 2f, LABEL_HEIGHT / 2f, ink)
    val height = bounds.width() * LABEL_HEIGHT / LABEL_WIDTH
    canvas.drawBitmap(
        raster,
        null,
        RectF(bounds.left, bounds.top, bounds.right, bounds.top + height),
        null,
    )
}

internal fun verifyOfflinePaperSearch(ui: UiDriver, log: ProbeLog) =
    log.check("local OCR locates raster-only text on a mixed PDF page") {
        ui.click("PDF 更多功能")
        val rebuild = ui.find("重新识别全文") != null
        ui.click(if (rebuild) "重新识别全文" else "离线识别全文")
        awaitCondition("offline index becomes searchable", SCAN_TIMEOUT_MS) {
            ui.find("PDF 搜索词") != null
        }
        ui.fill(0, "Sunrise")
        ui.click("下一处匹配")
        ui.awaitText("第 3 / 3 页")
        ui.awaitText("1/1")
        ui.click("关闭搜索")
    }

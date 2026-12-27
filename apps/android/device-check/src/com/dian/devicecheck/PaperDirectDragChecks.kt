package com.dian.devicecheck

import android.graphics.Bitmap
import android.graphics.PointF

private const val PAPER_GATHER_HOLD_MS = 480L

internal fun verifyDirectPaperTextDrag(
    ui: UiDriver,
    facts: FixtureFacts,
    gestures: Gestures,
    drag: PaperTextDragProbe,
    log: ProbeLog,
): String {
    lateinit var saved: String
    log.check("dropping long-pressed PDF text onto a module saves it as a child") {
        ui.click("浏览")
        gestures.move(drag.word, drag.word, longPress = true)
        ui.awaitText("选区起点拖柄")
        ui.awaitText("选区终点拖柄")
        val before = facts.graphSource()
        val modules = facts.nodes(drag.canvas).map { it.getString("module") }.toSet()
        val files = facts.root.list().orEmpty().toSet()

        val reader = ui.bounds("PDF 阅读区")
        val outside = PointF(reader.exactCenterX(), reader.exactCenterY())
        gestures.move(drag.word, outside)
        check(
            facts.quiet() &&
                facts.graphSource() == before &&
                facts.root.list().orEmpty().toSet() == files
        )

        val parent = ui.canvasNodeBounds(drag.parentTitle)
        var held: Bitmap? = null
        try {
            gestures.move(
                drag.word,
                PointF(parent.exactCenterX(), parent.exactCenterY()),
                holdBeforeUpMs = PAPER_GATHER_HOLD_MS,
            ) {
                held = gestures.screenshot()
            }
            facts.awaitGraph("direct PDF text drop creates one module") {
                facts.nodes(drag.canvas).size == modules.size + 1
            }
            val node = facts.nodes(drag.canvas).single { it.getString("module") !in modules }
            check(node.getString("parent") == drag.parentId)
            val note = facts.note(node.getString("module"))
            check(facts.root.list().orEmpty().toSet() - files == setOf(note.name))
            check(node.getString("shape") == "rounded_rectangle")
            checkNotNull(held).saveEvidence(facts, "pdf-excerpt-held-dot-matrix")
            saved = note.readText().substringAfter("\n---\n")
        } finally {
            held?.recycle()
        }
        check(saved.substringBefore("\n\n").trimEnd() == "> Paragraph") {
            "Expected the word Paragraph"
        }
        ui.awaitText("第 2 / 3 页")
        ui.awaitText("模块与画布关联已保存")
        gestures.capture(facts, "pdf-excerpt-notice-dot-matrix")
        ui.dismissOptionalNotice()
    }
    return saved
}

internal data class PaperTextDragProbe(
    val canvas: String,
    val word: PointF,
    val parentTitle: String,
    val parentId: String,
)

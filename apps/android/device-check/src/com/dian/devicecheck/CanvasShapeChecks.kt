package com.dian.devicecheck

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import java.io.File

private const val PNG_QUALITY = 100
private const val MEDIUM_NODE_SIZE = 160.0
private const val RESIZE_TRAVEL = 48f
private const val RESIZE_ZOOM = 1.5f
private const val ZOOM_RADIUS = 75f
private const val ZOOMED_RESIZE_TRAVEL = 120f
private const val MIN_RESIZE_FOLLOW_RATIO = 0.6f
private const val GEOMETRY_EPSILON = 0.000001

internal class CanvasShapeChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val gestures: Gestures,
    private val context: Context,
) {
    private val child = facts.canvas("DeviceChild")
    private val owner =
        facts.graph().getJSONObject("canvases").getJSONObject(child).getString("owner")
    private val module =
        facts.graph().getJSONObject("occurrences").getJSONObject(owner).getString("module")

    fun resize() {
        ui.scrollTo("调整大小")
        ui.click("调整大小")
        val before = facts.graph().getJSONObject("occurrences").getJSONObject(owner)
        val handle = ui.bounds("调整宽度")
        val start = PointF(handle.exactCenterX(), handle.exactCenterY())
        gestures.move(start, PointF(start.x + RESIZE_TRAVEL, start.y))
        facts.awaitGraph("resized circle") {
            it.getJSONObject("occurrences").getJSONObject(owner).getDouble("width") >
                MEDIUM_NODE_SIZE
        }
        val changed = facts.graph().getJSONObject("occurrences").getJSONObject(owner)
        check(changed.getDouble("width") == changed.getDouble("height"))
        check(changed.getBoolean("pinned") == before.getBoolean("pinned"))
        check(
            kotlin.math.abs(
                changed.getDouble("x") + changed.getDouble("width") / 2 -
                    before.getDouble("x") -
                    before.getDouble("width") / 2
            ) < GEOMETRY_EPSILON
        )
        ui.scrollTo("撤销")
        ui.click("撤销")
        facts.awaitGraph("undo resize") {
            it.getJSONObject("occurrences").getJSONObject(owner).getDouble("width") ==
                MEDIUM_NODE_SIZE
        }
        ui.scrollTo("重做")
        ui.click("重做")
        facts.awaitGraph("redo resize") {
            it.getJSONObject("occurrences").getJSONObject(owner).getDouble("width") ==
                changed.getDouble("width")
        }
        ui.click("RootShared")
        ui.scrollTo("调整大小")
        ui.click("调整大小")
    }

    fun zoomedResize() {
        val bounds = ui.canvasNodeBounds("RootShared")
        val center = PointF(bounds.exactCenterX(), bounds.exactCenterY())
        gestures.zoom(center, ZOOM_RADIUS, RESIZE_ZOOM)
        val before =
            facts.graph().getJSONObject("occurrences").getJSONObject(owner).getDouble("width")
        val handle = ui.bounds("调整宽度")
        val start = PointF(handle.exactCenterX(), handle.exactCenterY())
        gestures.move(start, PointF(start.x + ZOOMED_RESIZE_TRAVEL, start.y))
        facts.awaitGraph("zoomed resize saved") {
            it.getJSONObject("occurrences").getJSONObject(owner).getDouble("width") > before
        }
        awaitCondition("resized edge follows the physical pointer") {
            ui.bounds("调整宽度").exactCenterX() - start.x >
                ZOOMED_RESIZE_TRAVEL * MIN_RESIZE_FOLLOW_RATIO
        }
        gestures.zoom(center, ZOOM_RADIUS, 1 / RESIZE_ZOOM)
        ui.click("收起")
        ui.click("RootShared")
    }

    fun presets() {
        val source = facts.note(module).readText()
        selectShapeInDetail("圆角矩形", "rounded_rectangle")
        if (ui.find("调整高度") == null) {
            ui.scrollTo("调整大小")
            ui.click("调整大小")
        }
        gestures.capture(facts, "canvas-rounded")
        verifyIndependentHeightResize()
        selectShapeInDetail("胶囊", "capsule")
        gestures.capture(facts, "canvas-capsule")
        selectShapeInDetail("圆形", "circle") { node ->
            node.getString("shape") == "circle" &&
                node.getDouble("width") == node.getDouble("height")
        }
        if (ui.find("收起") == null) ui.click("RootShared")
        check(facts.note(module).readText() == source)
        check(ui.nodes().none { it.isEditable })
        check(ui.texts().any { it.contains("Original body 0") })
    }

    private fun selectShapeInDetail(
        label: String,
        expectedShape: String,
        predicate: (org.json.JSONObject) -> Boolean = { it.getString("shape") == expectedShape },
    ) {
        if (ui.find("编辑") == null) ui.click("RootShared")
        ui.click("编辑")
        ui.awaitText(DETAIL_BACK)
        ui.scrollTo(label)
        ui.click(label)
        facts.awaitGraph("$expectedShape preset") {
            predicate(it.getJSONObject("occurrences").getJSONObject(owner))
        }
        ui.click("返回画布")
        ui.awaitText("RootShared")
        if (ui.find("编辑") == null) ui.click("RootShared")
    }

    private fun verifyIndependentHeightResize() {
        val before = facts.graph().getJSONObject("occurrences").getJSONObject(owner)
        val handle = ui.bounds("调整高度")
        val from = PointF(handle.exactCenterX(), handle.exactCenterY())
        gestures.move(from, PointF(from.x, from.y + RESIZE_TRAVEL))
        facts.awaitGraph("rectangle independent height") {
            it.getJSONObject("occurrences").getJSONObject(owner).getDouble("height") >
                before.getDouble("height")
        }
        val after = facts.graph().getJSONObject("occurrences").getJSONObject(owner)
        check(after.getDouble("width") == before.getDouble("width"))
        check(after.getBoolean("pinned") == before.getBoolean("pinned"))
        check(
            kotlin.math.abs(
                after.getDouble("y") + after.getDouble("height") / 2 -
                    before.getDouble("y") -
                    before.getDouble("height") / 2
            ) < GEOMETRY_EPSILON
        )
    }

    fun hit() {
        val before = facts.graphSource()
        val source = facts.note(module).readText()
        ui.click("收起")
        val bounds = ui.canvasNodeBounds("RootShared")
        val inset = context.resources.displayMetrics.density
        val corner = PointF(bounds.left + inset, bounds.top + inset)
        gestures.move(corner, corner)
        check(ui.find("颜色") == null)
        val center = PointF(bounds.exactCenterX(), bounds.exactCenterY())
        gestures.move(center, center)
        ui.awaitText("颜色")
        check(ui.nodes().none { it.isEditable })
        check(facts.graphSource() == before && facts.note(module).readText() == source)
        gestures.capture(facts, "canvas-circle-preview")
    }
}

internal fun Gestures.capture(facts: FixtureFacts, name: String) {
    val bitmap = screenshot()
    try {
        bitmap.saveEvidence(facts, name)
    } finally {
        bitmap.recycle()
    }
}

internal fun Bitmap.saveEvidence(facts: FixtureFacts, name: String) {
    File(facts.root, "$name.png").outputStream().use {
        check(compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it))
    }
}

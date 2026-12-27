package com.dian.devicecheck

import android.graphics.PointF

private const val REFERENCE_SCALE = 50
private const val TARGET_ROW = 0.69f

internal fun checkCrossCanvasReference(ui: UiDriver, facts: FixtureFacts, gestures: Gestures) {
    val before = facts.graphSource()
    val old = facts.graph()
    val destination = facts.canvas("DeviceChild")
    val original = facts.nodes(destination).map { it.getString("id") }.toSet()
    val bindings = old.getJSONObject("relation_bindings")
    ui.awaitStableViewport()
    if (ui.toolSelected("连线")) ui.click("连线")
    ui.awaitText("多选")
    ui.zoomTo(REFERENCE_SCALE)
    ui.awaitStableViewport()
    val sourceBounds = ui.canvasNodeBounds("RootShared")
    previewOnChild(ui, gestures, facts)
    ui.click("取消引用")
    ui.click("返回上一画布 · DeviceMindmap")
    ui.awaitText("Branch")
    ui.awaitStableViewport()
    check(ui.canvasNodeBounds("RootShared") == sourceBounds)
    check(facts.quiet() && facts.graphSource() == before)
    previewOnChild(ui, gestures, facts)
    ui.click("确认引用")
    facts.awaitGraph("internal displays reference the same relations") { graph ->
        graph.getJSONObject("relation_bindings").length() == bindings.length() * 2
    }
    val after = facts.graph()
    val added = facts.nodes(destination).filter { it.getString("id") !in original }
    check(added.size == 2)
    val parent = added.single { it.isNull("parent") }
    check(added.single { !it.isNull("parent") }.getString("parent") == parent.getString("id"))
    check(
        old.getJSONObject("shared_relations").toString() ==
            after.getJSONObject("shared_relations").toString()
    )
    val next = after.getJSONObject("relation_bindings")
    for (key in bindings.keys()) {
        check(next.getString(key) == bindings.getString(key))
        check(next.keys().asSequence().count { next.getString(it) == bindings.getString(key) } == 2)
    }
    ui.scrollTo("撤销")
    ui.click("撤销")
    awaitCondition("one undo restores both canvases") {
        facts.quiet() && facts.graphSource() == before
    }
}

private fun previewOnChild(ui: UiDriver, gestures: Gestures, facts: FixtureFacts) {
    ui.scrollTo("多选")
    ui.click("多选")
    ui.click("RootShared")
    ui.click("Branch")
    ui.awaitText("已选 2 个点")
    ui.click("引用")
    ui.awaitText("DeviceChild")
    ui.awaitStableViewport()
    gestures.capture(facts, "reference-destination")
    ui.click("DeviceChild")
    ui.awaitText("取消引用")
    ui.zoomTo(REFERENCE_SCALE)
    ui.awaitStableViewport()
    val area = ui.bounds("画布操作区")
    gestures.tap(PointF(area.exactCenterX(), area.top + area.height() * TARGET_ROW))
    ui.awaitText("引用 2 个点")
    ui.awaitStableViewport()
    gestures.capture(facts, "reference-preview")
}

internal fun checkGlobalPointDeletion(ui: UiDriver, facts: FixtureFacts) {
    ui.click("返回上一画布 · DeviceMindmap")
    ui.awaitText("Branch")
    ui.awaitStableViewport()
    val before = facts.graphSource()
    val branch =
        facts.nodes(facts.canvas("DeviceMindmap")).single {
            it.getString("id").endsWith("000000000002")
        }
    val id = branch.getString("module")
    val body = facts.note(id).readText()
    ui.scrollTo("删除", backwards = true)
    ui.click("删除")
    ui.click("Branch")
    ui.awaitText("范围：全局模块及所有引用分支")
    check(facts.graphSource() == before && facts.note(id).readText() == body)
    ui.click("确认移入回收站")
    facts.awaitGraph("deleted module is absent from all canvases and the relation catalog") { graph
        ->
        !facts.note(id).exists() &&
            graph.getJSONObject("occurrences").objects().none { it.getString("module") == id } &&
            graph.getJSONObject("shared_relations").objects().none {
                it.getString("from") == id || it.getString("to") == id
            }
    }
    ui.awaitText("已移入回收站")
    ui.scrollTo("撤销")
    ui.click("撤销")
    awaitCondition("restoring a module restores its Markdown and relation identities") {
        facts.quiet() &&
            facts.note(id).isFile &&
            facts.note(id).readText() == body &&
            facts.graphSource() == before
    }
}

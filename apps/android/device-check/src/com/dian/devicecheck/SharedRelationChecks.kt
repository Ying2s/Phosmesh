package com.dian.devicecheck

internal fun checkSharedRelation(ui: UiDriver, facts: FixtureFacts) {
    val before = facts.graphSource()
    val old = facts.graph()
    val id = old.getJSONObject("relationship_curves").keys().asSequence().single()
    ui.scrollTo("名称")
    ui.click("名称")
    ui.awaitText("关联名称")
    ui.click("取消")
    check(facts.quiet() && facts.graphSource() == before)
    ui.click("名称")
    ui.fill(0, "Reference")
    ui.click("升级并保存")
    facts.awaitGraph("shared name stored against the old edge identity") {
        it.optJSONObject("shared_relations")?.optJSONObject(id)?.optString("name") == "Reference"
    }
    val named = facts.graphSource()
    val graph = facts.graph()
    check(graph.getJSONObject("relation_bindings").getString(id) == id)
    for (key in
        listOf(
            "relationships",
            "relationship_curves",
            "relationship_anchors",
            "free_lines",
            "occurrences",
        )) {
        check(graph.getJSONObject(key).toString() == old.getJSONObject(key).toString()) {
            "Upgrade changed $key"
        }
    }
    ui.awaitText("反转方向")
    ui.scrollTo("更多", backwards = true)
    ui.click("更多")
    ui.click("从本画布移除")
    facts.awaitGraph("last display hidden without deleting the relation") {
        !it.getJSONObject("relationships").has(id) &&
            !it.getJSONObject("relation_bindings").has(id) &&
            it.getJSONObject("shared_relations").has(id)
    }
    ui.scrollTo("撤销")
    ui.click("撤销")
    awaitCondition("one undo restores the local curve and anchors") {
        facts.quiet() && facts.graphSource() == named
    }
}

internal fun checkParallelRelations(ui: UiDriver, facts: FixtureFacts, gestures: Gestures) {
    val before = facts.graphSource()
    val prior = facts.graph().getJSONObject("relationships").length()
    ui.awaitStableViewport()
    ui.scrollTo("连线", backwards = true)
    if (!ui.toolSelected("连线")) ui.click("连线")
    ui.awaitText("普通关联")
    ui.click("双向关联")
    ui.awaitText("升级到关系语义格式 7")
    ui.click("取消")
    ui.awaitText("普通关联")
    check(facts.quiet() && facts.graphSource() == before)
    ui.click("双向关联")
    ui.click("确认升级并选用")
    facts.awaitGraph("semantic schema enabled") { it.getInt("schema") == SEMANTIC_SCHEMA }
    ui.awaitStableViewport()
    gestures.capture(facts, "semantic-presets")
    ui.click("RootShared")
    ui.click("Branch")
    facts.awaitGraph("two parallel relationships") {
        it.getJSONObject("relationships").length() == prior + 1 &&
            it.getJSONObject("shared_relations").length() == prior + 1
    }
    val linked = facts.graphSource()
    ui.awaitText("关联标签 · 双向关联")
    ui.click("RootShared")
    ui.click("Branch")
    awaitCondition("duplicate semantic edge selected") { ui.texts().any { it.contains("已有同向连线") } }
    ui.awaitText("展开多重关系 · 共 2 条")
    ui.click("展开多重关系 · 共 2 条")
    ui.awaitText("选择关联 · Reference")
    ui.awaitText("选择关联 · 双向关联")
    ui.awaitStableViewport()
    gestures.capture(facts, "parallel-relations")
    ui.click("选择关联 · Reference")
    ui.click("收起多重关系")
    ui.awaitText("关联标签 · Reference")
    check(facts.quiet() && facts.graphSource() == linked)
    ui.click("删除连线")
    ui.awaitText("确认移除影响")
    ui.click("取消，返回")
    check(facts.quiet() && facts.graphSource() == linked)
    ui.click("删除连线")
    ui.click("确认移入回收站")
    facts.awaitGraph("only the named relation is retired") { graph ->
        val shared = graph.getJSONObject("shared_relations").objects()
        shared.size == prior &&
            shared.none { it.optString("name") == "Reference" } &&
            shared.any { it.optString("preset") == "bidirectional" }
    }
    ui.scrollTo("撤销")
    ui.click("撤销")
    awaitCondition("undo restores both parallel relations") {
        facts.quiet() && facts.graphSource() == linked
    }
}

private const val SEMANTIC_SCHEMA = 7

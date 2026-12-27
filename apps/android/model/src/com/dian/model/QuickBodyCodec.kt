package com.dian.model

/** Pure Markdown segment splicing and inline syntax helpers for quick editing. */
object QuickBodyCodec {
    private const val MARKER_PREFIX = "<!-- dian:block:"

    fun extractSegments(
        body: String,
        plan: QuickBodyEditability.MarkedSegments,
    ): List<QuickSegmentPatch>? {
        val result = ArrayList<QuickSegmentPatch>(plan.segments.size)
        var cursor = 0
        var valid = body.endsWith(plan.suffix)
        for (index in plan.segments.indices) {
            if (!valid) break
            val segment = plan.segments[index]
            if (!body.startsWith(segment.prefix, startIndex = cursor)) {
                valid = false
            } else {
                cursor += segment.prefix.length
                val end = nextBoundary(body, cursor, plan, index)
                if (end == null) {
                    valid = false
                } else {
                    val raw = body.substring(cursor, end)
                    if (raw.contains(MARKER_PREFIX)) {
                        valid = false
                    } else {
                        result.add(QuickSegmentPatch(segment.id, raw))
                        cursor = end
                    }
                }
            }
        }
        return if (valid && cursor + plan.suffix.length == body.length) result else null
    }

    fun reassemble(
        plan: QuickBodyEditability.MarkedSegments,
        patches: List<QuickSegmentPatch>,
    ): Result<String> {
        var error: WorkspaceFailure? =
            if (patches.size != plan.segments.size) {
                WorkspaceFailure(FailureKind.INPUT, "快捷编辑区块数量不匹配")
            } else {
                null
            }
        val out = StringBuilder()
        for (index in plan.segments.indices) {
            if (error != null) break
            val segment = plan.segments[index]
            val patch = patches[index]
            error =
                when {
                    patch.id != segment.id -> WorkspaceFailure(FailureKind.INPUT, "快捷编辑区块身份不匹配")
                    patch.text.contains(MARKER_PREFIX) ->
                        WorkspaceFailure(FailureKind.INPUT, "快捷编辑区块内不能直接写入段落标记")
                    else -> null
                }
            if (error == null) {
                out.append(segment.prefix)
                out.append(patch.text)
            }
        }
        if (error == null) out.append(plan.suffix)
        return error?.let { Result.failure(it) } ?: Result.success(out.toString())
    }

    fun insertTodoLine(body: String, cursor: Int): Pair<String, Int> {
        val safeCursor = cursor.coerceIn(0, body.length)
        val before = body.substring(0, safeCursor)
        val after = body.substring(safeCursor)
        val marker = "- [ ] "
        val insertion = if (before.isNotEmpty() && !before.endsWith('\n')) "\n$marker" else marker
        return (before + insertion + after) to (safeCursor + insertion.length)
    }

    fun wrapInlineSyntax(
        body: String,
        selectionStart: Int,
        selectionEnd: Int,
        prefix: String,
        suffix: String,
    ): Triple<String, Int, Int> {
        val start = minOf(selectionStart, selectionEnd).coerceIn(0, body.length)
        val end = maxOf(selectionStart, selectionEnd).coerceIn(0, body.length)
        val selected = body.substring(start, end)
        val updated = buildString {
            append(body.substring(0, start))
            append(prefix)
            append(selected)
            append(suffix)
            append(body.substring(end))
        }
        val nextStart = start + prefix.length
        val nextEnd = if (start == end) nextStart else nextStart + selected.length
        return Triple(updated, nextStart, nextEnd)
    }

    fun insertMediaMarkdown(
        body: String,
        quickBody: QuickBodyEditability,
        cursorIndex: Int,
        markdown: String,
    ): Result<String> {
        val snippet = markdown.trim()
        return when {
            snippet.isEmpty() -> Result.success(body)
            quickBody == QuickBodyEditability.FullBody -> {
                val pos = cursorIndex.coerceIn(0, body.length)
                val before = body.substring(0, pos)
                val after = body.substring(pos)
                val prefix = if (before.isNotEmpty() && !before.endsWith('\n')) "\n" else ""
                val suffix = if (after.isNotEmpty() && !after.startsWith('\n')) "\n" else ""
                Result.success(before + prefix + snippet + suffix + after)
            }
            quickBody is QuickBodyEditability.MarkedSegments ->
                insertIntoMarkedSegments(body, quickBody, snippet)
            else -> Result.failure(WorkspaceFailure(FailureKind.INPUT, "当前复杂正文请先在完整编辑器中插入媒体"))
        }
    }

    private fun insertIntoMarkedSegments(
        body: String,
        quickBody: QuickBodyEditability.MarkedSegments,
        snippet: String,
    ): Result<String> {
        val current = extractSegments(body, quickBody)
        return when {
            current == null ->
                Result.failure(WorkspaceFailure(FailureKind.INPUT, "当前段落标记结构已损坏，请先在完整编辑器中处理"))
            current.isEmpty() ->
                Result.failure(WorkspaceFailure(FailureKind.INPUT, "当前无可插入媒体的编辑区块"))
            else -> {
                val updated = current.toMutableList()
                val last = updated.last()
                val nextText =
                    if (last.text.isEmpty() || last.text.endsWith('\n')) last.text + snippet
                    else "${last.text}\n$snippet"
                updated[updated.lastIndex] = last.copy(text = nextText)
                reassemble(quickBody, updated)
            }
        }
    }

    private fun nextBoundary(
        body: String,
        cursor: Int,
        plan: QuickBodyEditability.MarkedSegments,
        index: Int,
    ): Int? {
        if (index + 1 >= plan.segments.size) {
            val end = body.length - plan.suffix.length
            return if (end >= cursor) end else null
        }
        val nextPrefix = plan.segments[index + 1].prefix
        val markerOffset = nextPrefix.indexOf(MARKER_PREFIX)
        val markerStart =
            if (markerOffset >= 0) {
                body.indexOf(nextPrefix.substring(markerOffset), startIndex = cursor)
            } else {
                -1
            }
        val boundary = markerStart - markerOffset
        val validPrefix = markerStart >= 0 && boundary >= cursor
        return if (validPrefix && body.startsWith(nextPrefix, startIndex = boundary)) boundary
        else null
    }
}

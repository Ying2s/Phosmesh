package com.dian.app

import com.dian.model.MediaKind
import com.dian.model.parseStandaloneMediaTarget
import com.dian.model.resolveRelativeMediaAssetPath

internal sealed interface MediaLinePiece {
    data class Text(val text: String) : MediaLinePiece

    data class Media(val block: MarkdownBlock) : MediaLinePiece
}

private data class InlineMediaHit(val start: Int, val end: Int, val block: MarkdownBlock)

internal fun parseMediaBlock(trimmed: String, notePath: String?): MarkdownBlock? =
    parseStandaloneMediaTarget(trimmed, notePath)?.let { parsed ->
        when (parsed.kind) {
            MediaKind.PDF -> null
            MediaKind.IMAGE,
            MediaKind.VIDEO_POSTER ->
                MarkdownBlock.MediaImage(parsed.label, parsed.assetPath, parsed.fallbackAssetPath)
            MediaKind.AUDIO ->
                MarkdownBlock.MediaAudio(parsed.label, parsed.assetPath, parsed.fallbackAssetPath)
            MediaKind.VIDEO ->
                MarkdownBlock.MediaVideo(parsed.label, parsed.assetPath, parsed.fallbackAssetPath)
        }
    }

internal fun splitInlineMediaLine(rawLine: String, notePath: String?): List<MediaLinePiece>? {
    if (!rawLine.contains("](")) return null
    val pieces = ArrayList<MediaLinePiece>()
    var textStart = 0
    var cursor = 0
    var foundMedia = false
    while (cursor < rawLine.length) {
        val next = findNextInlineMedia(rawLine, cursor, notePath)
        if (next == null) {
            cursor++
        } else {
            val before = rawLine.substring(textStart, next.start).trim()
            if (before.isNotEmpty()) pieces.add(MediaLinePiece.Text(before))
            pieces.add(MediaLinePiece.Media(next.block))
            foundMedia = true
            cursor = next.end
            textStart = next.end
        }
    }
    return if (!foundMedia) {
        null
    } else {
        val tail = rawLine.substring(textStart).trim()
        if (tail.isNotEmpty()) pieces.add(MediaLinePiece.Text(tail))
        pieces
    }
}

internal fun appendMixedMediaLine(
    pieces: List<MediaLinePiece>,
    paragraph: MutableList<String>,
    blocks: MutableList<MarkdownBlock>,
    flush: (MutableList<String>, MutableList<MarkdownBlock>) -> Unit,
) {
    pieces.forEach { piece ->
        when (piece) {
            is MediaLinePiece.Text -> paragraph.add(piece.text)
            is MediaLinePiece.Media -> {
                flush(paragraph, blocks)
                if (blocks.size < MAX_PREVIEW_BLOCKS) blocks.add(piece.block)
            }
        }
    }
}

private fun findNextInlineMedia(line: String, index: Int, notePath: String?): InlineMediaHit? {
    val isImage = line[index] == '!' && line.getOrNull(index + 1) == '['
    val bracketStart = if (isImage) index + 1 else if (line[index] == '[') index else -1
    val closeBracket = if (bracketStart >= 0) findMatchingCloseBracket(line, bracketStart) else -1
    val closeParen =
        if (closeBracket >= 0 && line.getOrNull(closeBracket + 1) == '(') {
            findMatchingCloseParen(line, closeBracket + 1)
        } else {
            -1
        }
    val block =
        if (closeParen >= 0) parseMediaBlock(line.substring(index, closeParen + 1), notePath)
        else null
    return block?.let { InlineMediaHit(index, closeParen + 1, it) }
}

private fun findMatchingCloseBracket(line: String, openBracket: Int): Int {
    var i = openBracket + 1
    var found = -1
    while (i < line.length && found < 0) {
        when (line[i]) {
            '\\' -> i += 2
            '[' -> i = line.length
            ']' -> found = i
            else -> i++
        }
    }
    return found
}

private fun findMatchingCloseParen(line: String, openParen: Int): Int {
    var i = openParen + 1
    var inAngles = false
    var found = -1
    while (i < line.length && found < 0) {
        when (line[i]) {
            '\\' -> i += 2
            '<' -> {
                if (i == openParen + 1) inAngles = true
                i++
            }
            '>' -> {
                inAngles = false
                i++
            }
            ')' -> if (!inAngles) found = i else i++
            else -> i++
        }
    }
    return found
}

internal fun resolveRelativeAssetPath(notePath: String?, rawTarget: String): String? =
    resolveRelativeMediaAssetPath(notePath, rawTarget)

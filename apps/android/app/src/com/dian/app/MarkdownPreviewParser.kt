package com.dian.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration

internal const val MAX_PREVIEW_CHARS = 32_768
internal const val MAX_PREVIEW_BLOCKS = 400
private const val HEADING_MAX_LEVEL = 4
private const val CODE_FENCE = "```"
private const val TILDE_FENCE = "~~~"
private const val INDENT_SPACES = "    "
private const val MIN_DIVIDER_CHARS = 3
private const val BULLET_PREFIX_LEN = 2
private const val TODO_PREFIX_LEN = 6

internal sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock

    data class CodeBlock(val language: String, val code: String) : MarkdownBlock

    data class Blockquote(val text: String) : MarkdownBlock

    data class TodoItem(val lineIndex: Int, val checked: Boolean, val text: String) : MarkdownBlock

    data class BulletItem(val text: String) : MarkdownBlock

    data class OrderedItem(val marker: String, val text: String) : MarkdownBlock

    data class Paragraph(val text: String) : MarkdownBlock

    data class MediaImage(
        val alt: String,
        val assetPath: String,
        val fallbackAssetPath: String? = null,
    ) : MarkdownBlock

    data class MediaAudio(
        val label: String,
        val assetPath: String,
        val fallbackAssetPath: String? = null,
    ) : MarkdownBlock

    data class MediaVideo(
        val label: String,
        val assetPath: String,
        val fallbackAssetPath: String? = null,
    ) : MarkdownBlock

    data object Divider : MarkdownBlock
}

internal class InlineStylePalette(
    val codeBackground: Color,
    val codeForeground: Color,
    val linkColor: Color,
    val internalLinkBg: Color,
)

internal fun parseMarkdownBlocks(source: String, notePath: String? = null): List<MarkdownBlock> {
    val lines = source.split('\n')
    val blocks = ArrayList<MarkdownBlock>()
    val paragraph = ArrayList<String>()
    var index = 0
    while (index < lines.size && blocks.size < MAX_PREVIEW_BLOCKS) {
        val raw = lines[index]
        val trimmed = raw.trim()
        val indented = raw.startsWith(INDENT_SPACES) || raw.startsWith("\t")
        index =
            when {
                trimmed.startsWith("<!-- dian:block:") && trimmed.endsWith("-->") -> index + 1
                !indented &&
                    (trimmed.startsWith(CODE_FENCE) || trimmed.startsWith(TILDE_FENCE)) -> {
                    flushParagraph(paragraph, blocks)
                    readCodeBlock(lines, index, blocks)
                }
                trimmed.isEmpty() -> {
                    flushParagraph(paragraph, blocks)
                    index + 1
                }
                indented -> {
                    paragraph.add(raw)
                    index + 1
                }
                else -> {
                    parseNonIndentedLine(index, raw, trimmed, notePath, paragraph, blocks)
                    index + 1
                }
            }
    }
    flushParagraph(paragraph, blocks)
    return blocks
}

private fun parseNonIndentedLine(
    index: Int,
    raw: String,
    trimmed: String,
    notePath: String?,
    paragraph: MutableList<String>,
    blocks: MutableList<MarkdownBlock>,
) {
    val single = parseSingleLineBlock(index, trimmed, notePath)
    if (single != null) {
        flushParagraph(paragraph, blocks)
        blocks.add(single)
        return
    }
    val mixed = splitInlineMediaLine(raw, notePath)
    if (mixed != null) {
        appendMixedMediaLine(mixed, paragraph, blocks, ::flushParagraph)
    } else {
        paragraph.add(raw)
    }
}

private fun flushParagraph(lines: MutableList<String>, blocks: MutableList<MarkdownBlock>) {
    if (lines.isNotEmpty() && blocks.size < MAX_PREVIEW_BLOCKS) {
        blocks.add(MarkdownBlock.Paragraph(lines.joinToString("\n")))
        lines.clear()
    }
}

private fun readCodeBlock(
    lines: List<String>,
    startIndex: Int,
    blocks: MutableList<MarkdownBlock>,
): Int {
    val opening = lines[startIndex].trim()
    val fenceChar = opening.first()
    val fenceLen = opening.takeWhile { it == fenceChar }.length
    val language = opening.drop(fenceLen).trim()
    val body = ArrayList<String>()
    var cursor = startIndex + 1
    while (
        cursor < lines.size &&
            !(lines[cursor].trim().takeWhile { it == fenceChar }.length >= fenceLen &&
                lines[cursor].trim().dropWhile { it == fenceChar }.isEmpty())
    ) {
        body.add(lines[cursor])
        cursor++
    }
    blocks.add(MarkdownBlock.CodeBlock(language, body.joinToString("\n")))
    return if (cursor < lines.size) cursor + 1 else cursor
}

private val BULLET_PREFIXES = listOf("- ", "* ", "+ ")
private val UNCHECKED_PREFIXES = listOf("- [ ] ", "* [ ] ")
private val CHECKED_PREFIXES = listOf("- [x] ", "* [x] ", "- [X] ", "* [X] ")

private fun parseSingleLineBlock(
    lineIndex: Int,
    trimmed: String,
    notePath: String?,
): MarkdownBlock? =
    when {
        trimmed.length >= MIN_DIVIDER_CHARS &&
            listOf('-', '*', '_').any { ch -> trimmed.all { it == ch } } -> MarkdownBlock.Divider
        parseMediaBlock(trimmed, notePath) != null -> parseMediaBlock(trimmed, notePath)
        parseHeading(trimmed) != null -> parseHeading(trimmed)
        trimmed.startsWith("> ") || trimmed == ">" ->
            MarkdownBlock.Blockquote(trimmed.removePrefix(">").trimStart())
        UNCHECKED_PREFIXES.any(trimmed::startsWith) ->
            MarkdownBlock.TodoItem(lineIndex, false, trimmed.drop(TODO_PREFIX_LEN))
        CHECKED_PREFIXES.any(trimmed::startsWith) ->
            MarkdownBlock.TodoItem(lineIndex, true, trimmed.drop(TODO_PREFIX_LEN))
        BULLET_PREFIXES.any(trimmed::startsWith) ->
            MarkdownBlock.BulletItem(trimmed.drop(BULLET_PREFIX_LEN))
        else -> parseOrderedListItem(trimmed)
    }

private fun parseHeading(trimmed: String): MarkdownBlock.Heading? {
    val level = trimmed.takeWhile { it == '#' }.length
    val valid = level in 1..HEADING_MAX_LEVEL && trimmed.getOrNull(level) == ' '
    return if (valid) MarkdownBlock.Heading(level, trimmed.drop(level + 1).trim()) else null
}

private fun parseOrderedListItem(trimmed: String): MarkdownBlock.OrderedItem? {
    val digits = trimmed.takeWhile { it.isDigit() }
    val valid =
        digits.isNotEmpty() &&
            trimmed.getOrNull(digits.length) == '.' &&
            trimmed.getOrNull(digits.length + 1) == ' '
    return if (valid) MarkdownBlock.OrderedItem("$digits.", trimmed.drop(digits.length + 2))
    else null
}

internal fun buildInlineMarkdown(text: String, palette: InlineStylePalette): AnnotatedString =
    buildAnnotatedString {
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            i =
                if (ch == '\\' && i + 1 < text.length) {
                    append(text[i + 1])
                    i + 2
                } else {
                    tryInlineToken(this, text, i, palette)
                        ?: run {
                            append(ch)
                            i + 1
                        }
                }
        }
    }

private fun tryInlineToken(
    builder: AnnotatedString.Builder,
    text: String,
    index: Int,
    palette: InlineStylePalette,
): Int? =
    when {
        text.startsWith("**", index) ->
            appendDelimited(builder, text, index + 2, "**", SpanStyle(fontWeight = FontWeight.Bold))
        text.startsWith("~~", index) ->
            appendDelimited(
                builder,
                text,
                index + 2,
                "~~",
                SpanStyle(textDecoration = TextDecoration.LineThrough),
            )
        text.startsWith("<u>", index) ->
            appendDelimited(
                builder,
                text,
                index + "<u>".length,
                "</u>",
                SpanStyle(textDecoration = TextDecoration.Underline),
            )
        text[index] == '`' ->
            appendDelimited(
                builder,
                text,
                index + 1,
                "`",
                SpanStyle(
                    fontFamily = FontFamily.Monospace,
                    background = palette.codeBackground,
                    color = palette.codeForeground,
                ),
            )
        text[index] == '*' ->
            appendDelimited(
                builder,
                text,
                index + 1,
                "*",
                SpanStyle(fontStyle = FontStyle.Italic),
            )
        text[index] == '[' -> appendLinkSpan(builder, text, index, palette)
        else -> null
    }

private fun appendDelimited(
    builder: AnnotatedString.Builder,
    text: String,
    contentStart: Int,
    closing: String,
    style: SpanStyle,
): Int? {
    val end = text.indexOf(closing, contentStart)
    return if (end <= contentStart) null
    else {
        builder.pushStyle(style)
        builder.append(text.substring(contentStart, end))
        builder.pop()
        end + closing.length
    }
}

private fun appendLinkSpan(
    builder: AnnotatedString.Builder,
    text: String,
    start: Int,
    palette: InlineStylePalette,
): Int? {
    val closeBracket = text.indexOf(']', start + 1)
    val openParen = closeBracket + 1
    val closeParen =
        if (closeBracket > start + 1 && text.getOrNull(openParen) == '(')
            text.indexOf(')', openParen + 1)
        else -1
    if (closeParen <= openParen + 1) return null
    val label = text.substring(start + 1, closeBracket).replace("\\", "")
    val url = text.substring(openParen + 1, closeParen)
    val isInternal = url.startsWith("phosmesh://module/")
    builder.pushStyle(
        SpanStyle(
            color = palette.linkColor,
            textDecoration = TextDecoration.Underline,
            background = if (isInternal) palette.internalLinkBg else Color.Unspecified,
        )
    )
    builder.append(label)
    builder.pop()
    return closeParen + 1
}

package com.dian.model

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

private val MANAGED_ROOTS =
    listOf("assets/images/", "assets/audio/", "assets/video-posters/", "assets/videos/")
private val DISALLOWED_UNBRACKETED_CHARS = setOf('<', '>', '(', ')', '\\', ':')
private val DISALLOWED_BRACKETED_CHARS = setOf('<', '>', '\\', ':')
private val HTML_ENTITY_REGEX =
    Regex("&([A-Za-z][A-Za-z0-9]{1,31}|#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6});")
private const val HEX_RADIX = 16
private const val HEX_NIBBLE_SHIFT = 4
private const val PERCENT_SPAN = 3

data class ParsedMediaTarget(
    val kind: MediaKind,
    val label: String,
    val assetPath: String,
    val fallbackAssetPath: String? = null,
)

fun parseStandaloneMediaTarget(trimmed: String, notePath: String?): ParsedMediaTarget? {
    val isImage = trimmed.startsWith("![")
    val body = if (isImage) trimmed.drop(1) else trimmed
    val parsed = parseStandaloneLink(body)
    val targets = parsed?.let { resolveRelativeAssetTargets(notePath, it.second) }
    val primary = targets?.first
    return when {
        parsed == null || targets == null || primary == null -> null
        isImage &&
            (primary.startsWith("assets/images/") || primary.startsWith("assets/video-posters/")) ->
            ParsedMediaTarget(MediaKind.IMAGE, parsed.first, primary, targets.second)
        !isImage && primary.startsWith("assets/audio/") ->
            ParsedMediaTarget(MediaKind.AUDIO, parsed.first, primary, targets.second)
        !isImage && primary.startsWith("assets/videos/") ->
            ParsedMediaTarget(MediaKind.VIDEO, parsed.first, primary, targets.second)
        else -> null
    }
}

fun resolveRelativeMediaAssetPath(notePath: String?, rawTarget: String): String? =
    resolveRelativeAssetTargets(notePath, rawTarget)?.first

private fun parseStandaloneLink(text: String): Pair<String, String>? {
    if (!text.startsWith("[") || !text.endsWith(")")) return null
    val closeBracket = findClosingBracket(text)
    val validParen = closeBracket > 0 && text.getOrNull(closeBracket + 1) == '('
    val target = if (validParen) text.substring(closeBracket + 2, text.length - 1).trim() else ""
    return if (validParen && target.isNotEmpty()) {
        text.substring(1, closeBracket).replace("\\", "") to target
    } else {
        null
    }
}

private fun findClosingBracket(text: String): Int {
    var index = 1
    var found = -1
    var invalid = false
    while (index < text.length && found < 0 && !invalid) {
        val ch = text[index]
        when {
            ch == '\\' -> index += 2
            ch == '[' -> invalid = true
            ch == ']' -> found = index
            else -> index++
        }
    }
    return if (invalid) -1 else found
}

private fun extractCommonMarkDestination(rawTarget: String): String? {
    val trimmed = rawTarget.trim()
    return when {
        trimmed.isEmpty() -> null
        trimmed.startsWith("<") -> {
            val inner =
                if (trimmed.endsWith(">") && trimmed.length >= 2) {
                    trimmed.substring(1, trimmed.length - 1)
                } else {
                    ""
                }
            inner.takeUnless {
                it.isEmpty() ||
                    it.any { ch -> ch in DISALLOWED_BRACKETED_CHARS || ch.isISOControl() } ||
                    HTML_ENTITY_REGEX.containsMatchIn(it)
            }
        }
        trimmed.endsWith(">") -> null
        trimmed.any { ch ->
            ch.isWhitespace() || ch in DISALLOWED_UNBRACKETED_CHARS || ch.isISOControl()
        } -> null
        HTML_ENTITY_REGEX.containsMatchIn(trimmed) -> null
        else -> trimmed
    }
}

private fun resolveRelativeAssetTargets(
    notePath: String?,
    rawTarget: String,
): Pair<String, String?>? {
    val dest = extractCommonMarkDestination(rawTarget)
    val pathPart = dest?.substringBefore('#')?.substringBefore('?') ?: ""
    return when {
        pathPart.isEmpty() || pathPart.startsWith("/") -> null
        !pathPart.contains('%') -> resolveCleanSegments(notePath, pathPart)?.let { it to null }
        else -> {
            val decoded = decodePercentUtf8(pathPart)
            if (decoded == null || isPercentNavigationInjection(pathPart, decoded)) {
                null
            } else {
                val primary = resolveCleanSegments(notePath, decoded)
                val literal = resolveCleanSegments(notePath, pathPart)
                if (primary != null && literal != null) {
                    primary to literal.takeIf { it != primary }
                } else {
                    null
                }
            }
        }
    }
}

private fun isPercentNavigationInjection(raw: String, decoded: String): Boolean {
    val unsafeDecoded =
        decoded.isEmpty() ||
            decoded.startsWith("/") ||
            decoded.any { it == '\\' || it == ':' || it.isISOControl() }
    val rawParts = raw.split('/')
    val decodedParts = decoded.split('/')
    return unsafeDecoded ||
        decodedParts.size != rawParts.size ||
        rawParts.zip(decodedParts).any { (rawSeg, decSeg) ->
            (decSeg == "." || decSeg == "..") && rawSeg != decSeg
        }
}

private fun decodePercentUtf8(input: String): String? {
    val out = ByteArrayOutputStream(input.length)
    var index = 0
    var valid = true
    while (index < input.length && valid) {
        val ch = input[index]
        if (ch == '%') {
            val hi = input.getOrNull(index + 1)?.let { Character.digit(it, HEX_RADIX) } ?: -1
            val lo = input.getOrNull(index + 2)?.let { Character.digit(it, HEX_RADIX) } ?: -1
            if (index + 2 >= input.length || hi < 0 || lo < 0) valid = false
            else {
                out.write((hi shl HEX_NIBBLE_SHIFT) or lo)
                index += PERCENT_SPAN
            }
        } else {
            val bytes = ch.toString().toByteArray(Charsets.UTF_8)
            out.write(bytes, 0, bytes.size)
            index++
        }
    }
    return if (!valid) {
        null
    } else {
        runCatching {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(out.toByteArray()))
                .toString()
        }
            .getOrNull()
    }
}

private fun resolveCleanSegments(notePath: String?, clean: String): String? {
    val base = ArrayList<String>()
    notePath?.split('/')?.dropLast(1)?.forEach { seg ->
        if (seg.isNotEmpty() && seg != ".") base.add(seg)
    }
    var valid = true
    for (segment in clean.split('/')) {
        valid = applyTargetSegment(base, segment)
        if (!valid) break
    }
    return if (valid) base.joinToString("/").takeIf { p -> MANAGED_ROOTS.any(p::startsWith) }
    else null
}

private fun applyTargetSegment(stack: MutableList<String>, segment: String): Boolean =
    when {
        segment.isEmpty() -> false
        segment == "." -> true
        segment == ".." ->
            if (stack.isEmpty()) false
            else {
                stack.removeAt(stack.size - 1)
                true
            }
        segment.endsWith('.') || segment.endsWith(' ') -> false
        else -> {
            stack.add(segment)
            true
        }
    }

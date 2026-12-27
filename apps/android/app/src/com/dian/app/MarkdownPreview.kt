package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp

private const val MAX_HEADER_LEVEL_3 = 3
private const val INTERNAL_LINK_BG_ALPHA = 0.5f
private const val CODE_BORDER_ALPHA = 0.55f

@Composable
internal fun MarkdownPreviewPane(
    markdown: String,
    modifier: Modifier = Modifier,
    notePath: String? = null,
    onToggleTodo: ((Int) -> Unit)? = null,
) {
    val truncated = markdown.length > MAX_PREVIEW_CHARS
    val parsed =
        remember(markdown, notePath) {
            parseMarkdownBlocks(markdown.take(MAX_PREVIEW_CHARS), notePath)
        }
    val palette =
        InlineStylePalette(
            codeBackground = MaterialTheme.colorScheme.surfaceContainerHighest,
            codeForeground = MaterialTheme.colorScheme.onSurface,
            linkColor = MaterialTheme.colorScheme.primary,
            internalLinkBg =
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = INTERNAL_LINK_BG_ALPHA),
        )
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        if (markdown.isBlank()) {
            Box(Modifier.fillMaxWidth().padding(AppSpace.extraLarge), Alignment.Center) {
                Text(
                    "暂无正文内容，输入 Markdown 后将实时预览排版效果",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            SelectionContainer {
                Column(
                    Modifier.fillMaxWidth().padding(AppSpace.medium),
                    verticalArrangement = Arrangement.spacedBy(AppSpace.small),
                ) {
                    val galleryItems = remember(parsed) { markdownImageGallery(parsed) }
                    var imageIdx = 0
                    parsed.forEach { block ->
                        val idx = if (block is MarkdownBlock.MediaImage) imageIdx++ else 0
                        RenderMarkdownBlock(block, galleryItems, idx, palette, onToggleTodo)
                    }
                    if (truncated || parsed.size >= MAX_PREVIEW_BLOCKS) {
                        Text(
                            "正文较长，预览仅展示前段内容；完整原文可在编辑区查看。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderMarkdownBlock(
    block: MarkdownBlock,
    galleryItems: List<ViewingImage>,
    imageIndex: Int,
    palette: InlineStylePalette,
    onToggleTodo: ((Int) -> Unit)?,
) {
    when (block) {
        is MarkdownBlock.Heading -> HeadingBlock(block, palette)
        is MarkdownBlock.CodeBlock -> CodeFenceBlock(block)
        is MarkdownBlock.Blockquote -> QuoteBlock(block.text, palette)
        is MarkdownBlock.TodoItem -> TodoRow(block, palette, onToggleTodo)
        is MarkdownBlock.BulletItem -> BulletRow("•", block.text, palette)
        is MarkdownBlock.OrderedItem -> BulletRow(block.marker, block.text, palette)
        is MarkdownBlock.Divider -> HorizontalDivider(Modifier.padding(vertical = AppSpace.tiny))
        is MarkdownBlock.MediaImage -> MediaImagePreviewBlock(block, galleryItems, imageIndex)
        is MarkdownBlock.MediaAudio -> MediaAudioPreviewBlock(block)
        is MarkdownBlock.MediaVideo -> MediaVideoPreviewBlock(block)
        is MarkdownBlock.Paragraph ->
            Text(
                buildInlineMarkdown(block.text, palette),
                style = MaterialTheme.typography.bodyLarge,
            )
    }
}

@Composable
private fun HeadingBlock(block: MarkdownBlock.Heading, palette: InlineStylePalette) {
    val style =
        when (block.level) {
            1 -> MaterialTheme.typography.headlineSmall
            2 -> MaterialTheme.typography.titleLarge
            MAX_HEADER_LEVEL_3 -> MaterialTheme.typography.titleMedium
            else -> MaterialTheme.typography.titleSmall
        }
    Text(
        buildInlineMarkdown(block.text, palette),
        style = style,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = AppSpace.tiny),
    )
}

@Composable
private fun CodeFenceBlock(block: MarkdownBlock.CodeBlock) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        border =
            BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = CODE_BORDER_ALPHA),
            ),
    ) {
        Column(
            Modifier.padding(AppSpace.small),
            verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        ) {
            if (block.language.isNotEmpty()) {
                Text(
                    block.language,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                block.code,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            )
        }
    }
}

@Composable
private fun QuoteBlock(text: String, palette: InlineStylePalette) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Box(
            Modifier.width(3.dp)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp))
        )
        Surface(
            modifier = Modifier.weight(1f).padding(start = AppSpace.small),
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Text(
                buildInlineMarkdown(text, palette),
                Modifier.padding(AppSpace.small),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TodoRow(
    item: MarkdownBlock.TodoItem,
    palette: InlineStylePalette,
    onToggleTodo: ((Int) -> Unit)?,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        Checkbox(
            checked = item.checked,
            onCheckedChange = onToggleTodo?.let { toggle -> { toggle(item.lineIndex) } },
            enabled = onToggleTodo != null,
            modifier = Modifier.size(32.dp),
        )
        Text(
            buildInlineMarkdown(item.text, palette),
            style = MaterialTheme.typography.bodyLarge,
            textDecoration = if (item.checked) TextDecoration.LineThrough else null,
            color =
                if (item.checked) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun BulletRow(marker: String, text: String, palette: InlineStylePalette) {
    Row(
        Modifier.fillMaxWidth().padding(start = AppSpace.tiny),
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        Text(
            marker,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold,
        )
        Text(
            buildInlineMarkdown(text, palette),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

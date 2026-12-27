package com.dian.app

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dian.model.BodyPreview
import com.dian.model.NoteLinkTarget
import com.dian.model.PaperExcerptKind

private const val MAX_EXCERPT_THUMB_PX = 480
private const val QUOTE_BAR_ALPHA = 0.48f
private const val FIGURE_FRAME_ALPHA = 0.52f
private const val FALLBACK_LINE_HEIGHT_SP = 17f
private val QUOTE_BAR_WIDTH = 2.5.dp
private val FIGURE_CORNER = 8.dp

internal class PaperExcerptCardActions(
    val enabled: Boolean,
    val open: () -> Unit,
    val select: () -> Unit,
    val showFull: () -> Unit,
)

@Composable
internal fun PaperExcerptCard(
    preview: BodyPreview,
    fileName: String,
    source: NoteLinkTarget.Pdf,
    inset: PaddingValues,
    actions: PaperExcerptCardActions,
) {
    var clipped by remember(preview.text) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().padding(inset),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (preview.paperExcerpt == PaperExcerptKind.IMAGE) {
            PaperExcerptImage(preview.media.thumbnails.firstOrNull(), Modifier.weight(1f))
        } else {
            PaperExcerptQuoteBody(
                text = preview.text.orEmpty().trimEnd(),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                onOverflowChange = { clipped = it },
            )
            if (clipped || preview.truncated) {
                Text(
                    "查看全文",
                    Modifier.align(Alignment.End)
                        .clickable(actions.enabled, role = Role.Button, onClick = actions.showFull)
                        .padding(horizontal = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        PaperExcerptFooter(fileName, source.page, actions)
    }
}

@Composable
private fun PaperExcerptQuoteBody(
    text: String,
    modifier: Modifier,
    onOverflowChange: (Boolean) -> Unit,
) {
    val style = MaterialTheme.typography.bodySmall
    val density = LocalDensity.current
    val lineHeightPx =
        with(density) {
            val lh = if (style.lineHeight.isSp) style.lineHeight else FALLBACK_LINE_HEIGHT_SP.sp
            lh.toPx().coerceAtLeast(1f)
        }
    val barColor = MaterialTheme.colorScheme.primary.copy(alpha = QUOTE_BAR_ALPHA)
    BoxWithConstraints(modifier) {
        val availPx = with(density) { maxHeight.toPx() }
        val maxLines = (availPx / lineHeightPx).toInt().coerceAtLeast(1)
        Row(Modifier.fillMaxSize()) {
            Box(
                Modifier.width(QUOTE_BAR_WIDTH)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(barColor)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = text,
                modifier = Modifier.weight(1f).fillMaxHeight(),
                style = style,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { onOverflowChange(it.hasVisualOverflow) },
            )
        }
    }
}

@Composable
private fun PaperExcerptFooter(fileName: String, page: Int, actions: PaperExcerptCardActions) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            shape = CircleShape,
        ) {
            Text(
                "PDF p.$page",
                Modifier.clickable(
                        actions.enabled,
                        role = Role.Button,
                        onClickLabel = "查看原文摘录",
                        onClick = actions.open,
                    )
                    .semantics {
                        contentDescription = "PDF 原文 · $fileName · 第 $page 页"
                    }
                    .padding(horizontal = 7.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
        Text(
            "操作",
            Modifier.clickable(actions.enabled, role = Role.Button, onClick = actions.select)
                .padding(horizontal = 4.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun PaperExcerptImage(path: String?, modifier: Modifier) {
    val host = LocalMediaHost.current
    val file = path?.let(host::resolveAssetFile)
    val bitmap by
        produceState<Bitmap?>(null, file, file?.lastModified()) {
            value = file?.let { MediaBitmapCache.load(it, MAX_EXCERPT_THUMB_PX) }
        }
    val loaded = bitmap
    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(FIGURE_CORNER))
            .background(
                MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = FIGURE_FRAME_ALPHA)
            )
            .padding(4.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (loaded != null) {
            Image(
                loaded.asImageBitmap(),
                "PDF 摘图",
                Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
        } else {
            Text(
                if (file == null) "摘图暂不可预览" else "正在加载摘图",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private const val CARD_SURFACE_ALPHA = 0.97f
private const val ZOOM_PILL_ALPHA = 0.92f
private const val PERCENT_SCALE = 100
private val CARD_CORNER = 14.dp
private val FLOAT_CARD_MAX_W = 252.dp

internal fun countRadialCategories(items: List<RadialRelationItem>): List<RadialSectorCount> =
    SemanticCategory.entries.mapNotNull { cat ->
        val count = items.count { it.category == cat }
        if (count == 0) null else RadialSectorCount(cat, count)
    }

@Composable
internal fun RadialInspectionCard(
    item: RadialRelationItem,
    actions: RadialMapActions,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.widthIn(max = FLOAT_CARD_MAX_W),
        shape = RoundedCornerShape(CARD_CORNER),
        color = colors.surface.copy(alpha = CARD_SURFACE_ALPHA),
        border = BorderStroke(1.dp, colors.outlineVariant),
        shadowElevation = 6.dp,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            InspectionCardHeader(item.title, onDismiss)
            val prefix = if (item.outgoing) "指向" else "来自"
            Text(
                text = "$prefix · ${item.relationLabel} · ${item.sourceLabel}",
                style = MaterialTheme.typography.labelSmall,
                color = colors.primary,
            )
            item.snippet?.let { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            InspectionCardActions(item, actions)
        }
    }
}

@Composable
private fun InspectionCardHeader(title: String, onDismiss: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "×",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.clickable(onClick = onDismiss).padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun InspectionCardActions(item: RadialRelationItem, actions: RadialMapActions) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!item.implicit && item.neighbor != null) {
            TextButton(onClick = { actions.onSwitchCenter(item) }) { Text("设为中心") }
        }
        val showImplicit = actions.onShowImplicit
        val locate = actions.onLocate
        if (item.implicit && item.showTargetId != null && showImplicit != null) {
            TextButton(onClick = { showImplicit(item) }) { Text("显示到本画布") }
        } else if (item.neighbor?.canLocate == true && locate != null) {
            TextButton(onClick = { locate(item) }) { Text("定位画布") }
        }
        actions.onOpenDocument?.let { openDoc ->
            TextButton(onClick = { openDoc(item) }) { Text("正文") }
        }
    }
}

@Composable
internal fun BoxScope.RadialZoomPill(
    zoom: Float,
    onZoomOut: () -> Unit,
    onZoomIn: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = colors.surface.copy(alpha = ZOOM_PILL_ALPHA),
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Text(
                "−",
                style = MaterialTheme.typography.labelLarge,
                modifier =
                    Modifier.clickable(onClick = onZoomOut)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
            )
            Text(
                "${(zoom * PERCENT_SCALE).roundToInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                modifier =
                    Modifier.clickable(onClick = onReset)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
            )
            Text(
                "+",
                style = MaterialTheme.typography.labelLarge,
                modifier =
                    Modifier.clickable(onClick = onZoomIn)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt

private const val SWATCH_BORDER_ALPHA = 0.25f
private const val CARD_BORDER_ALPHA = 0.65f
private val COMPACT_WIDTH_BREAKPOINT = 600.dp
private val COMPACT_ACTION_HEIGHT = 40.dp

internal fun adaptivePagePadding(maxWidth: Dp): Dp =
    if (maxWidth >= COMPACT_WIDTH_BREAKPOINT) AppSpace.large else AppSpace.medium

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CompactPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = COMPACT_ACTION_HEIGHT),
        enabled = enabled,
        shapes = ButtonDefaults.shapes(),
        contentPadding = PaddingValues(horizontal = AppSpace.medium, vertical = AppSpace.small),
        content = content,
    )
}

/** Intercepts hits over sibling GraphBoard in hit-test without consuming child pointer gestures. */
internal fun Modifier.blockBoardTouch(): Modifier =
    pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent(PointerEventPass.Main)
            }
        }
    }

@Composable
internal fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border =
            BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = CARD_BORDER_ALPHA),
            ),
    ) {
        Column(
            Modifier.padding(AppSpace.medium),
            verticalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            content()
        }
    }
}

@Composable
internal fun PageHeaderBar(
    title: String,
    backLabel: String,
    onBack: () -> Unit,
    backEnabled: Boolean,
    content: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = AppSpace.tiny),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        TextButton(
            onClick = onBack,
            enabled = backEnabled,
            contentPadding = PaddingValues(horizontal = AppSpace.small, vertical = AppSpace.tiny),
        ) {
            Icon(AppIcons.Back, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(AppSpace.tiny))
            Text(backLabel, maxLines = 1)
        }
        Text(
            title,
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        content()
    }
}

@Composable
internal fun ColorSwatchDot(hex: String, modifier: Modifier = Modifier, size: Dp = 20.dp) {
    val parsed = runCatching {
        Color(hex.toColorInt())
    }
        .getOrElse { MaterialTheme.colorScheme.primary }
    Box(
        modifier
            .size(size)
            .background(parsed, CircleShape)
            .border(
                1.dp,
                MaterialTheme.colorScheme.onSurface.copy(alpha = SWATCH_BORDER_ALPHA),
                CircleShape,
            )
    )
}

@Composable
internal fun ColorPickerRow(
    hex: String,
    label: String,
    enabled: Boolean,
    onOpenPicker: () -> Unit,
) {
    OutlinedButton(onClick = onOpenPicker, enabled = enabled) {
        ColorSwatchDot(hex, size = 16.dp)
        Spacer(Modifier.width(AppSpace.small))
        Text(label)
    }
}

@Composable
internal fun StatusPill(
    text: String,
    icon: ImageVector? = null,
    containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
) {
    Surface(shape = CircleShape, color = containerColor, contentColor = contentColor) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp))
            Text(text, style = MaterialTheme.typography.labelMedium)
        }
    }
}

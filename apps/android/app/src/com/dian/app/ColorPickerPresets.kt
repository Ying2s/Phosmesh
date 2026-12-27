package com.dian.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import kotlin.math.cos
import kotlin.math.sin

private const val FULL_CIRCLE_DEG = 360
private const val SWATCH_LUMINANCE_THRESHOLD = 0.22f
private const val SWATCH_COLUMNS = 4
private const val SELECTED_SCALE = 1.04f
private const val UNSELECTED_SCALE = 0.96f
private const val SWATCH_RING_DOTS = 8
private const val RING_RADIUS_RATIO = 0.28f
private val SWATCH_HEIGHT = 44.dp
private val SWATCH_RADIUS = 10.dp
private val RECENT_DOT_SIZE = 26.dp
private val TAB_DOT_SIZE = 10.dp
private val CUSTOM_WHEEL_SIZE = 32.dp
private val ACTIVE_BORDER_WIDTH = 1.8.dp
private val RING_DOT_RADIUS_DP = 1.6.dp
private val CUSTOM_RING_STROKE = 3.2.dp
private val CUSTOM_CORE_RADIUS = 3.dp
private val TAB_DOT_BORDER = 0.6.dp
private val SWATCH_RING_CANVAS = 22.dp

@Composable
internal fun PaletteSwitcherBar(
    activePaletteId: String,
    customSelected: Boolean,
    onSelectPalette: (String) -> Unit,
    onToggleCustom: () -> Unit,
) {
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MasterPalettes.all.forEach { palette ->
                PaletteDotPill(
                    palette = palette,
                    selected = !customSelected && palette.id == activePaletteId,
                    onClick = {
                        feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
                        onSelectPalette(palette.id)
                    },
                )
            }
        }
        CustomWheelToggle(
            selected = customSelected,
            onClick = {
                feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
                onToggleCustom()
            },
        )
    }
}

@Composable
private fun PaletteDotPill(palette: MasterPalette, selected: Boolean, onClick: () -> Unit) {
    val scale by
        animateFloatAsState(
            targetValue = if (selected) SELECTED_SCALE else UNSELECTED_SCALE,
            animationSpec =
                spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            label = "palettePillScale",
        )
    val borderColor by
        animateColorAsState(
            targetValue =
                if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outlineVariant,
            label = "palettePillBorder",
        )
    Surface(
        onClick = onClick,
        modifier =
            Modifier.graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .semantics { contentDescription = palette.label },
        shape = CircleShape,
        color =
            if (selected) MaterialTheme.colorScheme.surfaceContainerHighest
            else MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(if (selected) ACTIVE_BORDER_WIDTH else 1.dp, borderColor),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            palette.previewSwatches.forEach { hex ->
                val swatch = runCatching { Color(hex.toColorInt()) }.getOrElse { Color.Gray }
                Box(
                    Modifier.size(TAB_DOT_SIZE)
                        .clip(CircleShape)
                        .background(swatch, CircleShape)
                        .border(
                            TAB_DOT_BORDER,
                            MaterialTheme.colorScheme.outlineVariant,
                            CircleShape,
                        )
                )
            }
        }
    }
}

@Composable
private fun CustomWheelToggle(selected: Boolean, onClick: () -> Unit) {
    val scale by
        animateFloatAsState(
            targetValue = if (selected) SELECTED_SCALE else UNSELECTED_SCALE,
            animationSpec =
                spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            label = "customWheelScale",
        )
    val borderColor by
        animateColorAsState(
            targetValue =
                if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outlineVariant,
            label = "customWheelBorder",
        )
    val coreColor = MaterialTheme.colorScheme.onSurface
    Surface(
        onClick = onClick,
        modifier =
            Modifier.size(CUSTOM_WHEEL_SIZE)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .semantics { contentDescription = "高级色值输入" },
        shape = CircleShape,
        color =
            if (selected) MaterialTheme.colorScheme.surfaceContainerHighest
            else MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(if (selected) ACTIVE_BORDER_WIDTH else 1.dp, borderColor),
    ) {
        Canvas(Modifier.padding(5.dp)) {
            val strokePx = CUSTOM_RING_STROKE.toPx()
            val radius = (minOf(size.width, size.height) - strokePx) / 2f
            drawCircle(
                brush =
                    Brush.sweepGradient(
                        listOf(
                            Color.Red,
                            Color.Yellow,
                            Color.Green,
                            Color.Cyan,
                            Color.Blue,
                            Color.Magenta,
                            Color.Red,
                        )
                    ),
                radius = radius,
                style = Stroke(strokePx),
            )
            drawCircle(color = coreColor, radius = CUSTOM_CORE_RADIUS.toPx())
        }
    }
}

@Composable
internal fun PresetPalettePane(
    palette: MasterPalette,
    selectedHex: String,
    recent: List<String>,
    onPick: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpace.small)) {
        palette.swatches.chunked(SWATCH_COLUMNS).forEach { rowHexes ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
            ) {
                rowHexes.forEach { hex ->
                    PresetSwatchTile(
                        hex = hex,
                        selected = hex.equals(selectedHex, ignoreCase = true),
                        onClick = { onPick(hex) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        if (recent.isNotEmpty()) {
            HorizontalDivider(
                modifier = Modifier.padding(top = AppSpace.tiny),
                color = MaterialTheme.colorScheme.outlineVariant,
            )
            RecentColorDots(recent, onPick)
        }
    }
}

@Composable
private fun PresetSwatchTile(
    hex: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val parsed = runCatching { Color(hex.toColorInt()) }.getOrElse { Color.Gray }
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    val ink = if (parsed.luminance() > SWATCH_LUMINANCE_THRESHOLD) Color.Black else Color.White
    val scale by
        animateFloatAsState(
            targetValue = if (selected) SELECTED_SCALE else 1f,
            animationSpec =
                spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
            label = "swatchScale",
        )
    Box(
        modifier
            .height(SWATCH_HEIGHT)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(SWATCH_RADIUS))
            .background(parsed)
            .border(
                width = if (selected) ACTIVE_BORDER_WIDTH else 1.dp,
                color = if (selected) ink else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(SWATCH_RADIUS),
            )
            .semantics { contentDescription = hex }
            .clickable {
                feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Canvas(Modifier.size(SWATCH_RING_CANVAS)) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val ringRadius = minOf(size.width, size.height) * RING_RADIUS_RATIO
                val dotRadius = RING_DOT_RADIUS_DP.toPx()
                repeat(SWATCH_RING_DOTS) { index ->
                    val angle =
                        Math.toRadians((FULL_CIRCLE_DEG / SWATCH_RING_DOTS) * index.toDouble())
                    drawCircle(
                        color = ink,
                        radius = dotRadius,
                        center =
                            Offset(
                                center.x + (cos(angle) * ringRadius).toFloat(),
                                center.y + (sin(angle) * ringRadius).toFloat(),
                            ),
                    )
                }
            }
        }
    }
}

@Composable
private fun RecentColorDots(recent: List<String>, choose: (String) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        recent.forEach { value ->
            val parsed = runCatching { Color(value.toColorInt()) }.getOrNull() ?: return@forEach
            Box(
                Modifier.size(RECENT_DOT_SIZE)
                    .clip(CircleShape)
                    .background(parsed, CircleShape)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                    .semantics { contentDescription = value }
                    .clickable { choose(value) }
            )
        }
    }
}

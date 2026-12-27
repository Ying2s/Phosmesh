package com.dian.app

import android.graphics.Color as AndroidColor
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.graphics.toColorInt
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

private const val HUE_CIRCLE = 360
private const val MAX_RECENT_COLORS = 8
private const val LUMINANCE_THRESHOLD = 0.22f
private const val HEX_MASK = 0xffffff
private val HEX_PATTERN = Regex("#[0-9a-fA-F]{6}")
private val DISC_SIZE = 188.dp
private val DISC_INDICATOR_RADIUS = 10.dp
private val DISC_INDICATOR_STROKE = 2.5.dp
private val PREVIEW_HEIGHT = 36.dp

private class ColorChoice(initial: String) {
    private val hsv = FloatArray(3).also { AndroidColor.colorToHSV(initial.toColorInt(), it) }
    var hue by mutableFloatStateOf(hsv[0])
    var saturation by mutableFloatStateOf(hsv[1])
    var value by mutableFloatStateOf(hsv[2])
    var advanced by mutableStateOf(false)
    var raw by mutableStateOf(initial.uppercase())
    val color: Color
        get() = Color.hsv(hue, saturation, value)

    val hex: String
        get() =
            String.format(
                "#%06X",
                AndroidColor.HSVToColor(floatArrayOf(hue, saturation, value)) and HEX_MASK,
            )

    fun chooseHex(next: String) {
        val normalized = next.uppercase()
        AndroidColor.colorToHSV(normalized.toColorInt(), hsv)
        hue = hsv[0]
        saturation = hsv[1]
        value = hsv[2]
        raw = normalized
    }

    fun choose(point: Offset, width: Float, height: Float) {
        val dx = point.x - width / 2f
        val dy = point.y - height / 2f
        hue = ((Math.toDegrees(atan2(dy, dx).toDouble()) + HUE_CIRCLE) % HUE_CIRCLE).toFloat()
        saturation = (hypot(dx, dy) / (minOf(width, height) / 2f)).coerceIn(0f, 1f)
        raw = hex
    }
}

@Composable
internal fun ColorPicker(initial: String, close: () -> Unit, save: (String) -> Unit) {
    val context = LocalContext.current
    val safeInitial = if (initial.matches(HEX_PATTERN)) initial.uppercase() else "#8BB8A8"
    val choice = remember(safeInitial) { ColorChoice(safeInitial) }
    val brightness = rememberSliderState(value = choice.value)
    var paletteId by remember { mutableStateOf(MasterPalettes.loadActiveId(context)) }
    val preferences = remember(context) { context.getSharedPreferences("recent_colors", 0) }
    val recent =
        remember(preferences) {
            preferences.getString("values", "").orEmpty().split(',').filter(String::isNotEmpty)
        }
    val selectPalette: (String) -> Unit = { id ->
        paletteId = id
        choice.advanced = false
        MasterPalettes.saveActiveId(context, id)
    }
    AlertDialog(
        onDismissRequest = close,
        shape = MaterialTheme.shapes.large,
        text = {
            ColorPickerContent(
                choice = choice,
                brightness = brightness,
                activePaletteId = paletteId,
                recent = recent,
                onSelectPalette = selectPalette,
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val chosen = if (choice.advanced) choice.raw else choice.hex
                    preferences.edit {
                        putString(
                            "values",
                            (listOf(chosen) + recent)
                                .distinct()
                                .take(MAX_RECENT_COLORS)
                                .joinToString(","),
                        )
                    }
                    save(chosen)
                },
                enabled = !choice.advanced || choice.raw.matches(HEX_PATTERN),
            ) {
                Text("提交颜色")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

@Composable
private fun ColorPickerContent(
    choice: ColorChoice,
    brightness: SliderState,
    activePaletteId: String,
    recent: List<String>,
    onSelectPalette: (String) -> Unit,
) {
    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
    ) {
        PaletteSwitcherBar(
            activePaletteId = activePaletteId,
            customSelected = choice.advanced,
            onSelectPalette = onSelectPalette,
            onToggleCustom = { choice.advanced = !choice.advanced },
        )
        AnimatedContent(targetState = choice.advanced, label = "colorPickerMode") { isCustom ->
            if (isCustom) {
                CustomColorPane(choice, brightness)
            } else {
                PresetPalettePane(
                    palette = MasterPalettes.byId(activePaletteId),
                    selectedHex = choice.hex,
                    recent = recent,
                    onPick = { hex ->
                        choice.chooseHex(hex)
                        brightness.value = choice.value
                    },
                )
            }
        }
    }
}

@Composable
private fun CustomColorPane(choice: ColorChoice, brightness: SliderState) {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpace.small)) {
        ColorPreviewBanner(choice)
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { ColorDisc(choice) }
        Slider(
            state = brightness,
            onValueChange = {
                brightness.value = it
                choice.value = it
                choice.raw = choice.hex
            },
            onValueChangeFinished = {},
        )
        OutlinedTextField(
            value = choice.raw,
            onValueChange = { choice.raw = it },
            label = { Text("#RRGGBB") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ColorPreviewBanner(choice: ColorChoice) {
    val active =
        if (choice.advanced && choice.raw.matches(HEX_PATTERN)) Color(choice.raw.toColorInt())
        else choice.color
    val ink = if (active.luminance() > LUMINANCE_THRESHOLD) Color.Black else Color.White
    Surface(
        modifier = Modifier.fillMaxWidth().height(PREVIEW_HEIGHT),
        shape = MaterialTheme.shapes.small,
        color = active,
        contentColor = ink,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.padding(horizontal = AppSpace.medium),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            Text(
                if (choice.advanced) choice.raw else choice.hex,
                style = MaterialTheme.typography.titleSmall,
            )
        }
    }
}

@Composable
private fun ColorDisc(choice: ColorChoice) {
    Canvas(
        Modifier.size(DISC_SIZE)
            .clip(CircleShape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
            .pointerInput(Unit) {
                detectTapGestures { choice.choose(it, size.width.toFloat(), size.height.toFloat()) }
            }
            .pointerInput(Unit) {
                detectDragGestures { change, _ ->
                    change.consume()
                    choice.choose(change.position, size.width.toFloat(), size.height.toFloat())
                }
            }
    ) {
        val radius = minOf(size.width, size.height) / 2f
        val center = Offset(size.width / 2f, size.height / 2f)
        drawCircle(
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
            )
        )
        drawCircle(Brush.radialGradient(listOf(Color.White, Color.Transparent)))
        val angle = Math.toRadians(choice.hue.toDouble())
        val dist = choice.saturation * radius
        val indicator =
            Offset(
                center.x + (cos(angle) * dist).toFloat(),
                center.y + (sin(angle) * dist).toFloat(),
            )
        val dotRadius = DISC_INDICATOR_RADIUS.toPx()
        drawCircle(choice.color, dotRadius, indicator)
        drawCircle(Color.White, dotRadius, indicator, style = Stroke(DISC_INDICATOR_STROKE.toPx()))
    }
}

package com.dian.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.dian.model.WorkspaceFailure
import kotlin.math.floor
import kotlinx.coroutines.delay

private const val LED_NOTICE_ROWS = 16
private const val LED_NOTICE_COLS_PER_SEC = 26f
private const val LED_NOTICE_HOLD_MS = 1500L
private const val LED_NOTICE_REDUCED_HOLD_MS = 2000L
private const val LED_NOTICE_UNLIT_ALPHA = 0.10f
private const val LED_NOTICE_GLOW_ALPHA = 0.14f
private const val LED_NOTICE_UNLIT_RATIO = 0.26f
private const val LED_NOTICE_LIT_RATIO = 0.39f
private const val LED_NOTICE_GLOW_RATIO = 0.48f
private const val LED_NOTICE_HALF = 0.5f
private const val ERROR_BANNER_BORDER_ALPHA = 0.35f
private const val MS_PER_SEC = 1000f
private val LED_NOTICE_HEIGHT = 38.dp
private val LED_NOTICE_DOT_PITCH = 1.6.dp
private val LED_NOTICE_HORIZ_PAD = 14.dp

@Composable
internal fun SubwayLedNoticeBanner(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val reducedMotion = remember(context, message) { isReducedMotionEnabled(context) }
    val word =
        remember(message, reducedMotion) {
            if (reducedMotion) null else rasterizeDotMatrixText(message, rows = LED_NOTICE_ROWS)
        }
    val progress = remember(message) { Animatable(0f) }
    val dismiss by rememberUpdatedState(onDismiss)
    val dotColor = MaterialTheme.colorScheme.primary
    val containerColor = MaterialTheme.colorScheme.surfaceContainerLowest
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = AppSpace.medium, vertical = AppSpace.tiny)
                .semantics {
                    contentDescription = "知道了"
                    onClick("知道了") {
                        dismiss()
                        true
                    }
                }
                .pointerInput(Unit) { detectTapGestures(onTap = { dismiss() }) },
        shape = CircleShape,
        color = containerColor,
        border = BorderStroke(1.2.dp, dotColor.copy(alpha = 0.55f)),
        tonalElevation = 2.dp,
    ) {
        if (word == null) {
            LaunchedEffect(message) {
                delay(LED_NOTICE_REDUCED_HOLD_MS)
                dismiss()
            }
            Text(
                message,
                Modifier.padding(horizontal = AppSpace.medium, vertical = AppSpace.small)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.onSurface,
            )
        } else {
            AnimatedNoticeDots(word, progress, dotColor, { dismiss() }) {
                text = AnnotatedString(message)
                liveRegion = LiveRegionMode.Polite
            }
        }
    }
}

@Composable
private fun AnimatedNoticeDots(
    word: RasterizedLedWord,
    progress: Animatable<Float, *>,
    dotColor: Color,
    onDismiss: () -> Unit,
    noticeSemantics: androidx.compose.ui.semantics.SemanticsPropertyReceiver.() -> Unit,
) {
    BoxWithConstraints(
        Modifier.fillMaxWidth()
            .height(LED_NOTICE_HEIGHT)
            .padding(horizontal = LED_NOTICE_HORIZ_PAD)
            .semantics(properties = noticeSemantics),
        contentAlignment = Alignment.Center,
    ) {
        val pitchPx = with(LocalDensity.current) { LED_NOTICE_DOT_PITCH.toPx() }
        val availPx = with(LocalDensity.current) { maxWidth.toPx() }
        val visibleCols = floor(availPx / pitchPx).toInt().coerceAtLeast(1)
        LaunchedEffect(word, visibleCols) {
            progress.snapTo(0f)
            delay(LED_NOTICE_HOLD_MS)
            val travel = word.cols - visibleCols
            if (travel > 0) {
                val duration = (travel / LED_NOTICE_COLS_PER_SEC * MS_PER_SEC).toInt()
                progress.animateTo(1f, tween(duration, easing = LinearEasing))
            }
            delay(LED_NOTICE_HOLD_MS)
            onDismiss()
        }
        SubwayLedNoticeCanvas(
            word = word,
            visibleCols = visibleCols,
            progress = progress.value,
            dotColor = dotColor,
        )
    }
}

@Composable
private fun SubwayLedNoticeCanvas(
    word: RasterizedLedWord,
    visibleCols: Int,
    progress: Float,
    dotColor: Color,
) {
    Canvas(Modifier.fillMaxWidth().height(LED_NOTICE_DOT_PITCH * LED_NOTICE_ROWS)) {
        val step = minOf(size.height / LED_NOTICE_ROWS, size.width / visibleCols)
        val startX = (size.width - visibleCols * step) / 2f
        val startY = (size.height - LED_NOTICE_ROWS * step) / 2f
        val unlitColor = dotColor.copy(alpha = LED_NOTICE_UNLIT_ALPHA)
        val unlitR = step * LED_NOTICE_UNLIT_RATIO
        for (row in 0 until LED_NOTICE_ROWS) {
            for (col in 0 until visibleCols) {
                drawCircle(
                    color = unlitColor,
                    radius = unlitR,
                    center =
                        Offset(
                            startX + (col + LED_NOTICE_HALF) * step,
                            startY + (row + LED_NOTICE_HALF) * step,
                        ),
                )
            }
        }
        val shiftCol =
            if (visibleCols >= word.cols) (visibleCols - word.cols) / 2
            else -floor(progress * (word.cols - visibleCols)).toInt()
        val glowColor = dotColor.copy(alpha = LED_NOTICE_GLOW_ALPHA)
        val glowR = step * LED_NOTICE_GLOW_RATIO
        val litR = step * LED_NOTICE_LIT_RATIO
        word.dots.forEach { dot ->
            val screenCol = dot.col + shiftCol
            if (screenCol in 0 until visibleCols) {
                val center =
                    Offset(
                        startX + (screenCol + LED_NOTICE_HALF) * step,
                        startY + (dot.row + LED_NOTICE_HALF) * step,
                    )
                drawCircle(color = glowColor, radius = glowR, center = center)
                drawCircle(color = dotColor, radius = litR, center = center)
            }
        }
    }
}

@Composable
internal fun AppErrorBanner(notice: String?, error: WorkspaceFailure?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val presentation = remember(notice, error) { buildHumanErrorPresentation(notice, error) }
    var copied by remember(notice, error) { mutableStateOf(false) }
    val showErrorCodeAction = error != null || presentation.explanation != notice
    Surface(
        modifier =
            Modifier.fillMaxWidth().padding(horizontal = AppSpace.medium, vertical = AppSpace.tiny),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        border =
            BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.error.copy(alpha = ERROR_BANNER_BORDER_ALPHA),
            ),
        tonalElevation = 2.dp,
    ) {
        Row(
            Modifier.padding(horizontal = AppSpace.medium, vertical = AppSpace.small),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            Icon(AppIcons.Warning, contentDescription = null, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (showErrorCodeAction) {
                    Text(
                        "${presentation.title} · ${presentation.code}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (notice != null && error != null && notice != error.message) {
                    Text(notice, style = MaterialTheme.typography.labelMedium)
                }
                Text(presentation.explanation, style = MaterialTheme.typography.bodyMedium)
            }
            if (showErrorCodeAction) {
                TextButton(
                    onClick = {
                        copyErrorReportToClipboard(context, presentation)
                        copied = true
                    }
                ) {
                    Text(if (copied) "已复制" else "复制错误码")
                }
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(32.dp).semantics { contentDescription = "知道了" },
            ) {
                Icon(
                    imageVector = AppIcons.Close,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

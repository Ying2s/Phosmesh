package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.dian.model.PaperRegion
import kotlin.math.roundToInt

private const val TEXT_HIGHLIGHT_FILL_ALPHA = 0.28f
private const val SEARCH_MATCH_FILL_ALPHA = 0.26f
private const val SEARCH_FOCUSED_FILL_ALPHA = 0.44f
private const val HANDLE_ACTIVE_SCALE = 1.22f
private const val HANDLE_CIRCLE_RATIO = 0.34f
private const val HANDLE_TIP_Y_RATIO = 0.14f
private const val HANDLE_CENTER_Y_RATIO = 0.56f
private const val HANDLE_START_X_RATIO = 0.72f
private const val HANDLE_END_X_RATIO = 0.28f
private const val HANDLE_HALF = 0.5f
private const val HANDLE_SHOULDER_X = 0.65f
private const val HANDLE_SHOULDER_Y = 0.2f
private const val HANDLE_INNER_DOT_ALPHA = 0.85f
private const val HANDLE_INNER_DOT_RATIO = 0.34f
private const val CAPSULE_SURFACE_ALPHA = 0.96f
private const val CAPSULE_BORDER_ALPHA = 0.65f
private const val CAPSULE_ESTIMATED_W_NARROW_DP = 152f
private const val CAPSULE_ESTIMATED_W_SPLIT_DP = 236f
private const val CAPSULE_ESTIMATED_H_DP = 44f
private const val CAPSULE_GAP_DP = 10f
private const val CAPSULE_EDGE_PAD_DP = 8f
private val SEARCH_MATCH_COLOR = Color(0xFFE0B44A)
private val SEARCH_FOCUSED_COLOR = Color(0xFFD97B29)
private val HANDLE_TOUCH_SIZE = 36.dp
private val CAPSULE_HEIGHT = 38.dp
private val CAPSULE_CLOSE_SIZE = 30.dp

internal fun mapPaperRegionsToRoot(
    regions: List<PaperRegion>,
    pageOrigin: Offset,
    pageWidthPx: Float,
    pageHeightPx: Float,
): List<Rect> {
    val unit = PaperRegion.UNITS.toFloat()
    return regions.map { box ->
        Rect(
            pageOrigin.x + box.left / unit * pageWidthPx,
            pageOrigin.y + box.top / unit * pageHeightPx,
            pageOrigin.x + box.right / unit * pageWidthPx,
            pageOrigin.y + box.bottom / unit * pageHeightPx,
        )
    }
}

@Composable
internal fun PaperSearchHighlightsCanvas(
    matches: List<PaperSearchMatch>,
    focusedIndex: Int,
    modifier: Modifier = Modifier,
) {
    if (matches.isEmpty()) return
    Canvas(modifier.fillMaxSize()) {
        val unit = PaperRegion.UNITS.toFloat()
        val corner = CornerRadius(3.dp.toPx(), 3.dp.toPx())
        matches.forEachIndexed { index, match ->
            val focused = index == focusedIndex
            val fillColor =
                if (focused) SEARCH_FOCUSED_COLOR.copy(alpha = SEARCH_FOCUSED_FILL_ALPHA)
                else SEARCH_MATCH_COLOR.copy(alpha = SEARCH_MATCH_FILL_ALPHA)
            match.highlights.forEach { box ->
                val left = box.left / unit * size.width
                val top = box.top / unit * size.height
                val w = (box.right - box.left) / unit * size.width
                val h = (box.bottom - box.top) / unit * size.height
                drawRoundRect(fillColor, Offset(left, top), Size(w, h), corner)
                if (focused) {
                    drawRoundRect(
                        SEARCH_FOCUSED_COLOR,
                        Offset(left, top),
                        Size(w, h),
                        corner,
                        style = Stroke(1.4.dp.toPx()),
                    )
                }
            }
        }
    }
}

@Composable
internal fun PaperTextRangeOverlay(
    range: PaperTextRange,
    pageWidthPx: Float,
    pageHeightPx: Float,
    pageOriginInRoot: Offset,
    split: Boolean,
    canDrag: Boolean,
    onAdjustHandle: (Boolean, PaperTextPoint) -> Unit,
    onDragCommit: (Offset) -> Unit,
) {
    val primary = MaterialTheme.colorScheme.primary
    val reader = LocalStudyReader.current
    val latestOrigin by rememberUpdatedState(pageOriginInRoot)
    val latestCommit by rememberUpdatedState(onDragCommit)
    val unit = PaperRegion.UNITS.toFloat()
    val firstBox = range.highlights.firstOrNull() ?: range.sourceRegion
    val lastBox = range.highlights.lastOrNull() ?: range.sourceRegion
    val startPx = Offset(firstBox.left / unit * pageWidthPx, firstBox.bottom / unit * pageHeightPx)
    val stopPx = Offset(lastBox.right / unit * pageWidthPx, lastBox.bottom / unit * pageHeightPx)

    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            val corner = CornerRadius(3.dp.toPx(), 3.dp.toPx())
            val fill = primary.copy(alpha = TEXT_HIGHLIGHT_FILL_ALPHA)
            range.highlights.forEach { box ->
                val left = box.left / unit * size.width
                val top = box.top / unit * size.height
                val w = (box.right - box.left) / unit * size.width
                val h = (box.bottom - box.top) / unit * size.height
                drawRoundRect(fill, Offset(left, top), Size(w, h), corner)
            }
        }
        if (split && canDrag) {
            PaperHighlightDragHotspot(
                range = range,
                pageWidthPx = pageWidthPx,
                pageHeightPx = pageHeightPx,
                pageOriginInRoot = latestOrigin,
                reader = reader,
                onCommit = latestCommit,
            )
        }
        PaperTeardropHandle(
            anchorPx = startPx,
            isStart = true,
            pageWidthPx = pageWidthPx,
            pageHeightPx = pageHeightPx,
            color = primary,
            onMovePoint = { pt -> onAdjustHandle(true, pt) },
        )
        PaperTeardropHandle(
            anchorPx = stopPx,
            isStart = false,
            pageWidthPx = pageWidthPx,
            pageHeightPx = pageHeightPx,
            color = primary,
            onMovePoint = { pt -> onAdjustHandle(false, pt) },
        )
    }
}

@Composable
private fun PaperHighlightDragHotspot(
    range: PaperTextRange,
    pageWidthPx: Float,
    pageHeightPx: Float,
    pageOriginInRoot: Offset,
    reader: StudyReader,
    onCommit: (Offset) -> Unit,
) {
    val unit = PaperRegion.UNITS.toFloat()
    val region = range.sourceRegion
    val leftPx = (region.left / unit * pageWidthPx).roundToInt()
    val topPx = (region.top / unit * pageHeightPx).roundToInt()
    val wDp =
        with(LocalDensity.current) { ((region.right - region.left) / unit * pageWidthPx).toDp() }
    val hDp =
        with(LocalDensity.current) { ((region.bottom - region.top) / unit * pageHeightPx).toDp() }
    val latestOrigin by rememberUpdatedState(pageOriginInRoot)
    val latestCommit by rememberUpdatedState(onCommit)
    Box(
        Modifier.offset { IntOffset(leftPx, topPx) }
            .size(wDp.coerceAtLeast(24.dp), hDp.coerceAtLeast(24.dp))
            .pointerInput(range.page, range.sourceRegion) {
                var activeSession: PaperDragSession? = null
                detectDragGestures(
                    onDragStart = { local ->
                        val rootFinger = latestOrigin + Offset(leftPx + local.x, topPx + local.y)
                        val rectsInRoot =
                            range.highlights.map { box ->
                                Rect(
                                    latestOrigin.x + box.left / unit * pageWidthPx,
                                    latestOrigin.y + box.top / unit * pageHeightPx,
                                    latestOrigin.x + box.right / unit * pageWidthPx,
                                    latestOrigin.y + box.bottom / unit * pageHeightPx,
                                )
                            }
                        val session =
                            PaperDragSession(range.text, rectsInRoot, rootFinger, latestCommit)
                        activeSession = session
                        reader.startExcerptDrag(session)
                    },
                    onDragCancel = {
                        activeSession?.let { reader.finishExcerptDrag(it, commit = false) }
                        activeSession = null
                    },
                    onDragEnd = {
                        activeSession?.let { reader.finishExcerptDrag(it, commit = true) }
                        activeSession = null
                    },
                ) { change, _ ->
                    change.consume()
                    val rootFinger =
                        latestOrigin + Offset(leftPx + change.position.x, topPx + change.position.y)
                    activeSession?.let { reader.updateExcerptDrag(it, rootFinger) }
                }
            }
    )
}

@Composable
private fun PaperTeardropHandle(
    anchorPx: Offset,
    isStart: Boolean,
    pageWidthPx: Float,
    pageHeightPx: Float,
    color: Color,
    onMovePoint: (PaperTextPoint) -> Unit,
) {
    val density = LocalDensity.current
    val touchPx = with(density) { HANDLE_TOUCH_SIZE.toPx() }
    var dragging by remember { mutableStateOf(false) }
    var dragOrigin by remember { mutableStateOf(anchorPx) }
    val latestAnchor by rememberUpdatedState(anchorPx)
    val latestMove by rememberUpdatedState(onMovePoint)
    val anchorRatioX = if (isStart) HANDLE_START_X_RATIO else HANDLE_END_X_RATIO
    val offsetX = (anchorPx.x - touchPx * anchorRatioX).roundToInt()
    val offsetY = (anchorPx.y - touchPx * HANDLE_TIP_Y_RATIO).roundToInt()
    Box(
        Modifier.offset { IntOffset(offsetX, offsetY) }
            .size(HANDLE_TOUCH_SIZE)
            .semantics { contentDescription = if (isStart) "选区起点拖柄" else "选区终点拖柄" }
            .pointerInput(isStart, pageWidthPx, pageHeightPx) {
                var accum = Offset.Zero
                detectDragGestures(
                    onDragStart = {
                        dragging = true
                        dragOrigin = latestAnchor
                        accum = Offset.Zero
                    },
                    onDragCancel = { dragging = false },
                    onDragEnd = { dragging = false },
                ) { change, dragAmount ->
                    change.consume()
                    accum += dragAmount
                    val nextPx = dragOrigin + accum
                    val xUnits =
                        ((nextPx.x / pageWidthPx).coerceIn(0f, 1f) * PaperRegion.UNITS).roundToInt()
                    val yUnits =
                        ((nextPx.y / pageHeightPx).coerceIn(0f, 1f) * PaperRegion.UNITS)
                            .roundToInt()
                    latestMove(PaperTextPoint(xUnits, yUnits))
                }
            }
    ) {
        PaperTeardropGraphic(dragging, anchorRatioX, color)
    }
}

@Composable
private fun PaperTeardropGraphic(dragging: Boolean, anchorRatioX: Float, color: Color) {
    Canvas(Modifier.fillMaxSize()) {
        val scale = if (dragging) HANDLE_ACTIVE_SCALE else 1f
        val r = size.minDimension * HANDLE_CIRCLE_RATIO * scale
        val tipX = size.width * anchorRatioX
        val tipY = size.height * HANDLE_TIP_Y_RATIO
        val cx = size.width * HANDLE_HALF
        val cy = size.height * HANDLE_CENTER_Y_RATIO
        val path =
            Path().apply {
                moveTo(tipX, tipY)
                lineTo(cx - r * HANDLE_SHOULDER_X, cy - r * HANDLE_SHOULDER_Y)
                lineTo(cx + r * HANDLE_SHOULDER_X, cy - r * HANDLE_SHOULDER_Y)
                close()
            }
        drawPath(path, color = color)
        drawCircle(color = color, radius = r, center = Offset(cx, cy))
        drawCircle(
            color = Color.White.copy(alpha = HANDLE_INNER_DOT_ALPHA),
            radius = r * HANDLE_INNER_DOT_RATIO,
            center = Offset(cx, cy),
        )
    }
}

@Composable
internal fun PaperSelectionFloatingBar(
    region: PaperRegion,
    pageWidthPx: Float,
    pageHeightPx: Float,
    previewText: String,
    sourceRectsInRoot: List<Rect>,
    enabled: Boolean,
    split: Boolean,
    attachHint: Boolean,
    onAdd: () -> Unit,
    onDragCommit: (Offset) -> Unit,
    onCancel: () -> Unit,
) {
    val offset = computeFloatingBarOffset(region, pageWidthPx, pageHeightPx, split && enabled)
    val primary = MaterialTheme.colorScheme.primary
    Surface(
        modifier = Modifier.offset { offset }.height(CAPSULE_HEIGHT),
        shape = CircleShape,
        color =
            MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = CAPSULE_SURFACE_ALPHA),
        border = BorderStroke(1.2.dp, primary.copy(alpha = CAPSULE_BORDER_ALPHA)),
        shadowElevation = 5.dp,
    ) {
        Row(
            Modifier.padding(start = 6.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (attachHint) {
                Canvas(Modifier.padding(start = 4.dp).size(6.dp)) { drawCircle(color = primary) }
            }
            TextButton(
                enabled = enabled,
                onClick = onAdd,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text("加入当前画布", style = MaterialTheme.typography.labelMedium)
            }
            if (split && enabled) {
                PaperDragToCanvasAnchor(previewText, sourceRectsInRoot, primary, onDragCommit)
            }
            IconButton(onClick = onCancel, modifier = Modifier.size(CAPSULE_CLOSE_SIZE)) {
                Icon(AppIcons.Close, contentDescription = "取消选区", modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun computeFloatingBarOffset(
    region: PaperRegion,
    pageWidthPx: Float,
    pageHeightPx: Float,
    wideCapsule: Boolean,
): IntOffset {
    val density = LocalDensity.current
    val unit = PaperRegion.UNITS.toFloat()
    val estW =
        with(density) {
            (if (wideCapsule) CAPSULE_ESTIMATED_W_SPLIT_DP else CAPSULE_ESTIMATED_W_NARROW_DP)
                .dp
                .toPx()
        }
    val estH = with(density) { CAPSULE_ESTIMATED_H_DP.dp.toPx() }
    val gap = with(density) { CAPSULE_GAP_DP.dp.toPx() }
    val pad = with(density) { CAPSULE_EDGE_PAD_DP.dp.toPx() }
    val centerX = (region.left + region.right) / 2f / unit * pageWidthPx
    val topY = region.top / unit * pageHeightPx
    val bottomY = region.bottom / unit * pageHeightPx
    val x = (centerX - estW / 2f).coerceIn(pad, (pageWidthPx - estW - pad).coerceAtLeast(pad))
    val y =
        if (topY - estH - gap >= pad) topY - estH - gap
        else (bottomY + gap).coerceAtMost((pageHeightPx - estH - pad).coerceAtLeast(pad))
    return IntOffset(x.roundToInt(), y.roundToInt())
}

@Composable
private fun PaperDragToCanvasAnchor(
    previewText: String,
    sourceRectsInRoot: List<Rect>,
    primary: Color,
    onDragCommit: (Offset) -> Unit,
) {
    val reader = LocalStudyReader.current
    var dragCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val latestCommit by rememberUpdatedState(onDragCommit)
    val latestPreview by rememberUpdatedState(previewText)
    val latestRects by rememberUpdatedState(sourceRectsInRoot)
    Text(
        "拖到画布",
        style = MaterialTheme.typography.labelMedium,
        color = primary,
        modifier =
            Modifier.padding(horizontal = 6.dp)
                .onGloballyPositioned { dragCoords = it }
                .pointerInput(Unit) {
                    var session: PaperDragSession? = null
                    detectDragGestures(
                        onDragStart = { local ->
                            val origin = dragCoords?.positionInRoot() ?: Offset.Zero
                            val s =
                                PaperDragSession(
                                    latestPreview,
                                    latestRects,
                                    origin + local,
                                    latestCommit,
                                )
                            session = s
                            reader.startExcerptDrag(s)
                        },
                        onDragCancel = {
                            session?.let { reader.finishExcerptDrag(it, commit = false) }
                            session = null
                        },
                        onDragEnd = {
                            session?.let { reader.finishExcerptDrag(it, commit = true) }
                            session = null
                        },
                    ) { change, _ ->
                        change.consume()
                        val origin = dragCoords?.positionInRoot() ?: Offset.Zero
                        session?.let { reader.updateExcerptDrag(it, origin + change.position) }
                    }
                },
    )
}

package com.dian.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import com.dian.model.PaperRegion
import java.io.File
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

private const val MAX_PAPER_ZOOM = 3f
private const val MAX_PAGE_LAYOUT_EDGE_PX = 12_000
private const val BOX_SELECTION_FILL_ALPHA = 0.16f
private val PAPER_CITATION_FILL = Color(0x55D4B46A)
private val PAPER_CITATION_BORDER = Color(0xFF9C7B32)
private val PAPER_PAGE_SPACING = 2.dp

internal class PaperViewportCallbacks(
    val split: Boolean,
    val canSubmitSelection: Boolean,
    val attachHint: Boolean,
    val onLongPressText: (Int, PaperTextPoint) -> Unit,
    val onAdjustTextHandle: (Int, Boolean, PaperTextPoint) -> Unit,
    val onClearSelection: () -> Unit,
    val onSubmitSelection: (Offset?) -> Unit,
)

internal class PaperViewportState(openingPage: Int) {
    val list = LazyListState(firstVisibleItemIndex = (openingPage - 1).coerceAtLeast(0))
    var citationRevealed = false
    var scale by mutableFloatStateOf(1f)
        private set

    var bounds by mutableStateOf(IntRect.Zero)
    private var horizontal by mutableFloatStateOf(0f)

    val page: Int
        get() = list.firstVisibleItemIndex + 1

    fun offset(width: Float): Float = horizontal * width

    fun pan(delta: Float, width: Float) {
        horizontal = (horizontal - delta / width).coerceIn(0f, scale - 1f)
    }

    fun transform(zoom: Float, center: Offset, pan: Offset, width: Float) {
        if (!center.x.isFinite() || !center.y.isFinite()) return
        if (!zoom.isFinite() || width <= 0f) return
        val next = (scale * zoom).coerceIn(1f, MAX_PAPER_ZOOM)
        val change = next / scale
        horizontal =
            ((horizontal + center.x / width) * change - (center.x + pan.x) / width).coerceIn(
                0f,
                next - 1f,
            )
        if (next != scale) {
            val scroll =
                ((list.firstVisibleItemScrollOffset + center.y) * change - center.y - pan.y)
            scale = next
            list.requestScrollToItem(
                list.firstVisibleItemIndex,
                scroll.roundToInt().coerceAtLeast(0),
            )
        } else {
            list.dispatchRawDelta(-pan.y)
        }
    }
}

@Composable
internal fun PaperViewport(
    file: File,
    document: PaperDocument,
    paper: PaperLocation,
    state: PaperReaderState,
    viewport: PaperViewportState,
    controlsHeight: Int,
    callbacks: PaperViewportCallbacks,
) {
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .clipToBounds()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .onGloballyPositioned { viewport.bounds = it.paperBoundsInRoot() }
            .semantics { contentDescription = "PDF 阅读区" }
    ) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val browsing = state.tool == PaperTool.BROWSE
        val pageWidth = maxWidth * viewport.scale
        val lastHeight = pageWidth / document.lastPageRatio
        val controlsSpace = with(density) { controlsHeight.toDp() }
        // Leave room for pixel rounding so the previous page cannot remain first on a jump.
        val margin = maxOf(controlsSpace, maxHeight - lastHeight + PAPER_PAGE_SPACING)
        val region = paper.target.region
        PaperRevealCitation(paper, document, state, viewport, maxWidth, maxHeight, controlsSpace)
        LazyColumn(
            modifier =
                Modifier.fillMaxSize()
                    .paperPinch(browsing, viewport, widthPx)
                    .draggable(
                        rememberDraggableState { viewport.pan(it, widthPx) },
                        Orientation.Horizontal,
                        enabled = browsing && viewport.scale > 1f,
                    ),
            state = viewport.list,
            userScrollEnabled = browsing,
            contentPadding = PaddingValues(bottom = margin),
            verticalArrangement = Arrangement.spacedBy(PAPER_PAGE_SPACING),
        ) {
            items(document.pages, key = { it + 1 }) { index ->
                val number = index + 1
                val opening = number == document.openingNumber
                val citedPage = number == paper.target.page
                PaperViewportPage(
                    file = file,
                    number = number,
                    opening = document.openingPage.takeIf { opening },
                    defaultRatio =
                        if (number == document.pages) document.lastPageRatio
                        else document.openingPage.ratio,
                    width = pageWidth,
                    viewport = viewport,
                    widthPx = widthPx,
                    state = state,
                    citation = region.takeIf { citedPage && state.showCitation },
                    callbacks = callbacks,
                )
            }
        }
    }
}

@Composable
private fun PaperRevealCitation(
    paper: PaperLocation,
    document: PaperDocument,
    state: PaperReaderState,
    viewport: PaperViewportState,
    width: Dp,
    height: Dp,
    controls: Dp,
) {
    val region = paper.target.region ?: return
    if (viewport.citationRevealed) return
    val density = LocalDensity.current
    LaunchedEffect(width, height, controls > 0.dp) {
        if (controls <= 0.dp || !state.showCitation || viewport.page != paper.target.page)
            return@LaunchedEffect
        val ratio = (region.top + region.bottom) / (2f * PaperRegion.UNITS)
        val pageHeight = width * viewport.scale / document.openingPage.ratio
        val exposedHeight = (height - controls).coerceAtLeast(1.dp)
        val scroll =
            (pageHeight * ratio - exposedHeight / 2).coerceIn(
                0.dp,
                maxOf(0.dp, pageHeight - exposedHeight),
            )
        viewport.list.scrollToItem(paper.target.page - 1, with(density) { scroll.roundToPx() })
        viewport.citationRevealed = true
    }
}

private fun Modifier.paperPinch(
    enabled: Boolean,
    viewport: PaperViewportState,
    width: Float,
): Modifier =
    if (!enabled) this
    else
        pointerInput(viewport, width) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var pinching = false
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.count { it.pressed } >= 2) {
                        pinching = true
                        viewport.transform(
                            event.calculateZoom(),
                            event.calculateCentroid(useCurrent = false),
                            event.calculatePan(),
                            width,
                        )
                    }
                    if (pinching) event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }

@Composable
private fun PaperViewportPage(
    file: File,
    number: Int,
    opening: RenderedPaperPage?,
    defaultRatio: Float,
    width: Dp,
    viewport: PaperViewportState,
    widthPx: Float,
    state: PaperReaderState,
    citation: PaperRegion?,
    callbacks: PaperViewportCallbacks,
) {
    var page by remember(file, number, opening) { mutableStateOf(opening) }
    var failure by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(file, number) {
        if (opening == null)
            paperOperation({ failure = it }) { page = renderPaperPage(file, number) }
    }
    val ratio = page?.ratio ?: defaultRatio
    val layoutEdge = with(LocalDensity.current) { MAX_PAGE_LAYOUT_EDGE_PX.toDp() }
    val displayWidth = minOf(width, layoutEdge, layoutEdge * ratio)
    Layout(
        modifier = Modifier.fillMaxWidth(),
        content = {
            val rendered = page
            if (rendered == null)
                Box(
                    Modifier.fillMaxWidth().aspectRatio(ratio).background(Color.White),
                    contentAlignment = Alignment.Center,
                ) {
                    failure?.let { Text(it, color = Color.Black) }
                }
            else
                PaperPageSurface(
                    page = rendered,
                    detail = PaperDetailSource(file, number, viewport),
                    width = displayWidth,
                    description = if (viewport.page == number) "PDF 页面" else "PDF 第 $number 页",
                    state = state,
                    pageNumber = number,
                    citation = citation,
                    callbacks = callbacks,
                )
        },
    ) { measurables, constraints ->
        val item =
            measurables
                .single()
                .measure(Constraints.fixedWidth(displayWidth.roundToPx().coerceAtLeast(1)))
        layout(constraints.maxWidth, item.height) {
            val overflow = (item.width - constraints.maxWidth).coerceAtLeast(0)
            val left =
                if (overflow == 0) (constraints.maxWidth - item.width) / 2
                else -viewport.offset(widthPx).roundToInt().coerceIn(0, overflow)
            item.place(left, 0)
        }
    }
}

@Composable
private fun PaperPageSurface(
    page: RenderedPaperPage,
    detail: PaperDetailSource,
    width: Dp,
    description: String,
    state: PaperReaderState,
    pageNumber: Int,
    citation: PaperRegion?,
    callbacks: PaperViewportCallbacks,
) {
    val density = LocalDensity.current
    var drag by remember { mutableStateOf<PaperSelection?>(null) }
    var bounds by remember { mutableStateOf<Rect?>(null) }
    var detailBounds by remember { mutableStateOf(IntRect.Zero) }
    val patch = rememberPaperDetailPatch(detail, page.bitmap) { detailBounds }
    val pageWidthPx = with(density) { width.toPx() }.coerceAtLeast(1f)
    val pageHeightPx = (pageWidthPx / page.ratio).coerceAtLeast(1f)
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    val currentCallbacks by rememberUpdatedState(callbacks)
    Box(
        Modifier.fillMaxWidth()
            .aspectRatio(page.ratio)
            .onGloballyPositioned {
                val origin = it.positionInRoot()
                bounds = Rect(origin, Size(it.size.width.toFloat(), it.size.height.toFloat()))
                detailBounds = it.paperBoundsInRoot()
            }
            .paperPageGesture(
                page = page,
                pageNumber = pageNumber,
                selecting = state.tool != PaperTool.BROWSE,
                boundsProvider = { bounds },
                onDragChange = { drag = it },
                onBoxSelect = { state.select(pageNumber, it) },
                onLongPressHaptic = { feedback.pulseFeedback(view, HapticStyle.LIGHT_TICK) },
                currentCallbacks = { currentCallbacks },
            )
    ) {
        Image(
            remember(page) { page.bitmap.asImageBitmap() },
            description,
            Modifier.fillMaxSize().semantics {
                if (patch != null) stateDescription = "可见区域已高清重绘"
            },
        )
        if (patch != null) PaperDetailOverlay(patch, Modifier.matchParentSize())
        PaperPageDecorations(
            state = state,
            pageNumber = pageNumber,
            width = width,
            ratio = page.ratio,
            pageWidthPx = pageWidthPx,
            pageHeightPx = pageHeightPx,
            pageOrigin = bounds?.topLeft ?: Offset.Zero,
            drag = drag,
            citation = citation,
            callbacks = callbacks,
        )
    }
}

private fun Modifier.paperPageGesture(
    page: RenderedPaperPage,
    pageNumber: Int,
    selecting: Boolean,
    boundsProvider: () -> Rect?,
    onDragChange: (PaperSelection?) -> Unit,
    onBoxSelect: (PaperSelection) -> Unit,
    onLongPressHaptic: () -> Unit,
    currentCallbacks: () -> PaperViewportCallbacks,
): Modifier =
    when {
        selecting -> paperBoxSelectGesture(page, boundsProvider, onDragChange, onBoxSelect)
        supportsPaperTextSelection() ->
            pointerInput(pageNumber) {
                detectTapGestures(
                    onTap = { currentCallbacks().onClearSelection() },
                    onLongPress = { local ->
                        val x =
                            ((local.x / size.width).coerceIn(0f, 1f) * PaperRegion.UNITS)
                                .roundToInt()
                        val y =
                            ((local.y / size.height).coerceIn(0f, 1f) * PaperRegion.UNITS)
                                .roundToInt()
                        onLongPressHaptic()
                        currentCallbacks().onLongPressText(pageNumber, PaperTextPoint(x, y))
                    },
                )
            }
        else -> this
    }

@Composable
private fun PaperPageDecorations(
    state: PaperReaderState,
    pageNumber: Int,
    width: Dp,
    ratio: Float,
    pageWidthPx: Float,
    pageHeightPx: Float,
    pageOrigin: Offset,
    drag: PaperSelection?,
    citation: PaperRegion?,
    callbacks: PaperViewportCallbacks,
) {
    val selectedBox = state.selection?.takeIf { it.page == pageNumber }?.area
    val textRange = state.textRange?.takeIf { it.page == pageNumber }
    val searchMatches =
        if (state.search.matchedPage == pageNumber) state.search.matches else emptyList()
    if (searchMatches.isNotEmpty()) {
        PaperSearchHighlightsCanvas(searchMatches, state.search.focusedIndex)
    }
    val hasActiveOverlay = drag != null || selectedBox != null || textRange != null
    if (!hasActiveOverlay && citation != null) {
        PaperCitationHighlight(citation, width, width / ratio)
    }
    (drag ?: selectedBox)?.let { PaperSelectionHighlight(it) }
    if (textRange != null) {
        PaperTextRangeOverlay(
            range = textRange,
            pageWidthPx = pageWidthPx,
            pageHeightPx = pageHeightPx,
            pageOriginInRoot = pageOrigin,
            split = callbacks.split,
            canDrag = callbacks.canSubmitSelection,
            onAdjustHandle = { isStart, pt ->
                callbacks.onAdjustTextHandle(pageNumber, isStart, pt)
            },
            onDragCommit = { drop -> callbacks.onSubmitSelection(drop) },
        )
    }
    val floatingRegion =
        if (drag != null) null else textRange?.sourceRegion ?: selectedBox?.region()
    if (floatingRegion != null) {
        PaperPageFloatingBar(
            region = floatingRegion,
            textRange = textRange,
            fallbackText = state.text,
            pageOrigin = pageOrigin,
            pageWidthPx = pageWidthPx,
            pageHeightPx = pageHeightPx,
            callbacks = callbacks,
        )
    }
}

@Composable
private fun PaperPageFloatingBar(
    region: PaperRegion,
    textRange: PaperTextRange?,
    fallbackText: String,
    pageOrigin: Offset,
    pageWidthPx: Float,
    pageHeightPx: Float,
    callbacks: PaperViewportCallbacks,
) {
    val rects =
        mapPaperRegionsToRoot(
            textRange?.highlights ?: listOf(region),
            pageOrigin,
            pageWidthPx,
            pageHeightPx,
        )
    PaperSelectionFloatingBar(
        region = region,
        pageWidthPx = pageWidthPx,
        pageHeightPx = pageHeightPx,
        previewText = textRange?.text ?: fallbackText.ifBlank { "PDF 摘图" },
        sourceRectsInRoot = rects,
        enabled = callbacks.canSubmitSelection,
        split = callbacks.split,
        attachHint = callbacks.attachHint,
        onAdd = { callbacks.onSubmitSelection(null) },
        onDragCommit = { drop -> callbacks.onSubmitSelection(drop) },
        onCancel = callbacks.onClearSelection,
    )
}

private fun Modifier.paperBoxSelectGesture(
    page: RenderedPaperPage,
    boundsProvider: () -> Rect?,
    onDragChange: (PaperSelection?) -> Unit,
    onSelect: (PaperSelection) -> Unit,
): Modifier =
    pointerInput(page) {
        var activeDrag: PaperSelection? = null
        var startBounds: Rect? = null
        fun normalized(point: Offset) =
            Offset(
                (point.x / size.width).coerceIn(0f, 1f),
                (point.y / size.height).coerceIn(0f, 1f),
            )
        try {
            detectDragGestures(
                orientationLock = null,
                onDragStart = { down, change, _ ->
                    startBounds = boundsProvider()
                    activeDrag =
                        PaperSelection(normalized(down.position), normalized(change.position))
                    onDragChange(activeDrag)
                },
                onDragCancel = {
                    activeDrag = null
                    onDragChange(null)
                },
                onDragEnd = { up ->
                    val area = activeDrag
                    activeDrag = null
                    onDragChange(null)
                    if (startBounds != null && boundsProvider() == startBounds) {
                        area?.copy(end = normalized(up.position))?.let(onSelect)
                    }
                },
            ) { change, _ ->
                activeDrag = activeDrag?.copy(end = normalized(change.position))
                onDragChange(activeDrag)
            }
        } finally {
            activeDrag = null
            onDragChange(null)
        }
    }

@Composable
private fun PaperCitationHighlight(region: PaperRegion, width: Dp, height: Dp) {
    val unit = PaperRegion.UNITS.toFloat()
    Box(
        Modifier.absoluteOffset(width * (region.left / unit), height * (region.top / unit))
            .size(
                width * ((region.right - region.left) / unit),
                height * ((region.bottom - region.top) / unit),
            )
            .background(PAPER_CITATION_FILL)
            .border(2.dp, PAPER_CITATION_BORDER)
            .semantics { contentDescription = "原文摘录位置" }
    )
}

@Composable
private fun PaperSelectionHighlight(area: PaperSelection) {
    Canvas(Modifier.fillMaxSize()) {
        val origin =
            Offset(
                min(area.start.x, area.end.x) * size.width,
                min(area.start.y, area.end.y) * size.height,
            )
        val extent =
            Size(
                abs(area.start.x - area.end.x) * size.width,
                abs(area.start.y - area.end.y) * size.height,
            )
        drawRect(Color.Blue.copy(alpha = BOX_SELECTION_FILL_ALPHA), origin, extent)
        drawRect(Color.Blue, origin, extent, style = Stroke(1.dp.toPx()))
    }
}

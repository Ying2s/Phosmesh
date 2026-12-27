package com.dian.app

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dian.model.removeMediaReference
import kotlinx.coroutines.launch

private const val MAX_VIEWER_IMAGE_PX = 2048
private const val VIEWER_ENTER_MS = 180
private const val VIEWER_EXIT_MS = 120
private const val VIEWER_START_SCALE = 0.93f
private const val MIN_VIEWER_SCALE = 1f
private const val MAX_VIEWER_SCALE = 5f
private const val VIEWER_DOUBLE_TAP_SCALE = 2.5f
private const val VIEWER_SCRIM_ALPHA = 0.94f
private const val VIEWER_STATUS_ALPHA = 0.85f
private val VIEWER_BUTTON_MIN_HEIGHT = 48.dp

internal fun AppMediaHost.openImage(
    assetPath: String,
    fallbackAssetPath: String? = null,
    title: String = "",
    moduleId: String? = null,
) {
    openImageGallery(
        listOf(ViewingImage(assetPath, fallbackAssetPath, title)),
        0,
        moduleId = moduleId,
    )
}

internal fun AppMediaHost.openImageGallery(
    items: List<ViewingImage>,
    initialIndex: Int,
    fallback: ViewingImage? = null,
    moduleId: String? = null,
) {
    val targetModuleId =
        moduleId ?: controller.state.value.let { it.draft?.module ?: it.editor?.module }
    val bounded = items.take(MAX_GALLERY_ITEMS)
    val resolved =
        if (initialIndex in bounded.indices) {
            ViewingImageGallery(bounded, initialIndex, targetModuleId)
        } else {
            fallback?.let { ViewingImageGallery(listOf(it), 0, targetModuleId) }
        }
    if (resolved != null) mutableViewingGallery.value = resolved
}

internal fun AppMediaHost.closeImage() {
    mutableViewingGallery.value = null
}

internal fun markdownImageGallery(blocks: List<MarkdownBlock>): List<ViewingImage> =
    blocks.filterIsInstance<MarkdownBlock.MediaImage>().take(MAX_GALLERY_ITEMS).map {
        ViewingImage(it.assetPath, it.fallbackAssetPath, it.alt)
    }

@Composable
internal fun MediaImageViewerOverlay(host: AppMediaHost) {
    val gallery by host.viewingGallery.collectAsStateWithLifecycle()
    val currentGallery = gallery ?: return
    val pagerState =
        rememberPagerState(initialPage = currentGallery.initialIndex) {
            currentGallery.items.size
        }
    val activeIdx = pagerState.currentPage.coerceIn(0, currentGallery.items.lastIndex)
    val item = currentGallery.items[activeIdx]
    val activePath = host.resolvePreferredAssetPath(item.assetPath, item.fallbackAssetPath)
    val workspaceKey = host.currentWorkspaceKey()
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    var lastObservedPage by
        remember(currentGallery) { mutableIntStateOf(currentGallery.initialIndex) }
    val transition = remember(currentGallery) { Animatable(0f) }
    var closing by remember(currentGallery) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(currentGallery) {
        transition.animateTo(1f, tween(VIEWER_ENTER_MS, easing = FastOutSlowInEasing))
    }
    LaunchedEffect(currentGallery, workspaceKey, activeIdx, activePath) {
        if (activeIdx != lastObservedPage) {
            lastObservedPage = activeIdx
            feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
        }
        host.coverImages.setCover(workspaceKey, currentGallery.moduleId, activePath)
    }
    val dismiss = {
        if (!closing) {
            closing = true
            host.coverImages.setCover(workspaceKey, currentGallery.moduleId, activePath)
            scope.launch {
                runCatching {
                    transition.animateTo(0f, tween(VIEWER_EXIT_MS, easing = FastOutSlowInEasing))
                }
                host.closeImage()
            }
        }
    }
    val suffix =
        if (currentGallery.items.size > 1 && currentGallery.moduleId != null) " · 模块封面" else ""
    ViewerDialogFrame(
        host,
        currentGallery,
        pagerState,
        item.title.ifBlank { activePath.substringAfterLast('/') },
        "${activeIdx + 1} / ${currentGallery.items.size}$suffix",
        host.resolveAssetFile(activePath),
        transition.value,
        closing,
        dismiss,
        activePath,
    )
}

@Composable
private fun ViewerDialogFrame(
    host: AppMediaHost,
    gallery: ViewingImageGallery,
    pagerState: PagerState,
    title: String,
    pageCounter: String,
    activeFile: java.io.File?,
    progress: Float,
    closing: Boolean,
    onDismiss: () -> Unit,
    activePath: String = "",
) {
    var confirmRemove by remember(gallery) { mutableStateOf(false) }
    val moduleId = gallery.moduleId
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val animScale = VIEWER_START_SCALE + (1f - VIEWER_START_SCALE) * progress
        Surface(
            modifier =
                Modifier.fillMaxSize()
                    .graphicsLayer {
                        alpha = progress
                        scaleX = animScale
                        scaleY = animScale
                    }
                    .then(if (closing) Modifier.clearAndSetSemantics {} else Modifier),
            color = Color.Black.copy(alpha = VIEWER_SCRIM_ALPHA),
        ) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                ViewerTopBar(
                    title = title,
                    pageCounter = pageCounter,
                    multiPage = gallery.items.size > 1,
                    canOpenExternally = activeFile != null && !closing,
                    onOpenExternally = {
                        activeFile?.let {
                            openImageExternally(host.context, it, host.onDialogError)
                        }
                    },
                    onClose = onDismiss,
                    onRequestRemove =
                        moduleId
                            ?.takeIf { !closing && activePath.isNotBlank() }
                            ?.let {
                                { confirmRemove = true }
                            },
                )
                ViewerGalleryPager(
                    host,
                    gallery.items,
                    pagerState,
                    Modifier.weight(1f).fillMaxWidth(),
                )
            }
        }
        if (confirmRemove && moduleId != null) {
            ViewerRemoveConfirmDialog(
                onDismiss = { confirmRemove = false },
                onConfirm = {
                    confirmRemove = false
                    host.controller.removeMediaReference(moduleId, activePath) { host.closeImage() }
                },
            )
        }
    }
}

@Composable
private fun ViewerRemoveConfirmDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("从当前笔记移除这张图片？") },
        text = { Text("将从此笔记正文移除该图片引用；原图片文件稍后可在「媒体清理」中释放。") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("移除") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun ViewerTopBar(
    title: String,
    pageCounter: String,
    multiPage: Boolean,
    canOpenExternally: Boolean,
    onOpenExternally: () -> Unit,
    onClose: () -> Unit,
    onRequestRemove: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = AppSpace.medium, vertical = AppSpace.small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (multiPage) {
                Text(
                    pageCounter,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = VIEWER_STATUS_ALPHA),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onRequestRemove != null) {
            FilledTonalButton(
                onClick = onRequestRemove,
                modifier = Modifier.heightIn(min = VIEWER_BUTTON_MIN_HEIGHT),
            ) {
                Icon(AppIcons.Trash, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(AppSpace.tiny))
                Text("移除")
            }
        }
        FilledTonalButton(
            onClick = onOpenExternally,
            enabled = canOpenExternally,
            modifier = Modifier.heightIn(min = VIEWER_BUTTON_MIN_HEIGHT),
        ) {
            Text("系统打开")
        }
        FilledTonalButton(
            onClick = onClose,
            modifier = Modifier.heightIn(min = VIEWER_BUTTON_MIN_HEIGHT),
        ) {
            Icon(AppIcons.Close, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(AppSpace.tiny))
            Text("关闭")
        }
    }
}

@Composable
private fun ViewerGalleryPager(
    host: AppMediaHost,
    items: List<ViewingImage>,
    pagerState: PagerState,
    modifier: Modifier = Modifier,
) {
    var zoomed by remember(pagerState.currentPage) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(modifier) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            userScrollEnabled = !zoomed,
            key = { page -> "$page:${items[page].assetPath}" },
        ) { page ->
            ViewerZoomablePage(host, items[page], page, pagerState.currentPage) { isZoomed ->
                zoomed = isZoomed
            }
        }
        if (items.size > 1) {
            Row(
                Modifier.fillMaxWidth()
                    .padding(horizontal = AppSpace.medium, vertical = AppSpace.small),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalButton(
                    onClick = {
                        scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
                    },
                    enabled = pagerState.currentPage > 0,
                    modifier = Modifier.heightIn(min = VIEWER_BUTTON_MIN_HEIGHT),
                ) {
                    Text("上一张")
                }
                Text(
                    "${pagerState.currentPage + 1} / ${items.size}",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                )
                FilledTonalButton(
                    onClick = {
                        scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                    },
                    enabled = pagerState.currentPage < items.lastIndex,
                    modifier = Modifier.heightIn(min = VIEWER_BUTTON_MIN_HEIGHT),
                ) {
                    Text("下一张")
                }
            }
        }
    }
}

@Composable
private fun ViewerZoomablePage(
    host: AppMediaHost,
    item: ViewingImage,
    page: Int,
    activePage: Int,
    onZoomChanged: (Boolean) -> Unit,
) {
    val path = host.resolvePreferredAssetPath(item.assetPath, item.fallbackAssetPath)
    val file = host.resolveAssetFile(path)
    val loadedState by
        produceState<Pair<Boolean, Bitmap?>>(
            initialValue = false to null,
            key1 = "${file?.absolutePath}|${file?.length()}|${file?.lastModified()}",
        ) {
            value = true to file?.let { MediaBitmapCache.load(it, MAX_VIEWER_IMAGE_PX) }
        }
    var scale by remember(page, path) { mutableFloatStateOf(MIN_VIEWER_SCALE) }
    var offset by remember(page, path) { mutableStateOf(Offset.Zero) }
    LaunchedEffect(activePage, scale) {
        if (activePage != page && (scale != MIN_VIEWER_SCALE || offset != Offset.Zero)) {
            scale = MIN_VIEWER_SCALE
            offset = Offset.Zero
        } else if (activePage == page) {
            onZoomChanged(scale > MIN_VIEWER_SCALE)
        }
    }
    val transformState = rememberTransformableState { _, zoomChange, panChange, _ ->
        val nextScale = (scale * zoomChange).coerceIn(MIN_VIEWER_SCALE, MAX_VIEWER_SCALE)
        scale = nextScale
        offset = if (nextScale <= MIN_VIEWER_SCALE) Offset.Zero else offset + panChange
    }
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    ViewerZoomableCanvas(
        path = path,
        page = page,
        ready = loadedState.first,
        bitmap = loadedState.second,
        scale = scale,
        offset = offset,
        transformState = transformState,
        onDoubleTap = {
            feedback.pulseFeedback(view, HapticStyle.LIGHT_TICK)
            if (scale > MIN_VIEWER_SCALE) {
                scale = MIN_VIEWER_SCALE
                offset = Offset.Zero
            } else {
                scale = VIEWER_DOUBLE_TAP_SCALE
            }
        },
    )
}

@Composable
private fun ViewerZoomableCanvas(
    path: String,
    page: Int,
    ready: Boolean,
    bitmap: Bitmap?,
    scale: Float,
    offset: Offset,
    transformState: androidx.compose.foundation.gestures.TransformableState,
    onDoubleTap: () -> Unit,
) {
    Box(
        Modifier.fillMaxSize()
            .transformable(state = transformState, canPan = { scale > MIN_VIEWER_SCALE })
            .pointerInput(page, path) { detectTapGestures(onDoubleTap = { onDoubleTap() }) },
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "大图预览",
                contentScale = ContentScale.Fit,
                modifier =
                    Modifier.fillMaxSize().graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
            )
        } else {
            Text(
                if (ready) "无法读取图片文件（$path）" else "正在加载高清图片…",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = VIEWER_STATUS_ALPHA),
            )
        }
    }
}

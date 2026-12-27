package com.dian.app

import android.app.Activity
import android.graphics.Rect
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo

/** Put the workspace on the larger unobstructed side of a separating fold or physical hinge. */
@Composable
internal fun FoldSafeWorkspace(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val activity = context as? Activity
    if (activity == null) {
        content()
        return
    }
    val changes =
        remember(activity) { WindowInfoTracker.getOrCreate(context).windowLayoutInfo(activity) }
    val layout by changes.collectAsStateWithLifecycle<WindowLayoutInfo?>(initialValue = null)
    val fold =
        layout?.displayFeatures?.filterIsInstance<FoldingFeature>()?.firstOrNull {
            it.isSeparating || it.occlusionType == FoldingFeature.OcclusionType.FULL
        }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val density = LocalDensity.current
    BoxWithConstraints(
        Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInWindow() }
    ) {
        val padding =
            fold?.let {
                val bounds = Rect(it.bounds).apply { offset(-origin.x.toInt(), -origin.y.toInt()) }
                with(density) {
                    foldPadding(bounds, constraints.maxWidth, constraints.maxHeight, it.orientation)
                }
            } ?: PaddingValues(0.dp)
        Box(Modifier.fillMaxSize().padding(padding)) { content() }
    }
}

private fun androidx.compose.ui.unit.Density.foldPadding(
    bounds: Rect,
    width: Int,
    height: Int,
    orientation: FoldingFeature.Orientation,
): PaddingValues {
    return if (orientation == FoldingFeature.Orientation.VERTICAL) {
        val left = bounds.left.coerceIn(0, width)
        val right = bounds.right.coerceIn(0, width)
        if (left >= width - right) PaddingValues(end = (width - left).toDp())
        else PaddingValues(start = right.toDp())
    } else {
        val top = bounds.top.coerceIn(0, height)
        val bottom = bounds.bottom.coerceIn(0, height)
        if (top >= height - bottom) PaddingValues(bottom = (height - top).toDp())
        else PaddingValues(top = bottom.toDp())
    }
}

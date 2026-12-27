package com.dian.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val TURN_RADIANS = (PI / 2).toFloat()
internal const val TURN_DEGREES = 90f
internal const val FOLD_LOCK_THRESHOLD = 0.42f
private const val FOLD_DRAG_X_WEIGHT = 0.55f
private const val FOLD_PACK_MS = 170
private const val DOMINO_DELAY = 0.065f
private const val CONTACT_END_EPS = 0.015f
private val HANGING_PIVOT = TransformOrigin(0.5f, 0f)

internal class ToolbarFoldMotion(private val scope: CoroutineScope) {
    private val rotation = Animatable(0f)
    private val pack = Animatable(0f)
    private var dragged by mutableStateOf<Float?>(null)
    private var initialProgress = 0f
    private var touchOrigin = Offset.Zero
    private var settling: Job? = null
    var folded by mutableStateOf(false)
        private set

    val progress: Float
        get() = (dragged ?: rotation.value).coerceIn(0f, 1f)

    val packing: Float
        get() = pack.value

    val isDragging: Boolean
        get() = dragged != null

    fun start(root: Offset) {
        settling?.cancel()
        initialProgress = progress
        touchOrigin = root
        dragged = initialProgress
    }

    fun move(root: Offset, distance: Float) {
        val travel = root - touchOrigin
        dragged =
            (initialProgress + (-travel.y + travel.x * FOLD_DRAG_X_WEIGHT) / distance).coerceIn(
                0f,
                1f,
            )
    }

    fun release(cancelled: Boolean) {
        settle(!cancelled && progress >= FOLD_LOCK_THRESHOLD)
    }

    fun settle(lock: Boolean) {
        settling?.cancel()
        val from = progress
        settling =
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                rotation.snapTo(from)
                dragged = null
                if (!lock) {
                    folded = false
                    if (pack.value > 0f) pack.animateTo(0f, tween(FOLD_PACK_MS))
                }
                rotation.animateTo(
                    if (lock) 1f else 0f,
                    spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMedium),
                )
                if (lock) {
                    pack.animateTo(1f, tween(FOLD_PACK_MS))
                    folded = true
                }
            }
    }

    fun dispose() {
        settling?.cancel()
    }
}

@Composable
internal fun ToolbarFoldHapticEffect(fold: ToolbarFoldMotion, contactStart: Map<Int, Float>) {
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    ToolbarFoldDragTicks(fold, contactStart, feedback, view)
    var wasFolded by remember(fold) { mutableStateOf(fold.folded) }
    LaunchedEffect(fold.folded) {
        if (fold.folded != wasFolded) {
            val style = if (fold.folded) HapticStyle.DOUBLE_CONFIRM else HapticStyle.LIGHT_TICK
            feedback.pulseFeedback(view, style)
            wasFolded = fold.folded
        }
    }
}

@Composable
private fun ToolbarFoldDragTicks(
    fold: ToolbarFoldMotion,
    contactStart: Map<Int, Float>,
    feedback: RulerFeedbackCoordinator,
    view: android.view.View,
) {
    var knockedCount by remember(fold) { mutableIntStateOf(0) }
    var crossedLock by remember(fold) { mutableStateOf(false) }
    val dragging = fold.isDragging
    val hits = if (dragging) contactStart.values.count { fold.progress >= it } else 0
    LaunchedEffect(dragging, hits) {
        if (dragging && hits > knockedCount) feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
        knockedCount = hits
    }
    val overLock = dragging && fold.progress >= FOLD_LOCK_THRESHOLD
    LaunchedEffect(dragging, overLock) {
        if (dragging && overLock != crossedLock) {
            val style = if (overLock) HapticStyle.CRISP_CLICK else HapticStyle.MICRO_TICK
            feedback.pulseFeedback(view, style)
        }
        crossedLock = overLock
    }
}

private data class FoldDisc(val center: Offset, val radius: Float)

internal class ToolbarFoldLayout {
    private val tools = mutableStateMapOf<Int, FoldDisc>()
    private val subSizes = mutableStateMapOf<Int, IntSize>()
    var columnOrigin by mutableStateOf(Offset.Zero)
    var hangingOrigin by mutableStateOf<Offset?>(null)
    var hangingSize by mutableStateOf(IntSize.Zero)

    fun measureTool(index: Int, coordinates: LayoutCoordinates) {
        val size = coordinates.size
        val center = coordinates.positionInRoot() + Offset(size.width / 2f, size.height / 2f)
        tools[index] = FoldDisc(center, minOf(size.width, size.height) / 2f)
    }

    fun measureSubtool(index: Int, size: IntSize) {
        subSizes[index] = size
    }

    fun hangingStart(active: Int, fallback: Float): Float =
        tools[active]?.let {
            (it.center.x - columnOrigin.x - hangingSize.width / 2f).coerceAtLeast(0f)
        } ?: fallback

    fun applyHangingPose(
        layer: GraphicsLayerScope,
        active: Int,
        fold: ToolbarFoldMotion,
        foldedGapPx: Float,
    ) {
        val origin = hangingOrigin ?: return
        val anchor = tools[active] ?: return
        val progress = fold.progress
        val angle = TURN_RADIANS * progress
        val restArm = (origin.y - anchor.center.y).coerceAtLeast(anchor.radius)
        val packedArm = anchor.radius + foldedGapPx
        val arm = restArm + (packedArm - restArm) * fold.packing
        val pivot = anchor.center + Offset(sin(angle) * arm, cos(angle) * arm)
        layer.transformOrigin = HANGING_PIVOT
        layer.rotationZ = -TURN_DEGREES * progress
        layer.translationX = pivot.x - origin.x - layer.size.width / 2f
        layer.translationY = pivot.y - origin.y
    }

    fun contacts(active: Int, toolCount: Int, subCount: Int, gap: Float): Map<Int, Float> {
        val anchor = tools[active]
        val origin = hangingOrigin
        if (anchor == null || origin == null) return emptyMap()
        val arm = (origin.y - anchor.center.y).coerceAtLeast(anchor.radius)
        val discs = sweepDiscs(subCount, arm, gap)
        val targets =
            ((active + 1) until toolCount).mapNotNull { index ->
                tools[index]?.let { index to it }
            }
        val direct = targets.mapNotNull { (i, target) ->
            firstContact(anchor.center, target, discs)?.let { i to it }
        }
        return direct
            .minByOrNull { it.second }
            ?.let { first ->
                targets.associate { (index, _) ->
                    val pin = direct.firstOrNull { it.first == index }?.second
                    val domino = first.second + DOMINO_DELAY * kotlin.math.abs(index - first.first)
                    index to minOf(pin ?: domino, domino, 1f - CONTACT_END_EPS)
                }
            } ?: emptyMap()
    }

    private fun sweepDiscs(count: Int, arm: Float, gap: Float): List<Pair<Float, Float>> {
        var top = arm
        return buildList {
            for (index in 0 until count) {
                val size = subSizes[index] ?: return@buildList
                add(top + size.height / 2f to minOf(size.width, size.height) / 2f)
                top += size.height + gap
            }
        }
    }
}

private fun firstContact(
    pivot: Offset,
    target: FoldDisc,
    sweep: List<Pair<Float, Float>>,
): Float? {
    val delta = target.center - pivot
    val distance = delta.getDistance()
    if (delta.x <= 0f || distance <= 0f) return null
    val axis = atan2(delta.x, delta.y)
    return sweep
        .minOfOrNull { (arm, radius) ->
            val reach = target.radius + radius
            val cosine = (distance * distance + arm * arm - reach * reach) / (2f * distance * arm)
            if (cosine > 1f) Float.POSITIVE_INFINITY
            else (axis - acos(cosine.coerceAtLeast(-1f))).coerceAtLeast(0f) / TURN_RADIANS
        }
        ?.takeIf { it <= 1f }
}

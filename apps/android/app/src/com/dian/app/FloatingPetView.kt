package com.dian.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import androidx.core.content.ContextCompat
import kotlin.math.hypot
import kotlin.math.roundToInt

internal const val SIMPLE_VIEW_W_DP = 36
internal const val SIMPLE_VIEW_H_DP = 64
internal const val PET_WAVE_W_DP = 76
internal const val PET_WOKEN_W_DP = 156
internal const val PET_VIEW_H_DP = 108
private const val SIMPLE_BAR_W_DP = 10f
private const val SIMPLE_BAR_H_DP = 46f
private const val SIMPLE_CORNER_DP = 6f
private const val SIMPLE_SPINE_W_DP = 2f
private const val SIMPLE_SPINE_H_DP = 18f
private const val SIMPLE_FILL_COLOR = 0xD81F6A50.toInt()
private const val SIMPLE_SPINE_COLOR = 0xE6F5F3EC.toInt()
private const val EDGE_HIDE_DP = 32f
private const val HALF = 0.5f

internal class FloatingPetCallbacks(
    val onWriteNow: () -> Unit,
    val onLongPressClose: () -> Unit,
    val onPersistPlacement: (Boolean, Float, Float?) -> Unit,
    val onPersistGoodnight: (String) -> Unit,
)

internal class FloatingPetConfig(
    val windowManager: WindowManager,
    val petStyle: Boolean,
    val initialRightSide: Boolean,
    val rhythm: PetRhythmPreferences,
    val callbacks: FloatingPetCallbacks,
)

internal class FloatingPetView
@JvmOverloads
constructor(context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0) :
    View(context, attrs, defStyleAttr) {
    internal val density = resources.displayMetrics.density
    private val powerManager = context.getSystemService(PowerManager::class.java)
    internal var windowManager: WindowManager? = null
    internal var petStyle = false
    internal var rhythm = PetRhythmPreferences()
    internal var callbacks = FloatingPetCallbacks({}, {}, { _, _, _ -> }, {})
    internal var simulation: PetSimulationState? = null
    internal var rightSide = true
    internal var screenInteractive = powerManager?.isInteractive != false
    private var receiverRegistered = false
    internal val exclusionRect = Rect()
    internal val barRect = RectF()
    internal val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val touchController = PetTouchController(this)

    private val screenReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        screenInteractive = false
                        touchController.cancelPending()
                        touchController.foldBackIfWoken()
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        screenInteractive = true
                        kickPetAnimation(this@FloatingPetView)
                    }
                }
            }
        }

    init {
        isClickable = true
        isLongClickable = true
        syncPetAccessibilityDescription(this)
    }

    internal fun configure(config: FloatingPetConfig) {
        windowManager = config.windowManager
        petStyle = config.petStyle
        rightSide = config.initialRightSide
        rhythm = config.rhythm
        callbacks = config.callbacks
        simulation = if (petStyle) PetSimulationState(FloatingPetCatalog.get(context)) else null
        syncPetAccessibilityDescription(this)
        simulation?.configureViewport(
            petTargetWidthDp(this).toFloat(),
            PET_VIEW_H_DP.toFloat(),
            rightSide,
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (petStyle && !receiverRegistered) {
            val filter =
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_SCREEN_ON)
                }
            ContextCompat.registerReceiver(
                context,
                screenReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            receiverRegistered = true
        }
        screenInteractive = powerManager?.isInteractive != false
        applySystemGestureExclusion(this)
        kickPetAnimation(this)
    }

    override fun onDetachedFromWindow() {
        touchController.cancelPending()
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(screenReceiver) }
            receiverRegistered = false
        }
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) kickPetAnimation(this)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        simulation?.configureViewport(w / density, h / density, rightSide)
        applySystemGestureExclusion(this)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (changed) applySystemGestureExclusion(this)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val sim = simulation
        if (!petStyle || sim == null) {
            drawSimpleEdgeBar(this, canvas)
        } else {
            sim.stepAndDraw(
                canvas,
                SystemClock.uptimeMillis(),
                density,
                rhythm,
                callbacks.onPersistGoodnight,
            )
            if (isContinuousPetAnimationAllowed(this)) postInvalidateOnAnimation()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val handled = touchController.handle(event)
        if (touchController.consumePendingTap()) performClick()
        return handled
    }

    override fun performClick(): Boolean {
        super.performClick()
        handlePetTap(this)
        return true
    }
}

internal fun petTargetWidthDp(view: FloatingPetView): Int =
    when {
        !view.petStyle -> SIMPLE_VIEW_W_DP
        view.simulation?.woken == true -> PET_WOKEN_W_DP
        else -> PET_WAVE_W_DP
    }

internal fun petTargetHeightDp(view: FloatingPetView): Int =
    if (view.petStyle) PET_VIEW_H_DP else SIMPLE_VIEW_H_DP

internal fun kickPetAnimation(view: FloatingPetView) {
    if (isContinuousPetAnimationAllowed(view)) view.postInvalidateOnAnimation()
    else view.invalidate()
}

internal fun handlePetTap(view: FloatingPetView) {
    val sim = view.simulation
    val params = view.layoutParams as? WindowManager.LayoutParams
    if (view.petStyle && sim != null && !sim.woken) {
        sim.setWokenState(true, SystemClock.uptimeMillis(), view.rhythm)
        syncPetAccessibilityDescription(view)
        if (params != null) resizePetOverlayWindow(view, params)
        kickPetAnimation(view)
    } else {
        view.callbacks.onWriteNow()
    }
}

internal fun syncPetAccessibilityDescription(view: FloatingPetView) {
    val sleepingPet = view.petStyle && view.simulation?.woken != true
    view.contentDescription = if (sleepingPet) "唤醒点阵桌宠，长按关闭悬浮快记" else "写下此刻，长按关闭悬浮快记"
}

internal fun isContinuousPetAnimationAllowed(view: FloatingPetView): Boolean =
    view.petStyle &&
        view.isAttachedToWindow &&
        view.windowVisibility == View.VISIBLE &&
        view.screenInteractive &&
        !isReducedMotionEnabled(view.context)

internal fun applySystemGestureExclusion(view: FloatingPetView) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && view.width > 0 && view.height > 0) {
        view.exclusionRect.set(0, 0, view.width, view.height)
        view.systemGestureExclusionRects = listOf(view.exclusionRect)
    }
}

internal fun resizePetOverlayWindow(view: FloatingPetView, params: WindowManager.LayoutParams) {
    val metrics = view.resources.displayMetrics
    val targetW = (petTargetWidthDp(view) * view.density).roundToInt()
    val targetH = (petTargetHeightDp(view) * view.density).roundToInt()
    params.width = targetW
    params.height = targetH
    params.x = if (view.rightSide) (metrics.widthPixels - targetW).coerceAtLeast(0) else 0
    view.simulation?.configureViewport(
        petTargetWidthDp(view).toFloat(),
        petTargetHeightDp(view).toFloat(),
        view.rightSide,
    )
    runCatching { view.windowManager?.updateViewLayout(view, params) }
    view.invalidate()
}

internal fun drawSimpleEdgeBar(view: FloatingPetView, canvas: Canvas) {
    val d = view.density
    val barW = SIMPLE_BAR_W_DP * d
    val barH = SIMPLE_BAR_H_DP * d
    val corner = SIMPLE_CORNER_DP * d
    val left = if (view.rightSide) view.width - barW else 0f
    val top = (view.height - barH) * HALF
    view.barRect.set(left, top, left + barW, top + barH)
    view.barPaint.color = SIMPLE_FILL_COLOR
    canvas.drawRoundRect(view.barRect, corner, corner, view.barPaint)
    val spineW = SIMPLE_SPINE_W_DP * d
    val spineH = SIMPLE_SPINE_H_DP * d
    val cx = view.barRect.centerX()
    val cy = view.barRect.centerY()
    view.barRect.set(
        cx - spineW * HALF,
        cy - spineH * HALF,
        cx + spineW * HALF,
        cy + spineH * HALF,
    )
    view.barPaint.color = SIMPLE_SPINE_COLOR
    canvas.drawRoundRect(view.barRect, spineW, spineW, view.barPaint)
}

private class PetTouchController(private val host: FloatingPetView) {
    private val touchSlop = ViewConfiguration.get(host.context).scaledTouchSlop
    private val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
    private var originRawX = 0f
    private var originRawY = 0f
    private var baseWinY = 0
    private var dragging = false
    private var longPressConsumed = false
    private var pendingTap = false

    private val longPressRunnable = Runnable {
        if (!dragging && host.isAttachedToWindow) {
            longPressConsumed = true
            host.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            host.callbacks.onLongPressClose()
        }
    }

    fun consumePendingTap(): Boolean {
        val hadTap = pendingTap
        pendingTap = false
        return hadTap
    }

    fun cancelPending() {
        host.removeCallbacks(longPressRunnable)
        dragging = false
        pendingTap = false
        host.simulation?.dragging = false
    }

    fun handle(event: MotionEvent): Boolean {
        val params = host.layoutParams as? WindowManager.LayoutParams ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> onDown(event, params)
            MotionEvent.ACTION_MOVE -> onMove(event, params)
            MotionEvent.ACTION_UP -> onUp(event, params)
            MotionEvent.ACTION_CANCEL -> cancelPending()
        }
        return true
    }

    private fun onDown(event: MotionEvent, params: WindowManager.LayoutParams) {
        originRawX = event.rawX
        originRawY = event.rawY
        baseWinY = params.y
        dragging = false
        longPressConsumed = false
        host.simulation?.dragging = false
        host.postDelayed(longPressRunnable, longPressTimeout)
    }

    private fun onMove(event: MotionEvent, params: WindowManager.LayoutParams) {
        val totalDx = event.rawX - originRawX
        val totalDy = event.rawY - originRawY
        if (!dragging && hypot(totalDx, totalDy) > touchSlop) {
            dragging = true
            host.removeCallbacks(longPressRunnable)
            wakeForDragIfNeeded(params)
        }
        if (dragging) {
            val metrics = host.resources.displayMetrics
            val oldX = params.x
            val oldY = params.y
            val x = event.rawX.roundToInt() - params.width / 2
            val y = baseWinY + totalDy.roundToInt()
            params.x = x.coerceIn(0, (metrics.widthPixels - params.width).coerceAtLeast(0))
            params.y = y.coerceIn(0, (metrics.heightPixels - params.height).coerceAtLeast(0))
            host.windowManager?.updateViewLayout(host, params)
            host.simulation?.onDragDelta(
                (params.x - oldX) / host.density,
                (params.y - oldY) / host.density,
                SystemClock.uptimeMillis(),
            )
            kickPetAnimation(host)
        }
    }

    private fun wakeForDragIfNeeded(params: WindowManager.LayoutParams) {
        val sim = host.simulation ?: return
        sim.dragging = true
        if (!sim.woken) {
            sim.setWokenState(true, SystemClock.uptimeMillis(), host.rhythm)
            syncPetAccessibilityDescription(host)
            val newWidth = (petTargetWidthDp(host) * host.density).roundToInt()
            params.width = newWidth
            sim.configureViewport(
                petTargetWidthDp(host).toFloat(),
                petTargetHeightDp(host).toFloat(),
                host.rightSide,
            )
        }
    }

    private fun onUp(event: MotionEvent, params: WindowManager.LayoutParams) {
        host.removeCallbacks(longPressRunnable)
        if (dragging) onMove(event, params)
        val wasDragging = dragging
        dragging = false
        host.simulation?.dragging = false
        if (longPressConsumed) return
        if (wasDragging) {
            if (settlePlacement(params, event.rawX)) return
            val dxDp = (event.rawX - originRawX) / host.density
            val dyDp = (event.rawY - originRawY) / host.density
            host.simulation?.onDragReleased(dxDp, dyDp, SystemClock.uptimeMillis(), host.rhythm)
            kickPetAnimation(host)
        } else {
            pendingTap = true
        }
    }

    private fun settlePlacement(params: WindowManager.LayoutParams, fingerX: Float): Boolean {
        val metrics = host.resources.displayMetrics
        val width = metrics.widthPixels.coerceAtLeast(1)
        val height = metrics.heightPixels.coerceAtLeast(1)
        val dock = !host.petStyle || minOf(fingerX, width - fingerX) <= EDGE_HIDE_DP * host.density
        host.rightSide = fingerX > width * HALF
        if (dock) {
            if (host.petStyle) foldBackIfWoken() else resizePetOverlayWindow(host, params)
        }
        val y = ((params.y + params.height * HALF) / height).coerceIn(0f, 1f)
        val x = if (dock) null else ((params.x + params.width * HALF) / width).coerceIn(0f, 1f)
        host.callbacks.onPersistPlacement(host.rightSide, y, x)
        return dock
    }

    fun foldBackIfWoken() {
        val sim = host.simulation
        val params = host.layoutParams as? WindowManager.LayoutParams
        if (sim != null && sim.woken && params != null) {
            sim.setWokenState(false, SystemClock.uptimeMillis(), host.rhythm)
            syncPetAccessibilityDescription(host)
            resizePetOverlayWindow(host, params)
            kickPetAnimation(host)
        }
    }
}

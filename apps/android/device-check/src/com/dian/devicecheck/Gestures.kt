package com.dian.devicecheck

import android.app.UiAutomation
import android.graphics.PointF
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent

private const val MOVE_STEPS = 12
private const val MOVE_DELAY_MS = 16L
private const val LONG_PRESS_MS = 650L

internal class Gestures(private val automation: UiAutomation) {
    fun tap(point: PointF) {
        val start = SystemClock.uptimeMillis()
        event(start, MotionEvent.ACTION_DOWN, listOf(point))
        event(start, MotionEvent.ACTION_UP, listOf(point))
    }

    fun screenshot(): android.graphics.Bitmap =
        checkNotNull(automation.takeScreenshot()) { "Screenshot unavailable" }

    private fun event(start: Long, action: Int, points: List<PointF>) {
        val properties =
            points.indices
                .map { id ->
                    MotionEvent.PointerProperties().apply {
                        this.id = id
                        toolType = MotionEvent.TOOL_TYPE_FINGER
                    }
                }
                .toTypedArray()
        val coordinates =
            points
                .map { point ->
                    MotionEvent.PointerCoords().apply {
                        x = point.x
                        y = point.y
                        pressure = 1f
                        size = 1f
                    }
                }
                .toTypedArray()
        val event =
            MotionEvent.obtain(
                start,
                SystemClock.uptimeMillis(),
                action,
                points.size,
                properties,
                coordinates,
                0,
                0,
                1f,
                1f,
                0,
                0,
                InputDevice.SOURCE_TOUCHSCREEN,
                0,
            )
        try {
            check(automation.injectInputEvent(event, true)) { "Input injection failed: $action" }
        } finally {
            event.recycle()
        }
    }

    fun move(
        from: PointF,
        to: PointF,
        longPress: Boolean = false,
        stepDelayMs: Long = MOVE_DELAY_MS,
        holdBeforeUpMs: Long = 0L,
        beforeRelease: (() -> Unit)? = null,
    ) {
        val start = SystemClock.uptimeMillis()
        event(start, MotionEvent.ACTION_DOWN, listOf(from))
        try {
            if (longPress) SystemClock.sleep(LONG_PRESS_MS)
            dragSegment(start, from, to, stepDelayMs)
            if (holdBeforeUpMs > 0L) SystemClock.sleep(holdBeforeUpMs)
            beforeRelease?.invoke()
        } finally {
            event(start, MotionEvent.ACTION_UP, listOf(to))
        }
    }

    fun moveThrough(points: List<PointF>, atWaypoint: (Int) -> Unit) {
        require(points.size >= 2)
        val start = SystemClock.uptimeMillis()
        var current = points.first()
        event(start, MotionEvent.ACTION_DOWN, listOf(current))
        try {
            points.drop(1).forEachIndexed { index, next ->
                dragSegment(start, current, next, MOVE_DELAY_MS)
                current = next
                atWaypoint(index)
            }
        } finally {
            event(start, MotionEvent.ACTION_UP, listOf(current))
        }
    }

    private fun dragSegment(start: Long, from: PointF, to: PointF, delay: Long) {
        for (step in 1..MOVE_STEPS) {
            val fraction = step.toFloat() / MOVE_STEPS
            val point =
                PointF(from.x + (to.x - from.x) * fraction, from.y + (to.y - from.y) * fraction)
            event(start, MotionEvent.ACTION_MOVE, listOf(point))
            SystemClock.sleep(delay)
        }
    }

    fun zoom(
        center: PointF,
        distance: Float,
        factor: Float,
        dragStart: PointF? = null,
        endCenter: PointF = center,
    ) {
        val start = SystemClock.uptimeMillis()
        fun points(fraction: Float): List<PointF> {
            val x = center.x + (endCenter.x - center.x) * fraction
            val y = center.y + (endCenter.y - center.y) * fraction
            val radius = distance * (1 + (factor - 1) * fraction)
            return listOf(PointF(x - radius, y), PointF(x + radius, y))
        }
        val initial = points(0f)
        event(start, MotionEvent.ACTION_DOWN, listOf(dragStart ?: initial.first()))
        if (dragStart != null) event(start, MotionEvent.ACTION_MOVE, initial.take(1))
        event(
            start,
            MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            initial,
        )
        var current = initial
        try {
            for (step in 1..MOVE_STEPS) {
                current = points(step.toFloat() / MOVE_STEPS)
                event(start, MotionEvent.ACTION_MOVE, current)
                SystemClock.sleep(MOVE_DELAY_MS)
            }
        } finally {
            event(
                start,
                MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                current,
            )
            event(start, MotionEvent.ACTION_UP, current.take(1))
        }
    }
}

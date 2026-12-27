package com.dian.model

import kotlin.math.PI

enum class CardDisplayTier {
    SMALL,
    MEDIUM,
    LARGE,
}

object CardTierLayout {
    private const val SMALL_MAX_AREA = 14_000.0
    private const val LARGE_MIN_AREA = 38_000.0
    private const val MIN_FONT_SCALE = 1.0
    private const val HALF = 0.5
    private const val CIRCLE_V_INSET_RATIO = 0.30
    private const val CAPSULE_V_INSET_RATIO = 0.28
    private const val COMPACT_HEIGHT = 100.0
    private const val COMPACT_V_PAD = 8.0
    private const val RECT_V_PAD = 24.0
    private const val CAPSULE_WIDE_V_PAD = 20.0
    private const val TITLE_RESERVE_DP = 36.0
    private const val EVENT_RESERVE_DP = 22.0
    private const val MEDIA_RESERVE_DP = 40.0
    private const val STATUS_RESERVE_DP = 24.0
    private const val BODY_LINE_HEIGHT_DP = 16.0

    fun usableArea(geometry: NodeGeometry): Double =
        when (geometry.shape) {
            NodeShape.ROUNDED_RECTANGLE -> geometry.width * geometry.height
            NodeShape.CIRCLE -> PI * (geometry.width * HALF) * (geometry.height * HALF)
            NodeShape.CAPSULE -> {
                val minDim = minOf(geometry.width, geometry.height)
                val maxDim = maxOf(geometry.width, geometry.height)
                val straight = (maxDim - minDim) * minDim
                straight + PI * (minDim * HALF) * (minDim * HALF)
            }
        }

    fun classify(geometry: NodeGeometry, fontScale: Float = 1.0f): CardDisplayTier {
        val rawScale = if (fontScale.isFinite()) fontScale.toDouble() else MIN_FONT_SCALE
        val scale = maxOf(rawScale, MIN_FONT_SCALE)
        val effectiveArea = usableArea(geometry) / (scale * scale)
        return when {
            effectiveArea < SMALL_MAX_AREA -> CardDisplayTier.SMALL
            effectiveArea < LARGE_MIN_AREA -> CardDisplayTier.MEDIUM
            else -> CardDisplayTier.LARGE
        }
    }

    fun estimateBodyLines(
        geometry: NodeGeometry,
        hasEvent: Boolean,
        hasMedia: Boolean,
        hasStatus: Boolean,
    ): Int {
        val verticalPadding =
            when (geometry.shape) {
                NodeShape.CIRCLE -> geometry.width * CIRCLE_V_INSET_RATIO
                NodeShape.CAPSULE ->
                    when {
                        geometry.height < COMPACT_HEIGHT -> COMPACT_V_PAD
                        geometry.width > geometry.height -> CAPSULE_WIDE_V_PAD
                        else -> minOf(geometry.width, geometry.height) * CAPSULE_V_INSET_RATIO
                    }
                NodeShape.ROUNDED_RECTANGLE ->
                    if (geometry.height < COMPACT_HEIGHT) COMPACT_V_PAD else RECT_V_PAD
            }
        val reserved =
            verticalPadding +
                TITLE_RESERVE_DP +
                (if (hasEvent) EVENT_RESERVE_DP else 0.0) +
                (if (hasMedia) MEDIA_RESERVE_DP else 0.0) +
                (if (hasStatus) STATUS_RESERVE_DP else 0.0)
        val available = (geometry.height - reserved).coerceAtLeast(BODY_LINE_HEIGHT_DP)
        return (available / BODY_LINE_HEIGHT_DP).toInt().coerceAtLeast(1)
    }
}

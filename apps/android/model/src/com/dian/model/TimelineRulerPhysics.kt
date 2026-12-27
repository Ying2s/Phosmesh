package com.dian.model

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

data class RulerDragStep(
    val rawPosition: Double,
    val displayPosition: Double,
    val activeIndex: Int,
    val crossedSlots: List<Int>,
)

object TimelineRulerPhysics {
    const val DAMPING_ALPHA = 0.42
    const val HYSTERESIS_MARGIN = 0.12
    private const val HALF_SLOT = 0.5
    private const val TAU = 2.0 * PI

    fun maxSlotIndex(slotCount: Int): Int = (slotCount - 1).coerceAtLeast(0)

    fun clampRaw(raw: Double, slotCount: Int): Double =
        if (!raw.isFinite() || slotCount <= 1) 0.0
        else raw.coerceIn(0.0, maxSlotIndex(slotCount).toDouble())

    fun dampedPosition(raw: Double): Double =
        if (!raw.isFinite()) 0.0 else raw - DAMPING_ALPHA * sin(TAU * raw) / TAU

    internal fun forwardThreshold(activeIndex: Int): Double =
        activeIndex + HALF_SLOT + HYSTERESIS_MARGIN

    internal fun backwardThreshold(activeIndex: Int): Double =
        activeIndex - HALF_SLOT - HYSTERESIS_MARGIN
}

class RulerDragTracker(slotCount: Int, initialIndex: Int = 0) {
    var slotCount: Int = slotCount.coerceAtLeast(0)
        private set

    var activeIndex: Int = clampIndex(initialIndex, this.slotCount)
        private set

    var rawPosition: Double = activeIndex.toDouble()
        private set

    val displayPosition: Double
        get() = TimelineRulerPhysics.dampedPosition(rawPosition)

    fun dragBy(deltaSlots: Double): RulerDragStep =
        if (!deltaSlots.isFinite()) currentStep(emptyList())
        else setRawPosition(rawPosition + deltaSlots)

    fun setRawPosition(raw: Double): RulerDragStep {
        val clamped = TimelineRulerPhysics.clampRaw(raw, slotCount)
        rawPosition = clamped
        val maxIdx = TimelineRulerPhysics.maxSlotIndex(slotCount)
        val crossed = ArrayList<Int>()
        while (
            activeIndex < maxIdx && clamped >= TimelineRulerPhysics.forwardThreshold(activeIndex)
        ) {
            activeIndex += 1
            crossed.add(activeIndex)
        }
        while (activeIndex > 0 && clamped <= TimelineRulerPhysics.backwardThreshold(activeIndex)) {
            activeIndex -= 1
            crossed.add(activeIndex)
        }
        return currentStep(crossed)
    }

    fun nearestIndex(): Int =
        if (slotCount <= 1) 0
        else rawPosition.roundToInt().coerceIn(0, TimelineRulerPhysics.maxSlotIndex(slotCount))

    fun snapTo(index: Int): RulerDragStep {
        val target = clampIndex(index, slotCount)
        rawPosition = target.toDouble()
        val crossed =
            if (target != activeIndex) {
                activeIndex = target
                listOf(target)
            } else {
                emptyList()
            }
        return currentStep(crossed)
    }

    fun stepBy(delta: Int): RulerDragStep = snapTo(activeIndex + delta)

    fun sync(newSlotCount: Int, preferredIndex: Int) {
        slotCount = newSlotCount.coerceAtLeast(0)
        activeIndex = clampIndex(preferredIndex, slotCount)
        rawPosition = activeIndex.toDouble()
    }

    private fun currentStep(crossed: List<Int>): RulerDragStep =
        RulerDragStep(
            rawPosition = rawPosition,
            displayPosition = displayPosition,
            activeIndex = activeIndex,
            crossedSlots = crossed,
        )

    private fun clampIndex(index: Int, count: Int): Int =
        if (count <= 1) 0 else index.coerceIn(0, TimelineRulerPhysics.maxSlotIndex(count))
}

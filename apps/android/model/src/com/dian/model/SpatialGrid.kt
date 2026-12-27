package com.dian.model

import kotlin.math.floor

/**
 * Uniform spatial hash broadphase storing node indices by cell coordinate plus an overflow list for
 * oversized boxes. Designed for up to 4096 nodes with incremental single-node updates.
 */
internal class SpatialGrid(
    private val count: Int,
    private val cellSize: Double = DEFAULT_CELL_SIZE,
    private val margin: Double = 0.0,
) {
    private val cells = HashMap<Long, MutableList<Int>>()
    private val largeIndices = ArrayList<Int>()
    private val spans = arrayOfNulls<CellSpan>(count)
    private val visited = IntArray(count)
    private var stamp = 0

    fun insert(index: Int, shape: ShapeGeometry) {
        val span = spanOf(shape)
        spans[index] = span
        if (span.oversized) {
            largeIndices.add(index)
            return
        }
        for (cx in span.minX..span.maxX) {
            for (cy in span.minY..span.maxY) {
                cells.getOrPut(pack(cx, cy)) { ArrayList(INITIAL_BUCKET_CAPACITY) }.add(index)
            }
        }
    }

    fun update(index: Int, newShape: ShapeGeometry) {
        val old = spans[index]
        val next = spanOf(newShape)
        if (old == next) return
        if (old != null) removeFromSpan(index, old)
        spans[index] = next
        if (next.oversized) {
            largeIndices.add(index)
        } else {
            for (cx in next.minX..next.maxX) {
                for (cy in next.minY..next.maxY) {
                    cells.getOrPut(pack(cx, cy)) { ArrayList(INITIAL_BUCKET_CAPACITY) }.add(index)
                }
            }
        }
    }

    fun query(shape: ShapeGeometry, output: MutableList<Int>, limit: Int = Int.MAX_VALUE) {
        require(limit > 0)
        output.clear()
        stamp++
        if (stamp == Int.MAX_VALUE) {
            visited.fill(0)
            stamp = 1
        }
        val span = spanOf(shape)
        if (span.oversized) {
            for (i in 0 until minOf(count, limit)) {
                visited[i] = stamp
                output.add(i)
            }
            return
        }
        for (cx in span.minX..span.maxX) {
            for (cy in span.minY..span.maxY) {
                val bucket = cells[pack(cx, cy)] ?: continue
                collect(bucket, output, limit)
                if (output.size >= limit) return
            }
        }
        collect(largeIndices, output, limit)
    }

    private fun collect(indices: List<Int>, output: MutableList<Int>, limit: Int) {
        for (idx in indices) {
            if (visited[idx] != stamp) {
                visited[idx] = stamp
                output.add(idx)
                if (output.size >= limit) break
            }
        }
    }

    private fun removeFromSpan(index: Int, span: CellSpan) {
        if (span.oversized) {
            largeIndices.remove(index)
            return
        }
        for (cx in span.minX..span.maxX) {
            for (cy in span.minY..span.maxY) {
                val key = pack(cx, cy)
                val bucket = cells[key] ?: continue
                bucket.remove(index)
                if (bucket.isEmpty()) cells.remove(key)
            }
        }
    }

    private fun spanOf(shape: ShapeGeometry): CellSpan {
        val minCx = cellCoord(shape.minX - margin)
        val maxCx = cellCoord(shape.maxX + margin)
        val minCy = cellCoord(shape.minY - margin)
        val maxCy = cellCoord(shape.maxY + margin)
        val oversized =
            (maxCx.toLong() - minCx.toLong() + 1L) > MAX_SPAN_CELLS ||
                (maxCy.toLong() - minCy.toLong() + 1L) > MAX_SPAN_CELLS
        return CellSpan(minCx, maxCx, minCy, maxCy, oversized)
    }

    private fun cellCoord(value: Double): Int =
        floor(value / cellSize)
            .toLong()
            .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
            .toInt()

    private fun pack(cx: Int, cy: Int): Long =
        (cx.toLong() shl CELL_SHIFT_BITS) or (cy.toLong() and LOWER_WORD_MASK)

    private data class CellSpan(
        val minX: Int,
        val maxX: Int,
        val minY: Int,
        val maxY: Int,
        val oversized: Boolean,
    )

    private companion object {
        const val DEFAULT_CELL_SIZE = 240.0
        const val MAX_SPAN_CELLS = 16L
        const val INITIAL_BUCKET_CAPACITY = 4
        const val CELL_SHIFT_BITS = 32
        const val LOWER_WORD_MASK = 0xffffffffL
    }
}

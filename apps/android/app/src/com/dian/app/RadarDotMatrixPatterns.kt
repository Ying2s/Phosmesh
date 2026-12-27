package com.dian.app

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

private const val PATTERN_ROWS = 12
private const val TRAIL_AFTERGLOW = 0.36f
private const val TRAIL_TAIL_FADE_GAIN = 5f
private const val HEAD_DECAY_WEIGHT = 0.62f
private const val MAX_STAGGER = 0.14f
private const val MIN_STAGGER_SPAN = 0.05f
private const val STAGGER_BUCKET_MOD = 7

internal data class GridPathTraveler(
    val path: List<DotCoord>,
    val stagger: Float,
    val keepStartLit: Boolean,
    val keepEndLit: Boolean,
)

internal data class GridPathMorphPlan(
    val cols: Int,
    val rows: Int,
    val staticDots: List<DotCoord>,
    val travelers: List<GridPathTraveler>,
)

internal enum class RadarMoodPattern(val label: String, val rows: List<String>) {
    HEART(
        label = "爱心",
        rows =
            listOf(
                "...............",
                "..####...####..",
                ".######.######.",
                "###############",
                "###############",
                ".#############.",
                "..###########..",
                "...#########...",
                "....#######....",
                ".....#####.....",
                "......###......",
                ".......#.......",
            ),
    ),
    CHECK(
        label = "完成",
        rows =
            listOf(
                "...............",
                "............#..",
                "...........##..",
                "..........###..",
                ".........###...",
                ".##.....###....",
                ".###...###.....",
                "..###.###......",
                "...#####.......",
                "....###........",
                ".....#.........",
                "...............",
            ),
    ),
    SMILE(
        label = "开心",
        rows =
            listOf(
                "...........................",
                "....##...............##....",
                "...#...................#...",
                "..#....##.........##....#..",
                ".#....#..#.......#..#....#.",
                ".#...#....#.....#....#...#.",
                ".#.......................#.",
                ".#.........#...#.........#.",
                "..#.........###.........#..",
                "...#...................#...",
                "....##...............##....",
                "...........................",
            ),
    ),
    BLINK_OPEN(
        label = "眨眼",
        rows =
            listOf(
                "...........................",
                "....##...............##....",
                "...#...................#...",
                "..#.....##.......##.....#..",
                ".#.....####.....####.....#.",
                ".#.....####.....####.....#.",
                ".#......##.......##......#.",
                ".#.........#...#.........#.",
                "..#.........###.........#..",
                "...#...................#...",
                "....##...............##....",
                "...........................",
            ),
    ),
    BLINK_CLOSED(
        label = "闭眼",
        rows =
            listOf(
                "...........................",
                "....##...............##....",
                "...#...................#...",
                "..#.....................#..",
                ".#.......................#.",
                ".#....#####.....#####....#.",
                ".#.......................#.",
                ".#.........#...#.........#.",
                "..#.........###.........#..",
                "...#...................#...",
                "....##...............##....",
                "...........................",
            ),
    ),
    STAR(
        label = "闪耀",
        rows =
            listOf(
                ".......#.......",
                ".......#.......",
                "......###......",
                "......###......",
                ".#############.",
                "..###########..",
                "...#########...",
                "....#######....",
                "...####.####...",
                "..###.....###..",
                ".##.........##.",
                "...............",
            ),
    ),
    CAT(
        label = "小猫",
        rows =
            listOf(
                "...........................",
                ".....#...............#.....",
                "....###.............###....",
                "....####...........####....",
                ".##...#....#####....#...##.",
                "....#....##.....##....#....",
                ".##.#...#..#...#..#...#.##.",
                "....#.................#....",
                "....#.......###.......#....",
                ".....#.....#.#.#.....#.....",
                "......###############......",
                "...........................",
            ),
    );

    fun toLedWord(): RasterizedLedWord = parseDotPattern(rows)
}

internal val PLAYFUL_MOOD_CYCLE: List<RadarMoodPattern> =
    listOf(
        RadarMoodPattern.HEART,
        RadarMoodPattern.SMILE,
        RadarMoodPattern.STAR,
        RadarMoodPattern.CAT,
        RadarMoodPattern.BLINK_OPEN,
    )

internal fun parseDotPattern(rows: List<String>): RasterizedLedWord {
    val cols = rows.maxOfOrNull { it.length } ?: PATTERN_ROWS
    val dots = buildList {
        rows.take(PATTERN_ROWS).forEachIndexed { r, line ->
            line.forEachIndexed { c, ch -> if (ch == '#') add(DotCoord(c, r)) }
        }
    }
    return RasterizedLedWord(cols = cols, dots = dots)
}

internal fun buildGridPathMorphPlan(
    from: RasterizedLedWord?,
    to: RasterizedLedWord,
): GridPathMorphPlan {
    val cols = max(from?.cols ?: to.cols, to.cols).coerceAtLeast(1)
    val fromCentered = from?.let { centerWordDots(it, cols) }.orEmpty()
    val toCentered = centerWordDots(to, cols)
    val fromSet = fromCentered.toHashSet()
    val toSet = toCentered.toHashSet()
    val staticDots = toCentered.filter { it in fromSet }
    val removed = fromCentered.filter { it !in toSet }.sortedWith(compareBy({ it.col }, { it.row }))
    val added = toCentered.filter { it !in fromSet }.sortedWith(compareBy({ it.col }, { it.row }))
    val travelers = pairGridTravelers(removed, added, fromCentered, toCentered)
    return GridPathMorphPlan(
        cols = cols,
        rows = PATTERN_ROWS,
        staticDots = staticDots,
        travelers = travelers,
    )
}

internal fun evaluateGridMorphIntensities(
    plan: GridPathMorphPlan,
    progress: Float,
    buffer: FloatArray,
) {
    buffer.fill(0f)
    val clamped = progress.coerceIn(0f, 1f)
    val cols = plan.cols
    for (dot in plan.staticDots) {
        setCellMax(buffer, cols, plan.rows, dot.col, dot.row, 1f)
    }
    for (traveler in plan.travelers) {
        val local = normalizeStaggeredProgress(clamped, traveler.stagger)
        applyTravelerToBuffer(traveler, local, cols, plan.rows, buffer)
    }
}

private fun centerWordDots(word: RasterizedLedWord, targetCols: Int): List<DotCoord> {
    val shift = ((targetCols - word.cols) / 2).coerceAtLeast(0)
    if (shift == 0) return word.dots
    return word.dots.map { DotCoord(it.col + shift, it.row) }
}

private fun pairGridTravelers(
    removed: List<DotCoord>,
    added: List<DotCoord>,
    fromAll: List<DotCoord>,
    toAll: List<DotCoord>,
): List<GridPathTraveler> {
    val travelers = ArrayList<GridPathTraveler>(max(removed.size, added.size))
    val remainingAdded = added.toMutableList()
    val unmatchedRemoved = ArrayList<DotCoord>()
    removed.forEachIndexed { idx, src ->
        val bestIdx = findNearestDotIndex(src, remainingAdded)
        if (bestIdx >= 0) {
            val dst = remainingAdded.removeAt(bestIdx)
            val stagger = (idx % STAGGER_BUCKET_MOD).toFloat() / STAGGER_BUCKET_MOD * MAX_STAGGER
            travelers.add(
                GridPathTraveler(
                    path = bresenhamGridPath(src, dst),
                    stagger = stagger,
                    keepStartLit = false,
                    keepEndLit = true,
                )
            )
        } else {
            unmatchedRemoved.add(src)
        }
    }
    remainingAdded.forEachIndexed { idx, dst ->
        val nearestIdx = findNearestDotIndex(dst, fromAll)
        val anchor = if (nearestIdx >= 0) fromAll[nearestIdx] else DotCoord(0, dst.row)
        val stagger =
            ((idx + removed.size) % STAGGER_BUCKET_MOD).toFloat() / STAGGER_BUCKET_MOD * MAX_STAGGER
        travelers.add(
            GridPathTraveler(
                path = bresenhamGridPath(anchor, dst),
                stagger = stagger,
                keepStartLit = fromAll.isNotEmpty(),
                keepEndLit = true,
            )
        )
    }
    unmatchedRemoved.forEachIndexed { idx, src ->
        val nearestIdx = findNearestDotIndex(src, toAll)
        val anchor = if (nearestIdx >= 0) toAll[nearestIdx] else DotCoord(0, src.row)
        val stagger =
            ((idx + added.size) % STAGGER_BUCKET_MOD).toFloat() / STAGGER_BUCKET_MOD * MAX_STAGGER
        travelers.add(
            GridPathTraveler(
                path = bresenhamGridPath(src, anchor),
                stagger = stagger,
                keepStartLit = false,
                keepEndLit = toAll.isNotEmpty(),
            )
        )
    }
    return travelers
}

private fun findNearestDotIndex(target: DotCoord, candidates: List<DotCoord>): Int {
    var bestIdx = -1
    var bestDist = Float.MAX_VALUE
    candidates.forEachIndexed { index, dot ->
        val d = hypot((dot.col - target.col).toFloat(), (dot.row - target.row).toFloat())
        if (d < bestDist) {
            bestDist = d
            bestIdx = index
        }
    }
    return bestIdx
}

internal fun bresenhamGridPath(start: DotCoord, end: DotCoord): List<DotCoord> {
    if (start == end) return listOf(start)
    val result = ArrayList<DotCoord>()
    var x0 = start.col
    var y0 = start.row
    val x1 = end.col
    val y1 = end.row
    val dx = abs(x1 - x0)
    val dy = -abs(y1 - y0)
    val sx = if (x0 < x1) 1 else -1
    val sy = if (y0 < y1) 1 else -1
    var err = dx + dy
    while (true) {
        result.add(DotCoord(x0, y0))
        if (x0 == x1 && y0 == y1) break
        val e2 = err * 2
        if (e2 >= dy) {
            err += dy
            x0 += sx
        }
        if (e2 <= dx) {
            err += dx
            y0 += sy
        }
    }
    return result
}

private fun normalizeStaggeredProgress(progress: Float, stagger: Float): Float {
    val span = (1f - stagger).coerceAtLeast(MIN_STAGGER_SPAN)
    return ((progress - stagger) / span).coerceIn(0f, 1f)
}

private fun applyTravelerToBuffer(
    traveler: GridPathTraveler,
    localProgress: Float,
    cols: Int,
    rows: Int,
    buffer: FloatArray,
) {
    val path = traveler.path
    if (path.isEmpty()) return
    val lastIdx = path.lastIndex
    if (lastIdx == 0) {
        val intensity = if (traveler.keepEndLit) localProgress else 1f - localProgress
        setCellMax(buffer, cols, rows, path[0].col, path[0].row, intensity)
        return
    }
    val stepPos = localProgress * lastIdx
    val headIdx = floor(stepPos).toInt().coerceIn(0, lastIdx)
    val nextIdx = ceil(stepPos).toInt().coerceIn(0, lastIdx)
    val frac = stepPos - headIdx
    val headCell = path[headIdx]
    val nextCell = path[nextIdx]
    val headIntensity =
        if (headIdx == lastIdx && !traveler.keepEndLit) 1f - frac else 1f - frac * HEAD_DECAY_WEIGHT
    setCellMax(buffer, cols, rows, headCell.col, headCell.row, headIntensity)
    if (nextIdx != headIdx) {
        val nextIntensity = if (nextIdx == lastIdx && !traveler.keepEndLit) 0f else frac
        setCellMax(buffer, cols, rows, nextCell.col, nextCell.row, nextIntensity)
    }
    if (headIdx > 0 && localProgress < 1f) {
        val prevCell = path[headIdx - 1]
        val endFade = ((1f - localProgress) * TRAIL_TAIL_FADE_GAIN).coerceIn(0f, 1f)
        val trailIntensity = TRAIL_AFTERGLOW * (1f - frac) * endFade
        setCellMax(buffer, cols, rows, prevCell.col, prevCell.row, trailIntensity)
    }
    if (traveler.keepStartLit && localProgress < 1f) {
        setCellMax(buffer, cols, rows, path.first().col, path.first().row, 1f)
    }
}

private fun setCellMax(
    buffer: FloatArray,
    cols: Int,
    rows: Int,
    col: Int,
    row: Int,
    intensity: Float,
) {
    if (col !in 0 until cols || row !in 0 until rows) return
    val idx = row * cols + col
    if (intensity > buffer[idx]) buffer[idx] = intensity
}

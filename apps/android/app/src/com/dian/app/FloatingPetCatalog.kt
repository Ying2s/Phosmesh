package com.dian.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private const val SPHERE_POINTS = 180
private const val GOLDEN_ANGLE = 2.399963f
private const val PALETTE_STEPS = 32
private const val DOT_RADIUS_RATIO = 0.39f
private const val WORD_PITCH_DP = 2.8f
private const val MOOD_PITCH_DP = 3.6f
private const val MINI_PITCH_DP = 2.3f
private const val BITMAP_SCALE = 2f
private const val INK_PINE = 0xFF185854.toInt()
private const val INK_HEART = 0xFFC35540.toInt()
private const val INK_STAR = 0xFFB87822.toInt()
private const val INK_SHINE = 0xFFCC8A2F.toInt()
private const val HUE_BASE = 168f
private const val HUE_STEP = 0.6f
private const val SATURATION = 0.48f
private const val LIGHT_BASE = 0.23f
private const val LIGHT_STEP = 0.0084f
private const val HALF = 0.5f
private const val EYE_CLEAR_ROW_START = 3
private const val EYE_CLEAR_ROW_END = 6
private const val EYE_CLEAR_COL_START = 5
private const val EYE_CLEAR_COL_END = 21
private const val LEFT_EYE_COL = 8
private const val RIGHT_EYE_COL = 18
private const val EYE_BASE_ROW = 5
private const val GAZE_GRID = 3

internal class PetDotTile(
    val offsetsDp: FloatArray,
    val dotCount: Int,
    val radiusDp: Float,
    val widthDp: Float,
    val heightDp: Float,
    val bitmap: Bitmap,
)

internal class SpherePoint(val h: Float, val xx: Float, val zz: Float)

internal class FloatingPetCatalog(context: Context, density: Float) {
    val sphere: Array<SpherePoint> = buildFibonacciSphere()
    val paletteColors: IntArray = buildPinePalette()
    val words: List<PetDotTile>
    val bedtimeWord: PetDotTile
    val blinkOpen: PetDotTile
    val blinkClosed: PetDotTile
    val smile: PetDotTile
    val grin: PetDotTile
    val cat: PetDotTile
    val catNap: PetDotTile
    val catEars: PetDotTile
    val shades: PetDotTile
    val squint: PetDotTile
    val heart: PetDotTile
    val star: PetDotTile
    val shine: PetDotTile
    val zed: PetDotTile
    val looks: List<PetDotTile>
    val moodCycle: List<PetDotTile>

    init {
        DotMatrixFontBank.init(context.applicationContext)
        words = PHRASES.map { buildWordTile(it, density) }
        bedtimeWord = buildWordTile("晚安", density)
        blinkOpen =
            buildPatternTile(RadarMoodPattern.BLINK_OPEN.rows, MOOD_PITCH_DP, INK_PINE, density)
        blinkClosed =
            buildPatternTile(RadarMoodPattern.BLINK_CLOSED.rows, MOOD_PITCH_DP, INK_PINE, density)
        smile = buildPatternTile(RadarMoodPattern.SMILE.rows, MOOD_PITCH_DP, INK_PINE, density)
        grin = buildPatternTile(GRIN_ROWS, MOOD_PITCH_DP, INK_PINE, density)
        cat = buildPatternTile(RadarMoodPattern.CAT.rows, MOOD_PITCH_DP, INK_PINE, density)
        catNap = buildPatternTile(CAT_NAP_ROWS, MOOD_PITCH_DP, INK_PINE, density)
        catEars = buildPatternTile(CAT_EARS_ROWS, MOOD_PITCH_DP, INK_PINE, density)
        shades = buildPatternTile(SHADES_ROWS, MOOD_PITCH_DP, INK_PINE, density)
        squint = buildPatternTile(SQUINT_ROWS, MOOD_PITCH_DP, INK_PINE, density)
        heart = buildPatternTile(RadarMoodPattern.HEART.rows, MOOD_PITCH_DP, INK_HEART, density)
        star = buildPatternTile(RadarMoodPattern.STAR.rows, MOOD_PITCH_DP, INK_STAR, density)
        shine = buildPatternTile(SHINE_ROWS, MINI_PITCH_DP, INK_SHINE, density)
        zed = buildPatternTile(ZED_ROWS, MINI_PITCH_DP, INK_PINE, density)
        looks =
            List(GAZE_GRID * GAZE_GRID) { i ->
                buildGazeTile(i % GAZE_GRID - 1, i / GAZE_GRID - 1, density)
            }
        moodCycle = listOf(blinkOpen, smile, blinkClosed, cat, shades, heart, squint, star)
    }

    companion object {
        private val PHRASES =
            listOf("我在呢", "记一下？", "路过～", "慢慢来", "歇一歇", "发会呆", "今天呢", "又见面啦", "有灵感？", "写两句", "好风呀")
        private val SHINE_ROWS = listOf("..#..", "..#..", "#####", "..#..", "..#..")
        private val ZED_ROWS = listOf("#####", "...#.", "..#..", ".#...", "#####")
        private val GRIN_ROWS =
            listOf(
                "...........................",
                "....##...............##....",
                "...#...................#...",
                "..#....##.........##....#..",
                ".#....#..#.......#..#....#.",
                ".#...#....#.....#....#...#.",
                ".#...##.............##...#.",
                ".#.........#####.........#.",
                "..#.........###.........#..",
                "...#...................#...",
                "....##...............##....",
                "...........................",
            )
        private val CAT_NAP_ROWS =
            listOf(
                "...........................",
                ".....#...............#.....",
                "....###.............###....",
                "....####...........####....",
                ".##...#....#####....#...##.",
                "....#....##.....##....#....",
                ".##.#....##...##....#.##...",
                "....#.................#....",
                "....#.......#.#.......#....",
                ".....#.....#.#.#.....#.....",
                "......###############......",
                "...........................",
            )
        private val CAT_EARS_ROWS =
            listOf(
                "....##...............##....",
                "....###.............###....",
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
            )
        private val SHADES_ROWS =
            listOf(
                "...........................",
                "....##...............##....",
                "...#...................#...",
                "..#.....................#..",
                ".#.#####################.#.",
                ".#..########...########..#.",
                ".#...######.....######...#.",
                ".#.......................#.",
                "..#........#####........#..",
                "...#...................#...",
                "....##...............##....",
                "...........................",
            )
        private val SQUINT_ROWS =
            listOf(
                "...........................",
                "....##...............##....",
                "...#...................#...",
                "..#....##.........##....#..",
                ".#......##.......##......#.",
                ".#....##...........##....#.",
                ".#.......................#.",
                ".#.........#####.........#.",
                "..#.........###.........#..",
                "...#.........#.........#...",
                "....##...............##....",
                "...........................",
            )

        @Volatile private var cached: Pair<Int, FloatingPetCatalog>? = null

        fun get(context: Context): FloatingPetCatalog {
            val densityDpi = context.resources.displayMetrics.densityDpi
            val existing = cached
            if (existing != null && existing.first == densityDpi) return existing.second
            val created = FloatingPetCatalog(context, context.resources.displayMetrics.density)
            cached = densityDpi to created
            return created
        }
    }
}

internal fun buildFibonacciSphere(): Array<SpherePoint> {
    val halfCount = SPHERE_POINTS / 2f
    return Array(SPHERE_POINTS) { i ->
        val h = (i + HALF) / halfCount - 1f
        val r = sqrt((1f - h * h).coerceAtLeast(0f))
        val a = i * GOLDEN_ANGLE
        SpherePoint(h, r * cos(a), r * sin(a))
    }
}

internal fun buildPinePalette(): IntArray =
    IntArray(PALETTE_STEPS) { i ->
        ColorUtils.HSLToColor(
            floatArrayOf(HUE_BASE + i * HUE_STEP, SATURATION, LIGHT_BASE + i * LIGHT_STEP)
        )
    }

internal fun buildWordTile(text: String, density: Float): PetDotTile {
    val raster = rasterizeDotMatrixText(text, DOT_GLYPH_SIZE)
    val grid = Array(DOT_GLYPH_SIZE) { CharArray(raster.cols) { '.' } }
    for (dot in raster.dots) {
        if (dot.row in 0 until DOT_GLYPH_SIZE && dot.col in 0 until raster.cols) {
            grid[dot.row][dot.col] = '#'
        }
    }
    return buildPatternTile(grid.map { String(it) }, WORD_PITCH_DP, INK_PINE, density)
}

internal fun buildGazeTile(dx: Int, dy: Int, density: Float): PetDotTile {
    val grid = RadarMoodPattern.BLINK_OPEN.rows.map { it.toCharArray() }
    for (r in EYE_CLEAR_ROW_START..EYE_CLEAR_ROW_END) {
        for (c in EYE_CLEAR_COL_START..EYE_CLEAR_COL_END) {
            if (r in grid.indices && c in grid[r].indices) grid[r][c] = '.'
        }
    }
    for (centerCol in intArrayOf(LEFT_EYE_COL, RIGHT_EYE_COL)) {
        for (dr in -1..1) {
            for (dc in -1..1) {
                val r = EYE_BASE_ROW + dy + dr
                val c = centerCol + dx + dc
                if (r in grid.indices && c in grid[r].indices) grid[r][c] = '#'
            }
        }
    }
    return buildPatternTile(grid.map { String(it) }, MOOD_PITCH_DP, INK_PINE, density)
}

internal fun buildPatternTile(
    rows: List<String>,
    pitchDp: Float,
    color: Int,
    density: Float,
): PetDotTile {
    val cols = rows.maxOfOrNull { it.length }?.coerceAtLeast(1) ?: 1
    val rowCount = rows.size.coerceAtLeast(1)
    val radiusDp = pitchDp * DOT_RADIUS_RATIO
    val coords = ArrayList<Float>()
    val bmpW = (cols * pitchDp * density * BITMAP_SCALE).toInt().coerceAtLeast(2)
    val bmpH = (rowCount * pitchDp * density * BITMAP_SCALE).toInt().coerceAtLeast(2)
    val bitmap = createBitmap(bmpW, bmpH)
    val canvas = Canvas(bitmap)
    canvas.scale(density * BITMAP_SCALE, density * BITMAP_SCALE)
    val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.FILL
        }
    for (c in 0 until cols) {
        for (r in 0 until rowCount) {
            if (c < rows[r].length && rows[r][c] == '#') {
                coords.add((c + HALF - cols / 2f) * pitchDp)
                coords.add((r + HALF - rowCount / 2f) * pitchDp)
                canvas.drawCircle((c + HALF) * pitchDp, (r + HALF) * pitchDp, radiusDp, paint)
            }
        }
    }
    if (coords.isEmpty()) {
        bitmap.eraseColor(Color.TRANSPARENT)
    }
    val arr = FloatArray(coords.size) { coords[it] }
    return PetDotTile(
        offsetsDp = arr,
        dotCount = arr.size / 2,
        radiusDp = radiusDp,
        widthDp = cols * pitchDp,
        heightDp = rowCount * pitchDp,
        bitmap = bitmap,
    )
}

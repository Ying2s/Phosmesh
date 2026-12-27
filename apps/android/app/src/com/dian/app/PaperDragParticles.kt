package com.dian.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private const val DRAG_GRID_HALF_SPAN = 3
private const val DRAG_DISK_LIMIT = 3.20f
private const val DRAG_NORM_DIVISOR = 3.16f
private const val DRAG_SPHERE_SPAN = 0.88f
private const val DRAG_MAX_TILT_RAD = 0.46f
private const val DRAG_DIR_EPS = 0.001f
private const val DRAG_PEAK_OFFSET = 0.52f
private const val DRAG_BASE_BULGE = 0.52f
private const val DRAG_MOVE_BULGE_GAIN = 0.62f
private const val DRAG_BULGE_TWO_SIGMA_SQ = 0.58f
private const val DRAG_BULGE_Z_BOOST = 0.56f
private const val DRAG_CAMERA_DIST = 3.1f
private const val DRAG_PERSP_CENTER_Z = 0.58f
private const val DRAG_PERSP_GAIN = 0.64f
private const val DRAG_LEAN_SHIFT = 0.14f
private const val DRAG_DISK_SOFT_CLIP = 0.96f
private const val DRAG_DEPTH_MIN_Z = 0.48f
private const val DRAG_DEPTH_MAX_Z = 1.62f
private const val DRAG_DEPTH_GAMMA = 1.42f
private const val DRAG_MIN_DOT_SCALE = 0.46f
private const val DRAG_MAX_DOT_SCALE = 1.72f
private const val DRAG_MIN_DOT_ALPHA = 0.34f
private const val DRAG_HIGHLIGHT_BLEND = 0.42f
private const val DRAG_GLOW_DEPTH_START = 0.52f
private const val DRAG_GLOW_RADIUS_MULT = 1.85f
private const val DRAG_GLOW_ALPHA_GAIN = 0.36f
private const val DRAG_SPECULAR_DEPTH_START = 0.48f
private const val DRAG_SPECULAR_RADIUS_RATIO = 0.32f
private const val DRAG_SPECULAR_OFFSET_RATIO = 0.24f
private const val DRAG_SPECULAR_ALPHA_MAX = 0.44f
private const val DRAG_RIM_ALPHA = 0.36f
private const val DRAG_GATHER_MS = 380
private const val DRAG_STAGGER_GAIN = 1.24f
private const val DRAG_STAGGER_DELAY = 0.24f
private const val DRAG_EMIT_SCALE_MIN = 0.55f
private const val DRAG_EMIT_ALPHA_MIN = 0.65f
private const val DRAG_HALF = 0.5f
private const val DRAG_SEED_TEXT_LIMIT = 64
private const val DRAG_LIGHT_INK_CUTOFF = 0.18f
private const val DRAG_MOVE_ATTACK_RATE = 15f
private const val DRAG_MOVE_DECAY_RATE = 5.5f
private const val DRAG_MIN_DT_SEC = 0.001f
private const val DRAG_MAX_DT_SEC = 0.05f
private const val NANOS_PER_SEC = 1_000_000_000f
private const val DRAG_VISIBLE_EPS = 0.01f
private val DRAG_MATRIX_RADIUS = 24.dp
private val DRAG_BASE_DOT_RADIUS = 1.95.dp
private val DRAG_RIM_WIDTH = 0.55.dp
private val DRAG_LIFT = 34.dp
private val DRAG_ARC_LIFT = 14.dp
private val DRAG_FULL_TILT_SPEED = 220.dp
private val DRAG_LABEL_OFFSET_X = 50.dp
private val DRAG_LABEL_OFFSET_Y = 76.dp

internal class PaperDragSession(
    val previewText: String,
    val sourceRectsInRoot: List<Rect>,
    val initialFingerInRoot: Offset,
    val onDrop: (Offset) -> Unit,
) {
    var fingerInRoot by mutableStateOf(initialFingerInRoot)
    var overCanvas by mutableStateOf(false)
}

private data class DragLatticePoint(val u: Float, val v: Float, val radialDist: Float)

private data class ProjectedDragBead(
    val index: Int,
    val offsetX: Float,
    val offsetY: Float,
    val z: Float,
    val depth: Float,
    val localProgress: Float,
)

private val DRAG_MATRIX_LATTICE: List<DragLatticePoint> = buildList {
    for (gy in -DRAG_GRID_HALF_SPAN..DRAG_GRID_HALF_SPAN) {
        for (gx in -DRAG_GRID_HALF_SPAN..DRAG_GRID_HALF_SPAN) {
            val gridR = hypot(gx.toFloat(), gy.toFloat())
            if (gridR <= DRAG_DISK_LIMIT) {
                val u = gx / DRAG_NORM_DIVISOR
                val v = gy / DRAG_NORM_DIVISOR
                add(DragLatticePoint(u = u, v = v, radialDist = hypot(u, v).coerceAtMost(1f)))
            }
        }
    }
}

@Composable
internal fun PaperDragParticleOverlay(session: PaperDragSession?, cardColor: String) {
    val active = session ?: return
    val context = LocalContext.current
    val reducedMotion = remember(context, active) { isReducedMotionEnabled(context) }
    val gather = remember(active) { Animatable(if (reducedMotion) 1f else 0f) }
    LaunchedEffect(active, reducedMotion) {
        if (reducedMotion) {
            gather.snapTo(1f)
        } else {
            gather.animateTo(1f, tween(DRAG_GATHER_MS, easing = FastOutSlowInEasing))
        }
    }
    val moveDirection = rememberDragMotionVector(active, reducedMotion)
    val color = remember(cardColor) { Color(cardColor.toColorInt()) }
    val edge = if (color.luminance() > DRAG_LIGHT_INK_CUTOFF) Color.Black else Color.White
    val seeds = remember(active) { sampleDragParticleSeeds(active) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }) {
        Canvas(Modifier.fillMaxSize()) {
            val center = active.fingerInRoot - origin - Offset(0f, DRAG_LIFT.toPx())
            val matrixRadius = DRAG_MATRIX_RADIUS.toPx()
            val baseDotR = DRAG_BASE_DOT_RADIUS.toPx()
            val rimWidth = DRAG_RIM_WIDTH.toPx()
            val arcLift = DRAG_ARC_LIFT.toPx()
            val projected =
                DRAG_MATRIX_LATTICE.mapIndexed { index, point ->
                        projectDragBead(index, point, gather.value, moveDirection)
                    }
                    .sortedBy { it.z }
            projected.forEach { bead ->
                if (bead.localProgress > DRAG_VISIBLE_EPS) {
                    val source = seeds[bead.index] - origin
                    val target =
                        Offset(
                            center.x + bead.offsetX * matrixRadius,
                            center.y + bead.offsetY * matrixRadius,
                        )
                    val flightArc =
                        if (reducedMotion) 0f else sin(bead.localProgress * PI.toFloat()) * arcLift
                    val point =
                        source + (target - source) * bead.localProgress - Offset(0f, flightArc)
                    drawDragBead(point, baseDotR, rimWidth, bead, color, edge)
                }
            }
        }
        if (active.overCanvas) {
            PaperDropLabel(active) { origin }
        }
    }
}

@Composable
private fun rememberDragMotionVector(session: PaperDragSession, reducedMotion: Boolean): Offset {
    if (reducedMotion) return Offset.Zero
    val fullSpeedPx = with(LocalDensity.current) { DRAG_FULL_TILT_SPEED.toPx() }
    var direction by remember(session) { mutableStateOf(Offset.Zero) }
    LaunchedEffect(session, fullSpeedPx) {
        var lastFinger = session.fingerInRoot
        var lastNanos = 0L
        while (true) {
            withFrameNanos { now ->
                val currentFinger = session.fingerInRoot
                if (lastNanos != 0L) {
                    val dt =
                        ((now - lastNanos) / NANOS_PER_SEC).coerceIn(
                            DRAG_MIN_DT_SEC,
                            DRAG_MAX_DT_SEC,
                        )
                    val delta = currentFinger - lastFinger
                    val speed = hypot(delta.x, delta.y) / dt
                    val target =
                        if (speed > DRAG_DIR_EPS && fullSpeedPx > DRAG_DIR_EPS) {
                            val mag = (speed / fullSpeedPx).coerceIn(0f, 1f)
                            val invDist = 1f / hypot(delta.x, delta.y)
                            Offset(delta.x * invDist * mag, delta.y * invDist * mag)
                        } else {
                            Offset.Zero
                        }
                    val rate =
                        if (target != Offset.Zero) DRAG_MOVE_ATTACK_RATE else DRAG_MOVE_DECAY_RATE
                    val blend = 1f - exp(-rate * dt)
                    direction =
                        Offset(
                            direction.x + (target.x - direction.x) * blend,
                            direction.y + (target.y - direction.y) * blend,
                        )
                }
                lastFinger = currentFinger
                lastNanos = now
            }
        }
    }
    return direction
}

private fun projectDragBead(
    index: Int,
    point: DragLatticePoint,
    gatherProgress: Float,
    moveDirection: Offset,
): ProjectedDragBead {
    val sx = point.u * DRAG_SPHERE_SPAN
    val sy = point.v * DRAG_SPHERE_SPAN
    val sz = sqrt((1f - sx * sx - sy * sy).coerceAtLeast(0f))
    val mag = hypot(moveDirection.x, moveDirection.y).coerceIn(0f, 1f)
    val (rx, ry, rz) = tiltDragSpherePoint(sx, sy, sz, moveDirection, mag)
    val peakX = moveDirection.x * DRAG_PEAK_OFFSET
    val peakY = moveDirection.y * DRAG_PEAK_OFFSET
    val dxPeak = rx - peakX
    val dyPeak = ry - peakY
    val bulgeWeight = DRAG_BASE_BULGE + DRAG_MOVE_BULGE_GAIN * mag
    val bulge = bulgeWeight * exp(-(dxPeak * dxPeak + dyPeak * dyPeak) / DRAG_BULGE_TWO_SIGMA_SQ)
    val zTotal = rz + bulge * DRAG_BULGE_Z_BOOST
    val persp =
        DRAG_CAMERA_DIST / (DRAG_CAMERA_DIST - (zTotal - DRAG_PERSP_CENTER_Z) * DRAG_PERSP_GAIN)
    val rawX = rx * persp + moveDirection.x * bulge * DRAG_LEAN_SHIFT
    val rawY = ry * persp + moveDirection.y * bulge * DRAG_LEAN_SHIFT
    val clamped = clampDragUnitDisk(rawX, rawY)
    val depth =
        ((zTotal - DRAG_DEPTH_MIN_Z) / (DRAG_DEPTH_MAX_Z - DRAG_DEPTH_MIN_Z)).coerceIn(0f, 1f)
    val localP =
        ((gatherProgress * DRAG_STAGGER_GAIN) - point.radialDist * DRAG_STAGGER_DELAY).coerceIn(
            0f,
            1f,
        )
    return ProjectedDragBead(
        index = index,
        offsetX = clamped.x,
        offsetY = clamped.y,
        z = zTotal,
        depth = depth,
        localProgress = localP,
    )
}

private fun tiltDragSpherePoint(
    sx: Float,
    sy: Float,
    sz: Float,
    direction: Offset,
    mag: Float,
): Triple<Float, Float, Float> {
    if (mag <= DRAG_DIR_EPS) return Triple(sx, sy, sz)
    val dirX = direction.x / mag
    val dirY = direction.y / mag
    val theta = mag * DRAG_MAX_TILT_RAD
    val cosT = cos(theta)
    val sinT = sin(theta)
    val parallel = sx * dirX + sy * dirY
    val perp = -sx * dirY + sy * dirX
    val rotatedParallel = parallel * cosT + sz * sinT
    val rotatedZ = -parallel * sinT + sz * cosT
    return Triple(
        rotatedParallel * dirX - perp * dirY,
        rotatedParallel * dirY + perp * dirX,
        rotatedZ,
    )
}

private fun clampDragUnitDisk(x: Float, y: Float): Offset {
    val len = hypot(x, y)
    return if (len <= DRAG_DISK_SOFT_CLIP || len <= DRAG_DIR_EPS) {
        Offset(x, y)
    } else {
        val scale = DRAG_DISK_SOFT_CLIP / len
        Offset(x * scale, y * scale)
    }
}

private fun DrawScope.drawDragBead(
    pos: Offset,
    baseDotR: Float,
    rimWidth: Float,
    bead: ProjectedDragBead,
    accentColor: Color,
    edgeColor: Color,
) {
    val depthCurve = bead.depth.pow(DRAG_DEPTH_GAMMA)
    val domeScale = DRAG_MIN_DOT_SCALE + (DRAG_MAX_DOT_SCALE - DRAG_MIN_DOT_SCALE) * depthCurve
    val emitScale = DRAG_EMIT_SCALE_MIN + (1f - DRAG_EMIT_SCALE_MIN) * bead.localProgress
    val radius = baseDotR * domeScale * emitScale
    val emitAlpha = DRAG_EMIT_ALPHA_MIN + (1f - DRAG_EMIT_ALPHA_MIN) * bead.localProgress
    val alpha = (DRAG_MIN_DOT_ALPHA + (1f - DRAG_MIN_DOT_ALPHA) * bead.depth) * emitAlpha
    val beadColor = lerp(accentColor, Color.White, bead.depth * bead.depth * DRAG_HIGHLIGHT_BLEND)
    if (bead.depth > DRAG_GLOW_DEPTH_START) {
        val glowAlpha = (bead.depth - DRAG_GLOW_DEPTH_START) * DRAG_GLOW_ALPHA_GAIN * emitAlpha
        drawCircle(accentColor.copy(alpha = glowAlpha), radius * DRAG_GLOW_RADIUS_MULT, pos)
    }
    drawCircle(edgeColor.copy(alpha = DRAG_RIM_ALPHA * alpha), radius + rimWidth, pos)
    drawCircle(beadColor.copy(alpha = alpha), radius, pos)
    if (bead.depth > DRAG_SPECULAR_DEPTH_START) {
        val specAlpha = bead.depth * bead.depth * DRAG_SPECULAR_ALPHA_MAX * emitAlpha
        val specOffset =
            Offset(-radius * DRAG_SPECULAR_OFFSET_RATIO, -radius * DRAG_SPECULAR_OFFSET_RATIO)
        drawCircle(
            Color.White.copy(alpha = specAlpha),
            radius * DRAG_SPECULAR_RADIUS_RATIO,
            pos + specOffset,
        )
    }
}

@Composable
private fun PaperDropLabel(session: PaperDragSession, origin: () -> Offset) {
    Surface(
        modifier =
            Modifier.offset {
                val finger = session.fingerInRoot - origin()
                IntOffset(
                    (finger.x - DRAG_LABEL_OFFSET_X.toPx())
                        .coerceIn(0f, Float.MAX_VALUE)
                        .roundToInt(),
                    (finger.y - DRAG_LABEL_OFFSET_Y.toPx())
                        .coerceIn(0f, Float.MAX_VALUE)
                        .roundToInt(),
                )
            },
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shadowElevation = 2.dp,
    ) {
        Text(
            "松手放入画布",
            Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

private fun sampleDragParticleSeeds(session: PaperDragSession): List<Offset> {
    val count = DRAG_MATRIX_LATTICE.size
    val rects = session.sourceRectsInRoot.filter { it.width > 0f && it.height > 0f }
    if (rects.isEmpty()) return List(count) { session.initialFingerInRoot }

    val word = rasterizeDotMatrixText(session.previewText.take(DRAG_SEED_TEXT_LIMIT))
    val glyphDots = word.dots.sortedBy { it.col }
    return List(count) { index ->
        val frac = (index + DRAG_HALF) / count
        val line = frac * rects.size
        val rect = rects[line.toInt().coerceIn(0, rects.lastIndex)]
        val along =
            if (rects.size == 1 && glyphDots.isNotEmpty()) {
                val dot =
                    glyphDots[(frac * glyphDots.size).toInt().coerceIn(0, glyphDots.lastIndex)]
                Offset((dot.col + DRAG_HALF) / word.cols, (dot.row + DRAG_HALF) / DOT_GLYPH_SIZE)
            } else {
                Offset(line - line.toInt(), if (index % 2 == 0) 0.31f else 0.69f)
            }
        Offset(rect.left + rect.width * along.x, rect.top + rect.height * along.y)
    }
}

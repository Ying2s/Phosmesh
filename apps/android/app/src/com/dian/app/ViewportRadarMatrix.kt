package com.dian.app

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

private const val GRID_HALF_SPAN = 3
private const val GRID_DISK_LIMIT = 3.20f
private const val GRID_NORM_DIVISOR = 3.16f
private const val SPHERE_CAP_SPAN = 0.88f
private const val MAX_TILT_RAD = 0.44f
private const val DIRECTION_EPS = 0.001f
private const val PEAK_OFFSET = 0.46f
private const val BULGE_TWO_SIGMA_SQ = 0.62f
private const val BULGE_Z_BOOST = 0.54f
private const val CAMERA_DIST = 3.2f
private const val PERSP_CENTER_Z = 0.55f
private const val PERSP_GAIN = 0.62f
private const val LEAN_SHIFT = 0.14f
private const val MATRIX_RADIUS_RATIO = 0.78f
private const val DISK_SOFT_CLIP = 0.94f
private const val DEPTH_MIN_Z = 0.28f
private const val DEPTH_MAX_Z = 1.50f
private const val DEPTH_RADIUS_GAMMA = 1.35f
private const val MIN_DOT_SCALE = 0.54f
private const val MAX_DOT_SCALE = 1.62f
private const val MIN_DOT_ALPHA = 0.24f
private const val STAGGER_GAIN = 1.18f
private const val STAGGER_DELAY = 0.18f
private const val HIGHLIGHT_BLEND_MAX = 0.46f
private const val GLOW_DEPTH_START = 0.52f
private const val GLOW_RADIUS_MULT = 1.95f
private const val GLOW_ALPHA_GAIN = 0.42f
private const val SPECULAR_DEPTH_START = 0.48f
private const val SPECULAR_RADIUS_RATIO = 0.34f
private const val SPECULAR_OFFSET_RATIO = 0.24f
private const val SPECULAR_ALPHA_MAX = 0.42f
private const val VISIBLE_DOT_EPS = 0.01f
private const val MATRIX_SCATTER_DAMPING = 0.68f
private const val MATRIX_REDUCED_MS = 120
private const val RADAR_INK_LUMINANCE_THRESHOLD = 0.45f
private const val DARK_RADAR_INK = 0xFF111814
private val BASE_MATRIX_DOT_RADIUS = 1.55.dp
private val CROSSHAIR_ARM = 6.2.dp
private val CROSSHAIR_STROKE = 1.8.dp

internal data class RadarMatrixMotion(val progress: Float, val smoothVector: Offset)

@Composable
internal fun rememberRadarMatrixMotion(
    joystickActive: Boolean,
    joystickVector: Offset,
): RadarMatrixMotion {
    val context = LocalContext.current
    val reducedMotion = remember(context) { isReducedMotionEnabled(context) }
    val progress by
        animateFloatAsState(
            targetValue = if (joystickActive) 1f else 0f,
            animationSpec =
                if (reducedMotion) {
                    tween(MATRIX_REDUCED_MS)
                } else {
                    spring(
                        dampingRatio = MATRIX_SCATTER_DAMPING,
                        stiffness = Spring.StiffnessMediumLow,
                    )
                },
            label = "radarMatrixScatter",
        )
    val vectorSpec =
        if (reducedMotion) {
            tween<Float>(MATRIX_REDUCED_MS)
        } else {
            spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)
        }
    val smoothX by
        animateFloatAsState(
            targetValue = if (joystickActive) joystickVector.x else 0f,
            animationSpec = vectorSpec,
            label = "radarVectorX",
        )
    val smoothY by
        animateFloatAsState(
            targetValue = if (joystickActive) joystickVector.y else 0f,
            animationSpec = vectorSpec,
            label = "radarVectorY",
        )
    return RadarMatrixMotion(progress = progress, smoothVector = Offset(smoothX, smoothY))
}

internal fun DrawScope.drawRadarCrosshair(
    crossPos: Offset,
    insideOrigin: Boolean,
    alpha: Float,
    themeColor: Color,
    crosshairColor: Color,
) {
    val arm = CROSSHAIR_ARM.toPx()
    val stroke = CROSSHAIR_STROKE.toPx()
    val insideInk =
        if (themeColor.luminance() > RADAR_INK_LUMINANCE_THRESHOLD) {
            Color(DARK_RADAR_INK)
        } else {
            Color.White
        }
    val ink = (if (insideOrigin) insideInk else crosshairColor).copy(alpha = alpha)
    drawLine(
        color = ink,
        start = Offset(crossPos.x - arm, crossPos.y),
        end = Offset(crossPos.x + arm, crossPos.y),
        strokeWidth = stroke,
        cap = StrokeCap.Round,
    )
    drawLine(
        color = ink,
        start = Offset(crossPos.x, crossPos.y - arm),
        end = Offset(crossPos.x, crossPos.y + arm),
        strokeWidth = stroke,
        cap = StrokeCap.Round,
    )
}

private data class MatrixLatticePoint(val u: Float, val v: Float, val radialDist: Float)

private data class ProjectedMatrixDot(
    val x: Float,
    val y: Float,
    val z: Float,
    val depth: Float,
    val localProgress: Float,
)

private val RADAR_MATRIX_LATTICE: List<MatrixLatticePoint> = buildList {
    for (gy in -GRID_HALF_SPAN..GRID_HALF_SPAN) {
        for (gx in -GRID_HALF_SPAN..GRID_HALF_SPAN) {
            val gridR = hypot(gx.toFloat(), gy.toFloat())
            if (gridR <= GRID_DISK_LIMIT) {
                val u = gx / GRID_NORM_DIVISOR
                val v = gy / GRID_NORM_DIVISOR
                add(MatrixLatticePoint(u = u, v = v, radialDist = hypot(u, v).coerceAtMost(1f)))
            }
        }
    }
}

internal fun DrawScope.drawRadarMatrix3d(
    center: Offset,
    frameR: Float,
    scatterProgress: Float,
    joystickVector: Offset,
    accentColor: Color,
) {
    if (scatterProgress <= VISIBLE_DOT_EPS) return
    val matrixR = frameR * MATRIX_RADIUS_RATIO
    val baseDotR = BASE_MATRIX_DOT_RADIUS.toPx()
    val projected =
        RADAR_MATRIX_LATTICE.map { point ->
                projectMatrixDot(point, scatterProgress, joystickVector)
            }
            .sortedBy { it.z }
    projected.forEach { dot ->
        if (dot.localProgress > VISIBLE_DOT_EPS) {
            drawProjectedBead(center, matrixR, baseDotR, dot, accentColor)
        }
    }
}

private fun projectMatrixDot(
    point: MatrixLatticePoint,
    scatterProgress: Float,
    joystickVector: Offset,
): ProjectedMatrixDot {
    val sx = point.u * SPHERE_CAP_SPAN
    val sy = point.v * SPHERE_CAP_SPAN
    val sz = sqrt((1f - sx * sx - sy * sy).coerceAtLeast(0f))
    val mag = hypot(joystickVector.x, joystickVector.y).coerceIn(0f, 1f)
    val (rx, ry, rz) = tiltSpherePoint(sx, sy, sz, joystickVector, mag)
    val peakX = joystickVector.x * PEAK_OFFSET
    val peakY = joystickVector.y * PEAK_OFFSET
    val dxPeak = rx - peakX
    val dyPeak = ry - peakY
    val bulge = mag * exp(-(dxPeak * dxPeak + dyPeak * dyPeak) / BULGE_TWO_SIGMA_SQ)
    val zTotal = rz + bulge * BULGE_Z_BOOST
    val persp = CAMERA_DIST / (CAMERA_DIST - (zTotal - PERSP_CENTER_Z) * PERSP_GAIN)
    val rawX = rx * persp + joystickVector.x * bulge * LEAN_SHIFT
    val rawY = ry * persp + joystickVector.y * bulge * LEAN_SHIFT
    val clamped = clampToUnitDisk(rawX, rawY)
    val depth = ((zTotal - DEPTH_MIN_Z) / (DEPTH_MAX_Z - DEPTH_MIN_Z)).coerceIn(0f, 1f)
    val localP =
        ((scatterProgress * STAGGER_GAIN) - point.radialDist * STAGGER_DELAY).coerceIn(0f, 1f)
    return ProjectedMatrixDot(
        x = clamped.x * localP,
        y = clamped.y * localP,
        z = zTotal,
        depth = depth,
        localProgress = localP,
    )
}

private fun tiltSpherePoint(
    sx: Float,
    sy: Float,
    sz: Float,
    joystickVector: Offset,
    mag: Float,
): Triple<Float, Float, Float> {
    if (mag <= DIRECTION_EPS) return Triple(sx, sy, sz)
    val dirX = joystickVector.x / mag
    val dirY = joystickVector.y / mag
    val theta = mag * MAX_TILT_RAD
    val cosT = cos(theta)
    val sinT = sin(theta)
    val parallel = sx * dirX + sy * dirY
    val perp = -sx * dirY + sy * dirX
    val rotatedParallel = parallel * cosT + sz * sinT
    val rotatedZ = -parallel * sinT + sz * cosT
    val rx = rotatedParallel * dirX - perp * dirY
    val ry = rotatedParallel * dirY + perp * dirX
    return Triple(rx, ry, rotatedZ)
}

private fun clampToUnitDisk(x: Float, y: Float): Offset {
    val len = hypot(x, y)
    return if (len <= DISK_SOFT_CLIP || len <= DIRECTION_EPS) {
        Offset(x, y)
    } else {
        val scale = DISK_SOFT_CLIP / len
        Offset(x * scale, y * scale)
    }
}

private fun DrawScope.drawProjectedBead(
    center: Offset,
    matrixR: Float,
    baseDotR: Float,
    dot: ProjectedMatrixDot,
    accentColor: Color,
) {
    val pos = Offset(center.x + dot.x * matrixR, center.y + dot.y * matrixR)
    val depthCurve = dot.depth.pow(DEPTH_RADIUS_GAMMA)
    val radius =
        baseDotR *
            (MIN_DOT_SCALE + (MAX_DOT_SCALE - MIN_DOT_SCALE) * depthCurve) *
            dot.localProgress
    val alpha = (MIN_DOT_ALPHA + (1f - MIN_DOT_ALPHA) * dot.depth) * dot.localProgress
    val beadColor = lerp(accentColor, Color.White, dot.depth * dot.depth * HIGHLIGHT_BLEND_MAX)
    if (dot.depth > GLOW_DEPTH_START) {
        val glowAlpha = (dot.depth - GLOW_DEPTH_START) * GLOW_ALPHA_GAIN * dot.localProgress
        drawCircle(
            color = accentColor.copy(alpha = glowAlpha),
            radius = radius * GLOW_RADIUS_MULT,
            center = pos,
        )
    }
    drawCircle(color = beadColor.copy(alpha = alpha), radius = radius, center = pos)
    if (dot.depth > SPECULAR_DEPTH_START) {
        val specAlpha = dot.depth * dot.depth * SPECULAR_ALPHA_MAX * dot.localProgress
        val specOffset = Offset(-radius * SPECULAR_OFFSET_RATIO, -radius * SPECULAR_OFFSET_RATIO)
        drawCircle(
            color = Color.White.copy(alpha = specAlpha),
            radius = radius * SPECULAR_RADIUS_RATIO,
            center = pos + specOffset,
        )
    }
}

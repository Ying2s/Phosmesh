package com.dian.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

private const val VIEWPORT = 24f
private const val STROKE_WIDTH = 1.9f
private val Ink = SolidColor(Color.Black)

internal fun strokeVector(name: String, draw: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(
            name = name,
            defaultWidth = VIEWPORT.dp,
            defaultHeight = VIEWPORT.dp,
            viewportWidth = VIEWPORT,
            viewportHeight = VIEWPORT,
        )
        .apply {
            path(
                fill = null,
                stroke = Ink,
                strokeLineWidth = STROKE_WIDTH,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = draw,
            )
        }
        .build()

internal fun fillVector(name: String, draw: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(
            name = name,
            defaultWidth = VIEWPORT.dp,
            defaultHeight = VIEWPORT.dp,
            viewportWidth = VIEWPORT,
            viewportHeight = VIEWPORT,
        )
        .apply { path(fill = Ink, pathFillType = PathFillType.NonZero, pathBuilder = draw) }
        .build()

internal object AppIcons {
    val Back: ImageVector by lazy {
        strokeVector("Back") {
            moveTo(15f, 6f)
            lineTo(9f, 12f)
            lineTo(15f, 18f)
        }
    }

    val ChevronRight: ImageVector by lazy {
        strokeVector("ChevronRight") {
            moveTo(9f, 6f)
            lineTo(15f, 12f)
            lineTo(9f, 18f)
        }
    }

    val More: ImageVector by lazy {
        fillVector("More") {
            moveTo(12f, 6.5f)
            arcTo(1.5f, 1.5f, 0f, true, true, 11.99f, 6.5f)
            moveTo(12f, 12f)
            arcTo(1.5f, 1.5f, 0f, true, true, 11.99f, 12f)
            moveTo(12f, 17.5f)
            arcTo(1.5f, 1.5f, 0f, true, true, 11.99f, 17.5f)
        }
    }

    val Add: ImageVector by lazy {
        strokeVector("Add") {
            moveTo(12f, 5f)
            verticalLineTo(19f)
            moveTo(5f, 12f)
            horizontalLineTo(19f)
        }
    }

    val Close: ImageVector by lazy {
        strokeVector("Close") {
            moveTo(6f, 6f)
            lineTo(18f, 18f)
            moveTo(18f, 6f)
            lineTo(6f, 18f)
        }
    }

    val Check: ImageVector by lazy {
        strokeVector("Check") {
            moveTo(5f, 12.5f)
            lineTo(9.5f, 17f)
            lineTo(19f, 7.5f)
        }
    }

    val Search: ImageVector by lazy {
        strokeVector("Search") {
            moveTo(11f, 4.5f)
            arcTo(6.5f, 6.5f, 0f, true, true, 10.99f, 4.5f)
            moveTo(15.7f, 15.7f)
            lineTo(20f, 20f)
        }
    }

    val Refresh: ImageVector by lazy {
        strokeVector("Refresh") {
            moveTo(19.5f, 12f)
            arcTo(7.5f, 7.5f, 0f, true, true, 17.3f, 6.7f)
            moveTo(19.5f, 4.5f)
            verticalLineTo(8.5f)
            horizontalLineTo(15.5f)
        }
    }

    val Backup: ImageVector by lazy {
        strokeVector("Backup") {
            moveTo(12f, 4f)
            verticalLineTo(14f)
            moveTo(8.5f, 10.5f)
            lineTo(12f, 14f)
            lineTo(15.5f, 10.5f)
            moveTo(5f, 15.5f)
            verticalLineTo(18.5f)
            horizontalLineTo(19f)
            verticalLineTo(15.5f)
        }
    }

    val Trash: ImageVector by lazy {
        strokeVector("Trash") {
            moveTo(5f, 7f)
            horizontalLineTo(19f)
            moveTo(9.5f, 7f)
            verticalLineTo(4.5f)
            horizontalLineTo(14.5f)
            verticalLineTo(7f)
            moveTo(7f, 7f)
            lineTo(8f, 19.5f)
            horizontalLineTo(16f)
            lineTo(17f, 7f)
        }
    }

    val Recovery: ImageVector by lazy {
        strokeVector("Recovery") {
            moveTo(12f, 3.5f)
            lineTo(19f, 6.5f)
            verticalLineTo(12f)
            curveTo(19f, 16.5f, 15.8f, 19.5f, 12f, 20.5f)
            curveTo(8.2f, 19.5f, 5f, 16.5f, 5f, 12f)
            verticalLineTo(6.5f)
            close()
            moveTo(9.5f, 12f)
            lineTo(11.3f, 13.8f)
            lineTo(15f, 10.2f)
        }
    }

    val Library: ImageVector by lazy {
        strokeVector("Library") {
            moveTo(5f, 5f)
            horizontalLineTo(9f)
            verticalLineTo(19f)
            horizontalLineTo(5f)
            close()
            moveTo(10.5f, 5f)
            horizontalLineTo(14.5f)
            verticalLineTo(19f)
            horizontalLineTo(10.5f)
            close()
            moveTo(16f, 6f)
            lineTo(19.5f, 18.5f)
            moveTo(16f, 6f)
            lineTo(18.5f, 5.2f)
        }
    }

    val Mindmap: ImageVector by lazy {
        strokeVector("Mindmap") {
            moveTo(7f, 12f)
            arcTo(2.5f, 2.5f, 0f, true, true, 6.99f, 12f)
            moveTo(17f, 7f)
            arcTo(2f, 2f, 0f, true, true, 16.99f, 7f)
            moveTo(17f, 17f)
            arcTo(2f, 2f, 0f, true, true, 16.99f, 17f)
            moveTo(9.3f, 11f)
            lineTo(15f, 7.8f)
            moveTo(9.3f, 13f)
            lineTo(15f, 16.2f)
        }
    }

    val Timeline: ImageVector by lazy {
        strokeVector("Timeline") {
            moveTo(5f, 12f)
            horizontalLineTo(19f)
            moveTo(7.5f, 9f)
            verticalLineTo(15f)
            moveTo(12f, 7f)
            verticalLineTo(17f)
            moveTo(16.5f, 9f)
            verticalLineTo(15f)
        }
    }

    val Edit: ImageVector by lazy {
        strokeVector("Edit") {
            moveTo(4.5f, 19.5f)
            lineTo(8.5f, 18.5f)
            lineTo(18.5f, 8.5f)
            lineTo(15.5f, 5.5f)
            lineTo(5.5f, 15.5f)
            close()
            moveTo(13.5f, 7.5f)
            lineTo(16.5f, 10.5f)
        }
    }

    val Palette: ImageVector by lazy {
        strokeVector("Palette") {
            moveTo(12f, 4f)
            curveTo(7.5f, 4f, 4f, 7.5f, 4f, 12f)
            curveTo(4f, 16.4f, 7.6f, 20f, 12f, 20f)
            curveTo(13.3f, 20f, 14f, 19.1f, 14f, 18f)
            curveTo(14f, 17f, 14.8f, 16.2f, 15.8f, 16.2f)
            horizontalLineTo(17.2f)
            curveTo(19f, 16.2f, 20f, 14.8f, 20f, 12.6f)
            curveTo(20f, 7.8f, 16.4f, 4f, 12f, 4f)
        }
    }

    val Tag: ImageVector by lazy {
        strokeVector("Tag") {
            moveTo(4f, 11.5f)
            verticalLineTo(5f)
            horizontalLineTo(10.5f)
            lineTo(19.5f, 14f)
            lineTo(13f, 20.5f)
            close()
            moveTo(8f, 8.5f)
            arcTo(0.8f, 0.8f, 0f, true, true, 7.99f, 8.5f)
        }
    }

    val Link: ImageVector by lazy {
        strokeVector("Link") {
            moveTo(10f, 14f)
            lineTo(14f, 10f)
            moveTo(8.5f, 15.5f)
            lineTo(6.8f, 17.2f)
            arcTo(3.2f, 3.2f, 0f, true, true, 2.3f, 12.7f)
            lineTo(4.5f, 10.5f)
            moveTo(15.5f, 8.5f)
            lineTo(17.2f, 6.8f)
            arcTo(3.2f, 3.2f, 0f, true, true, 21.7f, 11.3f)
            lineTo(19.5f, 13.5f)
        }
    }

    val Calendar: ImageVector by lazy {
        strokeVector("Calendar") {
            moveTo(4.5f, 6.5f)
            horizontalLineTo(19.5f)
            verticalLineTo(19.5f)
            horizontalLineTo(4.5f)
            close()
            moveTo(8f, 4f)
            verticalLineTo(7.5f)
            moveTo(16f, 4f)
            verticalLineTo(7.5f)
            moveTo(4.5f, 10.5f)
            horizontalLineTo(19.5f)
        }
    }

    val Clock: ImageVector by lazy {
        strokeVector("Clock") {
            moveTo(12f, 4.5f)
            arcTo(7.5f, 7.5f, 0f, true, true, 11.99f, 4.5f)
            moveTo(12f, 8f)
            verticalLineTo(12.2f)
            lineTo(15f, 14f)
        }
    }

    val Pin: ImageVector by lazy {
        strokeVector("Pin") {
            moveTo(8f, 11f)
            verticalLineTo(8f)
            arcTo(4f, 4f, 0f, true, true, 16f, 8f)
            verticalLineTo(11f)
            moveTo(6.5f, 11f)
            horizontalLineTo(17.5f)
            verticalLineTo(19.5f)
            horizontalLineTo(6.5f)
            close()
        }
    }

    val Warning: ImageVector by lazy {
        strokeVector("Warning") {
            moveTo(12f, 4f)
            lineTo(20.5f, 19f)
            horizontalLineTo(3.5f)
            close()
            moveTo(12f, 9.5f)
            verticalLineTo(13.5f)
            moveTo(12f, 16.5f)
            verticalLineTo(16.7f)
        }
    }

    val TodoOpen: ImageVector by lazy {
        strokeVector("TodoOpen") {
            moveTo(5.5f, 5.5f)
            horizontalLineTo(18.5f)
            verticalLineTo(18.5f)
            horizontalLineTo(5.5f)
            close()
        }
    }

    val TodoDone: ImageVector by lazy {
        strokeVector("TodoDone") {
            moveTo(5.5f, 5.5f)
            horizontalLineTo(18.5f)
            verticalLineTo(18.5f)
            horizontalLineTo(5.5f)
            close()
            moveTo(8.5f, 12.2f)
            lineTo(11f, 14.8f)
            lineTo(15.8f, 9.5f)
        }
    }

    val AppointmentOpen: ImageVector by lazy {
        strokeVector("AppointmentOpen") {
            moveTo(4.5f, 6.5f)
            horizontalLineTo(19.5f)
            verticalLineTo(19.5f)
            horizontalLineTo(4.5f)
            close()
            moveTo(8f, 4f)
            verticalLineTo(7f)
            moveTo(16f, 4f)
            verticalLineTo(7f)
            moveTo(12f, 12f)
            verticalLineTo(15f)
            lineTo(14.5f, 16.5f)
        }
    }

    val AppointmentDone: ImageVector by lazy {
        strokeVector("AppointmentDone") {
            moveTo(4.5f, 6.5f)
            horizontalLineTo(19.5f)
            verticalLineTo(19.5f)
            horizontalLineTo(4.5f)
            close()
            moveTo(8f, 4f)
            verticalLineTo(7f)
            moveTo(16f, 4f)
            verticalLineTo(7f)
            moveTo(8.5f, 13.5f)
            lineTo(11f, 16f)
            lineTo(15.8f, 11.2f)
        }
    }

    val ChevronUp: ImageVector by lazy {
        strokeVector("ChevronUp") {
            moveTo(6f, 15f)
            lineTo(12f, 9f)
            lineTo(18f, 15f)
        }
    }

    val ChevronDown: ImageVector by lazy {
        strokeVector("ChevronDown") {
            moveTo(6f, 9f)
            lineTo(12f, 15f)
            lineTo(18f, 9f)
        }
    }

    val Camera: ImageVector by lazy {
        strokeVector("Camera") {
            moveTo(4f, 8f)
            horizontalLineTo(8f)
            lineTo(9.5f, 5.5f)
            horizontalLineTo(14.5f)
            lineTo(16f, 8f)
            horizontalLineTo(20f)
            verticalLineTo(19f)
            horizontalLineTo(4f)
            close()
            moveTo(15f, 13.5f)
            arcTo(3f, 3f, 0f, true, false, 9f, 13.5f)
            arcTo(3f, 3f, 0f, true, false, 15f, 13.5f)
        }
    }

    val Photo: ImageVector by lazy {
        strokeVector("Photo") {
            moveTo(4f, 5.5f)
            horizontalLineTo(20f)
            verticalLineTo(18.5f)
            horizontalLineTo(4f)
            close()
            moveTo(6.5f, 16f)
            lineTo(10.5f, 11.5f)
            lineTo(14f, 15f)
            lineTo(16.5f, 12.5f)
            lineTo(18.5f, 16f)
            moveTo(10f, 9.5f)
            arcTo(1.2f, 1.2f, 0f, true, false, 7.6f, 9.5f)
            arcTo(1.2f, 1.2f, 0f, true, false, 10f, 9.5f)
        }
    }

    val Mic: ImageVector by lazy {
        strokeVector("Mic") {
            moveTo(9.5f, 6.5f)
            arcTo(2.5f, 2.5f, 0f, true, true, 14.5f, 6.5f)
            verticalLineTo(11f)
            arcTo(2.5f, 2.5f, 0f, true, true, 9.5f, 11f)
            close()
            moveTo(6.5f, 11f)
            arcTo(5.5f, 5.5f, 0f, false, false, 17.5f, 11f)
            moveTo(12f, 16.5f)
            verticalLineTo(20f)
            moveTo(9f, 20f)
            horizontalLineTo(15f)
        }
    }

    val Video: ImageVector by lazy {
        strokeVector("Video") {
            moveTo(3.5f, 7f)
            horizontalLineTo(15f)
            verticalLineTo(17f)
            horizontalLineTo(3.5f)
            close()
            moveTo(15f, 10.5f)
            lineTo(20.5f, 7.5f)
            verticalLineTo(16.5f)
            lineTo(15f, 13.5f)
            close()
        }
    }

    val Play: ImageVector by lazy {
        fillVector("Play") {
            moveTo(7.5f, 5.5f)
            lineTo(18.5f, 12f)
            lineTo(7.5f, 18.5f)
            close()
        }
    }

    val Pause: ImageVector by lazy {
        fillVector("Pause") {
            moveTo(7f, 6f)
            horizontalLineTo(10f)
            verticalLineTo(18f)
            horizontalLineTo(7f)
            close()
            moveTo(14f, 6f)
            horizontalLineTo(17f)
            verticalLineTo(18f)
            horizontalLineTo(14f)
            close()
        }
    }

    val Stop: ImageVector by lazy {
        fillVector("Stop") {
            moveTo(7f, 7f)
            horizontalLineTo(17f)
            verticalLineTo(17f)
            horizontalLineTo(7f)
            close()
        }
    }

    val Sweep: ImageVector by lazy {
        strokeVector("Sweep") {
            moveTo(15f, 4f)
            lineTo(19f, 8f)
            moveTo(17f, 6f)
            lineTo(10f, 13f)
            moveTo(5f, 13f)
            horizontalLineTo(14f)
            lineTo(17f, 19.5f)
            horizontalLineTo(6.5f)
            close()
        }
    }
}

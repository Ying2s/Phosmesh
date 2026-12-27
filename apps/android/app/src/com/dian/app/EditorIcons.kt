package com.dian.app

import androidx.compose.ui.graphics.vector.ImageVector

internal object EditorIcons {
    val Logo: ImageVector by lazy {
        strokeVector("PhosmeshLogo") {
            moveTo(6.5f, 8.5f)
            arcTo(2.2f, 2.2f, 0f, true, true, 6.49f, 8.5f)
            moveTo(16.5f, 6.5f)
            arcTo(2f, 2f, 0f, true, true, 16.49f, 6.5f)
            moveTo(14.5f, 13.5f)
            arcTo(2.8f, 2.8f, 0f, true, true, 14.49f, 13.5f)
            moveTo(7.5f, 17.5f)
            arcTo(2f, 2f, 0f, true, true, 7.49f, 17.5f)
            moveTo(8.5f, 9.6f)
            lineTo(12.2f, 12.2f)
            moveTo(15.8f, 8.3f)
            lineTo(15f, 10.8f)
            moveTo(12.4f, 15.2f)
            lineTo(9.2f, 16.8f)
        }
    }

    val FormatHeading: ImageVector by lazy {
        strokeVector("FormatHeading") {
            moveTo(6f, 6f)
            verticalLineTo(18f)
            moveTo(14f, 6f)
            verticalLineTo(18f)
            moveTo(6f, 12f)
            horizontalLineTo(14f)
            moveTo(18f, 10f)
            verticalLineTo(18f)
        }
    }

    val FormatList: ImageVector by lazy {
        strokeVector("FormatList") {
            moveTo(9f, 7f)
            horizontalLineTo(19f)
            moveTo(9f, 12f)
            horizontalLineTo(19f)
            moveTo(9f, 17f)
            horizontalLineTo(19f)
            moveTo(5f, 7f)
            horizontalLineTo(5.5f)
            moveTo(5f, 12f)
            horizontalLineTo(5.5f)
            moveTo(5f, 17f)
            horizontalLineTo(5.5f)
        }
    }

    val FormatTodo: ImageVector by lazy {
        strokeVector("FormatTodo") {
            moveTo(4.5f, 6.5f)
            horizontalLineTo(10.5f)
            verticalLineTo(12.5f)
            horizontalLineTo(4.5f)
            close()
            moveTo(6.2f, 9.5f)
            lineTo(7.6f, 10.9f)
            lineTo(9.5f, 8.2f)
            moveTo(13.5f, 9.5f)
            horizontalLineTo(19.5f)
            moveTo(4.5f, 16.5f)
            horizontalLineTo(10.5f)
            moveTo(13.5f, 16.5f)
            horizontalLineTo(19.5f)
        }
    }

    val FormatQuote: ImageVector by lazy {
        strokeVector("FormatQuote") {
            moveTo(6f, 6f)
            verticalLineTo(18f)
            moveTo(10.5f, 8.5f)
            horizontalLineTo(19f)
            moveTo(10.5f, 13f)
            horizontalLineTo(17f)
            moveTo(10.5f, 17f)
            horizontalLineTo(15f)
        }
    }

    val FormatBold: ImageVector by lazy {
        strokeVector("FormatBold") {
            moveTo(7f, 6f)
            horizontalLineTo(13f)
            arcTo(3f, 3f, 0f, true, true, 13f, 12f)
            horizontalLineTo(7f)
            close()
            moveTo(7f, 12f)
            horizontalLineTo(14f)
            arcTo(3f, 3f, 0f, true, true, 14f, 18f)
            horizontalLineTo(7f)
            close()
        }
    }

    val FormatCode: ImageVector by lazy {
        strokeVector("FormatCode") {
            moveTo(8.5f, 8f)
            lineTo(4.5f, 12f)
            lineTo(8.5f, 16f)
            moveTo(15.5f, 8f)
            lineTo(19.5f, 12f)
            lineTo(15.5f, 16f)
            moveTo(13f, 6f)
            lineTo(11f, 18f)
        }
    }

    val FormatItalic: ImageVector by lazy {
        strokeVector("FormatItalic") {
            moveTo(10f, 6f)
            horizontalLineTo(16f)
            moveTo(8f, 18f)
            horizontalLineTo(14f)
            moveTo(13f, 6f)
            lineTo(11f, 18f)
        }
    }

    val FormatUnderline: ImageVector by lazy {
        strokeVector("FormatUnderline") {
            moveTo(7.5f, 5.5f)
            verticalLineTo(11f)
            arcTo(4.5f, 4.5f, 0f, true, false, 16.5f, 11f)
            verticalLineTo(5.5f)
            moveTo(6f, 19f)
            horizontalLineTo(18f)
        }
    }

    val FormatStrikethrough: ImageVector by lazy {
        strokeVector("FormatStrikethrough") {
            moveTo(7f, 18f)
            curveTo(9f, 21f, 17f, 20f, 17f, 16f)
            curveTo(17f, 12f, 7f, 12f, 7f, 8f)
            curveTo(7f, 4f, 15f, 3f, 17f, 6f)
            moveTo(4f, 12f)
            horizontalLineTo(20f)
        }
    }
}

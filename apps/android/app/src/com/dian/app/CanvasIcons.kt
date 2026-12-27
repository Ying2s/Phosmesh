package com.dian.app

import androidx.compose.ui.graphics.vector.ImageVector
import com.dian.model.CanvasTool
import com.dian.model.NodeShape

internal object CanvasIcons {
    val Undo: ImageVector by lazy {
        strokeVector("Undo") {
            moveTo(8f, 9f)
            horizontalLineTo(15.5f)
            arcTo(4.5f, 4.5f, 0f, true, true, 15.5f, 18f)
            horizontalLineTo(10f)
            moveTo(8f, 9f)
            lineTo(11f, 6f)
            moveTo(8f, 9f)
            lineTo(11f, 12f)
        }
    }

    val Redo: ImageVector by lazy {
        strokeVector("Redo") {
            moveTo(16f, 9f)
            horizontalLineTo(8.5f)
            arcTo(4.5f, 4.5f, 0f, true, false, 8.5f, 18f)
            horizontalLineTo(14f)
            moveTo(16f, 9f)
            lineTo(13f, 6f)
            moveTo(16f, 9f)
            lineTo(13f, 12f)
        }
    }

    val Customize: ImageVector by lazy {
        strokeVector("Customize") {
            moveTo(5f, 7f)
            horizontalLineTo(19f)
            moveTo(5f, 12f)
            horizontalLineTo(19f)
            moveTo(5f, 17f)
            horizontalLineTo(19f)
            moveTo(9f, 5.5f)
            verticalLineTo(8.5f)
            moveTo(15f, 10.5f)
            verticalLineTo(13.5f)
            moveTo(10.5f, 15.5f)
            verticalLineTo(18.5f)
        }
    }

    val ExpandMore: ImageVector by lazy {
        strokeVector("ExpandMore") {
            moveTo(6.5f, 9.5f)
            lineTo(12f, 15f)
            lineTo(17.5f, 9.5f)
        }
    }

    val ExpandLess: ImageVector by lazy {
        strokeVector("ExpandLess") {
            moveTo(6.5f, 14.5f)
            lineTo(12f, 9f)
            lineTo(17.5f, 14.5f)
        }
    }

    val CenterFocus: ImageVector by lazy {
        strokeVector("CenterFocus") {
            moveTo(4.5f, 8.5f)
            verticalLineTo(5f)
            horizontalLineTo(8.5f)
            moveTo(15.5f, 5f)
            horizontalLineTo(19.5f)
            verticalLineTo(8.5f)
            moveTo(19.5f, 15.5f)
            verticalLineTo(19f)
            horizontalLineTo(15.5f)
            moveTo(8.5f, 19f)
            horizontalLineTo(4.5f)
            verticalLineTo(15.5f)
            moveTo(12f, 9.5f)
            arcTo(2.5f, 2.5f, 0f, true, true, 11.99f, 9.5f)
        }
    }

    val ZoomOut: ImageVector by lazy {
        strokeVector("ZoomOut") {
            moveTo(6f, 12f)
            horizontalLineTo(18f)
        }
    }

    val NewPoint: ImageVector by lazy {
        strokeVector("NewPoint") {
            moveTo(12f, 4.5f)
            arcTo(7.5f, 7.5f, 0f, true, true, 11.99f, 4.5f)
            moveTo(12f, 8.5f)
            verticalLineTo(15.5f)
            moveTo(8.5f, 12f)
            horizontalLineTo(15.5f)
        }
    }

    val ChildNode: ImageVector by lazy {
        strokeVector("ChildNode") {
            moveTo(6f, 6.5f)
            arcTo(2.2f, 2.2f, 0f, true, true, 5.99f, 6.5f)
            moveTo(17f, 17f)
            arcTo(2.5f, 2.5f, 0f, true, true, 16.99f, 17f)
            moveTo(6f, 9f)
            verticalLineTo(17f)
            horizontalLineTo(14.5f)
            moveTo(17f, 9f)
            verticalLineTo(12.5f)
            moveTo(15.2f, 10.7f)
            horizontalLineTo(18.8f)
        }
    }

    val LinkArrow: ImageVector by lazy {
        strokeVector("LinkArrow") {
            moveTo(6f, 18f)
            lineTo(18f, 6f)
            moveTo(11f, 6f)
            horizontalLineTo(18f)
            verticalLineTo(13f)
        }
    }

    val Resize: ImageVector by lazy {
        strokeVector("Resize") {
            moveTo(14.5f, 5f)
            horizontalLineTo(19f)
            verticalLineTo(9.5f)
            moveTo(9.5f, 19f)
            horizontalLineTo(5f)
            verticalLineTo(14.5f)
            moveTo(19f, 5f)
            lineTo(13.5f, 10.5f)
            moveTo(5f, 19f)
            lineTo(10.5f, 13.5f)
        }
    }

    val Browse: ImageVector by lazy {
        strokeVector("Browse") {
            moveTo(12f, 4f)
            verticalLineTo(20f)
            moveTo(4f, 12f)
            horizontalLineTo(20f)
            moveTo(9.5f, 6.5f)
            lineTo(12f, 4f)
            lineTo(14.5f, 6.5f)
            moveTo(9.5f, 17.5f)
            lineTo(12f, 20f)
            lineTo(14.5f, 17.5f)
        }
    }

    val CollapseTree: ImageVector by lazy {
        strokeVector("CollapseTree") {
            moveTo(4.5f, 5.5f)
            horizontalLineTo(19.5f)
            verticalLineTo(10.5f)
            horizontalLineTo(4.5f)
            close()
            moveTo(7.5f, 14.5f)
            horizontalLineTo(16.5f)
            moveTo(9.5f, 18.5f)
            horizontalLineTo(14.5f)
        }
    }

    val ReferenceNode: ImageVector by lazy {
        strokeVector("ReferenceNode") {
            moveTo(6f, 5f)
            horizontalLineTo(15f)
            verticalLineTo(14f)
            horizontalLineTo(6f)
            close()
            moveTo(10f, 18.5f)
            horizontalLineTo(19f)
            verticalLineTo(9.5f)
        }
    }

    val SubcanvasLayer: ImageVector by lazy {
        strokeVector("SubcanvasLayer") {
            moveTo(4.5f, 7f)
            horizontalLineTo(15f)
            verticalLineTo(17.5f)
            horizontalLineTo(4.5f)
            close()
            moveTo(9f, 7f)
            verticalLineTo(4.5f)
            horizontalLineTo(19.5f)
            verticalLineTo(15f)
            horizontalLineTo(15f)
        }
    }

    val ShapeCircle: ImageVector by lazy {
        strokeVector("ShapeCircle") {
            moveTo(12f, 4.5f)
            arcTo(7.5f, 7.5f, 0f, true, true, 11.99f, 4.5f)
        }
    }

    val ShapeRounded: ImageVector by lazy {
        strokeVector("ShapeRounded") {
            moveTo(5.5f, 6f)
            horizontalLineTo(18.5f)
            verticalLineTo(18f)
            horizontalLineTo(5.5f)
            close()
        }
    }

    val ShapeCapsule: ImageVector by lazy {
        strokeVector("ShapeCapsule") {
            moveTo(8f, 7f)
            horizontalLineTo(16f)
            arcTo(5f, 5f, 0f, true, true, 16f, 17f)
            horizontalLineTo(8f)
            arcTo(5f, 5f, 0f, true, true, 8f, 7f)
        }
    }

    val Arrange: ImageVector by lazy {
        strokeVector("Arrange") {
            moveTo(5f, 5.5f)
            horizontalLineTo(10.5f)
            verticalLineTo(10.5f)
            horizontalLineTo(5f)
            close()
            moveTo(13.5f, 5.5f)
            horizontalLineTo(19f)
            verticalLineTo(10.5f)
            horizontalLineTo(13.5f)
            close()
            moveTo(5f, 13.5f)
            horizontalLineTo(10.5f)
            verticalLineTo(18.5f)
            horizontalLineTo(5f)
            close()
            moveTo(13.5f, 13.5f)
            horizontalLineTo(19f)
            verticalLineTo(18.5f)
            horizontalLineTo(13.5f)
            close()
        }
    }

    val BoxSelect: ImageVector by lazy {
        strokeVector("BoxSelect") {
            moveTo(5f, 8.5f)
            verticalLineTo(5f)
            horizontalLineTo(8.5f)
            moveTo(15.5f, 5f)
            horizontalLineTo(19f)
            verticalLineTo(8.5f)
            moveTo(19f, 15.5f)
            verticalLineTo(19f)
            horizontalLineTo(15.5f)
            moveTo(8.5f, 19f)
            horizontalLineTo(5f)
            verticalLineTo(15.5f)
            moveTo(9.5f, 12f)
            horizontalLineTo(14.5f)
            moveTo(12f, 9.5f)
            verticalLineTo(14.5f)
        }
    }

    val CurveLine: ImageVector by lazy {
        strokeVector("CurveLine") {
            moveTo(5f, 18f)
            curveTo(5f, 10f, 19f, 14f, 19f, 6f)
            moveTo(10.5f, 12f)
            lineTo(13.5f, 12f)
        }
    }

    val ReverseArrow: ImageVector by lazy {
        strokeVector("ReverseArrow") {
            moveTo(5f, 9f)
            horizontalLineTo(18f)
            moveTo(14.5f, 5.5f)
            lineTo(18f, 9f)
            lineTo(14.5f, 12.5f)
            moveTo(19f, 15f)
            horizontalLineTo(6f)
            moveTo(9.5f, 11.5f)
            lineTo(6f, 15f)
            lineTo(9.5f, 18.5f)
        }
    }
}

internal fun toolIcon(tool: CanvasTool): ImageVector =
    when (tool) {
        CanvasTool.NEW -> CanvasIcons.NewPoint
        CanvasTool.CHILD -> CanvasIcons.ChildNode
        CanvasTool.LINK -> CanvasIcons.LinkArrow
        CanvasTool.DELETE -> AppIcons.Trash
        CanvasTool.RESIZE -> CanvasIcons.Resize
        CanvasTool.BROWSE -> CanvasIcons.Browse
        CanvasTool.COLLAPSE -> CanvasIcons.CollapseTree
        CanvasTool.REFERENCE -> CanvasIcons.ReferenceNode
        CanvasTool.SUBCANVAS -> CanvasIcons.SubcanvasLayer
        CanvasTool.ARRANGE -> CanvasIcons.Arrange
    }

internal fun shapeIcon(shape: NodeShape): ImageVector =
    when (shape) {
        NodeShape.CIRCLE -> CanvasIcons.ShapeCircle
        NodeShape.ROUNDED_RECTANGLE -> CanvasIcons.ShapeRounded
        NodeShape.CAPSULE -> CanvasIcons.ShapeCapsule
    }

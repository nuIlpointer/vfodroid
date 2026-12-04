package com.bandscope.sdr.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Uniform 1.5dp stroke Lucide-style line icon set (24x24 viewport, rendered at 18dp).
 */
object BandscopeIcons {
    private fun icon(name: String, block: PathBuilder.() -> Unit): ImageVector {
        return ImageVector.Builder(
            name = name,
            defaultWidth = 18.dp,
            defaultHeight = 18.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).path(
            fill = null,
            fillAlpha = 1f,
            stroke = SolidColor(Color.Black),
            strokeAlpha = 1f,
            strokeLineWidth = 1.5f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            strokeLineMiter = 4f,
            pathFillType = PathFillType.NonZero,
            pathBuilder = block,
        ).build()
    }

    val Play: ImageVector by lazy {
        icon("Play") {
            moveTo(6f, 4f)
            lineTo(20f, 12f)
            lineTo(6f, 20f)
            close()
        }
    }

    val Stop: ImageVector by lazy {
        icon("Stop") {
            moveTo(6f, 6f)
            horizontalLineTo(18f)
            verticalLineTo(18f)
            horizontalLineTo(6f)
            close()
        }
    }

    val Radio: ImageVector by lazy {
        icon("Radio") {
            moveTo(12f, 12f)
            moveToRelative(-2f, 0f)
            arcToRelative(2f, 2f, 0f, true, false, 4f, 0f)
            arcToRelative(2f, 2f, 0f, true, false, -4f, 0f)
            moveTo(16.2f, 7.8f)
            arcToRelative(6f, 6f, 0f, false, true, 0f, 8.4f)
            moveTo(7.8f, 16.2f)
            arcToRelative(6f, 6f, 0f, false, true, 0f, -8.4f)
            moveTo(19.1f, 4.9f)
            arcToRelative(10f, 10f, 0f, false, true, 0f, 14.2f)
            moveTo(4.9f, 19.1f)
            arcToRelative(10f, 10f, 0f, false, true, 0f, -14.2f)
        }
    }

    val Sliders: ImageVector by lazy {
        icon("Sliders") {
            moveTo(4f, 21f); lineTo(4f, 14f)
            moveTo(4f, 10f); lineTo(4f, 3f)
            moveTo(12f, 21f); lineTo(12f, 12f)
            moveTo(12f, 8f); lineTo(12f, 3f)
            moveTo(20f, 21f); lineTo(20f, 16f)
            moveTo(20f, 12f); lineTo(20f, 3f)
            moveTo(2f, 14f); lineTo(6f, 14f)
            moveTo(10f, 8f); lineTo(14f, 8f)
            moveTo(18f, 16f); lineTo(22f, 16f)
        }
    }

    val Bookmark: ImageVector by lazy {
        icon("Bookmark") {
            moveTo(19f, 21f)
            lineTo(12f, 16f)
            lineTo(5f, 21f)
            verticalLineTo(5f)
            arcTo(2f, 2f, 0f, false, true, 7f, 3f)
            horizontalLineTo(17f)
            arcTo(2f, 2f, 0f, false, true, 19f, 5f)
            close()
        }
    }

    val Search: ImageVector by lazy {
        icon("Search") {
            moveTo(11f, 11f)
            moveToRelative(-7f, 0f)
            arcToRelative(7f, 7f, 0f, true, false, 14f, 0f)
            arcToRelative(7f, 7f, 0f, true, false, -14f, 0f)
            moveTo(21f, 21f)
            lineTo(16.65f, 16.65f)
        }
    }

    val VolumeOn: ImageVector by lazy {
        icon("VolumeOn") {
            moveTo(11f, 5f)
            lineTo(6f, 9f)
            horizontalLineTo(2f)
            verticalLineTo(15f)
            horizontalLineTo(6f)
            lineTo(11f, 19f)
            close()
            moveTo(15.5f, 8.5f)
            arcToRelative(5f, 5f, 0f, false, true, 0f, 7f)
            moveTo(18.5f, 5.5f)
            arcToRelative(9f, 9f, 0f, false, true, 0f, 13f)
        }
    }

    val VolumeOff: ImageVector by lazy {
        icon("VolumeOff") {
            moveTo(11f, 5f)
            lineTo(6f, 9f)
            horizontalLineTo(2f)
            verticalLineTo(15f)
            horizontalLineTo(6f)
            lineTo(11f, 19f)
            close()
            moveTo(22f, 9f); lineTo(16f, 15f)
            moveTo(16f, 9f); lineTo(22f, 15f)
        }
    }

    val Plus: ImageVector by lazy {
        icon("Plus") {
            moveTo(12f, 5f); lineTo(12f, 19f)
            moveTo(5f, 12f); lineTo(19f, 12f)
        }
    }

    val Minus: ImageVector by lazy {
        icon("Minus") {
            moveTo(5f, 12f); lineTo(19f, 12f)
        }
    }

    val Trash: ImageVector by lazy {
        icon("Trash") {
            moveTo(3f, 6f); lineTo(21f, 6f)
            moveTo(8f, 6f); lineTo(8f, 4f); lineTo(16f, 4f); lineTo(16f, 6f)
            moveTo(19f, 6f); lineTo(18f, 20f); lineTo(6f, 20f); lineTo(5f, 6f)
        }
    }

    val Check: ImageVector by lazy {
        icon("Check") {
            moveTo(5f, 13f)
            lineTo(9f, 17f)
            lineTo(19f, 7f)
        }
    }

    val RotateCcw: ImageVector by lazy {
        icon("RotateCcw") {
            moveTo(3f, 12f)
            arcToRelative(9f, 9f, 0f, true, false, 3f, -6.7f)
            lineTo(3f, 8f)
            moveTo(3f, 3f); lineTo(3f, 8f); lineTo(8f, 8f)
        }
    }

    val Lock: ImageVector by lazy {
        icon("Lock") {
            moveTo(5f, 11f)
            horizontalLineTo(19f)
            verticalLineTo(20f)
            horizontalLineTo(5f)
            close()
            moveTo(7f, 11f)
            verticalLineTo(7f)
            arcToRelative(5f, 5f, 0f, false, true, 10f, 0f)
            verticalLineTo(11f)
        }
    }

    val Folder: ImageVector by lazy {
        icon("Folder") {
            moveTo(3f, 6f)
            horizontalLineTo(9f)
            lineTo(11f, 8f)
            horizontalLineTo(21f)
            verticalLineTo(19f)
            horizontalLineTo(3f)
            close()
        }
    }
}

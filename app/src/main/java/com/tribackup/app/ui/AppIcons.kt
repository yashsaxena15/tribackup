package com.tribackup.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** The app's line icons, all drawn on a 24 x 24 grid with the same stroke. */
internal object AppIcons {
    private fun icon(vararg paths: String, mirror: Boolean = false): ImageVector =
        ImageVector.Builder(
            defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f, autoMirror = mirror,
        ).apply {
            paths.forEach {
                addPath(
                    addPathNodes(it),
                    stroke = SolidColor(Color.Black),
                    strokeLineWidth = 1.8f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()

    private fun circle(x: Float, y: Float, r: Float) =
        "M${x - r} ${y}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0z"

    private fun box(x: Float, y: Float, w: Float, h: Float) = "M$x ${y}h${w}v${h}h${-w}z"

    val Home = icon("M4 11L12 4L20 11V20H15V14H9V20H4z")
    val Apps = icon(box(4f, 4f, 6.5f, 6.5f), box(13.5f, 4f, 6.5f, 6.5f), box(4f, 13.5f, 6.5f, 6.5f), box(13.5f, 13.5f, 6.5f, 6.5f))
    val Tune = icon("M4 7H13M17 7H20M4 17H7M11 17H20", circle(15f, 7f, 2f), circle(9f, 17f, 2f))
    val Send = icon("M20 4L3.5 11L9.5 13.5L12 20z", "M9.5 13.5L20 4", mirror = true)
    val Clock = icon(circle(12f, 12f, 8f), "M12 7.5V12L15 14")
    val Lock = icon("M7 11H17A2 2 0 0 1 19 13V18A2 2 0 0 1 17 20H7A2 2 0 0 1 5 18V13A2 2 0 0 1 7 11z", "M8 11V8A4 4 0 0 1 16 8V11")
    val Key = icon(circle(8f, 15f, 4f), "M11 12L19 4M16 7L19 10")
    val Next = icon("M9 5L16 12L9 19", mirror = true)
    val Expand = icon("M5 9L12 16L19 9")
    val Collapse = icon("M5 15L12 8L19 15")
    val Back = icon("M20 12H5M11 6L5 12L11 18", mirror = true)
    val Check = icon("M5 12.5L9.5 17L19 7.5")
    val Close = icon("M6 6L18 18M18 6L6 18")
    val Search = icon(circle(11f, 11f, 6f), "M16 16L20 20")
    val Folder = icon("M4 7A2 2 0 0 1 6 5H10L12 7.5H18A2 2 0 0 1 20 9.5V17A2 2 0 0 1 18 19H6A2 2 0 0 1 4 17z")
    val Cloud = icon("M7 18A4 4 0 0 1 6.5 10A6 6 0 0 1 17.8 11.5A3.3 3.3 0 0 1 17 18z")
    val Box = icon("M4 8L12 4L20 8V16L12 20L4 16z", "M4 8L12 12L20 8M12 12V20")
    val Restore = icon("M5 12A7 7 0 1 0 7.2 6.9L5 9", "M5 4.5V9H9.5")
    val More = icon(circle(12f, 5.5f, 0.6f), circle(12f, 12f, 0.6f), circle(12f, 18.5f, 0.6f))
    val Sort = icon("M7 5V19M4 16L7 19L10 16M13 7H20M13 12H18M13 17H16")
    val Message = icon("M6 5H18A2 2 0 0 1 20 7V14A2 2 0 0 1 18 16H9.5L5.5 20V16A1.8 1.8 0 0 1 4 14V7A2 2 0 0 1 6 5z", "M8 9H16M8 12H13")
    val Call = icon("M6.5 4H9.5L11 8.5L8.8 10A11 11 0 0 0 14 15.2L15.5 13L20 14.5V17.5A2.5 2.5 0 0 1 17.5 20A13.5 13.5 0 0 1 4 6.5A2.5 2.5 0 0 1 6.5 4z")
    val Wifi = icon("M3.5 9.5A12.5 12.5 0 0 1 20.5 9.5M6.5 13A8 8 0 0 1 17.5 13M9.5 16.3A3.8 3.8 0 0 1 14.5 16.3", circle(12f, 19f, 0.6f))
    val Picture = icon(box(4f, 5f, 16f, 14f), circle(9f, 10f, 1.5f), "M4.5 17L9.5 13L12.5 15.5L16 12L20 16")
    val Tag = icon("M4 5.5A1.5 1.5 0 0 1 5.5 4H11.5L20 12.5L12.5 20L4 11.5z", circle(8.3f, 8.3f, 1f))
    val Info = icon(circle(12f, 12f, 8f), "M12 11V16M12 8V8.2")
    val Warning = icon("M12 4.5L21 19.5H3z", "M12 10V14M12 16.8V17")
    val Skip = icon("M6 12H18")
}

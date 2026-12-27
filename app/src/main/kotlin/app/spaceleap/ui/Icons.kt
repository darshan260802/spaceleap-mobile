package app.spaceleap.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** The few symbols the app needs, all drawn with the same rounded line. */
object Icons {
    val Microphone = icon("M12 3.5a3 3 0 0 0-3 3v5a3 3 0 0 0 6 0v-5a3 3 0 0 0-3-3zM5.5 11.5a6.5 6.5 0 0 0 13 0M12 18v3")
    val Keyboard = icon("M4.5 6h15a1.8 1.8 0 0 1 1.8 1.8v8.4a1.8 1.8 0 0 1-1.8 1.8h-15a1.8 1.8 0 0 1-1.8-1.8V7.800a1.8 1.8 0 0 1 1.8-1.8zM7 10h.01M10.300 10h.01M13.600 10h.01M17 10h.01M8.500 14.200h7")
    val Close = icon("M6.500 6.500l11 11M17.500 6.500l-11 11")
    val Send = icon("M12 19V5.500M6 11.200l6-6 6 6")
    val Check = icon("M5.500 12.500l4.300 4.300L18.500 7.500")
    val Next = icon("M9.500 6l6 6-6 6")
    val Stop = icon("M8 8h8v8H8z", isFilled = true)

    private fun icon(path: String, isFilled: Boolean = false) = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(PathParser().parsePathString(path).toNodes(), fill = if (isFilled) SolidColor(Color.White) else null, stroke = SolidColor(Color.White), strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round).build()
}

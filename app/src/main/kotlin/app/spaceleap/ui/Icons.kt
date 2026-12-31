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
    val MicrophoneOff = icon("M15 10.500V6.500a3 3 0 0 0-5.700-1.300M9 9v2.500a3 3 0 0 0 4.800 2.400M18.500 11.500a6.500 6.500 0 0 1-.9 3.300M5.500 11.500a6.500 6.500 0 0 0 9.800 5.600M12 18v3M4.500 4l15 16")
    val Keyboard = icon("M4.5 6h15a1.8 1.8 0 0 1 1.8 1.8v8.4a1.8 1.8 0 0 1-1.8 1.8h-15a1.8 1.8 0 0 1-1.8-1.8V7.800a1.8 1.8 0 0 1 1.8-1.8zM7 10h.01M10.300 10h.01M13.600 10h.01M17 10h.01M8.500 14.200h7")
    val Close = icon("M6.500 6.500l11 11M17.500 6.500l-11 11")
    val Send = icon("M12 19V5.500M6 11.200l6-6 6 6")
    val Check = icon("M5.500 12.500l4.300 4.300L18.500 7.500")
    val Next = icon("M9.500 6l6 6-6 6")
    val Back = icon("M14.500 5.500l-6.500 6.500 6.500 6.500")
    val Sliders = icon("M4 8h8.500M17.500 8h2.500M4 16h2.500M11.500 16h8.500M15 5.500a2.500 2.500 0 1 0 0 5a2.500 2.500 0 1 0 0-5zM9 13.500a2.500 2.500 0 1 0 0 5a2.500 2.500 0 1 0 0-5z")
    val Voice = icon("M4 10.500v3M8 7.500v9M12 4.500v15M16 8.500v7M20 10.500v3")
    val Spark = icon("M12 3.500c.6 5.200 3.300 7.900 8.500 8.500c-5.200.6-7.900 3.300-8.500 8.500c-.6-5.200-3.300-7.900-8.500-8.500c5.200-.6 7.900-3.300 8.500-8.500z")
    val Pointer = icon("M5 4.500l14.500 6.200-6 2.300-2.300 6.200z")
    val Shield = icon("M12 3.500l7 2.800v5.200c0 4.300-2.800 7.500-7 9c-4.200-1.500-7-4.700-7-9V6.300zM9 11.800l2.200 2.200 4-4.200")
    /** Without the tick: it still asks. */
    val ShieldOpen = icon("M12 3.500l7 2.800v5.200c0 4.300-2.800 7.500-7 9c-4.200-1.500-7-4.700-7-9V6.300z")
    val Memory = icon("M12 6.300c-1.900-1.500-4.600-1.900-8-1.600v13.200c3.400-.3 6.100.2 8 1.700c1.900-1.500 4.600-2 8-1.700V4.700c-3.400-.3-6.100.1-8 1.600zM12 6.300v13.300")
    val Play = icon("M8.500 6l9.500 6-9.500 6z")
    val Stop = icon("M8 8h8v8H8z", isFilled = true)

    private fun icon(path: String, isFilled: Boolean = false) = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(PathParser().parsePathString(path).toNodes(), fill = if (isFilled) SolidColor(Color.White) else null, stroke = SolidColor(Color.White), strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round).build()
}

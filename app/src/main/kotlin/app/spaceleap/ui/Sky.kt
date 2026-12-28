package app.spaceleap.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import kotlin.math.exp
import kotlin.math.min
import kotlin.random.Random

/** The space Spaceleap lives in. Stars drift while it waits and streak past while it is on its way. The user's voice brightens those it passes. */
@Composable fun BoxScope.Sky(mood: Mood, voice: VoiceTrace? = null) {
    val target by rememberUpdatedState(when (mood) { Mood.WORKING -> 300f; Mood.THINKING -> 100f; Mood.HAPPY -> 50f; Mood.PAUSED, Mood.SAD -> 2f; else -> 8f })
    val stars = remember { Random(7).let { random -> List(64) { floatArrayOf(random.nextFloat(), random.nextFloat(), 0.25f + 0.75f * random.nextFloat() * random.nextFloat()) } } }
    var distance by remember { mutableFloatStateOf(0f) }
    var speed by remember { mutableFloatStateOf(8f) }
    if (!rememberIsStill()) LaunchedEffect(Unit) {
        var last = 0L
        while (true) withFrameNanos { now ->
            val elapsed = if (last == 0L) 0f else min((now - last) / 1e9f, 0.1f)
            last = now
            speed += (target - speed) * (1 - exp(-elapsed * 3.5f))
            distance += speed * elapsed
        }
    }
    Canvas(Modifier.matchParentSize()) {
        drawRect(Brush.linearGradient(listOf(Color(0.115f, 0.115f, 0.115f), Color(0.05f, 0.05f, 0.05f), Color(0.02f, 0.02f, 0.02f))))
        // A little of the character's light, and a pale far-off glow.
        drawRect(Brush.radialGradient(listOf(Color(0.98f, 0.76f, 0.27f, 0.13f), Color.Transparent), Offset(34.dp.toPx(), size.height / 2), 130.dp.toPx()))
        drawRect(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.07f), Color.Transparent), Offset(size.width * 0.86f, 0f), size.width * 0.42f))
    }
    Canvas(Modifier.matchParentSize()) {
        val span = size.width + 60.dp.toPx()
        for ((x, y, depth) in stars) {
            val left = (x * span - distance.dp.toPx() * depth).mod(span) - 30.dp.toPx()
            val lit = voice?.earlier((left / size.width).coerceIn(0f, 1f)) ?: 0f
            val width = (0.6f + depth * 1.1f + lit * 0.5f).dp.toPx()
            val trail = min(46f, speed * depth * 0.075f).dp.toPx()
            val isResting = trail < 1.5.dp.toPx()
            // Streaks run behind the words, so they are fainter than resting stars.
            val rest = 0.2f + depth * 0.55f
            val colour = Color.White.copy(alpha = (rest + (1 - rest) * 0.8f * lit) * if (isResting) 1f else 0.45f)
            val from = Offset(left, y * size.height)
            if (isResting) drawCircle(colour, width / 2, from)
            else Offset(left + trail, from.y).let { to -> drawLine(Brush.linearGradient(listOf(colour, Color.Transparent), from, to), from, to, width, StrokeCap.Round) }
        }
    }
}

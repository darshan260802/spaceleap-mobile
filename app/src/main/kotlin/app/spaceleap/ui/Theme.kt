package app.spaceleap.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import app.spaceleap.R

private fun grey(level: Float) = Color(level, level, level)

@OptIn(ExperimentalTextApi::class)
private val figtree = FontFamily(listOf(400, 500, 600, 700).map { Font(R.font.figtree, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it))) })

/** Doing everything without asking has a colour of its own: the shield, the moon and the stars behind the pointer. */
internal val gold = Color(1f, 0.79f, 0.32f)

/** Black, white and silver. Orange belongs to the character and what it draws, and gold to what the user needs to notice. */
private val night = darkColorScheme(
    primary = grey(0.96f), onPrimary = grey(0.06f), secondary = grey(0.8f), onSecondary = grey(0.06f), secondaryContainer = grey(0.24f), onSecondaryContainer = grey(0.96f),
    background = Color.Black, onBackground = grey(0.96f), surface = Color.Black, onSurface = grey(0.96f), surfaceVariant = grey(0.16f), onSurfaceVariant = grey(0.66f),
    surfaceContainer = grey(0.09f), surfaceContainerHigh = grey(0.13f), surfaceContainerHighest = grey(0.18f), outline = grey(0.36f), outlineVariant = grey(0.2f), error = Color(1f, 0.8f, 0.36f), onError = Color.Black,
)
private val day = lightColorScheme(
    primary = grey(0.1f), onPrimary = Color.White, secondary = grey(0.25f), onSecondary = Color.White, secondaryContainer = grey(0.86f), onSecondaryContainer = grey(0.08f),
    background = grey(0.955f), onBackground = grey(0.08f), surface = grey(0.955f), onSurface = grey(0.08f), surfaceVariant = grey(0.9f), onSurfaceVariant = grey(0.4f),
    surfaceContainer = Color.White, surfaceContainerHigh = grey(0.97f), surfaceContainerHighest = grey(0.92f), outline = grey(0.62f), outlineVariant = grey(0.88f), error = Color(0.58f, 0.38f, 0f), onError = Color.White,
)

private val type = Typography().run {
    fun TextStyle.ours() = copy(fontFamily = figtree, letterSpacing = 0.sp)
    Typography(displaySmall.ours(), displaySmall.ours(), displaySmall.ours(), headlineLarge.ours(), headlineMedium.ours(), headlineSmall.ours(), titleLarge.ours(), titleMedium.ours(), titleSmall.ours(),
        bodyLarge.ours(), bodyMedium.ours(), bodySmall.ours(), labelLarge.ours(), labelMedium.ours(), labelSmall.ours())
}

@Composable fun SpaceleapTheme(isNight: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colours: ColorScheme = if (isNight) night else day
    // Without a Surface around it, text would fall back to black in the dark as well.
    MaterialTheme(colours, typography = type) { CompositionLocalProvider(LocalContentColor provides colours.onSurface, content = content) }
}

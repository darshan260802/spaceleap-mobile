package app.spaceleap.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.spaceleap.Phase
import app.spaceleap.SpaceleapApp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Draws the interface into build/looks, sized like a Galaxy S23, so it can be checked without a phone. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h780dp-xxhdpi")
class LooksTest {
    @get:Rule val rule = createComposeRule()
    private val pressed = mutableListOf<String>()
    private val actions = object : PillActions {
        override fun tapMicrophone() { pressed += "listen" }
        override fun holdMicrophone() { pressed += "hold" }
        override fun stop() { pressed += "stop" }
        override fun close() { pressed += "close" }
        override fun decide(isAllowed: Boolean) { pressed += "allow $isAllowed" }
        override fun send(text: String) { pressed += text }
    }

    private fun save(name: String) {
        // The character never holds still, so time moves only when told to.
        rule.mainClock.advanceTimeBy(900)
        val file = File("build/looks/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val states = listOf(
        PillState(isListening = true),
        PillState(talkHint = "Hold the mic to talk"),
        PillState(passing = "I’ll be home by seven"),
        PillState(isListening = true, words = "Message Mom that I’ll be"),
        PillState(Phase.Working("Thinking"), isThinking = true, isListening = true, request = "Message Mom that I’ll be late"),
        PillState(Phase.Working("Tapping New chat"), isListening = true, request = "Message Mom that I’ll be late"),
        PillState(Phase.Confirming("Tap “Send”"), isListening = true, hint = "Tap Allow to continue"),
        PillState(Phase.Asking("Which Rahul do you mean, Rahul Shah or Rahul Mehta?"), isListening = true),
        PillState(Phase.Finished("The total is ₹1,240, due on 5 January. It includes ₹189 of tax.", true)),
        PillState(Phase.Finished("I couldn’t find a way to continue. Try giving me a little more detail.", false)),
    )

    @Test @Config(qualifiers = "w360dp-h1060dp-xxhdpi") fun pill() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            Column(Modifier.background(Color(0xFFB9C4D0)).padding(glowRoom), Arrangement.spacedBy(glowRoom)) { for (state in states) Pill(state, ::voice, false, {}, actions) }
        }
        save("pill")
    }

    /** Syllables rather than one steady tone, so the hills travel the way they do in use. */
    private fun voice() = (0.45f + 0.4f * kotlin.math.sin(rule.mainClock.currentTime / 55f)).coerceIn(0f, 1f)

    @Test fun buttonsDoWhatTheySay() {
        rule.mainClock.autoAdvance = false
        rule.setContent { Column { Pill(states[6], { 0f }, false, {}, actions) } }
        rule.mainClock.advanceTimeBy(500)
        for (name in listOf("Allow", "Don’t allow")) rule.onNodeWithText(name).performClick()
        rule.onNodeWithContentDescription("Stop").performClick()
        rule.onNodeWithContentDescription("Stop listening").performTouchInput { down(center); advanceEventTime(60); up() }
        rule.onNodeWithContentDescription("Stop listening").performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithContentDescription("Stop listening").performTouchInput { up() }
        assertEquals(listOf("allow true", "allow false", "stop", "listen", "hold"), pressed)
    }

    private fun settings(name: String, page: Page? = null) {
        rule.mainClock.autoAdvance = false
        val app = ApplicationProvider.getApplicationContext<SpaceleapApp>()
        rule.setContent { SpaceleapTheme { SettingsScreen(app.assistant, 0, page, {}, object : SettingsLinks {
            override fun askForMicrophone() = Unit
            override fun openAccessibility() = Unit
            override fun openAssistantChoice() = Unit
            override fun openAppInfo() = Unit
        }) } }
        save(name)
    }

    @Test @Config(qualifiers = "w360dp-h1240dp-xxhdpi") fun home() = settings("settings")
    @Test @Config(qualifiers = "w360dp-h1240dp-xxhdpi") fun general() = settings("settings-general", Page.GENERAL)
    @Test @Config(qualifiers = "w360dp-h1700dp-night-xxhdpi") fun voicePage() = settings("settings-voice", Page.VOICE)
    @Test @Config(qualifiers = "w360dp-h780dp-night-xxhdpi") fun model() = settings("settings-model", Page.MODEL)
    @Test @Config(qualifiers = "w360dp-h780dp-xxhdpi") fun control() = settings("settings-control", Page.CONTROL)
    @Test @Config(qualifiers = "w360dp-h1000dp-xxhdpi") fun privacy() = settings("settings-privacy", Page.PRIVACY)
}

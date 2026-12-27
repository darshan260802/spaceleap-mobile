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
        override fun toggleListening() { pressed += "listen" }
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
        PillState(isListening = true, words = "Message Mom that I’ll be"),
        PillState(Phase.Working("Thinking"), isThinking = true, isListening = true, request = "Message Mom that I’ll be late"),
        PillState(Phase.Working("Tapping New chat"), isListening = true, request = "Message Mom that I’ll be late"),
        PillState(Phase.Confirming("Tap “Send”"), isListening = true, hint = "Tap Allow to continue"),
        PillState(Phase.Asking("Which Rahul do you mean, Rahul Shah or Rahul Mehta?"), isListening = true),
        PillState(Phase.Finished("The total is ₹1,240, due on 5 January. It includes ₹189 of tax.", true)),
        PillState(Phase.Finished("I couldn’t find a way to continue. Try giving me a little more detail.", false)),
    )

    @Test @Config(qualifiers = "w360dp-h900dp-xxhdpi") fun pill() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            Column(Modifier.background(Color(0xFFB9C4D0)).padding(10.dp), Arrangement.spacedBy(10.dp)) { for (state in states) Pill(state, { 0.6f }, false, {}, actions) }
        }
        save("pill")
    }

    @Test fun buttonsDoWhatTheySay() {
        rule.mainClock.autoAdvance = false
        rule.setContent { Column { Pill(states[4], { 0f }, false, {}, actions) } }
        rule.mainClock.advanceTimeBy(500)
        for (name in listOf("Allow", "Don’t allow")) rule.onNodeWithText(name).performClick()
        rule.onNodeWithContentDescription("Stop").performClick()
        assertEquals(listOf("allow true", "allow false", "stop"), pressed)
    }

    private fun settings(name: String) {
        rule.mainClock.autoAdvance = false
        val app = ApplicationProvider.getApplicationContext<SpaceleapApp>()
        rule.setContent { SpaceleapTheme { SettingsScreen(app.assistant, 0, object : SettingsLinks {
            override fun askForMicrophone() = Unit
            override fun openAccessibility() = Unit
            override fun openAssistantChoice() = Unit
            override fun openAppInfo() = Unit
        }) } }
        save(name)
    }

    @Test @Config(qualifiers = "w360dp-h1700dp-xxhdpi") fun settingsByDay() = settings("settings-day")
    @Test @Config(qualifiers = "w360dp-h1700dp-night-xxhdpi") fun settingsByNight() = settings("settings-night")
}

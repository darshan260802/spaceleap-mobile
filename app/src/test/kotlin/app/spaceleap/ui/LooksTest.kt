package app.spaceleap.ui

import android.Manifest
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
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
import app.spaceleap.core.Artwork
import app.spaceleap.core.Mark
import app.spaceleap.core.MemoryAction
import app.spaceleap.core.Rect
import app.spaceleap.core.SetupStep
import app.spaceleap.core.SketchPart
import app.spaceleap.voice.VoiceLearner
import app.spaceleap.voice.WakeRecorder
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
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
        override fun decideSaving(isAllowed: Boolean) { pressed += "save $isAllowed" }
        override fun trust(isOn: Boolean) { pressed += "trust $isOn" }
        override fun explainTrust() { pressed += "explain" }
        override fun poke() { pressed += "poke" }
        override fun send(text: String) { pressed += text }
    }

    private fun save(name: String) {
        // The character never holds still, so time moves only when told to.
        rule.mainClock.advanceTimeBy(900)
        val file = File("build/looks/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val asking = PillState(Phase.Confirming("Tap “Send”"), isListening = true, hint = "Tap Allow to continue")
    private val states = listOf(
        PillState(isListening = true),
        PillState(talkHint = "Hold the mic to talk"),
        PillState(passing = "I’ll be home by seven"),
        PillState(isListening = true, words = "Message Mom that I’ll be"),
        PillState(Phase.Working("Thinking"), isThinking = true, thinkingSince = -72_000, isListening = true, request = "Message Mom that I’ll be late"),
        PillState(Phase.Working("Tapping New chat"), isListening = true, isTrusted = true, request = "Message Mom that I’ll be late"),
        asking,
        PillState(Phase.Asking("Should I save your name and email for next time?"), isListening = true, asksToSave = true),
        PillState(Phase.Finished("The total is ₹1,240, due on 5 January. It includes ₹189 of tax.", true), isTrusted = true),
        PillState(Phase.Finished("I couldn’t find a way to continue. Try giving me a little more detail.", false)),
    )

    @Test @Config(qualifiers = "w360dp-h1120dp-xxhdpi") fun pill() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            Column(Modifier.background(Color(0xFFB9C4D0)).padding(glowRoom), Arrangement.spacedBy(glowRoom)) { for (state in states) Pill(state, ::voice, { Surroundings(isTrusted = state.isTrusted) }, false, {}, actions) }
        }
        save("pill")
    }

    /** Syllables rather than one steady tone, so the light travels the way it does in use. */
    private fun voice() = (0.45f + 0.4f * kotlin.math.sin(rule.mainClock.currentTime / 55f)).coerceIn(0f, 1f)

    @Test fun buttonsDoWhatTheySay() {
        rule.mainClock.autoAdvance = false
        rule.setContent { Column { Pill(asking, { 0f }, { Surroundings() }, false, {}, actions) } }
        rule.mainClock.advanceTimeBy(500)
        for (name in listOf("Allow", "Don’t allow")) rule.onNodeWithText(name).performClick()
        rule.onNodeWithContentDescription("Stop").performClick()
        val microphone = rule.onNodeWithContentDescription("Stop listening")
        microphone.performTouchInput { down(center); advanceEventTime(60); up() }
        microphone.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(500)
        microphone.performTouchInput { up() }
        assertEquals(listOf("allow true", "allow false", "stop", "listen", "hold"), pressed)
    }

    /** Letting go early changes nothing. Only holding it until the ring is full does, and then one tap undoes it. */
    @Test fun shieldHasToBeHeld() {
        rule.mainClock.autoAdvance = false
        var state by mutableStateOf(asking)
        rule.setContent { Column { Pill(state, { 0f }, { Surroundings() }, false, {}, actions) } }
        val shield = rule.onNodeWithContentDescription("Allow everything")
        shield.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(TRUST_HOLD - 200L)
        shield.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(500)
        assertEquals(listOf("explain"), pressed)
        shield.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(TRUST_HOLD * 2 / 3L)
        save("shield")
        shield.performTouchInput { up() }
        assertEquals(listOf("explain", "trust true"), pressed)
        state = state.copy(isTrusted = true)
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithContentDescription("Ask first again").performTouchInput { down(center); advanceEventTime(60); up() }
        assertEquals("trust false", pressed.last())
    }

    /** The pill opens up over the two buttons in one smooth movement: its lower edge stays, and the upper one only ever goes up. */
    @Test fun questionOpensSmoothly() {
        rule.mainClock.autoAdvance = false
        var state by mutableStateOf(PillState(Phase.Working("Tapping New chat"), request = "Message Mom"))
        var top = 0f; var bottom = 0f
        rule.setContent {
            Box(Modifier.fillMaxSize(), Alignment.BottomCenter) { Pill(state, { 0f }, { Surroundings() }, false, {}, actions, Modifier.onGloballyPositioned { it.boundsInRoot().let { bounds -> top = bounds.top; bottom = bounds.bottom } }) }
        }
        rule.mainClock.advanceTimeBy(600)
        val low = bottom
        fun follow(next: PillState): List<Float> { state = next; return List(45) { rule.mainClock.advanceTimeByFrame(); rule.waitForIdle(); assertEquals(low, bottom, 0.5f); top } }
        val opening = follow(PillState(Phase.Confirming("Tap “Send”"), hint = "Tap Allow to continue"))
        val steps = opening.zipWithNext { one, next -> one - next }
        assertTrue("$opening", steps.all { it >= -0.5f } && opening.first() - opening.last() > 100)
        // No single frame takes a large part of the way.
        assertTrue("$steps", steps.max() < (opening.first() - opening.last()) * 0.2f)
        assertTrue(follow(PillState(Phase.Working("Continuing"), request = "Message Mom")).zipWithNext { one, next -> next - one }.all { it >= -0.5f })
    }

    @Test @Config(qualifiers = "w360dp-h180dp-xxhdpi") fun moods() {
        rule.mainClock.autoAdvance = false
        rule.setContent { Column(Modifier.background(Color(0xFF101010))) { for (row in Mood.entries.chunked(5)) Row { for (mood in row) Face(mood, 72.dp, around = { Surroundings(isTrusted = mood == Mood.THINKING, isDrawing = mood == Mood.WORKING, isTalking = mood == Mood.ASKING) }) } } }
        save("moods")
    }

    @Test fun ink() {
        rule.mainClock.autoAdvance = false
        fun at(left: Int, top: Int, right: Int, bottom: Int) = Rect(left * 3.0, top * 3.0, right * 3.0, bottom * 3.0)
        fun around(name: String, shape: Mark.Shape, frame: Rect, label: String) = InkItem(name, InkItem.Shape.Around(shape), frame, label, born = 0)
        val flower = Artwork(listOf(SketchPart("rect", mapOf("x" to "290", "y" to "300", "width" to "20", "height" to "260", "fill" to "#22C55E"))) + (0 until 6).map { petal ->
            val angle = petal * Math.PI / 3
            SketchPart("ellipse", mapOf("cx" to "0", "cy" to "-90", "rx" to "48", "ry" to "80", "fill" to "#F9A8D4"), matrix = listOf(Math.cos(angle), Math.sin(angle), -Math.sin(angle), Math.cos(angle), 300.0, 260.0))
        } + SketchPart("circle", mapOf("cx" to "300", "cy" to "260", "r" to "46", "fill" to "gold")) + SketchPart("path", mapOf("d" to "M300 480 C 380 400 440 420 460 440", "stroke" to "#22C55E", "stroke-width" to "14")) +
            SketchPart("text", mapOf("x" to "300", "y" to "640", "font-size" to "40", "text-anchor" to "middle", "dominant-baseline" to "middle"), "A flower"), 600.0, 700.0)
        val items = listOf(
            around("d1", Mark.Shape.POINT, at(300, 40, 340, 80), "Tap here to export"), around("d2", Mark.Shape.CIRCLE, at(20, 60, 110, 90), "Your balance"), around("d3", Mark.Shape.BOX, at(24, 700, 200, 740), "Total with tax"),
            InkItem("g1", InkItem.Shape.Grid(3, 3, mapOf(1 to "O", 5 to "X", 9 to "O", 3 to "X", 7 to "7")), at(40, 210, 180, 350), lasts = true, born = 0), InkItem("s1", InkItem.Shape.Picture(flower), at(40, 390, 250, 635), lasts = true, born = 0),
        )
        rule.setContent { SpaceleapTheme(isNight = true) { Box(Modifier.fillMaxSize().background(Color(0xFFE9EDF2))) { InkView(items) { 5000 } } } }
        save("ink")
    }

    private fun settings(name: String, page: Page? = null, setup: SetupStep? = null, prepare: (SpaceleapApp) -> Unit = {}) {
        rule.mainClock.autoAdvance = false
        val app = ApplicationProvider.getApplicationContext<SpaceleapApp>()
        prepare(app)
        rule.setContent { SpaceleapTheme { SettingsScreen(app.assistant, 0, page, {}, object : SettingsLinks {
            override fun askForMicrophone() = Unit
            override fun openAccessibility() = Unit
            override fun openAssistantChoice() = Unit
            override fun openAppInfo() = Unit
            override fun showSetup() = Unit
        }, setup) } }
        save(name)
    }

    @Test @Config(qualifiers = "w360dp-h1300dp-xxhdpi") fun home() = settings("settings")
    @Test @Config(qualifiers = "w360dp-h1360dp-xxhdpi") fun general() = settings("settings-general", Page.GENERAL)
    @Test @Config(qualifiers = "w360dp-h2500dp-night-xxhdpi") fun voicePage() = settings("settings-voice", Page.VOICE) { app -> app.assistant.change { it.copy(speaksReplies = true) } }
    @Test @Config(qualifiers = "w360dp-h780dp-night-xxhdpi") fun model() = settings("settings-model", Page.MODEL)
    @Test @Config(qualifiers = "w360dp-h1300dp-xxhdpi") fun control() = settings("settings-control", Page.CONTROL) { app -> app.assistant.change { it.copy(allowsEverything = true) } }
    @Test @Config(qualifiers = "w360dp-h1300dp-xxhdpi") fun privacy() = settings("settings-privacy", Page.PRIVACY)
    @Test @Config(qualifiers = "w360dp-h1300dp-xxhdpi") fun memory() = settings("settings-memory", Page.MEMORY) { app ->
        runBlocking {
            for (text in listOf("Prefers window seats", "Flies from Ahmedabad", "Likes masala chai in the morning")) app.assistant.memory.perform(MemoryAction.Remember(text, ""))
            app.assistant.memory.perform(MemoryAction.Learn("send the weekly report", listOf("open Files", "hold the report", "tap Share, Gmail", "send it to Asha")))
            app.assistant.memory.finished("open my report", worked = true, used = emptySet())
        }
    }
    @Test @Config(qualifiers = "w360dp-h1300dp-xxhdpi") fun setupPeople() = settings("setup-4", setup = SetupStep.PEOPLE)
    @Test @Config(qualifiers = "w360dp-h300dp-night-xxhdpi") fun readAloud() {
        rule.mainClock.autoAdvance = false
        rule.setContent { SpaceleapTheme { Box(Modifier.fillMaxSize().background(Color.Black).padding(16.dp)) { Section { ReadAloud(VoiceLearner.State.Reading(1, 0.6f)) {} } } } }
        save("read-aloud")
    }
    /** Before the first example, while the second is spoken, and after it. */
    @Test @Config(qualifiers = "w360dp-h640dp-xxhdpi") fun recordPhrase() {
        rule.mainClock.autoAdvance = false
        val states = listOf(WakeRecorder.State.Recording("Hey buddy"), WakeRecorder.State.Recording("Hey buddy", 1, 0.7f, true, "I hear you…"), WakeRecorder.State.Recording("Hey buddy", 2, 0.05f, false, "That sounded different from before. Say it the same way again."))
        rule.setContent { SpaceleapTheme { Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).padding(16.dp), Arrangement.spacedBy(16.dp)) { for (state in states) Section { RecordPhrase(state) {} } } } }
        rule.onNodeWithText("1 of 3 recorded").assertExists()
        save("record-phrase")
    }
    /** The words are chosen first, and only then the microphone goes on. */
    @Test @Config(qualifiers = "w360dp-h1300dp-night-xxhdpi") fun namePhrase() {
        shadowOf(ApplicationProvider.getApplicationContext<SpaceleapApp>()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        settings("name-phrase", Page.VOICE)
        rule.onNodeWithText("Record").performClick()
        save("name-phrase")
        rule.onNodeWithText("Start recording").assertExists()
    }
    @Test fun setupStart() = settings("setup-1", setup = SetupStep.PERMISSIONS)
    @Test @Config(qualifiers = "w360dp-h780dp-night-xxhdpi") fun setupEnd() = settings("setup-13", setup = SetupStep.DONE)
}

package app.spaceleap.voice

import android.Manifest
import androidx.test.core.app.ApplicationProvider
import app.spaceleap.SpaceleapApp
import app.spaceleap.core.WakeProfile
import app.spaceleap.voice.Room.Companion.pause
import app.spaceleap.voice.Room.Companion.phrase
import app.spaceleap.voice.Room.Companion.waitFor
import app.spaceleap.voice.WakeRecorder.State
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** From the microphone to the bar opening: recording the wake phrase, everything that can go wrong with it, and being called by it. */
@RunWith(RobolectricTestRunner::class)
class WakeFlowTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    @After fun end() = scope.cancel()

    private var kept: WakeProfile? = null
    private val seen = linkedSetOf<Int>()
    private val notes = linkedSetOf<String>()
    private var loudest = 0f

    private fun recorder(patience: Long = 20_000) = WakeRecorder(scope, PitchModel, patience) { kept = it }

    /** Runs until the recording is over, and collects what the user would have seen. */
    private fun WakeRecorder.record(phrase: String = "Hey buddy"): State {
        var saved: String? = null
        start(phrase) { saved = it }
        waitFor("the end", { state }) { (state as? State.Recording)?.let { seen += it.count; notes += it.note; loudest = maxOf(loudest, it.level) }; !isRecording }
        assertEquals((state as? State.Saved)?.phrase, saved)
        return state
    }

    /** Ordinary speech an arm's length away, which 0.4.0 never noticed. */
    @Test fun recordsThreeAndShowsEachOne() {
        Room().play(pause() + phrase() + pause() + phrase(pace = 1.15) + pause() + phrase(decibels = 63.0) + pause())
        assertEquals(State.Saved("Hey buddy"), recorder().record())
        assertEquals(setOf(0, 1, 2), seen)
        assertTrue("$notes", "I hear you…" in notes && "Got it. Say it again." in notes && loudest > 0.4f)
        assertNotNull(kept)
    }

    @Test fun saysWhenItHeardNobodyAndWorksTheNextTime() {
        val recorder = recorder(patience = 1200)
        Room().play(emptyList())
        assertTrue((recorder.record() as State.Failed).reason.startsWith("I didn’t hear anyone speak."))
        assertNull(kept)
        Room().play(pause() + phrase() + pause() + phrase() + pause() + phrase() + pause())
        assertEquals(State.Saved("Hey buddy"), recorder.record())
    }

    /** The first is a cough and the third another word. Neither counts, and neither spoils the others. */
    @Test fun whatWentWrongIsSaidAndLeftOut() {
        Room().play(pause() + phrase(1500.0, 1700.0) + pause() + phrase() + pause() + phrase(700.0, 300.0) + pause() + listOf(Room.Sound(0.12, 400.0, 62.0)) + pause() + phrase() + pause() + phrase() + pause())
        assertEquals(State.Saved("Hey buddy"), recorder().record())
        assertTrue("$notes", notes.any { it.startsWith("That sounded different") } && notes.any { it.startsWith("That was very short") })
    }

    @Test fun saysWhenNoThreeAreAlike() {
        Room().play((0 until 6).flatMap { phrase(300.0 + it * 260, 420.0 + it * 260) + pause() })
        assertTrue((recorder(patience = 1500).record() as State.Failed).reason.startsWith("I heard you, but"))
    }

    @Test fun saysWhyTheMicrophoneGivesNothing() {
        Room().mute()
        val reason = (recorder().record() as State.Failed).reason
        assertTrue(reason, reason.startsWith("Android gives me only silence."))
        Room().fail()
        assertEquals(State.Failed("The microphone stopped. Try again in a moment."), recorder().record())
    }

    @Test fun beingStoppedIsNeverSilent() {
        val recorder = recorder()
        Room().play(pause() + phrase() + pause(60.0))
        for ((reason, end) in listOf("Recording stopped, because you left this page." to State.Failed("Recording stopped, because you left this page."), null to State.Idle)) {
            recorder.start("Hey buddy") {}
            waitFor("one", { recorder.state }) { (recorder.state as? State.Recording)?.count == 1 }
            recorder.cancel(reason)
            assertEquals(end, recorder.state)
        }
    }

    /** What was recorded is what opens the bar, in quiet and in a louder room, alone and with a request in the same breath. */
    @Test fun opensOnThePhraseAndOnNothingElse() {
        Room().play(pause() + phrase() + pause() + phrase(pace = 1.1) + pause() + phrase() + pause())
        recorder().record()
        class Ear : WakeEar.Events {
            var calls = 0; var ends = 0; var more: Phrase? = null; var problem: String? = null
            override fun called() { calls++ }
            override fun finished(more: Phrase?) { ends++; this.more = more }
            override fun failed(reason: String, isForGood: Boolean) { problem = reason }
        }
        fun hear(room: Room, sounds: List<Room.Sound>, isCalled: Boolean): Ear {
            val events = Ear(); val ear = WakeEar(scope, PitchModel, events)
            room.play(pause() + sounds + pause(2.0))
            ear.start(kept!!, guard = null)
            val seconds = sounds.sumOf(Room.Sound::seconds) + 3.4
            val until = System.currentTimeMillis() + (seconds * 50 * 1.6).toLong() + 400
            waitFor("the end of it", { events.calls }) { if (isCalled) events.ends == 1 else System.currentTimeMillis() > until }
            ear.stop()
            assertEquals(if (isCalled) 1 else 0, events.calls)
            return events
        }
        assertNull(hear(Room(), phrase(decibels = 58.0), isCalled = true).more)
        assertNull(hear(Room(noise = 48.0), phrase(decibels = 66.0, pace = 0.9), isCalled = true).more)
        val request = listOf(Room.Sound(0.3, 1200.0, 60.0), Room.Sound(0.3, 500.0, 60.0), Room.Sound(0.4, 1500.0, 60.0))
        assertNotNull(hear(Room(), phrase() + request, isCalled = true).more)
        hear(Room(), request + pause() + phrase(900.0, 400.0) + pause() + phrase(400.0, 420.0), isCalled = false)
    }

    /** The bar and the recorder never share the microphone, and the assistant says what went wrong. */
    @Test fun theAssistantPassesProblemsOn() {
        val app = ApplicationProvider.getApplicationContext<SpaceleapApp>()
        val assistant = app.assistant
        assistant.recordPhrase("Hey buddy")
        assertFalse(assistant.wakeRecorder.isRecording)
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        Room().play(pause() + phrase() + pause(60.0))
        assistant.recordPhrase("Hey buddy")
        assertTrue(assistant.wakeRecorder.isRecording && !assistant.listener.isOn)
        // The real model has no native half here. That is said, too, and nothing is switched on.
        waitFor("the reason", { assistant.wakeRecorder.state }) { !assistant.wakeRecorder.isRecording }
        assertEquals(State.Failed("Recognising a phrase doesn’t work on this phone."), assistant.wakeRecorder.state)
        assertFalse(assistant.settings.now.wakeIsTaught || assistant.settings.now.wakes)
    }
}

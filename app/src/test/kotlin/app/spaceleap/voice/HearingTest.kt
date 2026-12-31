package app.spaceleap.voice

import android.os.Bundle
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import app.spaceleap.SpaceleapApp
import app.spaceleap.core.SpeakerCheck
import app.spaceleap.providers.Secrets
import java.util.Collections
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.shadows.ShadowSpeechRecognizer

/** The microphone code itself, fed with sound instead of a room. */
@RunWith(RobolectricTestRunner::class)
class HearingTest {
    private val app = ApplicationProvider.getApplicationContext<SpaceleapApp>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    @After fun end() = scope.cancel()

    /** Sound for so many seconds, then a pause, and so on. After the last it stays quiet. */
    private fun play(vararg seconds: Double) {
        var at = 0L
        fun isLoud(second: Double): Boolean { var left = second; for ((index, length) in seconds.withIndex()) { if (left < length) return index % 2 == 0; left -= length }; return false }
        ShadowAudioRecord.setSourceProvider { object : ShadowAudioRecord.AudioRecordSource {
            override fun readInByteArray(data: ByteArray, offset: Int, size: Int, isBlocking: Boolean): Int {
                // Much faster than a real one, but not endlessly.
                if (at > (seconds.sum() + 1) * PhraseMicrophone.RATE) Thread.sleep(5)
                for (i in 0 until size / 2) {
                    val second = at++ / PhraseMicrophone.RATE.toDouble()
                    val value = ((if (isLoud(second)) 0.3 else 0.0005) * sin(2 * PI * 220 * second) * 32767).toInt()
                    data[offset + i * 2] = value.toByte(); data[offset + i * 2 + 1] = (value shr 8).toByte()
                }
                return size
            }
        } }
    }

    /** What it was doing when a wait took too long. */
    private var last: Any? = null

    private fun waitFor(what: String, isTrue: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
        while (!isTrue()) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5); assertTrue("$what, $last", System.currentTimeMillis() < until) }
    }

    @Test fun cutsSoundIntoPhrases() {
        play(0.0, 1.0, 1.2, 1.5, 0.6, 1.5)
        val ended = Collections.synchronizedList(mutableListOf<Phrase>())
        val job = scope.launch(Dispatchers.IO) {
            PhraseMicrophone(scope).listen(object : PhraseMicrophone.Events {
                override suspend fun began(phrase: Phrase) = Unit
                override fun ended(phrase: Phrase) { ended += phrase }
            })
        }
        waitFor("two phrases") { ended.size == 2 }
        job.cancel()
        // The pipe is a file here, so it is read once everything has been written.
        Thread.sleep(300)
        val streams = ended.map { phrase -> ParcelFileDescriptor.AutoCloseInputStream(phrase.sound).use { it.readBytes().size } }
        // Only the sound counts as spoken, and the recogniser gets the moment before and the pause after as well.
        assertEquals(1.2, ended[0].seconds, 0.12)
        assertEquals(0.6, ended[1].seconds, 0.12)
        assertTrue("$streams", streams.all { it / 32_000.0 in 1.5..2.6 })
        assertEquals("This phone", ended[0].microphone.name)
    }

    /** Three sentences, the second with a pause in the middle, and a recogniser that writes them down. */
    @Test fun readsThreeSentences() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        play(0.0, 0.8, 3.5, 1.2, 1.5, 1.2, 1.8, 1.2, 3.2, 1.5)
        val learner = VoiceLearner(app, scope, VoiceGuard(app, Secrets(app)) { SpeakerCheck.Strictness.BALANCED })
        val steps = linkedSetOf<Int>()
        val answered = mutableSetOf<SpeechRecognizer>()
        learner.start("en-IN", prefersOnDevice = true) {}
        waitFor("the end") {
            last = learner.state
            (learner.state as? VoiceLearner.State.Reading)?.let { steps += it.step }
            ShadowSpeechRecognizer.getLatestSpeechRecognizer()?.takeIf(answered::add)?.let { shadowOf(it).triggerOnResults(Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("open my calendar")) }) }
            learner.state !is VoiceLearner.State.Reading && learner.state != VoiceLearner.State.Working
        }
        // The sound plays much faster than a person reads, so a step may pass unseen.
        assertEquals(2, steps.last())
        // It got as far as the voice model, whose native half only exists on a phone, and says so instead of waiting forever.
        assertEquals(VoiceLearner.State.Failed("The voice check doesn’t work on this phone."), learner.state)
    }
}

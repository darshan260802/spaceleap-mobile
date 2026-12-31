package app.spaceleap.core

import app.spaceleap.core.SpeakerCheck.Strictness
import app.spaceleap.core.SpeakerCheck.Verdict
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Only listen to me". The rules are the Mac app's, with limits measured for the phone's voice model. */
class SpeakerTest {
    private fun judge(likeness: Double, seconds: Double = 2.0, own: Double? = 0.77, strictness: Strictness = Strictness.BALANCED) = SpeakerCheck.judge(likeness, seconds, own, strictness)

    @Test fun `tells the user from others`() {
        assertEquals(Verdict.SURE, judge(0.75).verdict)
        assertTrue(judge(0.15).isClearlyOther)
        assertEquals(Verdict.UNCLEAR, judge(0.9, seconds = 0.3).verdict)
        // A short word is allowed to sound less like the user, and a doubtful one isn't clearly somebody else.
        assertTrue(judge(0.35, seconds = 0.6).isUser && !judge(0.35, seconds = 2.0).isUser)
        assertTrue(judge(0.46).run { isDoubtful && !isUser && !isClearlyOther })
        assertTrue(judge(0.46, strictness = Strictness.RELAXED).isUser && judge(0.55).isUser && !judge(0.55, strictness = Strictness.STRICT).isUser)
        // A microphone it hasn't been taught on.
        assertTrue(judge(0.6, own = null).isUser && judge(0.2, own = null).isClearlyOther)
    }

    @Test fun `the user's own stop always counts and another voice has to insist`() {
        for (voice in listOf(SpeakerCheck.Result(Verdict.SURE), SpeakerCheck.Result(Verdict.USER), SpeakerCheck.Result(Verdict.UNCLEAR), SpeakerCheck.Result(Verdict.STRANGER, isDoubtful = true))) assertTrue(Stopping().counts("Stop.", voice, at = 0))
        val other = SpeakerCheck.Result(Verdict.STRANGER)
        val stopping = Stopping()
        assertEquals(listOf(false, true, false, false, true), listOf("Stop." to 0L, "Stop!" to 4_000L, "Stop." to 5_000L, "Stop." to 60_000L, "Stop, stop!" to 200_000L).map { (text, at) -> stopping.counts(text, other, at = at) })
        // A reply doesn't stop itself.
        assertFalse(Stopping().counts("Stop.", SpeakerCheck.Result(Verdict.UNCLEAR), isEcho = true, at = 0))
    }

    /** The expected values come from NumPy, computed the way the model was measured. */
    @Test fun `hears sound the way the model was trained`() {
        val samples = FloatArray(8000) { val t = it / 16_000.0; (0.3 * sin(2 * PI * (200 + 600 * t) * t) + 0.1 * sin(2 * PI * 1500 * t)).toFloat() }
        val values = VoiceFeatures.of(samples)!!
        assertEquals(48 * 80, values.size)
        for ((place, value) in listOf(0 to 3.1231, 10 to 1.9047, 10 * 80 + 20 to -6.8277, 24 * 80 + 40 to -0.0505)) assertEquals(value, values[place].toDouble(), 0.002)
        assertNull(VoiceFeatures.of(FloatArray(2000)))
    }

    @Test fun `learns from three sentences that sound alike`() {
        // The first sample says whose voice it is, which stands in for the model.
        fun describe(samples: FloatArray) = VoicePrints.unit(floatArrayOf(samples[0], 1 - samples[0], samples[0] * 0.1f))
        fun take(voice: Float) = FloatArray(4 * VoiceFeatures.RATE) { voice }
        val sample = VoiceProfile.learn(List(3) { take(1f) }, "mic", "This phone", 5, ::describe)
        assertEquals(1.0, sample.own, 0.001)
        assertFailsWith<CommandError> { VoiceProfile.learn(listOf(take(1f), take(1f), take(0f)), "mic", "This phone", 5, ::describe) }
        assertFailsWith<CommandError> { VoiceProfile.learn(List(3) { take(1f) }, "mic", "This phone", 5) { null } }

        val profile = VoiceProfile().adding(sample).adding(sample.copy(device = "headset"))
        assertEquals(2, profile.adding(sample.copy(created = 9)).samples.size)
        assertTrue(profile.judge(describe(take(1f)), 2.0, "mic", Strictness.BALANCED).isUser && profile.judge(describe(take(0f)), 2.0, "mic", Strictness.BALANCED).isClearlyOther)
        assertEquals(listOf("headset"), profile.without("mic").samples.map { it.device })
        assertEquals(Verdict.UNCLEAR, profile.judge(null, 2.0, "mic", Strictness.BALANCED).verdict)
    }
}

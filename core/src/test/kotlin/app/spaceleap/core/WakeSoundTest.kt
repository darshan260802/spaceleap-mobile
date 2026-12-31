package app.spaceleap.core

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

class WakeSoundTest {
    private val random = Random(2)
    private val none = FloatArray(SoundPrint.SIZE)
    /** Each number is a sound of its own, repeated for as long as it lasts. 0 is silence. `rough` makes no two alike. */
    private fun print(vararg sounds: Int, rough: Float = 0.25f) = SoundPrint.of(FloatArray(sounds.size * SoundPrint.SIZE) { at ->
        val sound = sounds[at / SoundPrint.SIZE]; (if (at % SoundPrint.SIZE == sound) 4f else 0f) + (random.nextFloat() - 0.5f) * rough
    }, none)
    private fun take(vararg sounds: Int) = WakeTeacher.Take(print(0, 0, *sounds), print(0, 0, 0, *sounds, 0, 0, 0))
    private val phrase = intArrayOf(5, 5, 6, 7, 7)

    private fun learn(vararg takes: WakeTeacher.Take): Pair<List<WakeTeacher.Answer>, WakeProfile?> {
        val teacher = WakeTeacher()
        val answers = takes.map(teacher::offer)
        return answers to (answers.last() as? WakeTeacher.Answer.Learned)?.profile
    }

    @Test fun `counts every example and knows the phrase afterwards`() {
        val (answers, profile) = learn(take(*phrase), take(5, 6, 6, 7), take(5, 5, 6, 6, 7, 7))
        assertEquals(listOf(WakeTeacher.Answer.Counted(1), WakeTeacher.Answer.Counted(2)), answers.take(2))
        // Slower, in the middle of other talk, and with a request behind it. Also after it was kept and read back.
        for (known in listOf(profile!!, Json.decodeFromString<WakeProfile>(Json.encodeToString(profile)))) {
            assertTrue(known.isIn(print(0, 0, 0, *phrase, 0, 0)) && known.isIn(print(9, 3, 0, 0, 5, 5, 5, 6, 6, 7, 7, 20, 21, 22)))
            assertTrue(!known.isIn(print(0, 0, 0, 5, 5, 8, 9, 9, 0)) && !known.isIn(print(0, 0, 7, 7, 6, 5, 5, 0)) && !known.isIn(print(0, 0, 0, 0)) && !known.isIn(SoundPrint(FloatArray(0))))
        }
    }

    @Test fun `one that went wrong is outvoted, even the first`() {
        val cough = take(30, 31, 32)
        assertEquals(listOf(WakeTeacher.Answer.Counted(1), WakeTeacher.Answer.Different, WakeTeacher.Answer.Counted(2)), learn(cough, take(*phrase), take(*phrase)).first)
        val (answers, profile) = learn(cough, take(*phrase), take(*phrase), take(*phrase))
        assertIs<WakeTeacher.Answer.Learned>(answers.last())
        assertTrue(profile!!.isIn(print(0, 0, *phrase, 0)) && !profile.isIn(print(0, 0, 30, 31, 32, 0)))
        // Three that have nothing in common teach nothing, however many there are.
        assertTrue(learn(*(0 until 9).map { take(10 + it * 3, 11 + it * 3, 12 + it * 3) }.toTypedArray()).first.none { it is WakeTeacher.Answer.Learned })
    }

    @Test fun `a whisper and a shout are the same sound`() {
        val sound = FloatArray(8000) { (random.nextFloat() - 0.5f) }
        val (quiet, loud) = listOf(0.002f, 0.7f).map { gain -> SoundPrint.levelled(FloatArray(8000) { sound[it] * gain }) }
        assertTrue(quiet.indices.all { abs(quiet[it] - loud[it]) < 1f } && sqrt(quiet.sumOf { it * it.toDouble() } / 8000) in 1500.0..2500.0)
        assertTrue(SoundPrint.levelled(FloatArray(8000)).all { it == 0f })
    }

    @Test fun `finds the request behind the phrase however it was written down`() {
        val phrases = listOf("Hey buddy")
        assertEquals("open my calendar", WakePhrase.after("Hey, Buddy, open my calendar.", phrases))
        assertEquals("open my calendar", WakePhrase.after("Hay bodi open my calendar", phrases))
        assertEquals("", WakePhrase.after("Hey buddy", phrases))
        assertEquals("", WakePhrase.after("", phrases))
        // It may be in any script.
        assertEquals(listOf(null, null), listOf("हे दोस्त", "કેમ છો દોસ્ત").map(WakePhrase::problem))
    }
}

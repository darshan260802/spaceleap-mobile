package app.spaceleap.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTest {
    @Test fun textIsCutWhereOneWouldBreathe() {
        assertEquals(listOf("Yes!", "Your table is booked. See you at eight."), Supertonic.pieces("Yes! Your table is booked. See you at eight."))
        val long = Supertonic.pieces("word ".repeat(200) + "end.")
        assertTrue(long.all { it.length <= 200 } && long.joinToString(" ").split(" ").size == 201)
        assertEquals("It's \"done\" at last.", Supertonic.tidy("It’s “done” 🎉 at last"))
    }
}

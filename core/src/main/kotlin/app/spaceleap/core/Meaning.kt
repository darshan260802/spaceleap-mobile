package app.spaceleap.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer
import kotlin.math.sqrt

/**
 * Turns words into numbers that lie close together when the meaning does, so "book a flight" finds "prefers window seats".
 *
 * The model is potion-base-8M (Model2Vec, MIT): one stored row of numbers per piece of a word, averaged over the text. There is no neural network to
 * run, which is why a text takes microseconds. It knows English only. `table` may be mapped from a file, so only the rows in use are read.
 */
class Meaning(table: ByteBuffer, words: List<String>) {
    private val table = table.duplicate().order(ByteOrder.LITTLE_ENDIAN)
    private val pieces = HashMap<String, Int>(words.size * 2).apply { words.forEachIndexed { index, word -> putIfAbsent(word, index) } }

    init { require(table.limit() == words.size * STRIDE) { "The memory model is damaged." } }

    /** Whether it is a word of its own, and not only pieces put together. Good for telling English from other languages. */
    fun knows(word: String) = pieces.containsKey(plain(word))

    /** Of length 1, or empty when no word is known. */
    fun vector(text: String): FloatArray {
        val sum = FloatArray(WIDTH)
        var isKnown = false
        for (row in rows(text)) {
            isKnown = true
            val start = row * STRIDE
            val scale = table.getFloat(start)
            for (index in 0 until WIDTH) sum[index] += table.get(start + 4 + index) * scale
        }
        val length = sqrt(sum.fold(0f) { all, value -> all + value * value })
        return if (isKnown && length > 0) FloatArray(WIDTH) { sum[it] / length } else FloatArray(0)
    }

    /** Splits as the model was trained: the longest known piece first. A word with an unknown piece is left out. */
    private fun rows(text: String): List<Int> = plain(text).split(gaps).filter { it.length in 1..100 }.flatMap { word ->
        val parts = mutableListOf<Int>()
        var at = 0
        while (at < word.length) {
            val end = (word.length downTo at + 1).firstOrNull { pieces.containsKey((if (at == 0) "" else "##") + word.substring(at, it)) } ?: return@flatMap emptyList()
            parts += pieces.getValue((if (at == 0) "" else "##") + word.substring(at, end))
            at = end
        }
        parts
    }

    companion object {
        private const val WIDTH = 256
        /** Each row is a scale and then one byte per number. */
        private const val STRIDE = 4 + WIDTH
        private val gaps = Regex("[^\\p{L}\\p{M}\\p{N}]+")
        private val marks = Regex("\\p{InCombiningDiacriticalMarks}+")
        private fun plain(text: String) = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(marks, "")

        /** From -1 to 1. Nothing is known about an empty one, so it is like nothing else. */
        fun likeness(one: FloatArray, other: FloatArray): Float {
            if (one.isEmpty() || one.size != other.size) return 0f
            var sum = 0f
            for (index in one.indices) sum += one[index] * other[index]
            return sum
        }
    }
}

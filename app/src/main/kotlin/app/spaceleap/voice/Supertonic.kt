package app.spaceleap.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.text.Normalizer
import java.util.Random
import kotlin.math.ceil
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * Supertonic 3, by Supertone, run with ONNX Runtime. It turns noise into speech in a few steps, following the text and the style of a voice.
 * The steps are those of the maker's own example. Belongs to one thread, and `close` gives back several hundred megabytes.
 */
class Supertonic(private val folder: File) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) }
    private fun open(name: String) = environment.createSession(File(folder, "onnx/$name.onnx").path, options)
    private val durations = open("duration_predictor")
    private val reader = open("text_encoder")
    private val shaper = open("vector_estimator")
    private val vocoder = open("vocoder")

    private fun json(name: String) = Json.parseToJsonElement(File(folder, name).readText())
    private val letters = json("onnx/unicode_indexer.json").jsonArray.let { all -> LongArray(all.size) { all[it].jsonPrimitive.long } }
    private val setup = json("onnx/tts.json").jsonObject
    private fun number(group: String, name: String) = setup.getValue(group).jsonObject.getValue(name).jsonPrimitive.int
    val rate = number("ae", "sample_rate")
    private val block = number("ae", "base_chunk_size") * number("ttl", "chunk_compress_factor")
    private val depth = number("ttl", "latent_dim") * number("ttl", "chunk_compress_factor")

    private class Style(val name: String, val sound: OnnxTensor, val pace: OnnxTensor) { fun close() { sound.close(); pace.close() } }
    private var style: Style? = null

    private fun style(name: String): Style {
        style?.let { if (it.name == name) return it else it.close() }
        val saved = json("voice_styles/$name.json").jsonObject
        fun tensor(part: String): OnnxTensor {
            val data = saved.getValue(part).jsonObject
            val numbers = ArrayList<Float>()
            fun collect(element: JsonElement) { if (element is JsonArray) element.forEach(::collect) else numbers += element.jsonPrimitive.float }
            collect(data.getValue("data"))
            return OnnxTensor.createTensor(environment, FloatBuffer.wrap(numbers.toFloatArray()), data.getValue("dims").jsonArray.let { dims -> LongArray(3) { dims[it].jsonPrimitive.long } })
        }
        return Style(name, tensor("style_ttl"), tensor("style_dp")).also { style = it }
    }

    /** One piece of a text as samples from -1 to 1. `isWanted` is asked between the steps, and null means it was no longer. */
    fun speak(text: String, language: String, voice: String, speed: Float, isWanted: () -> Boolean = { true }): FloatArray? {
        val style = style(voice)
        val ids = "<$language>${tidy(text)}</$language>".codePoints().toArray().map { letters.getOrElse(it) { -1L } }.filter { it >= 0 }.toLongArray()
        val open = ArrayList<AutoCloseable>()
        fun <T : AutoCloseable> T.kept() = also(open::add)
        fun floats(values: FloatArray, vararg shape: Long) = OnnxTensor.createTensor(environment, FloatBuffer.wrap(values), shape).kept()
        try {
            val length = ids.size.toLong()
            val words = OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), longArrayOf(1, length)).kept()
            val mask = floats(FloatArray(ids.size) { 1f }, 1, 1, length)
            val predicted = durations.run(mapOf("text_ids" to words, "style_dp" to style.pace, "text_mask" to mask)).kept()
            val seconds = (predicted[0] as OnnxTensor).floatBuffer.get(0) / speed
            val meaning = reader.run(mapOf("text_ids" to words, "style_ttl" to style.sound, "text_mask" to mask)).kept()[0] as OnnxTensor

            val blocks = ceil(seconds * rate / block).toInt().coerceAtLeast(1)
            val shape = longArrayOf(1, depth.toLong(), blocks.toLong())
            val noise = Random()
            var sound = FloatArray(depth * blocks) { noise.nextGaussian().toFloat() }
            val whole = floats(FloatArray(blocks) { 1f }, 1, 1, blocks.toLong())
            val steps = floats(floatArrayOf(STEPS.toFloat()), 1)
            for (step in 0 until STEPS) {
                if (!isWanted()) return null
                val rough = OnnxTensor.createTensor(environment, FloatBuffer.wrap(sound), shape)
                val now = OnnxTensor.createTensor(environment, FloatBuffer.wrap(floatArrayOf(step.toFloat())), longArrayOf(1))
                sound = rough.use { now.use { shaper.run(mapOf("noisy_latent" to rough, "text_emb" to meaning, "style_ttl" to style.sound, "latent_mask" to whole, "text_mask" to mask, "current_step" to now, "total_step" to steps)).use { read(it) } } }
            }
            if (!isWanted()) return null
            val samples = floats(sound, *shape).let { vocoder.run(mapOf("latent" to it)).use(::read) }
            return samples.copyOf(minOf(samples.size, (seconds * rate).toInt()))
        } finally { open.asReversed().forEach(AutoCloseable::close) }
    }

    private fun read(result: OrtSession.Result) = (result[0] as OnnxTensor).floatBuffer.let { FloatArray(it.remaining()).also(it::get) }

    override fun close() { style?.close(); listOf(durations, reader, shaper, vocoder).forEach(OrtSession::close); options.close() }

    companion object {
        /** More steps sound a little cleaner and take longer. */
        private const val STEPS = 8
        val languages = setOf("en", "ko", "ja", "ar", "bg", "cs", "da", "de", "el", "es", "et", "fi", "fr", "hi", "hr", "hu", "id", "it", "lt", "lv", "nl", "pl", "pt", "ro", "ru", "sk", "sl", "sv", "tr", "uk", "vi")

        private val same = listOf("[–‑—]" to "-", "[“”]" to "\"", "[‘’´`]" to "'", "[_\\[\\]|/#→←]" to " ", "[♥☆♡©\\\\]" to "", "@" to " at ", "\\p{So}|\\p{Cs}|\\x{FE0F}" to "", "\\s+([,.!?;:])" to "$1", "\\s+" to " ").map { (from, to) -> Regex(from) to to }
        /** Written the way the voice was trained: letters taken apart, plain quotes, and an end to every sentence. */
        internal fun tidy(text: String): String {
            val plain = same.fold(Normalizer.normalize(text, Normalizer.Form.NFKD)) { all, (from, to) -> all.replace(from, to) }.trim()
            return if (plain.isEmpty() || plain.last() in ".!?;:,'\")]}…。") plain else if (plain.last() == '।') plain.dropLast(1) + "." else "$plain."
        }

        /** Pieces short enough to start soon, cut where one would breathe. The first is the shortest, because the listener waits for it. */
        fun pieces(text: String): List<String> {
            val sentences = text.split(Regex("(?<=[.!?।…])\\s+|\\n+")).map(String::trim).filter(String::isNotEmpty)
                .flatMap { sentence -> if (sentence.length <= LONGEST) listOf(sentence) else sentence.split(Regex("(?<=[,;:])\\s+")).flatMap { part -> if (part.length <= LONGEST) listOf(part) else part.chunkedByWords() } }
            val pieces = mutableListOf<String>()
            for (sentence in sentences) {
                val last = pieces.lastOrNull()
                if (last != null && pieces.size > 1 && last.length + sentence.length < LONGEST) pieces[pieces.size - 1] = "$last $sentence" else pieces += sentence
            }
            return pieces
        }

        private const val LONGEST = 200
        private fun String.chunkedByWords(): List<String> = split(" ").fold(mutableListOf("")) { all, word -> if (all.last().length + word.length < LONGEST) all[all.size - 1] = "${all.last()} $word".trim() else all += word; all }
    }
}

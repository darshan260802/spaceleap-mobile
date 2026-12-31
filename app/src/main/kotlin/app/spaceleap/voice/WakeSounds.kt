package app.spaceleap.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import app.spaceleap.core.CommandError
import app.spaceleap.core.SoundPrint
import app.spaceleap.core.WakeProfile
import app.spaceleap.providers.Secrets
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlinx.serialization.json.Json

/**
 * Describes sound so that a phrase can be recognised by how it sounds. The model is Google's speech embedding (Apache 2.0), made for telling a few
 * spoken examples from everything else. It runs on this phone. Whoever uses it does so from one thread at a time.
 */
interface SoundModel {
    /** Null when there is too little sound to describe. */
    fun print(samples: FloatArray): SoundPrint?
}

class PhraseSounds(private val context: Context) : SoundModel {
    private val environment by lazy { OrtEnvironment.getEnvironment() }
    private val mel by lazy { open("mel.onnx") }
    private val model by lazy { open("sound.onnx") }
    private val common by lazy { ByteBuffer.wrap(asset("common.f32")).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().let { FloatArray(it.remaining()).also(it::get) } }
    private fun asset(name: String) = context.assets.open("wake/$name").use { it.readBytes() }
    private fun open(name: String): OrtSession = environment.createSession(asset(name), OrtSession.SessionOptions().apply { setIntraOpNumThreads(1) })

    override fun print(samples: FloatArray): SoundPrint? = try {
        val sound = SoundPrint.levelled(samples)
        val bands = OnnxTensor.createTensor(environment, FloatBuffer.wrap(sound), longArrayOf(1, sound.size.toLong())).use { input -> mel.run(mapOf("input" to input)).use(::read) }
        // Pieces of three quarters of a second, 80 ms apart.
        val pieces = (bands.size / BANDS - PIECE) / 8 + 1
        if (bands.size / BANDS < PIECE) null else {
            val input = FloatArray(pieces * PIECE * BANDS) { at -> bands[at / (PIECE * BANDS) * 8 * BANDS + at % (PIECE * BANDS)] / 10 + 2 }
            OnnxTensor.createTensor(environment, FloatBuffer.wrap(input), longArrayOf(pieces.toLong(), PIECE.toLong(), BANDS.toLong(), 1)).use { tensor -> model.run(mapOf("input_1" to tensor)).use { SoundPrint.of(read(it), common) } }
        }
        // The native half couldn't be loaded.
    } catch (_: LinkageError) { throw CommandError("Recognising a phrase doesn’t work on this phone.") }

    private fun read(result: OrtSession.Result) = (result[0] as OnnxTensor).floatBuffer.let { FloatArray(it.remaining()).also(it::get) }

    private companion object { const val BANDS = 32; const val PIECE = 76 }
}

/** The recorded phrase, sealed like a password: it is the sound of the user's voice, as numbers. */
class WakeStore(private val secrets: Secrets) {
    var profile: WakeProfile? = secrets.read(NAME).takeIf(String::isNotEmpty)?.let { runCatching { Json.decodeFromString<WakeProfile>(it) }.getOrNull() }
        private set

    /** Reads it back, so a phrase that couldn't be kept is noticed now and not when it doesn't work. */
    fun keep(new: WakeProfile) {
        secrets.write(NAME, Json.encodeToString(new))
        if (secrets.read(NAME).isEmpty()) throw CommandError("The phrase couldn’t be saved. Is the phone’s storage full?")
        profile = new
    }

    private companion object { const val NAME = "wake-phrase" }
}

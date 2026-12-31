package app.spaceleap.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.spaceleap.core.SpokenNumbers
import app.spaceleap.providers.Http
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

/** The files of the natural voices. They come from their maker's page, and each is checked before it is used. */
class VoicePack(context: Context, private val scope: CoroutineScope, private val fetched: () -> Unit) {
    sealed interface State { data object Missing : State; data class Loading(val share: Float) : State; data object Ready : State; data class Failed(val reason: String) : State }
    private class Part(val path: String, val bytes: Long, val sha256: String? = null)

    val folder = File(context.noBackupFilesDir, "voices")
    private val mark = File(folder, REVISION)
    var state by mutableStateOf(if (mark.exists()) State.Ready else State.Missing); private set
    private var work: Job? = null

    fun download() {
        if (state is State.Loading || state == State.Ready) return
        state = State.Loading(0f)
        work = scope.launch {
            state = try { withContext(Dispatchers.IO) { fetch() }; fetched(); State.Ready }
            catch (error: CancellationException) { throw error }
            catch (error: IOException) { State.Failed(error.message?.takeIf { it.startsWith("The ") } ?: "The download stopped. Try again to go on from here.") }
        }
    }

    /** What has arrived so far is kept for the next try. */
    fun pause() { work?.cancel(); state = State.Missing }

    fun remove() {
        work?.cancel()
        state = State.Missing
        scope.launch(Dispatchers.IO) { folder.deleteRecursively() }
    }

    private suspend fun fetch() {
        val free = folder.apply { mkdirs() }.usableSpace
        val missing = parts.sumOf { part -> part.bytes - File(folder, part.path).length() }
        if (missing > free) throw IOException("The phone needs ${(missing - free) / 1_000_000} MB more free space.")
        // Hugging Face passes large files on to another server. Nothing secret goes along.
        val client = Http.client.newBuilder().followRedirects(true).build()
        for (part in parts) {
            val file = File(folder, part.path).apply { parentFile?.mkdirs() }
            val have = file.length()
            if (have < part.bytes) client.newCall(Request.Builder().url("$SOURCE/${part.path}").apply { if (have > 0) header("Range", "bytes=$have-") }.build()).execute().use { response ->
                if (!response.isSuccessful) throw IOException()
                RandomAccessFile(file, "rw").use { out ->
                    // A server that sends everything again starts from the beginning.
                    if (response.code == 206) out.seek(have) else out.setLength(0)
                    val buffer = ByteArray(1 shl 17)
                    val input = response.body.byteStream()
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer).takeIf { it >= 0 } ?: break
                        out.write(buffer, 0, count)
                        state = State.Loading(parts.sumOf { File(folder, it.path).length() } / total.toFloat())
                    }
                }
            }
            if (file.length() != part.bytes || (part.sha256 != null && hash(file) != part.sha256)) { file.delete(); throw IOException("The download was damaged. Try again.") }
        }
        mark.createNewFile()
    }

    private fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input -> val buffer = ByteArray(1 shl 17); while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) } }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** Pinned, so nobody can change what is run here later. */
        private const val REVISION = "3cadd1ee6394adea1bd021217a0e650ede09a323"
        private const val SOURCE = "https://huggingface.co/Supertone/supertonic-3/resolve/$REVISION"
        val voices = listOf("F1", "F2", "F3", "F4", "F5", "M1", "M2", "M3", "M4", "M5")
        private val parts = listOf(
            Part("onnx/duration_predictor.onnx", 3700147, "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db"),
            Part("onnx/text_encoder.onnx", 36416150, "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff"),
            Part("onnx/vector_estimator.onnx", 256534781, "883ac868ea0275ef0e991524dc64f16b3c0376efd7c320af6b53f5b780d7c61c"),
            Part("onnx/vocoder.onnx", 101424195, "085de76dd8e8d5836d6ca66826601f615939218f90e519f70ee8a36ed2a4c4ba"),
            Part("onnx/tts.json", 8253), Part("onnx/unicode_indexer.json", 277676),
        ) + voices.zip(listOf(292046L, 292423, 290794, 291808, 291479, 291748, 292055, 290198, 291522, 291469)) { voice, bytes -> Part("voice_styles/$voice.json", bytes) }
        private val total = parts.sumOf(Part::bytes)
        val megabytes get() = total / 1_000_000
    }
}

/** Speaks with a voice from the pack. If anything goes wrong, the phone's own voice takes over. */
class NaturalVoice(private val scope: CoroutineScope, private val pack: VoicePack, private val fallback: VoiceEngine, private val chosen: () -> String) : VoiceEngine {
    private val thread = Dispatchers.Default.limitedParallelism(1)
    private var model: Supertonic? = null
    private var work: Job? = null
    private var rest: Job? = null
    private var output: Output? = null

    fun canSpeak(language: String) = pack.state == VoicePack.State.Ready && chosen() in VoicePack.voices && language in Supertonic.languages

    /** Loads the voice, which takes a moment, so the first reply doesn't have to wait. */
    fun prepare() {
        if (!canSpeak("en")) return
        scope.launch(thread) { runCatching { ready() } }
        restLater()
    }

    /** When the native half can't be loaded, that is a failure like any other, and the phone's own voice speaks. */
    private fun ready() = model ?: try { Supertonic(pack.folder).also { model = it } } catch (error: LinkageError) { throw IOException(error) }

    /** The voice takes several hundred megabytes, so it is given back after a while of silence. */
    private fun restLater() {
        rest?.cancel()
        rest = scope.launch { delay(90_000); withContext(thread) { model?.close(); model = null } }
    }

    override fun say(text: String, language: Locale, speed: Float, finished: () -> Unit) {
        stop()
        rest?.cancel()
        val voice = chosen()
        val out = Output().also { output = it }
        work = scope.launch {
            try {
                // The next piece is made while the last one is being heard.
                coroutineScope {
                    val made = Channel<FloatArray>(2)
                    launch(thread) {
                        val model = ready()
                        out.rate = model.rate
                        for (piece in Supertonic.pieces(SpokenNumbers.written(text, language.language))) made.send(model.speak(piece, language.language, voice, speed) { isActive } ?: break)
                        made.close()
                    }
                    withContext(Dispatchers.IO) { for (samples in made) out.play(samples); out.drain() }
                }
                finished()
            } catch (error: CancellationException) { throw error
            } catch (_: Exception) {
                // Half a reply is not said twice.
                if (out.hasSpoken) finished() else fallback.say(text, language, speed, finished)
            } finally { out.release(); restLater() }
        }
    }

    override fun stop() {
        work?.cancel()
        output?.silence()
        fallback.stop()
    }

    override fun soften(isOn: Boolean) { output?.volume = if (isOn) 0.3f else 1f }

    /** The loudspeaker, for one reply. */
    private class Output {
        var rate = 44_100
        var hasSpoken = false
            private set
        var volume = 1f
            set(value) { field = value; runCatching { track?.setVolume(value) } }
        @Volatile private var track: AudioTrack? = null
        private var written = 0

        private fun open() = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(rate * 2).build().apply { setVolume(volume); play() }

        suspend fun play(samples: FloatArray) {
            val out = track ?: open().also { track = it }
            hasSpoken = true
            // A short breath between two pieces.
            for (part in listOf(samples, FloatArray(rate / 8))) {
                var at = 0
                // In small parts, so stopping is heard at once.
                while (at < part.size) {
                    currentCoroutineContext().ensureActive()
                    val count = out.write(part, at, minOf(rate / 10, part.size - at), AudioTrack.WRITE_BLOCKING)
                    if (count <= 0) throw IOException()
                    at += count
                }
                written += part.size
            }
        }

        /** Waits until the last sound has been heard. */
        suspend fun drain() {
            val out = track ?: return
            var last = -1
            while (out.playbackHeadPosition.let { it < written && it != last.also { _ -> last = it } }) delay(120)
        }

        /** At once, before the last buffer has run out. */
        fun silence() { runCatching { track?.pause(); track?.flush() } }
        fun release() { runCatching { track?.release() }; track = null }
    }
}


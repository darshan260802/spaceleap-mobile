package app.spaceleap.providers

import app.spaceleap.core.ModelClient
import app.spaceleap.core.ModelRequest
import app.spaceleap.core.ProviderConfig
import app.spaceleap.core.ProviderError
import app.spaceleap.core.ProviderKind
import app.spaceleap.core.Rect
import app.spaceleap.core.ReplyReader
import app.spaceleap.core.RequestBuilder
import app.spaceleap.core.ScreenImage
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

object Http {
    /**
     * One client, so later turns reuse the open connection. A redirect could send the key somewhere the user did not choose. A model may think for
     * as long as it needs: the user sets a limit if they want one.
     */
    val client: OkHttpClient = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.MINUTES).build()
}

/** Streams replies. The connection closes as soon as the flow is no longer collected. */
class HttpModelClient(private val config: ProviderConfig, private val secret: suspend () -> String) : ModelClient {
    /** Opens the connection before the first request needs it. Sends no key and no content. */
    fun warmUp() {
        val base = if (config.kind == ProviderKind.CHATGPT) config.kind.defaultBase else config.baseUrl
        val address = runCatching { RequestBuilder.url(base, "") }.getOrNull() ?: return
        Http.client.newCall(Request.Builder().url(address).head().build()).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = Unit
            override fun onResponse(call: Call, response: Response) = response.close()
        })
    }

    override fun stream(request: ModelRequest): Flow<String> = channelFlow {
        val http = RequestBuilder.build(request, config, secret())
        val call = Http.client.newCall(Request.Builder().url(http.url).apply { http.headers.forEach { (name, value) -> header(name, value) } }
            .post(http.body.toRequestBody("application/json".toMediaType())).build())
        var problem: ProviderError? = null
        // Reading blocks its thread, so stopping has to close the connection from outside.
        val reading = launch(Dispatchers.IO) {
            try { read(call) { send(it) } } catch (error: ProviderError) { problem = error } catch (_: IOException) {
                ensureActive()
                problem = ProviderError("Couldn’t reach the model. Check your connection.", isRetryable = true)
            }
        }
        try { reading.join() } finally { call.cancel() }
        // Behind the text, so whatever arrived before the problem is still used.
        problem?.let { close(it) }
    }

    private suspend fun read(call: Call, send: suspend (String) -> Unit) = call.execute().use { response ->
        if (!response.isSuccessful) throw ProviderError.from(response.code, response.body.string().take(65_536))
        val reader = ReplyReader(config.kind)
        val source = response.body.source()
        while (true) {
            val text = reader.line(source.readUtf8Line() ?: break)
            if (text.isNotEmpty()) send(text)
        }
        reader.finish().takeIf(String::isNotEmpty)?.let { send(it) }
    }
}

class ConnectionReport(val config: ProviderConfig, val milliseconds: Long, val seesImages: Boolean)

/** Checks that a model answers and can see, trying the other API when the first one isn't supported. */
object ConnectionTester {
    suspend fun find(config: ProviderConfig, green: ByteArray, secret: suspend () -> String): ConnectionReport = try { run(config, green, secret) } catch (first: ProviderError) {
        val other = config.alternative?.takeIf { first.mayWorkElsewhere } ?: throw first
        try { run(other, green, secret) } catch (second: ProviderError) { throw if (second.mayWorkElsewhere) first else second }
    }

    private suspend fun run(config: ProviderConfig, green: ByteArray, secret: suspend () -> String): ConnectionReport {
        val start = System.nanoTime()
        val question = ModelRequest("Answer with one lowercase word and nothing else.", "What colour fills this image?", listOf(ScreenImage(green, 128, 128, Rect.ZERO)))
        val reply = StringBuilder()
        try { HttpModelClient(config, secret).stream(question).collect(reply::append) } catch (error: ProviderError) {
            // Nothing is acted on here, so a one-word reply without a formal end is fine.
            if (error.code != ReplyReader.UNANNOUNCED_END) throw error
        }
        return ConnectionReport(config, (System.nanoTime() - start) / 1_000_000, "green" in reply.toString().lowercase())
    }
}

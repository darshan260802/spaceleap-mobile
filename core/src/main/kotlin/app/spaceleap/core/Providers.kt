package app.spaceleap.core

import java.net.URI
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

enum class ProviderKind(val path: String) {
    RESPONSES("/responses"), CHAT_COMPLETIONS("/chat/completions"), ANTHROPIC("/messages"), CHATGPT("/responses");

    val defaultBase get() = if (this == ANTHROPIC) "https://api.anthropic.com/v1" else "https://api.openai.com/v1"
}

/** `OFF` is what ChatGPT calls Instant. */
enum class Thinking(val effort: String?) { AUTOMATIC(null), OFF("none"), LOW("low"), MEDIUM("medium"), HIGH("high") }

@Serializable
data class ProviderConfig(
    val kind: ProviderKind,
    val baseUrl: String = kind.defaultBase,
    val model: String = "",
    val thinking: Thinking = Thinking.AUTOMATIC,
    /** OpenAI's quicker service, for more usage. */
    val isFast: Boolean = false,
) {
    /** Only OpenAI's own service is known to have it. Others may refuse the whole request. */
    val offersFast get() = kind == ProviderKind.CHATGPT || (kind != ProviderKind.ANTHROPIC && hostOf(baseUrl) == "api.openai.com")

    /** "OpenAI compatible" covers two APIs, and many models support only one of them. */
    val alternative get() = when (kind) {
        ProviderKind.RESPONSES -> copy(kind = ProviderKind.CHAT_COMPLETIONS)
        ProviderKind.CHAT_COMPLETIONS -> copy(kind = ProviderKind.RESPONSES)
        else -> null
    }
}

class ProviderError(override val message: String, val status: Int? = null, val code: String? = null, val isRetryable: Boolean = false) : Exception(message) {
    /** Whether another API could still work. A rejected key or a reached limit would fail everywhere. */
    val mayWorkElsewhere get() = status in setOf(400, 404, 405, 422, 501)

    companion object {
        /** Reads the error shapes used by OpenAI, Anthropic and most compatible servers. */
        fun from(status: Int, body: String): ProviderError {
            val json = parse(body)
            val error = json?.get("error") as? JsonObject
            val message = error.text("message") ?: json.text("error") ?: json.text("detail") ?: json.text("message")
            val fallback = when (status) {
                401 -> "The API key or sign-in was not accepted."
                403 -> "This account can’t use that model."
                404 -> "Model or address not found. Check the address and model name."
                429 -> "The provider’s usage limit was reached."
                else -> "The provider returned an error ($status)."
            }
            return ProviderError(message ?: fallback, status, error.text("code") ?: error.text("type") ?: json.text("error"), status == 408 || status >= 500)
        }
    }
}

fun parse(text: String): JsonObject? = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
fun JsonObject?.text(key: String): String? = (this?.get(key) as? JsonPrimitive)?.contentOrNull
private fun JsonObject?.child(key: String) = this?.get(key) as? JsonObject
private fun JsonElement?.first() = (this as? JsonArray)?.firstOrNull() as? JsonObject

class HttpCall(val url: String, val headers: Map<String, String>, val body: String)

object RequestBuilder {
    fun url(base: String, path: String): String {
        val trimmed = base.trim().trimEnd('/')
        val address = if (trimmed.endsWith(path)) trimmed else trimmed + path
        val uri = runCatching { URI(address) }.getOrNull()
        val host = uri?.host ?: throw ProviderError("The address isn’t valid.")
        if (uri.scheme != "https" && !(uri.scheme == "http" && isLocal(host))) throw ProviderError("Use an https address. Plain http is allowed only for a model on your own network.")
        return address
    }

    private fun isLocal(host: String): Boolean {
        if (host == "localhost" || host.endsWith(".local")) return true
        val parts = host.split(".").map { it.toIntOrNull()?.takeIf { part -> part in 0..255 } ?: return false }
        return parts.size == 4 && (parts[0] == 127 || parts[0] == 10 || (parts[0] == 192 && parts[1] == 168) || (parts[0] == 172 && parts[1] in 16..31))
    }

    fun build(request: ModelRequest, config: ProviderConfig, secret: String): HttpCall {
        if (config.model.isBlank()) throw ProviderError("Choose a model in Settings.")
        val base = if (config.kind == ProviderKind.CHATGPT) config.kind.defaultBase else config.baseUrl
        val headers = buildMap {
            put("Accept", "text/event-stream")
            if (config.kind == ProviderKind.ANTHROPIC) put("anthropic-version", "2023-06-01")
            if (secret.isNotEmpty()) if (config.kind == ProviderKind.ANTHROPIC) put("x-api-key", secret) else put("Authorization", "Bearer $secret")
        }
        return HttpCall(url(base, config.kind.path), headers, body(request, config).toString())
    }

    private fun body(request: ModelRequest, config: ProviderConfig) = buildJsonObject {
        val images = request.images.map { Base64.getEncoder().encodeToString(it.jpeg) }
        val effort = config.thinking.effort
        put("model", config.model.trim())
        put("stream", true)
        if (config.isFast && config.offersFast) put("service_tier", "priority")
        when (config.kind) {
            ProviderKind.RESPONSES, ProviderKind.CHATGPT -> {
                put("instructions", request.instructions)
                put("store", false)
                putJsonArray("input") {
                    addJsonObject {
                        put("role", "user")
                        putJsonArray("content") {
                            addJsonObject { put("type", "input_text"); put("text", request.text) }
                            images.forEach { addJsonObject { put("type", "input_image"); put("image_url", "data:image/jpeg;base64,$it"); put("detail", "high") } }
                        }
                    }
                }
                if (effort != null) putJsonObject("reasoning") { put("effort", effort) }
            }
            ProviderKind.CHAT_COMPLETIONS -> {
                putJsonArray("messages") {
                    addJsonObject { put("role", "system"); put("content", request.instructions) }
                    addJsonObject {
                        put("role", "user")
                        putJsonArray("content") {
                            addJsonObject { put("type", "text"); put("text", request.text) }
                            images.forEach { image ->
                                addJsonObject {
                                    put("type", "image_url")
                                    putJsonObject("image_url") {
                                        put("url", "data:image/jpeg;base64,$image")
                                        // Compatible servers may refuse the whole request over a field they don't know.
                                        if (hostOf(config.baseUrl) == "api.openai.com") put("detail", "high")
                                    }
                                }
                            }
                        }
                    }
                }
                if (effort != null) put("reasoning_effort", effort)
            }
            ProviderKind.ANTHROPIC -> anthropic(request, images, config.thinking)
        }
    }

    private fun JsonObjectBuilder.anthropic(request: ModelRequest, images: List<String>, thinking: Thinking) {
        put("max_tokens", 16000)
        putJsonArray("system") {
            addJsonObject { put("type", "text"); put("text", request.instructions); putJsonObject("cache_control") { put("type", "ephemeral") } }
        }
        putJsonArray("messages") {
            addJsonObject {
                put("role", "user")
                putJsonArray("content") {
                    images.forEach { addJsonObject { put("type", "image"); putJsonObject("source") { put("type", "base64"); put("media_type", "image/jpeg"); put("data", it) } } }
                    addJsonObject { put("type", "text"); put("text", request.text) }
                }
            }
        }
        when (thinking) {
            Thinking.AUTOMATIC -> Unit
            Thinking.OFF -> putJsonObject("thinking") { put("type", "disabled") }
            else -> putJsonObject("output_config") { put("effort", thinking.effort) }
        }
    }
}

/** Reads a streamed reply line by line and decides whether it ended properly. */
class ReplyReader(private val kind: ProviderKind) {
    /** The start of the reply, for servers that don't stream and for explaining what went wrong. */
    private val opening = StringBuilder()
    private var hasText = false
    private var isComplete = false
    private var lastLine = ""

    fun line(raw: String): String {
        if (!hasText && opening.length < 1_000_000) opening.append(raw)
        val payload = raw.trim().takeIf { it.startsWith("data:") }?.drop(5)?.trim() ?: return ""
        val text = read(payload)
        if (text.isNotEmpty()) {
            hasText = true
            lastLine = (lastLine + text).substringAfterLast('\n')
        }
        return text
    }

    /** Call when the connection has closed without an error. Throws if the reply can't be trusted to be whole. */
    fun finish(): String {
        if (isComplete) return ""
        if (hasText) {
            // Compatible servers don't all announce the end, and a dropped connection looks just the same. The last line is trusted only
            // if it can't be the start of a longer one: "tap e1" may have been "tap e12".
            val end = lastLine.trim()
            if (kind == ProviderKind.CHAT_COMPLETIONS && (end.isEmpty() || end.endsWith('"') || end.startsWith("```"))) return ""
            throw ProviderError("The model’s reply ended early.", code = UNANNOUNCED_END, isRetryable = true)
        }
        // The server may have ignored the request to stream and sent one ordinary reply.
        val json = parse(opening.toString())
        if (json != null && ("error" in json || json.text("message") != null)) throw ProviderError.from(200, opening.toString())
        val choice = json?.get("choices").first()
        val text = content(choice.child("message"))
        if (text.isNotEmpty()) { if (choice.text("finish_reason") == "length") throw cutShort(); return text }
        val start = PromptBuilder.clean(opening.take(200).toString(), 200)
        throw ProviderError(if (start.isEmpty()) "The provider sent an empty reply." else "The provider sent a reply that couldn’t be read: $start")
    }

    private fun read(payload: String): String {
        if (payload == "[DONE]") { isComplete = true; return "" }
        val json = parse(payload) ?: return ""
        val type = json.text("type")
        if (type == "error" || (type == null && json["error"] is JsonObject)) throw failure(json.child("error") ?: json)
        if (type == null) json.text("error")?.let { throw ProviderError(it) }
        return when (kind) {
            ProviderKind.RESPONSES, ProviderKind.CHATGPT -> when (type) {
                "response.output_text.delta" -> json.text("delta").orEmpty()
                "response.completed" -> { isComplete = true; "" }
                "response.incomplete" -> throw cutShort()
                "response.failed" -> throw failure(json.child("response").child("error"))
                else -> ""
            }
            ProviderKind.CHAT_COMPLETIONS -> {
                val choice = json["choices"].first()
                when (choice.text("finish_reason")) {
                    null, "" -> Unit
                    "length" -> throw cutShort()
                    "content_filter" -> throw ProviderError("The model declined this request.")
                    else -> isComplete = true
                }
                content(choice.child("delta"))
            }
            ProviderKind.ANTHROPIC -> when (type) {
                "content_block_delta" -> json.child("delta").text("text").orEmpty()
                "message_delta" -> when (json.child("delta").text("stop_reason")) {
                    "max_tokens" -> throw cutShort()
                    "refusal" -> throw ProviderError("The model declined this request.")
                    else -> ""
                }
                "message_stop" -> { isComplete = true; "" }
                else -> ""
            }
        }
    }

    /** The content of a message, given either as text or as a list of parts. */
    private fun content(message: JsonObject?) = message.text("content")
        ?: (message?.get("content") as? JsonArray)?.joinToString("") { (it as? JsonObject).text("text").orEmpty() }.orEmpty()

    private fun cutShort() = ProviderError("The model’s reply was cut short.", isRetryable = true)

    private fun failure(error: JsonObject?): ProviderError {
        val code = error.text("code") ?: error.text("type")
        return ProviderError(error.text("message") ?: "The model stopped with an error.", code = code, isRetryable = code in setOf("overloaded_error", "api_error", "server_error"))
    }

    companion object { const val UNANNOUNCED_END = "unannounced_end" }
}

package app.spaceleap.providers

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.core.content.edit
import androidx.core.net.toUri
import app.spaceleap.core.Brand
import app.spaceleap.core.ProviderError
import app.spaceleap.core.parse
import app.spaceleap.core.text
import java.io.IOException
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.Request

class PlanModel(val id: String, val name: String)

/** OpenAI's sign-in for open-source apps, which lets people use their ChatGPT plan. The same flow as the Mac app. */
class ChatGptAuth(private val context: Context, private val secrets: Secrets) {
    @Serializable
    private data class Record(val clientId: String, val subject: String, val email: String, val idToken: String?, val accessToken: String, val refreshToken: String?, val expires: Long)

    private var record: Record? = secrets.read(ACCOUNT).takeIf(String::isNotEmpty)?.let { runCatching { Json.decodeFromString<Record>(it) }.getOrNull() }
    private val refreshing = Mutex()

    /** The signed-in email, or null when signed out. */
    val email get() = record?.takeIf { it.refreshToken != null }?.email

    suspend fun signIn(): String = withContext(Dispatchers.IO) {
        val known = record
        val state = random(); val nonce = random(); val verifier = random(48)
        LoopbackServer().use { server ->
            val redirect = "http://127.0.0.1:${server.port}/auth/callback"
            val page = "$ISSUER/api/accounts/authorize".toUri().buildUpon().apply {
                mapOf(
                    "client_id" to (known?.clientId ?: NEW_CLIENT), "ext_agent_host_id" to hostId(), "response_type" to "code", "redirect_uri" to redirect, "scope" to SCOPES,
                    "resource" to RESOURCE, "state" to state, "nonce" to nonce, "code_challenge_method" to "S256",
                    "code_challenge" to encode(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())),
                ).forEach(::appendQueryParameter)
                if (known == null) appendQueryParameter("agent_name_hint", Brand.NAME) else appendQueryParameter("login_hint", known.email)
            }.build()
            context.startActivity(Intent(Intent.ACTION_VIEW, page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

            val reply = server.callback()
            if (reply["state"] != state) throw ProviderError("The sign-in reply didn’t match this request. Please try again.")
            reply["error"]?.let { throw ProviderError(if (it == "access_denied") "Sign-in was cancelled." else reply["error_description"] ?: "Sign-in failed.") }
            val client = known?.clientId ?: reply["client_id"]
            val code = reply["code"]
            if (code == null || client == null || client == NEW_CLIENT || (reply["client_id"] ?: client) != client) throw ProviderError("Sign-in didn’t finish. Please try again.")

            val tokens = exchange("grant_type" to "authorization_code", "client_id" to client, "code" to code, "code_verifier" to verifier, "redirect_uri" to redirect, "resource" to RESOURCE)
            val identity = tokens.text("id_token") ?: throw ProviderError("Sign-in didn’t return an identity.")
            val claims = verify(identity, client, nonce)
            val subject = claims.text("sub")!!
            if (known != null && known.subject != subject) throw ProviderError("That is a different ChatGPT account. Sign out first to use it.")
            if (PLAN_SCOPE !in (tokens.text("scope") ?: reply["scope"].orEmpty()).split(" ")) throw ProviderError("ChatGPT plan use wasn’t allowed for ${Brand.NAME}, so there is nothing to connect.")
            save(Record(client, subject, claims.text("email") ?: "ChatGPT account", identity, tokens.text("access_token").orEmpty(), tokens.text("refresh_token"), expiry(tokens)))
            record!!.email
        }
    }

    suspend fun signOut() = withContext(Dispatchers.IO) {
        val current = record ?: return@withContext
        record = null
        secrets.write(ACCOUNT, "")
        // Told to OpenAI as well when it can be reached. The phone has forgotten it either way.
        runCatching {
            val revoke = get("$ISSUER/.well-known/openid-configuration").text("revocation_endpoint")!!
            val form = FormBody.Builder().add("token", current.refreshToken!!).add("token_type_hint", "refresh_token").add("client_id", current.clientId).build()
            Http.client.newCall(Request.Builder().url(revoke).post(form).build()).execute().close()
        }
        Unit
    }

    /** Refresh tokens are replaced each time, so two refreshes at once would undo each other. */
    suspend fun accessToken(): String = refreshing.withLock {
        withContext(Dispatchers.IO) {
            val current = record
            val refresh = current?.refreshToken ?: throw ProviderError("Sign in with ChatGPT in Settings.", 401)
            if (current.expires > System.currentTimeMillis() + 120_000) return@withContext current.accessToken
            try {
                val tokens = exchange("grant_type" to "refresh_token", "client_id" to current.clientId, "refresh_token" to refresh, "resource" to RESOURCE)
                save(current.copy(accessToken = tokens.text("access_token").orEmpty(), refreshToken = tokens.text("refresh_token") ?: refresh, idToken = tokens.text("id_token") ?: current.idToken, expires = expiry(tokens)))
                record!!.accessToken
            } catch (error: ProviderError) {
                if (error.code !in ENDED) throw error
                save(current.copy(accessToken = "", refreshToken = null))
                throw ProviderError("Your ChatGPT sign-in has ended. Sign in again in Settings.", 401)
            }
        }
    }

    suspend fun models(): List<PlanModel> {
        val token = accessToken()
        return withContext(Dispatchers.IO) {
            (get("$RESOURCE/models", token)["models"] as? JsonArray).orEmpty().mapNotNull { item ->
                val model = item as? JsonObject
                val id = model.text("slug")?.takeIf { model.text("visibility") == "list" } ?: return@mapNotNull null
                PlanModel(id, model.text("display_name") ?: id)
            }
        }
    }

    // Requests

    private fun exchange(vararg fields: Pair<String, String>): JsonObject {
        val form = FormBody.Builder().apply { fields.forEach { (name, value) -> add(name, value) } }.build()
        return send(Request.Builder().url("$ISSUER/api/accounts/oauth/token").post(form).build())
    }

    private fun get(url: String, token: String? = null) = send(Request.Builder().url(url).apply { if (token != null) header("Authorization", "Bearer $token") }.build())

    private fun send(request: Request): JsonObject = try {
        Http.client.newCall(request).execute().use { response ->
            val body = response.body.string()
            if (!response.isSuccessful) throw ProviderError.from(response.code, body)
            parse(body) ?: throw ProviderError("OpenAI’s reply couldn’t be read.")
        }
    } catch (error: IOException) { throw ProviderError("OpenAI couldn’t be reached. Check your connection.", isRetryable = true) }

    private fun expiry(tokens: JsonObject) = System.currentTimeMillis() + ((tokens["expires_in"] as? JsonPrimitive)?.longOrNull ?: 3600) * 1000

    private fun save(new: Record) {
        record = new
        secrets.write(ACCOUNT, Json.encodeToString(new))
    }

    // Identity

    /** Checks the identity token against OpenAI's published keys. */
    private fun verify(token: String, audience: String, nonce: String): JsonObject {
        val invalid = ProviderError("The sign-in identity couldn’t be verified. Please try again.")
        val parts = token.split(".")
        if (parts.size != 3) throw invalid
        val header = parse(String(decode(parts[0]))) ?: throw invalid
        val claims = parse(String(decode(parts[1]))) ?: throw invalid
        val settings = get("$ISSUER/.well-known/openid-configuration")
        val address = settings.text("jwks_uri")?.takeIf { it.startsWith("https://") } ?: throw invalid
        val key = (get(address)["keys"] as? JsonArray).orEmpty().firstOrNull { (it as? JsonObject).text("kid") == header.text("kid") } as? JsonObject ?: throw invalid
        fun number(name: String) = BigInteger(1, decode(key.text(name) ?: throw invalid))
        val isSigned = header.text("alg") == "RS256" && Signature.getInstance("SHA256withRSA").run {
            initVerify(KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(number("n"), number("e"))))
            update("${parts[0]}.${parts[1]}".toByteArray())
            verify(decode(parts[2]))
        }
        val audiences = (claims["aud"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: listOfNotNull(claims.text("aud"))
        val expires = (claims["exp"] as? JsonPrimitive)?.longOrNull ?: 0
        if (!isSigned || claims.text("iss")?.trimEnd('/') != ISSUER || audience !in audiences || claims.text("nonce") != nonce
            || expires < System.currentTimeMillis() / 1000 - 60 || claims.text("sub").isNullOrEmpty()) throw invalid
        return claims
    }

    /** Identifies this copy of Spaceleap. It is not a secret and carries no personal data. */
    private fun hostId(): String {
        val saved = context.getSharedPreferences("chatgpt", Context.MODE_PRIVATE)
        return saved.getString("host", null) ?: "urn:uuid:${UUID.randomUUID()}".also { saved.edit { putString("host", it) } }
    }

    private fun random(count: Int = 32) = encode(ByteArray(count).also(SecureRandom()::nextBytes))
    private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    private fun decode(text: String) = Base64.decode(text, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    private companion object {
        const val ACCOUNT = "chatgpt-plan"
        const val NEW_CLIENT = "dynamic_agent_client"
        const val ISSUER = "https://auth.openai.com"
        const val RESOURCE = "https://api.openai.com/v1"
        const val PLAN_SCOPE = "chatgpt.tokens.use.direct"
        const val SCOPES = "openid profile email offline_access resource.invoke $PLAN_SCOPE"
        val ENDED = setOf("invalid_grant", "invalid_refresh_token", "token_expired", "refresh_token_expired", "refresh_token_invalidated", "refresh_token_reused")
    }
}

/** Receives one sign-in callback on this phone only, then closes. */
private class LoopbackServer : AutoCloseable {
    private val socket = listOf(1455, 1457, 14550, 54321).firstNotNullOfOrNull { port -> runCatching { ServerSocket(port, 4, InetAddress.getByName("127.0.0.1")) }.getOrNull() }
        ?: throw ProviderError("Sign-in needs a free local port. Close other sign-in pages and try again.")
    val port get() = socket.localPort

    suspend fun callback(): Map<String, String> {
        val deadline = System.currentTimeMillis() + 170_000
        socket.soTimeout = 500
        while (System.currentTimeMillis() < deadline) {
            kotlin.coroutines.coroutineContext.ensureActive()
            val connection = try { socket.accept() } catch (_: SocketTimeoutException) { continue }
            connection.use {
                it.soTimeout = 3000
                val line = runCatching { it.getInputStream().bufferedReader().readLine() }.getOrNull()?.split(" ") ?: return@use
                val address = line.getOrNull(1)?.takeIf { line[0] == "GET" }?.let { path -> Uri.parse("http://127.0.0.1$path") }
                val isCallback = address?.path == "/auth/callback"
                val body = if (isCallback) PAGE else ""
                it.getOutputStream().write(("HTTP/1.1 ${if (isCallback) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.toByteArray().size}\r\n" +
                    "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n$body").toByteArray())
                if (isCallback) return address.queryParameterNames.associateWith { name -> address.getQueryParameter(name).orEmpty() }
            }
        }
        throw ProviderError("Sign-in timed out. Please try again.")
    }

    override fun close() = socket.close()

    private companion object {
        val PAGE = """
            <!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>${Brand.NAME}</title>
            <style>:root{color-scheme:light dark}body{font:17px/1.5 system-ui;display:grid;place-content:center;gap:20px;text-align:center;height:90vh;margin:0}
            a{background:CanvasText;color:Canvas;padding:14px 28px;border-radius:99px;text-decoration:none;font-weight:600}</style>
            <div>You’re signed in.</div><a href="spaceleap://signed-in">Return to ${Brand.NAME}</a>
        """.trimIndent()
    }
}

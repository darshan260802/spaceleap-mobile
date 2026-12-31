package app.spaceleap

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.spaceleap.core.Addressed
import app.spaceleap.core.Consent
import app.spaceleap.core.ModelRequest
import app.spaceleap.core.ProviderError
import app.spaceleap.providers.ChatGptAuth
import app.spaceleap.providers.ConnectionTester
import app.spaceleap.providers.HttpModelClient
import app.spaceleap.providers.PlanModel
import app.spaceleap.providers.Secrets
import app.spaceleap.providers.SignInService
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

sealed interface TestState {
    data object None : TestState
    data object Running : TestState
    data class Passed(val milliseconds: Long, val seesImages: Boolean) : TestState
    data class Failed(val reason: String) : TestState
}

/** The AI model the user connected: signing in, choosing one and testing it. */
class ModelAccess(private val app: Application, private val scope: CoroutineScope, private val settings: SettingsStore, private val secrets: Secrets) {
    private val auth = ChatGptAuth(app, secrets)
    var planEmail by mutableStateOf(auth.email); private set
    var planModels by mutableStateOf<List<PlanModel>>(emptyList()); private set
    var planProblem by mutableStateOf<String?>(null); private set
    var isSigningIn by mutableStateOf(false); private set
    var testState by mutableStateOf<TestState>(TestState.None); private set

    val hasModel get() = settings.now.provider.model.isNotBlank() && (settings.now.connection != Connection.CHATGPT || planEmail != null)

    fun client() = HttpModelClient(settings.now.provider) { secret() }
    private suspend fun secret() = if (settings.now.connection == Connection.CHATGPT) auth.accessToken() else secrets.read(settings.now.connection.secret)

    fun changed() { testState = TestState.None }
    fun key() = if (settings.now.connection == Connection.CHATGPT) "" else secrets.read(settings.now.connection.secret)
    fun saveKey(value: String) { if (settings.now.connection != Connection.CHATGPT) secrets.write(settings.now.connection.secret, value.trim()); changed() }

    fun signIn() {
        if (isSigningIn) return
        isSigningIn = true
        planProblem = null
        val waiting = Intent(app, SignInService::class.java)
        app.startForegroundService(waiting)
        scope.launch {
            try { planEmail = auth.signIn(); loadModels() } catch (error: ProviderError) { planProblem = error.message } finally { isSigningIn = false; app.stopService(waiting) }
        }
    }

    fun signOut() { scope.launch { auth.signOut(); planEmail = null; planModels = emptyList() } }

    suspend fun loadModels() {
        if (planEmail == null) return
        try {
            planModels = auth.models()
            planProblem = null
            if (settings.now.chatGpt.model.isEmpty()) planModels.firstOrNull()?.let { first -> settings.update { it.copy(chatGpt = it.chatGpt.copy(model = first.id)) } }
        } catch (error: ProviderError) { planProblem = error.message; planEmail = auth.email }
    }

    fun test() {
        val config = settings.now.provider
        testState = TestState.Running
        scope.launch {
            testState = try {
                val report = ConnectionTester.find(config, green()) { secret() }
                if (settings.now.provider == config) settings.update { it.with(report.config) }
                TestState.Passed(report.milliseconds, report.seesImages)
            } catch (error: ProviderError) { TestState.Failed(error.message) }
        }
    }

    private fun green(): ByteArray = ByteArrayOutputStream().also { out ->
        Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(0, 166, 51)) }.compress(Bitmap.CompressFormat.JPEG, 80, out)
    }.toByteArray()

    // Small questions about what was heard. Null when there was no answer in time.

    /** How sure the model is that words were meant for Spaceleap, from 0 to 100. */
    suspend fun meantScore(words: String, task: String, recent: List<String>, app: String, aloud: String, name: String): Int? = ask(Addressed.question(words, task, recent, app, aloud, name))?.let(Addressed::score)

    /** What somebody meant who was asked about a step. */
    suspend fun consent(words: String, step: String, task: String): Consent? = ask(Consent.question(words, step, task))?.let(Consent::read)

    private suspend fun ask(question: ModelRequest): String? = withTimeoutOrNull(6000) {
        val reply = StringBuilder()
        try { client().stream(question).collect(reply::append) } catch (_: ProviderError) { return@withTimeoutOrNull null }
        reply.toString()
    }
}

package app.spaceleap

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import app.spaceleap.core.ProviderConfig
import app.spaceleap.core.ProviderKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class Connection(val title: String) {
    CHATGPT("ChatGPT plan"), OPENAI("OpenAI compatible"), ANTHROPIC("Anthropic");

    val secret get() = "api-key-$name"
}

@Serializable
data class Settings(
    val connection: Connection = Connection.CHATGPT,
    val chatGpt: ProviderConfig = ProviderConfig(ProviderKind.CHATGPT),
    val openAi: ProviderConfig = ProviderConfig(ProviderKind.RESPONSES),
    val anthropic: ProviderConfig = ProviderConfig(ProviderKind.ANTHROPIC),
    val customInstructions: String = "",
    /** A language tag such as "en-IN". Empty follows the phone. */
    val language: String = "",
    /** Speech stays on the phone when it can. */
    val prefersOnDevice: Boolean = true,
    /** Goes on listening while it works, so "Stop" and corrections are heard. */
    val keepsListening: Boolean = true,
    val speaksReplies: Boolean = false,
    /** Password managers and authenticators. */
    val blockedApps: Set<String> = setOf(
        "com.agilebits.onepassword", "com.onepassword.android", "com.x8bit.bitwarden", "com.lastpass.lpandroid", "com.dashlane", "com.samsung.android.samsungpass",
        "com.google.android.apps.authenticator2", "com.azure.authenticator", "com.authy.authy",
    ),
) {
    val provider get() = when (connection) { Connection.CHATGPT -> chatGpt; Connection.OPENAI -> openAi; Connection.ANTHROPIC -> anthropic }

    fun with(provider: ProviderConfig) = when (connection) {
        Connection.CHATGPT -> copy(chatGpt = provider)
        Connection.OPENAI -> copy(openAi = provider)
        Connection.ANTHROPIC -> copy(anthropic = provider)
    }
}

class SettingsStore(context: Context) {
    private val saved = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    var now by mutableStateOf(saved.getString(KEY, null)?.let { runCatching { json.decodeFromString<Settings>(it) }.getOrNull() } ?: Settings())
        private set

    fun update(change: (Settings) -> Settings) {
        now = change(now)
        saved.edit { putString(KEY, json.encodeToString(now)) }
    }

    private companion object { const val KEY = "settings" }
}

package app.spaceleap

import android.content.Context
import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import app.spaceleap.core.Addressed
import app.spaceleap.core.Patience
import app.spaceleap.core.ProviderConfig
import app.spaceleap.core.ProviderKind
import app.spaceleap.core.SetupProgress
import app.spaceleap.core.SpeakerCheck
import app.spaceleap.core.WakePhrase
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class Connection(val title: String) {
    CHATGPT("ChatGPT plan"), OPENAI("OpenAI compatible"), ANTHROPIC("Anthropic");

    val secret get() = "api-key-$name"
}

// `word` is what a setting is called in commands, so it can be changed by asking.

enum class Opening(val word: String, val title: String) {
    LISTENS("listen", "Listen right away"), WAITS("push-to-talk", "Wait until I hold the microphone"), TYPES("type", "Let me type")
}

/** Volume up is left out on purpose. On a phone too busy to answer in time a key can go on repeating, and that must never make it louder. */
enum class TalkKey(val word: String, val code: Int?) { OFF("off", null), VOLUME_DOWN("volume-down", KeyEvent.KEYCODE_VOLUME_DOWN) }

enum class PointerSpeed(val word: String, val title: String, val milliseconds: Long) { INSTANT("instant", "Instant", 0), FAST("fast", "Fast", 120), RELAXED("relaxed", "Relaxed", 400) }

@Serializable
data class Settings(
    val connection: Connection = Connection.CHATGPT,
    val chatGpt: ProviderConfig = ProviderConfig(ProviderKind.CHATGPT),
    val openAi: ProviderConfig = ProviderConfig(ProviderKind.RESPONSES),
    val anthropic: ProviderConfig = ProviderConfig(ProviderKind.ANTHROPIC),
    val customInstructions: String = "",

    val opening: Opening = Opening.LISTENS,
    /** Holding this key talks from any app. Off at first, because it changes what the key does. */
    val talkKey: TalkKey = TalkKey.OFF,
    /** How long to wait after the user goes quiet. */
    val pace: Patience = Patience.NATURAL,
    /** Ignore everybody but the user. Only works once their voice was learned. */
    val onlyMe: Boolean = false,
    val strictness: SpeakerCheck.Strictness = SpeakerCheck.Strictness.BALANCED,
    /** How sure it must be that words were meant for it and not for somebody in the room. */
    val care: Addressed.Care = Addressed.Care.BALANCED,
    /** A language tag such as "en-IN". Empty follows the phone. */
    val language: String = "",
    /** Speech stays on the phone when it can. */
    val prefersOnDevice: Boolean = true,
    /** Goes on listening while it works, so "Stop" and corrections are heard. */
    val keepsListening: Boolean = true,
    val speaksReplies: Boolean = false,
    /** Also when the user switched the microphone off. */
    val speaksWhenOff: Boolean = false,
    /** Listens while it reads aloud, so the user can cut in. */
    val hearsOverReplies: Boolean = true,
    /** Name of the natural voice, such as "F2". Empty for the phone's own. */
    val replyVoice: String = "",
    val replySpeed: Float = 1f,
    /** Off at first: any voice nearby could give it. */
    val approvesByVoice: Boolean = false,
    /** Listen for a phrase that opens Spaceleap. */
    val wakes: Boolean = false,
    val wakePhrase: String = "Hey buddy",
    /** How the recogniser wrote the phrase when it was recorded. Empty until then, and until then it can't be used. */
    val wakeHeard: List<String> = emptyList(),

    /** Get to know the user, and repeat what worked without waiting for the model. */
    val remembers: Boolean = true,
    val learnsTasks: Boolean = true,
    /** Minutes the model may think before its first word. 0 for as long as it needs. */
    val thinkingLimit: Int = 0,

    /** Never asks before sending, buying, deleting and the like. Only the user's own hand can change this, never a request. */
    val allowsEverything: Boolean = false,
    /** Two quick presses of Volume down stop a task. */
    val stopsWithKey: Boolean = false,
    /** Shows an orange pointer where it taps. */
    val showsPointer: Boolean = true,
    val pointerSpeed: PointerSpeed = PointerSpeed.FAST,
    /** Where the user put the pill: the middle of its first line, from 0 at the top of the screen to 1 at the bottom. Null for the usual place. */
    val barPlace: Float? = null,
    /** Password managers and authenticators. */
    val blockedApps: Set<String> = setOf(
        "com.agilebits.onepassword", "com.onepassword.android", "com.x8bit.bitwarden", "com.lastpass.lpandroid", "com.dashlane", "com.samsung.android.samsungpass",
        "com.google.android.apps.authenticator2", "com.azure.authenticator", "com.authy.authy",
    ),

    val checksUpdates: Boolean = true,
    val updatesCheckedAt: Long = 0,
    /** Versions up to 0.2.0 never wrote this, so after an update the setup is shown once. */
    val setup: SetupProgress = SetupProgress(),
) {
    val provider get() = when (connection) { Connection.CHATGPT -> chatGpt; Connection.OPENAI -> openAi; Connection.ANTHROPIC -> anthropic }

    fun with(provider: ProviderConfig) = when (connection) {
        Connection.CHATGPT -> copy(chatGpt = provider)
        Connection.OPENAI -> copy(openAi = provider)
        Connection.ANTHROPIC -> copy(anthropic = provider)
    }

    /** Every way the phrase may be written down. Empty while it isn't ready to be used. */
    val wakePhrases get() = if (wakes && wakeHeard.isNotEmpty() && WakePhrase.problem(wakePhrase) == null) wakeHeard + wakePhrase else emptyList()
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

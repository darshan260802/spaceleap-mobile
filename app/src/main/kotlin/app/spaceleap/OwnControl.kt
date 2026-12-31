package app.spaceleap

import app.spaceleap.control.ControlService
import app.spaceleap.core.Addressed
import app.spaceleap.core.Brand
import app.spaceleap.core.OwnAction
import app.spaceleap.core.OwnSettings
import app.spaceleap.core.OwnSettings.Setting
import app.spaceleap.core.Patience
import app.spaceleap.core.Thinking
import app.spaceleap.core.WakePhrase
import app.spaceleap.ui.MainActivity

// Lets requests such as "switch to push to talk" reach Spaceleap's own settings. The connection, its keys, the list of blocked apps and doing
// everything without asking are left out on purpose. Those are only for the user's own hands.

val languages = listOf("" to "Phone’s language", "en-IN" to "English (India)", "en-US" to "English (US)", "en-GB" to "English (UK)", "hi-IN" to "Hindi", "gu-IN" to "Gujarati")
private const val PHONE_LANGUAGE = "phone"

val Assistant.ownSettings: OwnSettings
    get() {
        val now = settings.now
        fun onOff(name: String, about: String, isOn: Boolean, guarded: Set<String> = emptySet()) = Setting(name, about, if (isOn) "on" else "off", listOf("on", "off"), guarded)
        // Can't be turned on before there is a voice to compare with. Turning it off lets others in, so that is asked first.
        val voice = if (guard.isTaught) listOf(onOff("only-my-voice", "Only listen to the user's voice", now.onlyMe, guarded = setOf("off"))) else emptyList()
        return OwnSettings(voice + listOf(
            Setting("opening", "What happens when it opens: listen is live voice, push-to-talk keeps the microphone off until the user holds it", now.opening.word, Opening.entries.map { it.word }),
            Setting("talk-key", "Key held to talk from any app", now.talkKey.word, TalkKey.entries.map { it.word }),
            Setting("pace", "How long it waits for the user to go on after a pause", now.pace.name.lowercase(), Patience.entries.map { it.name.lowercase() }),
            Setting("meant-for-me", "How sure it must be that words are for it and not for other people", now.care.name.lowercase(), Addressed.Care.entries.map { it.name.lowercase() }),
            Setting("language", "Language the user speaks", now.language.ifEmpty { PHONE_LANGUAGE }, languages.map { it.first.ifEmpty { PHONE_LANGUAGE } }),
            onOff("wake", "Open when the wake phrase “${now.wakePhrase}” is said", now.wakes),
            onOff("keep-listening", "Keep listening while it works", now.keepsListening),
            onOff("speak-replies", "Read replies aloud", now.speaksReplies),
            onOff("speak-when-mic-is-off", "Read replies aloud also when the user switched the microphone off", now.speaksWhenOff),
            onOff("approve-by-voice", "Approve steps by voice", now.approvesByVoice, guarded = setOf("on")),
            onOff("memory", "Get to know the user and remember how they want things done", now.remembers),
            onOff("shortcuts", "Repeat requests that worked without waiting for the AI model", now.learnsTasks),
            onOff("stop-key", "Pressing Volume down twice stops the task", now.stopsWithKey),
            onOff("pointer", "Show an orange pointer where it taps", now.showsPointer),
            Setting("pointer-speed", "Pointer speed", now.pointerSpeed.word, PointerSpeed.entries.map { it.word }),
            Setting("thinking", "How long the AI model thinks", now.provider.thinking.name.lowercase(), Thinking.entries.map { it.name.lowercase() }),
            onOff("check-updates", "Look for new versions", now.checksUpdates),
        ), listOf("Version ${updater.version}. Opens when Home is held. AI model: ${now.provider.model}. Speech is understood with the phone's own recogniser."))
    }

/** Does what was asked about Spaceleap itself. Returns what went wrong, or null. The value has been checked against the choices already. */
internal fun Assistant.perform(action: OwnAction): String? {
    when (action) {
        is OwnAction.OpenPage -> (ControlService.instance ?: return "the settings can't be opened now").let { it.startActivity(MainActivity.intent(it, action.page)) }
        OwnAction.Update -> { updater.check(byHand = true); return perform(OwnAction.OpenPage("general")) }
        is OwnAction.Change -> {
            val value = action.value
            val isOn = value == "on"
            if (action.name == "wake" && isOn) {
                if (settings.now.wakeHeard.isEmpty()) return "the wake phrase has to be recorded once first. Open your voice settings for the user"
                WakePhrase.problem(settings.now.wakePhrase)?.let { return it }
            }
            change { now ->
                when (action.name) {
                    "opening" -> now.copy(opening = Opening.entries.first { it.word == value })
                    "talk-key" -> now.copy(talkKey = TalkKey.entries.first { it.word == value })
                    "pace" -> now.copy(pace = Patience.valueOf(value.uppercase()))
                    "meant-for-me" -> now.copy(care = Addressed.Care.valueOf(value.uppercase()))
                    "language" -> now.copy(language = if (value == PHONE_LANGUAGE) "" else value)
                    "wake" -> now.copy(wakes = isOn)
                    "only-my-voice" -> now.copy(onlyMe = isOn)
                    "keep-listening" -> now.copy(keepsListening = isOn)
                    "speak-replies" -> now.copy(speaksReplies = isOn)
                    "speak-when-mic-is-off" -> now.copy(speaksWhenOff = isOn)
                    "memory" -> now.copy(remembers = isOn)
                    "shortcuts" -> now.copy(learnsTasks = isOn)
                    "stop-key" -> now.copy(stopsWithKey = isOn)
                    "approve-by-voice" -> now.copy(approvesByVoice = isOn)
                    "pointer" -> now.copy(showsPointer = isOn)
                    "pointer-speed" -> now.copy(pointerSpeed = PointerSpeed.entries.first { it.word == value })
                    "thinking" -> now.with(now.provider.copy(thinking = Thinking.valueOf(value.uppercase())))
                    "check-updates" -> now.copy(checksUpdates = isOn)
                    else -> error("${Brand.NAME} has no setting ${action.name}")
                }
            }
        }
    }
    return null
}

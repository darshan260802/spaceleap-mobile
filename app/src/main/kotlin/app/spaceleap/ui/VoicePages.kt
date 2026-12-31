package app.spaceleap.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.spaceleap.Assistant
import app.spaceleap.Opening
import app.spaceleap.TalkKey
import app.spaceleap.core.Addressed
import app.spaceleap.core.Brand
import app.spaceleap.core.Patience
import app.spaceleap.languages
import app.spaceleap.voice.VoicePack
import app.spaceleap.voice.WakeRecorder

// Everything about talking. The setup shows the same sections, one at a time.

@Composable internal fun VoicePage(assistant: Assistant) {
    ListeningSection(assistant)
    LanguageSection(assistant)
    RepliesSection(assistant)
    HandsFreeSection(assistant)
    PeopleSection(assistant)
    VoiceApprovalSection(assistant)
    Section("While ${Brand.NAME} works", note = "People talking to each other nearby don’t disturb the task.") {
        Item("Stop the task", "Say “Stop” or “Cancel”, in whatever way it comes out")
        Line()
        Item("Change course", "Just say it, or start with “${Brand.NAME}”")
    }
    LatelySection(assistant)
}

@Composable internal fun ListeningSection(assistant: Assistant) {
    val now = assistant.settings.now
    Section("Listening", note = "It listens to your words to tell whether you have finished, and waits longer when you haven’t.") {
        Choices("When ${Brand.NAME} opens", Opening.entries, now.opening, { it.title }) { choice -> assistant.change { it.copy(opening = choice) } }
        Line()
        Toggle("Hold Volume down to talk", "Works from any app. Hold it, speak, and let go. A short press still lowers the volume. Holding the microphone in the bar always works.", now.talkKey != TalkKey.OFF) { on ->
            assistant.change { it.copy(talkKey = if (on) TalkKey.VOLUME_DOWN else TalkKey.OFF) }
        }
        Line()
        Choices("Time to think", Patience.entries, now.pace, { it.name.lowercase().replaceFirstChar(Char::uppercase) }, {
            when (it) { Patience.QUICK -> "Acts almost at once"; Patience.NATURAL -> "Allows for a short pause"; Patience.PATIENT -> "Gives you time to think in the middle of a sentence" }
        }) { choice -> assistant.change { it.copy(pace = choice) } }
        Line()
        Toggle("Keep listening while it works", "So you can say “Stop” or change something.", now.keepsListening) { on -> assistant.change { it.copy(keepsListening = on) } }
    }
}

@Composable internal fun LanguageSection(assistant: Assistant) {
    val now = assistant.settings.now
    Section("Language") {
        Choices("I speak", languages, languages.firstOrNull { it.first == now.language }, { it.second }) { choice -> assistant.change { it.copy(language = choice.first) } }
        Line()
        Toggle("Recognise speech on this phone", "Used when your language is available. Otherwise Google’s recogniser hears you, which may use the internet.", now.prefersOnDevice) { on -> assistant.change { it.copy(prefersOnDevice = on) } }
    }
}

@Composable internal fun RepliesSection(assistant: Assistant) {
    val now = assistant.settings.now
    val pack = assistant.voicePack
    val state = pack.state
    val isReady = state == VoicePack.State.Ready
    Section("Spoken replies", note = if (!now.speaksReplies) null else "Speech is made on this phone and never uploaded. Natural voices speak Hindi, English and 29 more languages. Gujarati, and any other language they don’t know, is read by the phone’s own voice. " +
        "They are Supertonic 3 by Supertone, under its OpenRAIL licence.") {
        Toggle("Read replies aloud", "In the language you speak to it.", now.speaksReplies) { on -> assistant.change { it.copy(speaksReplies = on) } }
        if (!now.speaksReplies) return@Section
        Line()
        Toggle("Let me talk over it", "It goes on listening while it speaks. Turn this off if it ever answers itself.", now.hearsOverReplies) { on -> assistant.change { it.copy(hearsOverReplies = on) } }
        Line()
        Toggle("Speak when the mic is off", "Also after you muted it, or when you type.", now.speaksWhenOff) { on -> assistant.change { it.copy(speaksWhenOff = on) } }
        Line()
        Item("Natural voices", when (state) {
            VoicePack.State.Missing -> "${VoicePack.megabytes} MB download, free. Use Wi-Fi."
            is VoicePack.State.Loading -> "Downloading, ${(state.share * 100).toInt()}%"
            VoicePack.State.Ready -> "On this phone"
            is VoicePack.State.Failed -> state.reason
        }, isProblem = state is VoicePack.State.Failed) {
            when (state) {
                is VoicePack.State.Loading -> TextButton(pack::pause) { Text("Stop") }
                VoicePack.State.Ready -> TextButton({ assistant.change { it.copy(replyVoice = "") }; pack.remove() }) { Text("Remove") }
                else -> Button(pack::download) { Text("Download") }
            }
        }
        if (isReady) {
            Line()
            Choices("Voice", listOf("") + VoicePack.voices, now.replyVoice, ::nameOf) { choice -> assistant.change { it.copy(replyVoice = choice) } }
        }
        Line()
        Choices("Speed", speeds, speeds.minBy { kotlin.math.abs(it - now.replySpeed) }, { if (it == 1f) "Normal" else "%.1f×".format(it) }) { choice -> assistant.change { it.copy(replySpeed = choice) } }
        Line()
        Item("Hear it") { FilledTonalButton(assistant::previewVoice) { Text(if (assistant.speaker.isSpeaking) "Stop" else "Play") } }
    }
}

private val speeds = listOf(0.8f, 0.9f, 1f, 1.1f, 1.2f, 1.3f)
/** "F2" is the second of the women's voices. */
private fun nameOf(voice: String) = if (voice.isEmpty()) "The phone’s own" else (if (voice.startsWith("F")) "Woman " else "Man ") + voice.drop(1)

@Composable internal fun HandsFreeSection(assistant: Assistant) {
    val now = assistant.settings.now
    val state = assistant.wakeRecorder.state
    Section("Hands-free", note = "You can go on in the same breath: “${now.wakePhrase}, open my calendar.” The microphone stays on while the screen is on, so Android shows its green dot and the battery drains a little faster. " +
        "Until it hears the phrase, everything stays on this phone and nothing is kept. The phrase works for anyone.") {
        if (state is WakeRecorder.State.Listening) {
            Item("Say your phrase, then pause", state.heard.lastOrNull()?.let { "${state.heard.size} of ${WakeRecorder.NEEDED}. Heard “$it”" } ?: "For example, “Hey buddy”. ${WakeRecorder.NEEDED} times in all.") { TextButton(assistant::cancelRecording) { Text("Cancel") } }
            return@Section
        }
        val isReady = now.wakeHeard.isNotEmpty()
        Toggle("Open when I say a phrase", if (isReady) null else "Record your phrase first.", now.wakes, isReady) { on -> assistant.change { it.copy(wakes = on) } }
        Line()
        Item("Phrase", if (isReady) "“${now.wakePhrase}”" else "Two or three words, such as “Hey buddy”") { FilledTonalButton(assistant::recordPhrase) { Text(if (isReady) "Change" else "Record") } }
        ((state as? WakeRecorder.State.Failed)?.reason ?: assistant.wakeProblem)?.let { Note(it, Modifier.padding(20.dp, 0.dp, 20.dp, 16.dp), isProblem = true) }
    }
}

@Composable internal fun PeopleSection(assistant: Assistant) = Section("Talking to others", note = "Tells your requests from talk with friends or on a call. When it isn’t clear from the words, your AI model is asked, with your last requests and the name of the app in front. " +
    "Saying “${Brand.NAME}” or holding the microphone always counts.") {
    Choices("Meant for ${Brand.NAME}", Addressed.Care.entries, assistant.settings.now.care, { it.name.lowercase().replaceFirstChar(Char::uppercase) }, {
        when (it) {
            Addressed.Care.RELAXED -> "Acts on anything that sounds like a request. Best when you are alone."
            Addressed.Care.BALANCED -> "Checks when it isn’t clear. A remark to a friend may still get through now and then."
            Addressed.Care.STRICT -> "Best in company or on a call. You may need to say “${Brand.NAME}” first more often."
        }
    }) { choice -> assistant.change { it.copy(care = choice) } }
}

@Composable internal fun VoiceApprovalSection(assistant: Assistant) = Section(note = "Lets you answer in your own words, such as “Yes”, “Go ahead” or “haan, kar do”, when ${Brand.NAME} asks before sending, buying or deleting. Anyone your phone can hear could say it too. Saying “No” always works.") {
    Toggle("Approve steps by voice", null, assistant.settings.now.approvesByVoice) { on -> assistant.change { it.copy(approvesByVoice = on) } }
}

@Composable private fun LatelySection(assistant: Assistant) {
    if (assistant.lately.isEmpty()) return
    Section("Last heard", note = "Shows why it did or didn’t react. Kept only until ${Brand.NAME} is closed by Android, and never saved.") {
        assistant.lately.forEachIndexed { index, heard ->
            if (index > 0) Line()
            Item("“${heard.words}”", heard.result)
        }
    }
}

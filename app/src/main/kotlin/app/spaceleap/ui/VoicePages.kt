package app.spaceleap.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.spaceleap.Assistant
import app.spaceleap.Opening
import app.spaceleap.TalkKey
import app.spaceleap.core.Addressed
import app.spaceleap.core.Brand
import app.spaceleap.core.Patience
import app.spaceleap.core.SpeakerCheck
import app.spaceleap.core.WakePhrase
import app.spaceleap.languages
import app.spaceleap.voice.VoiceLearner
import app.spaceleap.voice.VoicePack
import app.spaceleap.voice.WakeRecorder
import java.text.DateFormat
import java.util.Date

// Everything about talking. The setup shows the same sections, one at a time.

@Composable internal fun VoicePage(assistant: Assistant) {
    ListeningSection(assistant)
    LanguageSection(assistant)
    RepliesSection(assistant)
    HandsFreeSection(assistant)
    OnlyMeSection(assistant)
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
    var isNaming by remember { mutableStateOf(false) }
    Section("Hands-free", note = "You can go on in the same breath: “${now.wakePhrase}, open my calendar.” The microphone stays on while the screen is on, so Android shows its green dot and the battery drains a little faster. " +
        "The phrase is recognised by its sound, on this phone, in any language. Until it hears the phrase, nothing is sent and nothing is kept. It works best in the voice that recorded it.") {
        if (state is WakeRecorder.State.Recording) { RecordPhrase(state) { assistant.cancelRecording() }; return@Section }
        Toggle("Open when I say a phrase", if (now.wakeIsTaught) null else "Record your phrase first.", now.wakes && now.wakeIsTaught, now.wakeIsTaught) { on -> assistant.change { it.copy(wakes = on) } }
        Line()
        if (isNaming) NamePhrase(now.wakePhrase, cancel = { isNaming = false }) { phrase -> isNaming = false; assistant.recordPhrase(phrase) }
        else Item("Phrase", if (now.wakeIsTaught) "“${now.wakePhrase}”" else "Two or three words, such as “Hey buddy”") { FilledTonalButton({ isNaming = true }, enabled = assistant.hasMicrophone) { Text(if (now.wakeIsTaught) "Change" else "Record") } }
        val problem = when {
            isNaming -> null
            state is WakeRecorder.State.Failed -> state.reason
            !assistant.hasMicrophone -> "Allow the microphone for ${Brand.NAME} first, under General."
            now.wakePhrases.isNotEmpty() && !assistant.hasControl -> "It listens once Accessibility is turned on for ${Brand.NAME}, under General."
            else -> assistant.wakeProblem
        }
        if (problem != null) Note(problem, Modifier.padding(20.dp, 0.dp, 20.dp, 16.dp), isProblem = true)
        else if (state is WakeRecorder.State.Saved && !isNaming) Note("Saved. Go to your Home Screen and say “${state.phrase}”.", Modifier.padding(20.dp, 0.dp, 20.dp, 16.dp))
    }
}

/** The words are only for showing and for finding a request behind them. What counts is how they sound. */
@Composable private fun NamePhrase(before: String, cancel: () -> Unit, record: (String) -> Unit) {
    var phrase by remember { mutableStateOf(before) }
    val problem = WakePhrase.problem(phrase)
    Entry("Your phrase", before) { phrase = it }
    if (problem != null && phrase.isNotBlank()) Note(problem, Modifier.padding(20.dp, 0.dp, 20.dp, 4.dp), isProblem = true)
    Row(Modifier.fillMaxWidth().padding(12.dp, 0.dp, 16.dp, 12.dp), Arrangement.End, Alignment.CenterVertically) {
        TextButton(cancel) { Text("Cancel") }
        Button({ record(phrase.trim()) }, Modifier.padding(start = 8.dp), enabled = problem == null) { Text("Start recording") }
    }
}

@Composable internal fun RecordPhrase(state: WakeRecorder.State.Recording, cancel: () -> Unit) {
    val view = LocalView.current
    // Nobody touches the screen meanwhile, and it going dark would end the recording.
    DisposableEffect(view) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    LaunchedEffect(state.count) { if (state.count > 0) view.performHapticFeedback(HapticFeedbackConstants.CONFIRM) }
    Item("Say “${state.phrase}”", "${state.count} of ${WakeRecorder.NEEDED} recorded") { TextButton(cancel) { Text("Cancel") } }
    Row(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        repeat(WakeRecorder.NEEDED) { index -> Example(isDone = index < state.count, isNow = index == state.count, level = if (index == state.count) state.level else 0f) }
    }
    Note(state.note, Modifier.padding(20.dp, 14.dp, 20.dp, 18.dp).semantics { liveRegion = LiveRegionMode.Polite })
}

/** One of the three. The current one swells with the voice, so it can be seen that the microphone hears something. */
@Composable private fun Example(isDone: Boolean, isNow: Boolean, level: Float) {
    val size by animateFloatAsState(level, spring(stiffness = Spring.StiffnessMedium), label = "voice")
    val line = MaterialTheme.colorScheme.outlineVariant
    Box(Modifier.size(44.dp).drawBehind {
        if (isDone) return@drawBehind
        drawCircle(if (isNow) orange else line, this.size.minDimension / 2 - 1.dp.toPx(), style = Stroke(2.dp.toPx()))
        if (isNow) drawCircle(orange.copy(alpha = 0.85f), (this.size.minDimension / 2 - 5.dp.toPx()) * (0.12f + 0.88f * size))
    }, contentAlignment = Alignment.Center) { if (isDone) Box(Modifier.size(44.dp).background(MaterialTheme.colorScheme.primary, CircleShape), Alignment.Center) { Icon(Icons.Check, "Recorded", Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onPrimary) } }
}

@Composable internal fun ReadAloud(state: VoiceLearner.State.Reading, cancel: () -> Unit) {
    Item("Read this aloud", "${state.step + 1} of ${VoiceLearner.SENTENCES.size}") { TextButton(cancel) { Text("Cancel") } }
    Text("“${VoiceLearner.SENTENCES[state.step]}”", Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.titleLarge)
    LinearProgressIndicator({ state.progress }, Modifier.fillMaxWidth().padding(20.dp, 18.dp, 20.dp, 8.dp), drawStopIndicator = {})
    Note(if (state.progress >= 1) "Got it. Finish the sentence and pause." else if (state.isAgain) "Almost. Go on, or read it once more." else "Speak as you normally would.", Modifier.padding(20.dp, 0.dp, 20.dp, 18.dp))
}

/** Teaching it the user's voice, and whether only that one counts. */
@Composable internal fun OnlyMeSection(assistant: Assistant) {
    val now = assistant.settings.now
    val samples = assistant.guard.profile.samples
    val isTaught = samples.isNotEmpty()
    val state = assistant.learner.state
    Section("Who to listen to", note = "Ignores other people, videos and music, also for the wake phrase. Holding the microphone always counts, and so does a “Stop” that is said twice. " +
        "Very short words say little about a voice, so one may slip through now and then. Your voice is kept as numbers on this phone, encrypted, and never as a recording.") {
        when (state) {
            is VoiceLearner.State.Reading -> { ReadAloud(state) { assistant.cancelRecording() }; return@Section }
            VoiceLearner.State.Working -> { Item("Learning your voice") { Busy() }; return@Section }
            else -> Unit
        }
        if (isTaught) {
            Toggle("Only listen to me", null, now.onlyMe) { on -> assistant.change { it.copy(onlyMe = on) } }
            Line()
            if (now.onlyMe) {
                Choices("Voice match", SpeakerCheck.Strictness.entries, now.strictness, { it.name.lowercase().replaceFirstChar(Char::uppercase) }, {
                    when (it) {
                        SpeakerCheck.Strictness.RELAXED -> "Knows you with a cold or from across the room. Someone next to you gets through more easily."
                        SpeakerCheck.Strictness.BALANCED -> "Allows for your voice changing a little."
                        SpeakerCheck.Strictness.STRICT -> "Best with other people around. It may turn you away when you are further from the phone."
                    }
                }) { choice -> assistant.change { it.copy(strictness = choice) } }
                Line()
            }
            for (sample in samples) { Item(sample.name, "Learned ${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(sample.created))}") { SymbolButton("Forget ${sample.name}", Icons.Close, tint = quiet) { assistant.forgetVoice(sample.device) } }; Line() }
        }
        val problem = (state as? VoiceLearner.State.Failed)?.reason ?: "Allow the microphone first.".takeIf { !assistant.hasMicrophone }
        Item(if (isTaught) "Improve it, or add a headset" else "Your voice", problem ?: if (isTaught) "Your voice sounds different on each microphone. Connect the headset first, then read the three sentences." else "Read three sentences aloud, about 20 seconds.", isProblem = problem != null) {
            FilledTonalButton(assistant::learnVoice, enabled = assistant.hasMicrophone) { Text(if (isTaught) "Record" else "Teach") }
        }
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

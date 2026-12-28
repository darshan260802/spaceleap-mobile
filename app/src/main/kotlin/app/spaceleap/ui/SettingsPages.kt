package app.spaceleap.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.spaceleap.Assistant
import app.spaceleap.Connection
import app.spaceleap.Opening
import app.spaceleap.PointerSpeed
import app.spaceleap.TalkKey
import app.spaceleap.TestState
import app.spaceleap.Updater
import app.spaceleap.core.Addressed
import app.spaceleap.core.Brand
import app.spaceleap.core.Patience
import app.spaceleap.core.Thinking
import app.spaceleap.languages
import app.spaceleap.voice.WakeRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable private fun Busy() = CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)

// General

@Composable internal fun GeneralPage(assistant: Assistant, permissions: @Composable () -> Unit) {
    val now = assistant.settings.now
    Section("Your preferences") {
        Entry("What it should always know", now.customInstructions, isLong = true, hint = "I use Samsung Internet. Call me Alex.") { text -> assistant.change { it.copy(customInstructions = text) } }
    }
    Section("The bar", note = "Hold the bar until it lifts, then slide it up or down. Tap it twice to put it back.") {
        Item("Place on the screen", if (now.barPlace == null) "At the bottom" else "Where you put it") { if (now.barPlace != null) TextButton({ assistant.change { it.copy(barPlace = null) } }) { Text("Put back") } }
    }
    Updates(assistant)
    permissions()
}

@Composable private fun Updates(assistant: Assistant) {
    val updater = assistant.updater
    val state = updater.state
    Section("Updates", note = "Looks on GitHub once a day, when ${Brand.NAME} is used. Nothing about you is sent. Android asks before it installs anything.") {
        Item("Version ${updater.version}", when (state) {
            Updater.State.Current -> "You have the newest version."
            is Updater.State.Available -> "${state.release.version} is available."
            is Updater.State.Failed -> state.reason
            else -> null
        }, isProblem = state is Updater.State.Failed) {
            when (state) {
                Updater.State.Checking -> Busy()
                is Updater.State.Available -> Button({ updater.download(state.release) }) { Text("Download") }
                else -> FilledTonalButton({ updater.check(byHand = true) }) { Text("Check") }
            }
        }
        if (state is Updater.State.Available && state.release.notes.isNotEmpty()) Note(state.release.notes, Modifier.padding(20.dp, 0.dp, 20.dp, 16.dp))
        Line()
        Toggle("Look for new versions", null, assistant.settings.now.checksUpdates) { on -> assistant.change { it.copy(checksUpdates = on) } }
    }
}

@Composable internal fun Permissions(steps: List<Boolean>, links: SettingsLinks) = Section("Permissions") {
    Permission("Microphone", "Hears you when you call it.", steps[0], "Allow", links::askForMicrophone)
    Line()
    Permission("Accessibility", "Reads the screen, taps and types for you. Find ${Brand.NAME} under Installed apps.", steps[1], "Turn on", links::openAccessibility)
    AnimatedVisibility(!steps[1]) {
        Column(Modifier.padding(start = 20.dp, end = 12.dp, bottom = 10.dp)) {
            Note("Greyed out? Open App info, tap ⋮ in the corner and choose Allow restricted settings. Android asks this of apps from outside its store.")
            TextButton(links::openAppInfo, contentPadding = PaddingValues(0.dp)) { Text("Open App info") }
        }
    }
    Line()
    Permission("Digital assistant", "Opens ${Brand.NAME} when you hold Home, instead of Google. Choose it under Digital assistant app.", steps[2], "Choose", links::openAssistantChoice)
}

@Composable private fun Permission(title: String, detail: String, isDone: Boolean, button: String, action: () -> Unit) = Item(title, detail) { if (isDone) Done() else Button(action) { Text(button) } }

// Voice

@Composable internal fun VoicePage(assistant: Assistant) {
    val now = assistant.settings.now
    Section("Listening", note = "It listens to your words to tell whether you have finished, and waits longer when you haven’t.") {
        Choices("When ${Brand.NAME} opens", Opening.entries, now.opening, { it.title }) { choice -> assistant.change { it.copy(opening = choice) } }
        Line()
        Choices("Hold a key to talk", TalkKey.entries, now.talkKey, { it.title }) { choice -> assistant.change { it.copy(talkKey = choice) } }
        Note(if (now.talkKey == TalkKey.OFF) "You can always hold the microphone in the bar. A volume key works from any app." else "Works from any app. Hold it, speak, and let go. A short press still changes the volume, but holding it no longer does.",
            Modifier.padding(20.dp, 0.dp, 20.dp, 14.dp))
        Line()
        Choices("Time to think", Patience.entries, now.pace, { it.name.lowercase().replaceFirstChar(Char::uppercase) }, {
            when (it) { Patience.QUICK -> "Acts almost at once"; Patience.NATURAL -> "Allows for a short pause"; Patience.PATIENT -> "Gives you time to think in the middle of a sentence" }
        }) { choice -> assistant.change { it.copy(pace = choice) } }
        Line()
        Toggle("Keep listening while it works", "So you can say “Stop” or change something.", now.keepsListening) { on -> assistant.change { it.copy(keepsListening = on) } }
    }
    Section("Language") {
        Choices("I speak", languages, languages.firstOrNull { it.first == now.language }, { it.second }) { choice -> assistant.change { it.copy(language = choice.first) } }
        Line()
        Toggle("Recognise speech on this phone", "Used when your language is available. Otherwise Google’s recogniser hears you, which may use the internet.", now.prefersOnDevice) { on -> assistant.change { it.copy(prefersOnDevice = on) } }
        Line()
        Toggle("Read replies aloud", null, now.speaksReplies) { on -> assistant.change { it.copy(speaksReplies = on) } }
    }
    HandsFree(assistant)
    Section("Talking to others", note = "Tells your requests from talk with friends or on a call. When it isn’t clear from the words, your AI model is asked, with your last requests and the name of the app in front. " +
        "Saying “${Brand.NAME}” or holding the microphone always counts.") {
        Choices("Meant for ${Brand.NAME}", Addressed.Care.entries, now.care, { it.name.lowercase().replaceFirstChar(Char::uppercase) }, {
            when (it) {
                Addressed.Care.RELAXED -> "Acts on anything that sounds like a request. Best when you are alone."
                Addressed.Care.BALANCED -> "Checks when it isn’t clear. A remark to a friend may still get through now and then."
                Addressed.Care.STRICT -> "Best in company or on a call. You may need to say “${Brand.NAME}” first more often."
            }
        }) { choice -> assistant.change { it.copy(care = choice) } }
    }
    Section(note = "Lets you say “Allow” or “Go ahead” when ${Brand.NAME} asks before sending, buying or deleting. Anyone your phone can hear could say it too. Saying “No” always works.") {
        Toggle("Approve steps by voice", null, now.approvesByVoice) { on -> assistant.change { it.copy(approvesByVoice = on) } }
    }
    Section("While ${Brand.NAME} works", note = "People talking to each other nearby don’t disturb the task.") {
        Item("Stop the task", "Say “Stop” or “Cancel”")
        Line()
        Item("Change course", "Just say it, or start with “${Brand.NAME}”")
    }
}

@Composable private fun HandsFree(assistant: Assistant) {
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

// Model

@Composable internal fun ColumnScope.ModelPage(assistant: Assistant) {
    val now = assistant.settings.now
    Section("Connect with") {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(16.dp, 16.dp, 16.dp, 8.dp)) {
            Connection.entries.forEachIndexed { index, choice ->
                SegmentedButton(now.connection == choice, { assistant.change { it.copy(connection = choice) } }, SegmentedButtonDefaults.itemShape(index, Connection.entries.size), icon = {}) {
                    Text(when (choice) { Connection.CHATGPT -> "ChatGPT"; Connection.OPENAI -> "OpenAI"; Connection.ANTHROPIC -> "Anthropic" }, maxLines = 1)
                }
            }
        }
        if (now.connection == Connection.CHATGPT) Plan(assistant) else key(now.connection) {
            Note(if (now.connection == Connection.OPENAI) "OpenAI, or any service that works like it, including a model on your own network." else "Claude, or any service that works like it.", Modifier.padding(20.dp, 4.dp))
            Entry("Address", now.provider.baseUrl, keyboard = KeyboardType.Uri) { text -> assistant.change { it.with(it.provider.copy(baseUrl = text)) } }
            Entry("Model name", now.provider.model, keyboard = KeyboardType.Ascii) { text -> assistant.change { it.with(it.provider.copy(model = text)) } }
            Entry("API key", remember { assistant.key() }, isSecret = true, onChange = assistant::saveKey)
            Spacer(Modifier.height(10.dp))
        }
    }
    if (!assistant.hasModel) return
    Section(note = "Instant answers without thinking first. Automatic keeps it short and thinks longer after a mistake.") {
        Choices("Thinking", Thinking.entries, now.provider.thinking, { when (it) { Thinking.AUTOMATIC -> "Automatic"; Thinking.OFF -> "Instant"; else -> it.name.lowercase().replaceFirstChar(Char::uppercase) } }) { level ->
            assistant.change { it.with(it.provider.copy(thinking = level)) }
        }
        if (now.provider.offersFast) { Line(); Toggle("Fast", "Quicker answers, for more of your usage.", now.provider.isFast) { on -> assistant.change { it.with(it.provider.copy(isFast = on)) } } }
    }
    Section {
        val state = assistant.testState
        Item("Test the connection", when (state) {
            TestState.None -> "Check that it answers and can see pictures."
            TestState.Running -> "Asking it something…"
            is TestState.Passed -> if (state.seesImages) "Works. It answered in ${"%.1f".format(state.milliseconds / 1000.0)} s." else "It answered, but it can’t see pictures. Choose a model that can."
            is TestState.Failed -> state.reason
        }, isProblem = state is TestState.Failed || (state is TestState.Passed && !state.seesImages)) { if (state == TestState.Running) Busy() else FilledTonalButton(assistant::test) { Text("Test") } }
    }
}

@Composable private fun Plan(assistant: Assistant) {
    val email = assistant.planEmail
    Item(email ?: "Use your ChatGPT plan", assistant.planProblem ?: if (assistant.isSigningIn) "Finish signing in in your browser." else if (email == null) "Needs Plus or Pro. It uses your plan’s allowance." else "Signed in", isProblem = assistant.planProblem != null) {
        when {
            assistant.isSigningIn -> Busy()
            email == null -> Button(assistant::signIn) { Text("Sign in") }
            else -> TextButton(assistant::signOut) { Text("Sign out") }
        }
    }
    if (email != null && assistant.planModels.isNotEmpty()) {
        Line()
        val chosen = assistant.settings.now.chatGpt.model
        Choices("Model", assistant.planModels, assistant.planModels.firstOrNull { it.id == chosen }, { it.name }) { model -> assistant.change { it.copy(chatGpt = it.chatGpt.copy(model = model.id)) } }
    }
}

// Control

@Composable internal fun ControlPage(assistant: Assistant) {
    val now = assistant.settings.now
    Section("Pointer", note = "A small golden arrow shows where ${Brand.NAME} taps, so you can follow what it does.") {
        Toggle("Show its pointer", null, now.showsPointer) { on -> assistant.change { it.copy(showsPointer = on) } }
        if (now.showsPointer) { Line(); Choices("Pointer speed", PointerSpeed.entries, now.pointerSpeed, { it.title }) { choice -> assistant.change { it.copy(pointerSpeed = choice) } } }
    }
    Section("Stop ${Brand.NAME}") {
        Item("Say or tap it", "“Stop”, or the stop button in the bar")
        Line()
        Item("Touch the screen", "It waits while you do something yourself, then carries on")
    }
    // Loading the names takes a moment, so it happens out of the way.
    var installed by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    LaunchedEffect(Unit) { installed = withContext(Dispatchers.Default) { assistant.apps.refresh(); assistant.apps.names.mapNotNull { name -> assistant.apps.find(name)?.let { name to it } }.sortedBy { it.first.lowercase() } } }
    val (blocked, free) = installed.partition { it.second in now.blockedApps }
    Section("Apps ${Brand.NAME} won’t control", note = "Password managers and authenticators are on this list from the start.") {
        for ((name, id) in blocked) { Item(name) { SymbolButton("Remove $name", Icons.Close, tint = quiet) { assistant.change { it.copy(blockedApps = it.blockedApps - id) } } }; Line() }
        Choices("Add an app", free, null, { it.first }) { (_, id) -> assistant.change { it.copy(blockedApps = it.blockedApps + id) } }
    }
}

// Privacy

@Composable internal fun PrivacyPage(assistant: Assistant) {
    val now = assistant.settings.now
    val destination = if (now.connection == Connection.CHATGPT) "ChatGPT" else now.provider.baseUrl.toUri().host ?: "the AI model you chose"
    Section("What is sent") {
        Item("Your screen, while a task runs", "Your request, the text and buttons on the screen, and sometimes a picture of it, go to $destination.")
        Line()
        Item("Your voice", if (now.prefersOnDevice) "Turned into text on this phone when your language is available. Otherwise by Google’s recogniser, which may use the internet. ${Brand.NAME} never saves it. Only the text goes to $destination, and that can include words said nearby while it listens."
            else "Turned into text by Google’s recogniser, which may use the internet. ${Brand.NAME} never saves it. Only the text goes to $destination, and that can include words said nearby while it listens.")
    }
    Section("What stays here") {
        Item("Pictures", "Kept in memory only and never saved.")
        Line()
        Item("Keys and sign-in", "Encrypted with a key that this phone’s own hardware guards.")
        Line()
        Item("Passwords", "Never read or typed. A password shown as plain text on the screen can still be seen.")
    }
    Section("Asking first") {
        Item("Before anything that can’t be undone", "It asks before it sends, calls, buys, deletes, installs or shares. It recognises English button names for now, so watch closely in other languages.")
    }
}

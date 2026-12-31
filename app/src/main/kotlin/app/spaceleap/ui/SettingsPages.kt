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
import app.spaceleap.PointerSpeed
import app.spaceleap.TestState
import app.spaceleap.Updater
import app.spaceleap.core.Brand
import app.spaceleap.core.Thinking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable internal fun Busy() = CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)

// General

@Composable internal fun GeneralPage(assistant: Assistant, links: SettingsLinks, permissions: @Composable () -> Unit) {
    val now = assistant.settings.now
    PreferencesSection(assistant)
    Section("The bar", note = "Hold the bar until it lifts, then slide it up or down. Tap it twice to put it back.") {
        Item("Place on the screen", if (now.barPlace == null) "At the bottom" else "Where you put it") { if (now.barPlace != null) TextButton({ assistant.change { it.copy(barPlace = null) } }) { Text("Put back") } }
    }
    UpdatesSection(assistant)
    permissions()
    Section { Item("Setup", "Go through every choice, one step at a time.") { FilledTonalButton(links::showSetup) { Text("Start") } } }
}

@Composable internal fun PreferencesSection(assistant: Assistant) = Section("Your preferences") {
    Entry("What it should always know", assistant.settings.now.customInstructions, isLong = true, hint = "I use Samsung Internet. Call me Alex.") { text -> assistant.change { it.copy(customInstructions = text) } }
}

@Composable internal fun UpdatesSection(assistant: Assistant) {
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

@Composable internal fun HomeTip() = Note("Holding Home opens Google’s search? Turn off Circle to Search in Settings > Display > Navigation bar. ${Brand.NAME} also has a Quick Settings tile, and holding its icon shows Talk.", Modifier.padding(horizontal = 20.dp))

// Model

@Composable internal fun ColumnScope.ModelPage(assistant: Assistant) {
    val now = assistant.settings.now
    val access = assistant.access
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
            Entry("API key", remember { access.key() }, isSecret = true, onChange = access::saveKey)
            Spacer(Modifier.height(10.dp))
        }
    }
    if (!access.hasModel) return
    Section(note = "Instant answers without thinking first. Automatic keeps it short and thinks longer after a mistake.") {
        Choices("Thinking", Thinking.entries, now.provider.thinking, { when (it) { Thinking.AUTOMATIC -> "Automatic"; Thinking.OFF -> "Instant"; else -> it.name.lowercase().replaceFirstChar(Char::uppercase) } }) { level ->
            assistant.change { it.with(it.provider.copy(thinking = level)) }
        }
        if (now.provider.offersFast) { Line(); Toggle("Fast", "Quicker answers, for more of your usage.", now.provider.isFast) { on -> assistant.change { it.with(it.provider.copy(isFast = on)) } } }
        Line()
        Choices("Longest wait", listOf(0, 1, 2, 5, 10), now.thinkingLimit, { when (it) { 0 -> "No limit"; 1 -> "1 minute"; else -> "$it minutes" } }, { if (it == 0) "The bar counts the seconds, and you can stop it at any time" else null }) { limit ->
            assistant.change { it.copy(thinkingLimit = limit) }
        }
    }
    Section {
        val state = access.testState
        Item("Test the connection", when (state) {
            TestState.None -> "Check that it answers and can see pictures."
            TestState.Running -> "Asking it something…"
            is TestState.Passed -> if (state.seesImages) "Works. It answered in ${"%.1f".format(state.milliseconds / 1000.0)} s." else "It answered, but it can’t see pictures. Choose a model that can."
            is TestState.Failed -> state.reason
        }, isProblem = state is TestState.Failed || (state is TestState.Passed && !state.seesImages)) { if (state == TestState.Running) Busy() else FilledTonalButton(access::test) { Text("Test") } }
    }
}

@Composable private fun Plan(assistant: Assistant) {
    val access = assistant.access
    val email = access.planEmail
    Item(email ?: "Use your ChatGPT plan", access.planProblem ?: if (access.isSigningIn) "Finish signing in in your browser." else if (email == null) "Needs Plus or Pro. It uses your plan’s allowance." else "Signed in", isProblem = access.planProblem != null) {
        when {
            access.isSigningIn -> Busy()
            email == null -> Button(access::signIn) { Text("Sign in") }
            else -> TextButton(access::signOut) { Text("Sign out") }
        }
    }
    if (email != null && access.planModels.isNotEmpty()) {
        Line()
        val chosen = assistant.settings.now.chatGpt.model
        Choices("Model", access.planModels, access.planModels.firstOrNull { it.id == chosen }, { it.name }) { model -> assistant.change { it.copy(chatGpt = it.chatGpt.copy(model = model.id)) } }
    }
}

// Control

@Composable internal fun ControlPage(assistant: Assistant) {
    PointerSection(assistant)
    StopSection(assistant)
    AskingSection(assistant)
    BlockedSection(assistant)
}

@Composable internal fun PointerSection(assistant: Assistant) {
    val now = assistant.settings.now
    Section("Pointer", note = "A small orange arrow shows where ${Brand.NAME} taps, so you can follow what it does.") {
        Toggle("Show its pointer", null, now.showsPointer) { on -> assistant.change { it.copy(showsPointer = on) } }
        if (now.showsPointer) { Line(); Choices("Pointer speed", PointerSpeed.entries, now.pointerSpeed, { it.title }) { choice -> assistant.change { it.copy(pointerSpeed = choice) } } }
    }
}

@Composable internal fun StopSection(assistant: Assistant) = Section("Stop ${Brand.NAME}") {
    Item("Say or tap it", "“Stop”, or the stop button in the bar")
    Line()
    Toggle("Press Volume down twice", "Stops the task at once, from any app.", assistant.settings.now.stopsWithKey) { on -> assistant.change { it.copy(stopsWithKey = on) } }
    Line()
    Item("Touch the screen", "It waits while you do something yourself, then carries on")
}

@Composable internal fun AskingSection(assistant: Assistant) {
    val isOn = assistant.settings.now.allowsEverything
    Section("Asking first", note = "Only for now? Hold the shield in the bar until its ring is full. ${Brand.NAME} then does everything without asking until the bar closes. A tap brings the questions back. " +
        "Nobody can turn this on by asking for it.") {
        Toggle("Allow everything without asking", if (isOn) "It sends, buys and deletes without checking with you. Text on a web page could mislead it, so keep an eye on it." else "It asks before it sends, calls, buys, deletes, installs or shares.", isOn, isProblem = isOn) { on ->
            assistant.change { it.copy(allowsEverything = on) }
        }
        Line()
        Item("Always left to you", "Passwords, the apps below, and loosening its own protections.")
    }
}

@Composable internal fun BlockedSection(assistant: Assistant) {
    val now = assistant.settings.now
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
        if (now.remembers) { Line(); Item("What it knows about you", "Only the parts that fit your request, together with it.") }
    }
    Section("What stays here") {
        Item("Pictures", "Kept in memory only and never saved.")
        Line()
        Item("Its memory", "On this phone, without a copy anywhere else. Removing the app removes it.")
        Line()
        Item("Keys, sign-in and your details", "Encrypted with a key that this phone’s own hardware guards.")
        Line()
        Item("How you sound", if (assistant.guard.isTaught) "As numbers that describe your voice, never a recording. Encrypted as well." else "Nothing, until you teach it your voice.")
        Line()
        Item("Spoken replies", "Made on this phone.")
        Line()
        Item("Passwords", "Never read or typed. A password shown as plain text on the screen can still be seen.")
    }
    Section("Asking first") {
        Item("Before anything that can’t be undone", if (now.allowsEverything) "Switched off. It does everything without asking, as you chose under Control." else "It asks before it sends, calls, buys, deletes, installs or shares. It recognises English button names for now, so watch closely in other languages.", isProblem = now.allowsEverything)
    }
}

package app.spaceleap.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.spaceleap.Assistant
import app.spaceleap.Connection
import app.spaceleap.TestState
import app.spaceleap.core.Brand
import app.spaceleap.core.Thinking

@Composable fun SettingsScreen(assistant: Assistant, visits: Int, links: SettingsLinks) {
    val steps = remember(visits, assistant.hasControl) { listOf(assistant.hasMicrophone, assistant.hasControl, assistant.isDefaultAssistant) }
    val isReady = steps[0] && steps[1] && assistant.hasModel
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding()) {
        Header(isReady, assistant::summon)
        Column(Modifier.padding(horizontal = 16.dp, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            Section("Permissions") {
                Permission("Microphone", "Hears you when you call it.", steps[0], "Allow", links::askForMicrophone)
                Line()
                Permission("Accessibility", "Reads the screen, taps and types for you. Find ${Brand.NAME} under Installed apps.", steps[1], "Turn on", links::openAccessibility)
                AnimatedVisibility(!steps[1]) {
                    Column(Modifier.padding(start = 20.dp, end = 12.dp, bottom = 10.dp)) {
                        Text("Greyed out? Open App info, tap ⋮ in the corner and choose Allow restricted settings. Android asks this of apps from outside its store.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(links::openAppInfo, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) { Text("Open App info") }
                    }
                }
                Line()
                Permission("Digital assistant", "Opens ${Brand.NAME} when you hold Home, instead of Google. Choose it under Digital assistant app.", steps[2], "Choose", links::openAssistantChoice)
            }
            Section("Model") { ModelSettings(assistant) }
            Section("Voice") { VoiceSettings(assistant) }
            Section("Your preferences") {
                Entry("What it should always know", assistant.settings.now.customInstructions, isLong = true, hint = "I use Samsung Internet. Call me Alex.") { text -> assistant.change { it.copy(customInstructions = text) } }
            }
            Text("Holding Home still opens Google’s search? Turn off Circle to Search in Settings > Display > Navigation bar. ${Brand.NAME} also has a Quick Settings tile, and holding its icon shows Talk.",
                Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable private fun Header(isReady: Boolean, talk: () -> Unit) = Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(bottomStart = 32.dp, bottomEnd = 32.dp))) {
    Sky(Mood.IDLE)
    Column(Modifier.fillMaxWidth().statusBarsPadding().padding(24.dp, 20.dp, 24.dp, 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Face(if (isReady) Mood.HAPPY else Mood.IDLE, 148.dp, leaps = if (isReady) 1 else 0)
        Text("Say it, and I leap", color = Color.White, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        Text(if (isReady) "Hold Home, then say what you need. Say “Stop” or tap the stop button at any time." else "I’m ${Brand.NAME}. I work in your apps while you watch. Let’s set up a few things first.",
            Modifier.padding(top = 8.dp, bottom = if (isReady) 20.dp else 0.dp), Color.White.copy(alpha = 0.75f), textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
        if (isReady) Box(Modifier.height(52.dp).clip(CircleShape).background(Color.White).clickable(role = Role.Button, onClick = talk).padding(horizontal = 32.dp), contentAlignment = Alignment.Center) {
            Text("Talk", color = Color.Black, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
        }
    }
}

@Composable private fun ColumnScope.ModelSettings(assistant: Assistant) {
    val now = assistant.settings.now
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(16.dp, 16.dp, 16.dp, 8.dp)) {
        Connection.entries.forEachIndexed { index, choice ->
            SegmentedButton(now.connection == choice, { assistant.change { it.copy(connection = choice) } }, SegmentedButtonDefaults.itemShape(index, Connection.entries.size), icon = {}) {
                Text(when (choice) { Connection.CHATGPT -> "ChatGPT"; Connection.OPENAI -> "OpenAI"; Connection.ANTHROPIC -> "Anthropic" }, maxLines = 1)
            }
        }
    }
    if (now.connection == Connection.CHATGPT) Plan(assistant) else key(now.connection) {
        Text(if (now.connection == Connection.OPENAI) "OpenAI, or any service that works like it, including a model on your own network." else "Claude, or any service that works like it.",
            Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Entry("Address", now.provider.baseUrl, keyboard = KeyboardType.Uri) { text -> assistant.change { it.with(it.provider.copy(baseUrl = text)) } }
        Entry("Model name", now.provider.model, keyboard = KeyboardType.Ascii) { text -> assistant.change { it.with(it.provider.copy(model = text)) } }
        Entry("API key", remember { assistant.key() }, isSecret = true, onChange = assistant::saveKey)
    }
    if (!assistant.hasModel) { Spacer(Modifier.height(8.dp)); return }
    Line()
    Choices("Thinking", Thinking.entries, now.provider.thinking, { when (it) { Thinking.AUTOMATIC -> "Automatic"; Thinking.OFF -> "Instant"; else -> it.name.lowercase().replaceFirstChar(Char::uppercase) } }) { level ->
        assistant.change { it.with(it.provider.copy(thinking = level)) }
    }
    if (now.provider.offersFast) { Line(); Toggle("Fast", "Quicker answers, for more of your usage.", now.provider.isFast) { on -> assistant.change { it.with(it.provider.copy(isFast = on)) } } }
    Line()
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(20.dp, 8.dp, 16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val state = assistant.testState
        Text(when (state) {
            TestState.None -> "Check that it answers and can see pictures."
            TestState.Running -> "Asking it something…"
            is TestState.Passed -> if (state.seesImages) "Works. It answered in ${"%.1f".format(state.milliseconds / 1000.0)} s." else "It answered, but it can’t see pictures. Choose a model that can."
            is TestState.Failed -> state.reason
        }, Modifier.weight(1f).padding(end = 12.dp), style = MaterialTheme.typography.bodyMedium,
            color = if (state is TestState.Failed || (state is TestState.Passed && !state.seesImages)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        if (state == TestState.Running) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) else FilledTonalButton(assistant::test) { Text("Test") }
    }
}

@Composable private fun Plan(assistant: Assistant) {
    val email = assistant.planEmail
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(20.dp, 8.dp, 16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(email ?: "Use your ChatGPT plan", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(assistant.planProblem ?: if (assistant.isSigningIn) "Finish signing in in your browser." else if (email == null) "Needs Plus or Pro. It uses your plan’s allowance." else "Signed in", style = MaterialTheme.typography.bodyMedium,
                color = if (assistant.planProblem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        when {
            assistant.isSigningIn -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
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

@Composable private fun VoiceSettings(assistant: Assistant) {
    val now = assistant.settings.now
    val languages = listOf("" to "Phone’s language", "en-IN" to "English (India)", "en-US" to "English (US)", "en-GB" to "English (UK)", "hi-IN" to "Hindi", "gu-IN" to "Gujarati")
    Choices("I speak", languages, languages.firstOrNull { it.first == now.language }, { it.second }) { choice -> assistant.change { it.copy(language = choice.first) } }
    Line()
    Toggle("Recognise speech on this phone", "Used when your language is available. Otherwise Google’s recogniser hears you, which may use the internet.", now.prefersOnDevice) { on -> assistant.change { it.copy(prefersOnDevice = on) } }
    Line()
    Toggle("Keep listening while it works", "So you can say “Stop” or change something.", now.keepsListening) { on -> assistant.change { it.copy(keepsListening = on) } }
    Line()
    Toggle("Read replies aloud", null, now.speaksReplies) { on -> assistant.change { it.copy(speaksReplies = on) } }
}

// Building blocks

@Composable private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) = Column {
    Text(title, Modifier.padding(start = 20.dp, bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(MaterialTheme.colorScheme.surfaceContainer), content = content)
}

@Composable private fun Line() = HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.outlineVariant)

@Composable private fun Permission(title: String, detail: String, isDone: Boolean, button: String, action: () -> Unit) =
    Row(Modifier.fillMaxWidth().heightIn(min = 76.dp).padding(20.dp, 12.dp, 16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (isDone) Box(Modifier.size(28.dp).background(MaterialTheme.colorScheme.primary, CircleShape).semantics { contentDescription = "Done" }, contentAlignment = Alignment.Center) {
            Icon(Icons.Check, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onPrimary)
        } else Button(action) { Text(button) }
    }

@Composable private fun Toggle(title: String, detail: String?, isOn: Boolean, set: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(role = Role.Switch) { set(!isOn) }.heightIn(min = 68.dp).padding(20.dp, 12.dp, 16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(isOn, null)
    }

/** Shows the choice made, and all of them once it is tapped. */
@Composable private fun <T> Choices(title: String, all: List<T>, chosen: T?, name: (T) -> String, choose: (T) -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { isOpen = !isOpen }.heightIn(min = 64.dp).padding(20.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Text(chosen?.let(name) ?: "Choose", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
    }
    AnimatedVisibility(isOpen) {
        Column(Modifier.padding(bottom = 8.dp)) {
            for (choice in all) Row(Modifier.fillMaxWidth().clickable(role = Role.RadioButton) { choose(choice); isOpen = false }.heightIn(min = 48.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(name(choice), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = if (choice == chosen) FontWeight.SemiBold else FontWeight.Normal)
                if (choice == chosen) Icon(Icons.Check, "Chosen", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable private fun Entry(title: String, value: String, isLong: Boolean = false, isSecret: Boolean = false, hint: String? = null, keyboard: KeyboardType = KeyboardType.Text, onChange: (String) -> Unit) {
    var text by remember { mutableStateOf(value) }
    OutlinedTextField(text, { text = it; onChange(it) }, Modifier.fillMaxWidth().padding(16.dp, if (isLong) 16.dp else 6.dp, 16.dp, if (isLong) 16.dp else 6.dp), label = { Text(title) }, placeholder = hint?.let { { Text(it) } },
        singleLine = !isLong, minLines = if (isLong) 3 else 1, shape = RoundedCornerShape(16.dp), visualTransformation = if (isSecret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (isSecret) KeyboardType.Password else keyboard, autoCorrectEnabled = isLong))
}

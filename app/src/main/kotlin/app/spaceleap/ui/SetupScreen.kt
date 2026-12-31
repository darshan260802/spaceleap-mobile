package app.spaceleap.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.spaceleap.Assistant
import app.spaceleap.TalkKey
import app.spaceleap.core.Brand
import app.spaceleap.core.SetupStep

/** Every choice there is, one screen at a time and in the character's own words. Each has a good answer already, so all of it can be passed over. */
@Composable internal fun SetupScreen(assistant: Assistant, steps: List<Boolean>, links: SettingsLinks, start: SetupStep, end: () -> Unit) {
    var step by remember { mutableStateOf(start) }
    fun go(to: SetupStep) { step = to; assistant.change { it.copy(setup = it.setup.reached(to)) } }
    val all = SetupStep.entries
    val places = remember { all.map { ScrollState(0) } }
    StatusSymbols(isOverSky = places[step.ordinal].value < with(LocalDensity.current) { skyHeight.toPx() })
    BackHandler(step.ordinal > 0) { go(all[step.ordinal - 1]) }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).imePadding()) {
        AnimatedContent(step, Modifier.weight(1f), transitionSpec = {
            val way = if (targetState > initialState) 1 else -1
            (slideInHorizontally { way * it / 6 } + fadeIn()) togetherWith (slideOutHorizontally { -way * it / 6 } + fadeOut())
        }, label = "step") { shown ->
            Column(Modifier.fillMaxSize().verticalScroll(places[shown.ordinal])) {
                Top(shown)
                Cards { Content(shown, assistant, steps, links) { go(it) } }
            }
        }
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).navigationBarsPadding().padding(12.dp, 10.dp, 16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (step.ordinal > 0) TextButton({ go(all[step.ordinal - 1]) }) { Text("Back") } else TextButton(end) { Text("Skip all") }
            Text("${step.ordinal + 1} of ${all.size}", Modifier.weight(1f).padding(horizontal = 8.dp), color = quiet, style = MaterialTheme.typography.bodyMedium)
            Button({ if (step == all.last()) end() else go(all[step.ordinal + 1]) }) { Text(if (step == all.last()) "Done" else "Next") }
        }
    }
}

@Composable private fun Top(step: SetupStep) = Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(bottomStart = 32.dp, bottomEnd = 32.dp))) {
    Sky(Mood.IDLE)
    Column(Modifier.fillMaxWidth().statusBarsPadding().padding(24.dp, 20.dp, 24.dp, 26.dp)) {
        Face(if (step == SetupStep.DONE) Mood.HAPPY else Mood.IDLE, 84.dp, leaps = step.ordinal)
        Spacer(Modifier.height(14.dp))
        Text(step.title, Modifier.semantics { heading() }, color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text(step.about, Modifier.padding(top = 8.dp), Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable private fun ColumnScope.Content(step: SetupStep, assistant: Assistant, steps: List<Boolean>, links: SettingsLinks, go: (SetupStep) -> Unit) {
    when (step) {
        SetupStep.PERMISSIONS -> { Permissions(steps, links); HomeTip() }
        SetupStep.MODEL -> ModelPage(assistant)
        SetupStep.TALKING -> { ListeningSection(assistant); LanguageSection(assistant) }
        SetupStep.PEOPLE -> { OnlyMeSection(assistant); PeopleSection(assistant); VoiceApprovalSection(assistant) }
        SetupStep.HANDS_FREE -> HandsFreeSection(assistant)
        SetupStep.REPLIES -> RepliesSection(assistant)
        SetupStep.MEMORY -> MemoryPage(assistant)
        SetupStep.HABITS -> PreferencesSection(assistant)
        SetupStep.CONTROL -> { PointerSection(assistant); StopSection(assistant) }
        SetupStep.SAFETY -> { AskingSection(assistant); BlockedSection(assistant) }
        SetupStep.UPDATES -> UpdatesSection(assistant)
        SetupStep.PRIVACY -> PrivacyPage(assistant)
        SetupStep.DONE -> Summary(assistant, steps, go)
    }
}

@Composable private fun Summary(assistant: Assistant, steps: List<Boolean>, go: (SetupStep) -> Unit) {
    val now = assistant.settings.now
    Section {
        State("AI model", if (assistant.access.hasModel) now.connection.title else "Needed before I can do anything.", assistant.access.hasModel) { go(SetupStep.MODEL) }
        Line()
        State("Permissions", if (steps.all { it }) "I can see the screen, tap and type." else "Something is still missing.", steps.all { it }) { go(SetupStep.PERMISSIONS) }
    }
    Section(note = "Everything can be changed later in the settings. To see these steps again, open General.") {
        Item("Open me", "Hold Home, or hold my icon and choose Talk")
        if (now.talkKey != TalkKey.OFF) { Line(); Item("Hold to talk", "Volume down, from any app") }
        if (now.wakePhrases.isNotEmpty()) { Line(); Item("Or say", "“${now.wakePhrase}”") }
        Line()
        Item("Stop me", "Say “Stop”, or tap the stop button" + if (now.stopsWithKey) ", or press Volume down twice" else "")
    }
}

@Composable private fun State(title: String, detail: String, isDone: Boolean, fix: () -> Unit) = Item(title, detail) { if (isDone) Done() else TextButton(fix) { Text("Set up") } }

private val SetupStep.title get() = when (this) {
    SetupStep.PERMISSIONS -> "Let me see and tap"
    SetupStep.MODEL -> "Choose my AI model"
    SetupStep.TALKING -> "Talk to me"
    SetupStep.PEOPLE -> "Whose voice I follow"
    SetupStep.HANDS_FREE -> "Open me by voice"
    SetupStep.REPLIES -> "Hear my replies"
    SetupStep.MEMORY -> "What I remember"
    SetupStep.HABITS -> "How you like things done"
    SetupStep.CONTROL -> "My pointer, and stopping me"
    SetupStep.SAFETY -> "When I ask first"
    SetupStep.UPDATES -> "Stay up to date"
    SetupStep.PRIVACY -> "What leaves your phone"
    SetupStep.DONE -> "Say it, and I leap"
}

/** What it is and how it works, in a few plain words. */
private val SetupStep.about get() = when (this) {
    SetupStep.PERMISSIONS -> "I’m ${Brand.NAME}. I work in your apps while you watch. Android asks you before an app may see the screen, tap or listen, and you can take it back at any time."
    SetupStep.MODEL -> "The AI model does my thinking. It gets your request and what is on your screen, and decides each step. Use a plan you have, or an API key."
    SetupStep.TALKING -> "Just speak, and I start when you pause. Choose whether I listen as soon as I open, only while you hold the microphone, or let you type."
    SetupStep.PEOPLE -> "I can learn how you sound and ignore everybody else. I also judge whether words were meant for me or for someone in the room."
    SetupStep.HANDS_FREE -> "Say a phrase, such as “Hey buddy”, and I open and listen, without a touch. This is optional."
    SetupStep.REPLIES -> "I can read my replies to you, and you can talk over me. Choose a voice and press Play to hear it."
    SetupStep.MEMORY -> "I can learn what you like and how you want things done, so you don’t have to repeat it. You can remove anything here."
    SetupStep.HABITS -> "Tell me in your own words what I should always keep in mind. I read it with every request."
    SetupStep.CONTROL -> "I tap and type as you would, in the apps you already use. You can take over or stop me at any moment."
    SetupStep.SAFETY -> "Before I send, buy, delete, install or share something, I ask you. You can also name apps that I must never control."
    SetupStep.UPDATES -> "I can look for new versions. Your settings and permissions stay."
    SetupStep.PRIVACY -> "This is what I send, what I keep and what I never touch. There is nothing to set here."
    SetupStep.DONE -> "That’s everything. Open me and tell me what you need. You can stop or redirect me at any time."
}

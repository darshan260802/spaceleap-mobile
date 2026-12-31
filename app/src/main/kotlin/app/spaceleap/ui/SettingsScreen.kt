package app.spaceleap.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.spaceleap.Assistant
import app.spaceleap.Updater
import app.spaceleap.core.Brand
import app.spaceleap.core.SetupStep

/** `word` is what the page is called in commands. The same six pages as on the Mac. */
enum class Page(val word: String, val title: String, val about: String, internal val icon: ImageVector) {
    GENERAL("general", "General", "Your preferences, updates, permissions", Icons.Sliders),
    VOICE("voice", "Voice", "Listening, spoken replies, hands-free", Icons.Voice),
    MEMORY("memory", "Memory", "What it knows about you and has learned", Icons.Memory),
    MODEL("model", "Model", "The AI it thinks with", Icons.Spark),
    CONTROL("control", "Control", "Pointer, stopping it, asking first", Icons.Pointer),
    PRIVACY("privacy", "Privacy", "What is sent and what stays here", Icons.Shield);

    companion object { fun of(word: String?) = entries.firstOrNull { it.word == word } }
}

/** `setup` is the step the setup begins with, or null once it is over. */
@Composable fun SettingsScreen(assistant: Assistant, visits: Int, page: Page?, go: (Page?) -> Unit, links: SettingsLinks, setup: SetupStep? = null, endSetup: () -> Unit = {}) {
    // Read again on every visit, because the permissions are given elsewhere.
    val steps = remember(visits, assistant.hasControl) { listOf(assistant.hasMicrophone, assistant.hasControl, assistant.isDefaultAssistant) }
    if (setup != null) return SetupScreen(assistant, steps, links, setup, endSetup)
    val home = rememberScrollState()
    StatusSymbols(isOverSky = page == null && home.value < with(LocalDensity.current) { skyHeight.toPx() })
    BackHandler(page != null) { go(null) }
    AnimatedContent(page, Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), transitionSpec = {
        // Deeper comes in from the right and goes back there, as in the phone's own settings.
        val way = if (targetState != null) 1 else -1
        (slideInHorizontally { way * it / 6 } + fadeIn()) togetherWith (slideOutHorizontally { -way * it / 6 } + fadeOut())
    }, label = "page") { shown ->
        Column(Modifier.fillMaxSize().verticalScroll(if (shown == null) home else rememberScrollState()).imePadding().navigationBarsPadding()) {
            if (shown == null) Home(assistant, steps, go, links) else {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp, 12.dp, 20.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    SymbolButton("Back", Icons.Back) { go(null) }
                    Text(shown.title, Modifier.padding(start = 4.dp).semantics { heading() }, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                }
                Cards {
                    when (shown) {
                        Page.GENERAL -> GeneralPage(assistant, links) { Permissions(steps, links) }
                        Page.VOICE -> VoicePage(assistant)
                        Page.MEMORY -> MemoryPage(assistant)
                        Page.MODEL -> ModelPage(assistant)
                        Page.CONTROL -> ControlPage(assistant)
                        Page.PRIVACY -> PrivacyPage(assistant)
                    }
                }
            }
        }
    }
}

@Composable internal fun Cards(content: @Composable ColumnScope.() -> Unit) = Column(Modifier.padding(16.dp, 16.dp, 16.dp, 28.dp), Arrangement.spacedBy(24.dp), content = content)

@Composable private fun Home(assistant: Assistant, steps: List<Boolean>, go: (Page?) -> Unit, links: SettingsLinks) {
    val isReady = steps[0] && steps[1] && assistant.access.hasModel
    Header(isReady, assistant::summon)
    Cards {
        // Only while something is missing. Afterwards they are found under General.
        if (false in steps) Permissions(steps, links)
        Section {
            for (page in Page.entries) {
                if (page != Page.entries.first()) Line()
                val news = when {
                    page == Page.GENERAL && assistant.updater.state is Updater.State.Available -> "A new version is available"
                    page == Page.MODEL && !assistant.access.hasModel -> "Choose one to get started"
                    else -> null
                }
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { go(page) }.heightIn(min = 72.dp).padding(20.dp, 10.dp, 16.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(page.icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurface)
                    Column(Modifier.weight(1f).padding(start = 18.dp, end = 12.dp)) {
                        Text(page.title, style = MaterialTheme.typography.titleMedium)
                        Note(news ?: page.about, isProblem = news != null)
                    }
                    Icon(Icons.Next, null, Modifier.size(18.dp), tint = quiet)
                }
            }
        }
        HomeTip()
    }
}

@Composable private fun Header(isReady: Boolean, talk: () -> Unit) = Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(bottomStart = 32.dp, bottomEnd = 32.dp))) {
    Sky(Mood.IDLE)
    Column(Modifier.fillMaxWidth().statusBarsPadding().padding(24.dp, 20.dp, 24.dp, 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Face(if (isReady) Mood.HAPPY else Mood.IDLE, 148.dp, leaps = if (isReady) 1 else 0)
        Text("Say it, and I leap", color = Color.White, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
        Text(if (isReady) "Hold Home, then say what you need. Say “Stop” or tap the stop button at any time." else "I’m ${Brand.NAME}. I work in your apps while you watch. Let’s set up a few things first.",
            Modifier.padding(top = 8.dp, bottom = if (isReady) 20.dp else 0.dp), Color.White.copy(alpha = 0.75f), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
        if (isReady) Box(Modifier.height(52.dp).clip(CircleShape).background(Color.White).clickable(role = Role.Button, onClick = talk).padding(horizontal = 32.dp), contentAlignment = Alignment.Center) {
            Text("Talk", color = Color.Black, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
        }
    }
}

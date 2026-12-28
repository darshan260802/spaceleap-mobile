package app.spaceleap.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.spaceleap.Phase

/** Everything the pill shows, so it can be drawn without a running assistant. */
data class PillState(
    val phase: Phase = Phase.Idle,
    val isThinking: Boolean = false,
    val isListening: Boolean = false,
    /** What is being said right now. */
    val words: String = "",
    val request: String = "",
    val hint: String? = null,
    /** Something heard that wasn't a request, shown for a moment. */
    val passing: String? = null,
    /** How to talk, while the microphone waits to be held. */
    val talkHint: String? = null,
    val leaps: Int = 0,
)

interface PillActions {
    fun tapMicrophone()
    /** It is being held to talk. Whoever draws the pill notices when it is let go of. */
    fun holdMicrophone()
    fun stop()
    fun close()
    fun decide(isAllowed: Boolean)
    fun send(text: String)
}

/** With one line in it. */
val pillHeight = 64.dp
/** About two lines beside the buttons. */
private const val SHORT = 32
private val faint = Color.White.copy(alpha = 0.68f)
private val horizon = Brush.linearGradient(listOf(Color.White.copy(alpha = 0.42f), Color.White.copy(alpha = 0.1f), Color.White.copy(alpha = 0.26f)))

/** One line for every state: the face, what is happening, and one or two round buttons. Typing happens in the same line. */
@Composable fun Pill(state: PillState, level: () -> Float, isTyping: Boolean, setTyping: (Boolean) -> Unit, actions: PillActions, modifier: Modifier = Modifier) {
    val mood = when {
        isTyping -> Mood.TYPING
        state.words.isNotEmpty() -> Mood.LISTENING
        else -> when (val phase = state.phase) {
            Phase.Idle -> if (state.isListening) Mood.LISTENING else Mood.IDLE
            is Phase.Working -> if (state.isThinking) Mood.THINKING else Mood.WORKING
            Phase.Paused -> Mood.PAUSED
            is Phase.Confirming, is Phase.Asking -> Mood.ASKING
            is Phase.Finished -> if (phase.isGood) Mood.HAPPY else Mood.SAD
        }
    }
    val isLong = state.words.isEmpty() && when (val phase = state.phase) { is Phase.Finished -> phase.text.length > SHORT; is Phase.Asking -> phase.question.length > SHORT; Phase.Idle -> (state.idle?.length ?: 0) > SHORT; else -> false }
    val shape = RoundedCornerShape(32.dp)
    SpaceleapTheme(isNight = true) {
        Box(modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().clip(shape).border(1.dp, horizon, shape)) {
                Sky(mood)
                Column(Modifier.animateContentSize(spring(0.86f, Spring.StiffnessMediumLow)).padding(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Face(mood, 48.dp, leaps = state.leaps, level = level)
                        Box(Modifier.weight(1f)) { if (isTyping) Field(state.phase) { text -> setTyping(false); if (text.isNotBlank()) actions.send(text) } else Message(state) }
                        if (!isTyping && !isLong) Buttons(state, level, actions, startTyping = { setTyping(true) })
                    }
                    // Long answers get the whole width, and the buttons a line of their own.
                    if (!isTyping && isLong) Box(Modifier.align(Alignment.End)) { Buttons(state, level, actions, startTyping = { setTyping(true) }) }
                    if (state.phase is Phase.Confirming && !isTyping) Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Choice("Don’t allow", isMain = false, Modifier.weight(1f)) { actions.decide(false) }
                        Choice("Allow", isMain = true, Modifier.weight(1f)) { actions.decide(true) }
                    }
                }
            }
            ListeningGlow(state.isListening && !isTyping, 32.dp, level)
        }
    }
}

/** What an idle pill says, apart from its usual words. */
private val PillState.idle get() = hint ?: passing?.let { "“$it”" } ?: talkHint.takeIf { !isListening }

@Composable private fun Message(state: PillState) {
    val said = state.words
    // Words from before the last pause stay visible, so it is clear they were heard.
    if (said.isNotEmpty() && state.phase !is Phase.Confirming) {
        val before = if (state.phase is Phase.Working && state.request.isNotEmpty()) state.request + " " else ""
        Text(buildAnnotatedString { withStyle(SpanStyle(color = faint)) { append(before) }; append(said) }, style = line, maxLines = 3, overflow = TextOverflow.StartEllipsis)
        return
    }
    val (text, note) = when (val phase = state.phase) {
        Phase.Idle -> (state.idle ?: if (state.isListening) "Where to?" else "Ready to leap") to null
        is Phase.Working -> phase.step to state.request
        Phase.Paused -> "Your turn. I’ll wait." to state.request
        is Phase.Confirming -> "${phase.reason}?" to state.hint
        is Phase.Asking -> phase.question to state.hint
        is Phase.Finished -> phase.text to (state.hint ?: state.passing?.let { "“$it”" })
    }
    val isResult = state.phase is Phase.Finished
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        AnimatedContent(text, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "message") { shown ->
            Text(shown, Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState(), enabled = isResult).padding(vertical = if (isResult) 4.dp else 0.dp),
                color = if (state.phase == Phase.Idle) faint else Color.White, style = line,
                fontWeight = if (isResult || state.phase == Phase.Idle) FontWeight.Normal else FontWeight.Medium, maxLines = if (isResult) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis)
        }
        if (!note.isNullOrEmpty()) Text(note, color = faint, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private val line @Composable get() = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.5.sp, lineHeight = 22.sp, color = Color.White)

@Composable private fun Field(phase: Phase, submit: (String) -> Unit) {
    var draft by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val style: TextStyle = line
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (draft.isEmpty()) Text(when (phase) { Phase.Idle -> "Where to?"; is Phase.Asking -> "Your answer"; is Phase.Finished -> "Where next?"; else -> "Add or change something" }, style = style, color = faint)
            // Some keyboards, and all physical ones, start a new line instead of sending.
            BasicTextField(draft, { if (it == draft + "\n") submit(draft) else draft = it },Modifier.fillMaxWidth().focusRequester(focus), textStyle = style, cursorBrush = SolidColor(Color.White), maxLines = 5,
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { submit(draft) }))
        }
        Round(if (draft.isBlank()) "Close" else "Send", if (draft.isBlank()) Icons.Close else Icons.Send, isMain = draft.isNotBlank()) { submit(draft) }
    }
}

@Composable private fun Buttons(state: PillState, level: () -> Float, actions: PillActions, startTyping: () -> Unit) = Row {
    if (state.phase !is Phase.Confirming && !(state.phase.isRunning && state.phase !is Phase.Asking)) Round("Type instead", Icons.Keyboard, onClick = startTyping)
    Talk(state.isListening, level, actions)
    if (state.phase.isRunning) Round("Stop", Icons.Stop, onClick = actions::stop) else Round("Close", Icons.Close, onClick = actions::close)
}

/** A tap turns the microphone on or off. Holding it talks for as long as it is held. */
@Composable private fun Talk(isListening: Boolean, level: () -> Float, actions: PillActions) {
    val name = if (isListening) "Stop listening" else "Start listening"
    var isPressed by remember { mutableStateOf(false) }
    val size by animateFloatAsState(if (isPressed) 1.16f else 1f, spring(0.6f, Spring.StiffnessMedium), label = "press")
    Circle(if (isListening) null else Icons.Microphone, isMain = false, Modifier.graphicsLayer { scaleX = size; scaleY = size }.semantics { role = Role.Button; contentDescription = name; onClick { actions.tapMicrophone(); true } }.pointerInput(actions) {
        awaitEachGesture {
            awaitFirstDown().consume()
            isPressed = true
            try {
                // Null when it is still down after that time, false when the touch turned into something else.
                val isTap = withTimeoutOrNull(350) { waitForUpOrCancellation()?.also { it.consume() } != null }
                if (isTap == true) actions.tapMicrophone()
                if (isTap != null) return@awaitEachGesture
                actions.holdMicrophone()
                do { val event = awaitPointerEvent().also { event -> event.changes.forEach { it.consume() } } } while (event.changes.any { it.pressed })
            } finally { isPressed = false }
        }
    }) { if (isListening) Waves(level) }
}

@Composable private fun Round(name: String, icon: ImageVector, isMain: Boolean = false, onClick: () -> Unit) =
    Circle(icon, isMain, Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = name })

/** The circle is 36 wide to keep the line calm, and the area that can be touched is larger. */
@Composable private fun Circle(icon: ImageVector?, isMain: Boolean, modifier: Modifier, content: @Composable () -> Unit = {}) {
    Box(Modifier.size(42.dp, 48.dp).then(modifier), contentAlignment = Alignment.Center) {
        Box(Modifier.size(36.dp).background(if (isMain) Color.White else Color.White.copy(alpha = 0.12f), CircleShape), contentAlignment = Alignment.Center) {
            if (icon != null) androidx.compose.material3.Icon(icon, null, Modifier.size(19.dp), tint = if (isMain) Color.Black else Color.White)
            content()
        }
    }
}

@Composable private fun Choice(name: String, isMain: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.height(48.dp).clip(CircleShape).background(if (isMain) Color.White else Color.White.copy(alpha = 0.14f)).clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Text(name, color = if (isMain) Color.Black else Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp)
    }
}

/** Shows that it hears the user. The bars move with the real loudness. */
@Composable private fun Waves(level: () -> Float) = Row(Modifier.height(20.dp), Arrangement.spacedBy(2.5.dp), Alignment.CenterVertically) {
    val loud by animateFloatAsState(level(), spring(stiffness = Spring.StiffnessMedium), label = "level")
    for (part in listOf(0.45f, 0.8f, 1f, 0.7f, 0.4f)) Box(Modifier.width(2.5.dp).height(18.dp).graphicsLayer { scaleY = 0.22f + 0.78f * loud * part }.background(Color.White, CircleShape))
}

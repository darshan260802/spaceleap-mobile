package app.spaceleap.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.spaceleap.Assistant
import app.spaceleap.core.Brand
import app.spaceleap.core.Fact
import kotlinx.coroutines.launch

// What Spaceleap knows about its user, all of it, so nothing is kept that can't be seen and removed.

/** How many are listed until more are asked for. */
private const val SHOWN = 30

@Composable internal fun MemoryPage(assistant: Assistant) {
    val now = assistant.settings.now
    val memory = assistant.memory
    val all = memory.all
    val scope = rememberCoroutineScope()
    Section(note = "Kept on this phone only. What fits a request goes to your AI model with it. Passwords, codes and card numbers are never kept.") {
        Toggle("Get to know me", "Learns what you like and how you want things done, so you don’t have to repeat it. You can also say “Remember that…” or “Forget that…”.", now.remembers) { on -> assistant.change { it.copy(remembers = on) } }
        Line()
        Toggle("Learn shortcuts", "Repeats a request that worked at once, without waiting for the AI model.", now.learnsTasks) { on -> assistant.change { it.copy(learnsTasks = on) } }
        memory.problem?.let { Note("New things couldn’t be saved: $it", Modifier.padding(20.dp, 0.dp, 20.dp, 16.dp), isProblem = true) }
    }
    if (memory.details.isNotEmpty()) Section("Your details", note = "Encrypted with a key that this phone’s own hardware guards. Your AI model gets them only when a task needs them.") {
        Rows(memory.details) { detail -> Item(detail.label.replaceFirstChar(Char::uppercase), detail.value) { Forget(detail.label) { scope.launch { memory.forgetDetail(detail.label) } } } }
    }
    About(assistant)
    if (all.ways.isNotEmpty()) Section("How you want things done", note = "It follows these steps instead of finding its own.") {
        Rows(all.ways.asReversed()) { way ->
            Item(way.task.replaceFirstChar(Char::uppercase), way.steps.mapIndexed { index, step -> "${index + 1}. $step" }.joinToString("\n")) { Forget(way.task) { memory.remove(way.id) } }
        }
    }
    if (assistant.shortcuts.all.isNotEmpty() || assistant.shortcuts.note != null) Section("Shortcuts it found", note = assistant.shortcuts.note?.let { "Nothing was learned from the last request, because $it." }) {
        if (assistant.shortcuts.all.isEmpty()) Item("None yet", "It learns one when a request with clear steps worked the first time.")
        Rows(assistant.shortcuts.all.asReversed()) { lesson -> Item(lesson.title, "${lesson.steps.size} ${if (lesson.steps.size == 1) "step" else "steps"}, by heart") { Forget(lesson.title) { assistant.shortcuts.forget(lesson.id) } } }
    }
    var isAsking by remember { mutableStateOf(false) }
    Section {
        if (all.diary.isNotEmpty()) {
            Item("Past requests", "${all.diary.size} kept, so you can ask “What did I do yesterday?” Only what you asked for, never what was on the screen.") { TextButton(memory::clearDiary) { Text("Clear") } }
            Line()
        }
        Item("Forget everything", "Removes all of the above.") { TextButton({ isAsking = true }) { Text("Forget") } }
    }
    if (isAsking) AlertDialog({ isAsking = false }, title = { Text("Forget everything?") }, text = { Text("Your details, what it learned about you, how you want things done and its shortcuts are removed. This can’t be undone.") },
        confirmButton = { TextButton({ isAsking = false; assistant.forgetEverything() }) { Text("Forget everything") } }, dismissButton = { TextButton({ isAsking = false }) { Text("Keep") } })
}

@Composable private fun About(assistant: Assistant) {
    val facts = assistant.memory.all.facts
    var search by remember { mutableStateOf("") }
    var edited by remember { mutableStateOf<Fact?>(null) }
    if (facts.isEmpty()) return Section("About you") { Item("Nothing yet", "Tell it something, such as “Remember that I prefer window seats”.") }
    Section("About you", note = "Tap one to change it.") {
        if (facts.size > 8) OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth().padding(16.dp, 14.dp, 16.dp, 6.dp), placeholder = { Text("Search ${facts.size} facts") }, singleLine = true, shape = RoundedCornerShape(16.dp))
        val words = search.lowercase().split(" ").filter(String::isNotEmpty)
        val found = facts.asReversed().filter { fact -> words.all { it in "${fact.text} ${fact.topics}".lowercase() } }
        if (found.isEmpty()) Item("Nothing fits “$search”")
        Rows(found) { fact -> Item(fact.text, modifier = Modifier.clickable(onClickLabel = "Change") { edited = fact }) { Forget(fact.text) { assistant.memory.remove(fact.id) } } }
    }
    edited?.let { fact -> Change(assistant, fact) { edited = null } }
}

@Composable private fun Change(assistant: Assistant, fact: Fact, close: () -> Unit) {
    var text by remember(fact) { mutableStateOf(fact.text) }
    var isRefused by remember(fact) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(close, title = { Text("Change it") }, text = {
        OutlinedTextField(text, { text = it; isRefused = false }, isError = isRefused, supportingText = if (isRefused) { { Text("${Brand.NAME} doesn’t keep passwords, codes or contact details here.") } } else null, shape = RoundedCornerShape(16.dp))
    }, confirmButton = { TextButton({ scope.launch { if (assistant.memory.edit(fact.id, text)) close() else isRefused = true } }, enabled = text.isNotBlank()) { Text("Save") } }, dismissButton = { TextButton(close) { Text("Cancel") } })
}

/** Rows with lines between them. A long list shows its first part, and the rest when asked. */
@Composable private fun <T> Rows(all: List<T>, row: @Composable (T) -> Unit) {
    var shown by remember { mutableStateOf(SHOWN) }
    all.take(shown).forEachIndexed { index, one -> if (index > 0) Line(); row(one) }
    if (all.size > shown) { Line(); Item("${all.size - shown} more", modifier = Modifier.clickable { shown += SHOWN * 2 }) }
}

@Composable private fun Forget(what: String, action: () -> Unit) = SymbolButton("Forget $what", Icons.Close, tint = quiet, onClick = action)

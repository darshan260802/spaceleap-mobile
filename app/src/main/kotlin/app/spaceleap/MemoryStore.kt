package app.spaceleap

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.spaceleap.core.CommandError
import app.spaceleap.core.Instant
import app.spaceleap.core.Lesson
import app.spaceleap.core.LocalPlan
import app.spaceleap.core.Meaning
import app.spaceleap.core.Memory
import app.spaceleap.core.MemoryAction
import app.spaceleap.core.Notes
import app.spaceleap.core.PersonalDetail
import app.spaceleap.core.Remembered
import app.spaceleap.providers.Secrets
import java.io.File
import java.nio.channels.FileChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

/** One file of what the user would hate to lose. It never leaves the phone, not even in a backup. */
private class Kept<T>(context: Context, name: String, private val serializer: KSerializer<T>) {
    private val file = File(context.noBackupFilesDir, name)

    fun read(): T? {
        val text = file.takeIf(File::exists)?.readText() ?: return null
        // Set aside instead of written over, so nothing learned is lost for good.
        return runCatching { json.decodeFromString(serializer, text) }.getOrElse { file.renameTo(File(file.path + ".damaged-${System.currentTimeMillis()}")); null }
    }

    /** Written beside the old one first, so a crash never leaves half a file. */
    fun write(value: T) {
        val next = File(file.path + ".new")
        next.writeText(json.encodeToString(serializer, value))
        next.renameTo(file)
    }
}

/**
 * What Spaceleap knows about its user. Reading, finding and learning happen one after the other on a thread of their own, never on the one that
 * draws. The properties are for the interface.
 */
class MemoryStore(private val context: Context, private val scope: CoroutineScope, private val secrets: Secrets) {
    var all by mutableStateOf(Remembered()); private set
    var details by mutableStateOf(emptyList<PersonalDetail>()); private set
    var problem by mutableStateOf<String?>(null); private set
    /** Every request the user taught a way of their own for. */
    private var taught = emptySet<String>()
    /** Also tells English from other languages. */
    @Volatile private var meaning: Meaning? = null

    private val thread = Dispatchers.IO.limitedParallelism(1)
    private val file = Kept(context, "memory.json", Remembered.serializer())
    private val loaded by lazy {
        // Without the model, entries are still found by their words.
        meaning = runCatching { load() }.getOrNull()
        details = secrets.read(DETAILS).takeIf(String::isNotEmpty)?.let { runCatching { json.decodeFromString<List<PersonalDetail>>(it) }.getOrNull() }.orEmpty()
        Memory(file.read() ?: Remembered(), meaning).also(::show)
    }

    private fun load(): Meaning {
        val table = context.assets.openFd("memory/meaning.bin").use { asset -> asset.createInputStream().channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length) }
        return Meaning(table, context.assets.open("memory/words.txt").bufferedReader().readText().split("\n"))
    }

    private fun show(memory: Memory) { all = memory.all; taught = memory.taught }

    fun prepare() { scope.launch(thread) { loaded } }

    private suspend fun <T> use(action: (Memory) -> T): T = withContext(thread) { action(loaded) }

    /** Saves whatever `action` changed. */
    private suspend fun <T> change(action: (Memory) -> T): T = use { memory ->
        try { action(memory) } finally { show(memory); problem = runCatching { file.write(memory.all) }.exceptionOrNull()?.let { it.message ?: "the storage is full" } }
    }

    /** True until the list is loaded, and for texts that are mostly English words. */
    fun isEnglish(text: String): Boolean {
        val known = meaning ?: return true
        val words = text.split(Regex("[^\\p{L}\\p{M}\\p{N}']+")).filter(String::isNotEmpty).map { it.substringBefore('\'') }
        return words.count { !known.knows(it) } * 5 < words.size.coerceAtLeast(1) * 2
    }

    fun hasWay(request: String) = Instant.normal(request) in taught

    // For a task

    /** `recent` is when the first request the task already knows about was made. */
    suspend fun notes(task: String, recent: Long): Notes = use { it.notes(task, recent) }.copy(details = details.map(PersonalDetail::label))
    suspend fun search(words: String): Notes = use { it.search(words) }
    suspend fun savedDetails(): List<PersonalDetail> = use { details }

    /** Returns what went wrong, in words for the model, or null. */
    suspend fun perform(action: MemoryAction): String? = try {
        when (action) {
            is MemoryAction.Remember -> change { it.remember(action.text, action.topics) }
            is MemoryAction.Learn -> change { it.learn(action.task, action.steps) }
            is MemoryAction.Forget -> if (details.any { it.label.equals(action.words, ignoreCase = true) }) forgetDetail(action.words.lowercase()) else change { it.forget(action.words) }
        }
        null
    } catch (error: CommandError) { error.message }

    /** Notes a finished request, and which entries it could use. */
    suspend fun finished(request: String, worked: Boolean, used: Set<String>) = change { it.note(request, worked); it.touch(used) }

    /** Only call this once the user has said yes. */
    suspend fun save(new: List<PersonalDetail>) = use { keep(details.filterNot { old -> new.any { it.label == old.label } } + new) }
    suspend fun forgetDetail(label: String) = use { keep(details.filterNot { it.label == label }) }

    private fun keep(new: List<PersonalDetail>) {
        secrets.write(DETAILS, if (new.isEmpty()) "" else json.encodeToString(new))
        details = new
    }

    // By hand

    fun remove(id: String) { scope.launch { change { it.remove(id) } } }
    /** False when the new words may not be kept, such as a password. */
    suspend fun edit(id: String, text: String): Boolean = change { it.change(id, text) }
    fun clearDiary() { scope.launch { change(Memory::clearDiary) } }
    fun forgetEverything() { scope.launch { use { keep(emptyList()) }; change(Memory::removeAll) } }

    private companion object { const val DETAILS = "personal-details" }
}

/** Requests Spaceleap can repeat without the model. */
class Shortcuts(context: Context, private val scope: CoroutineScope) {
    private val file = Kept(context, "shortcuts.json", ListSerializer(Lesson.serializer()))
    var all by mutableStateOf(file.read().orEmpty()); private set
    /** Why the last task wasn't learned. */
    var note by mutableStateOf<String?>(null)

    /** Every shortcut that fits, most specific first. Which one suits the screen is decided when the task starts. */
    fun plans(request: String): List<LocalPlan> = all.sortedWith(compareByDescending<Lesson> { it.startSite != null }.thenByDescending { it.pattern.length }).mapNotNull { it.plan(request) }

    fun add(lesson: Lesson) = keep((all.filterNot { it.id == lesson.id } + lesson).takeLast(200))
    fun forget(id: String) = keep(all.filterNot { it.id == id })
    fun forgetAll() = keep(emptyList())

    private fun keep(new: List<Lesson>) {
        all = new
        scope.launch(Dispatchers.IO) { file.write(new) }
    }
}

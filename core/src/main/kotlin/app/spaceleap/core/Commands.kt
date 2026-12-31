package app.spaceleap.core

import java.net.URI

sealed interface Target {
    data class Element(val id: String) : Target
    /** A position in the picture, with the model's own words for what is there. */
    data class Spot(val at: Point, val label: String) : Target
}

enum class TapKind(val word: String) { TAP("tap"), DOUBLE("double"), HOLD("hold") }
enum class Direction { UP, DOWN, LEFT, RIGHT }
enum class Expectation { SCREEN, TEXT, GONE }

enum class PhoneKey(val word: String, val title: String) {
    BACK("back", "Going back"), HOME("home", "Going home"), RECENTS("recents", "Opening recent apps"), ENTER("enter", "Pressing Enter"),
    NOTIFICATIONS("notifications", "Opening notifications"), QUICK_SETTINGS("quicksettings", "Opening quick settings"), HIDE_KEYBOARD("hidekeyboard", "Hiding the keyboard"),
}

sealed interface Command {
    data class Tap(val kind: TapKind, val target: Target) : Command
    data class Drag(val from: Target, val to: Target) : Command
    data class Scroll(val direction: Direction, val times: Int, val target: Target?) : Command
    data class Type(val text: String, val into: String?) : Command
    data class Fill(val text: String, val into: String) : Command
    data class Key(val key: PhoneKey) : Command
    data class Open(val app: String) : Command
    data class Url(val address: String) : Command
    /** A close-up of one area, or the whole screen when a turn came without a picture. */
    data class Look(val area: Rect?) : Command
    data class Wait(val milliseconds: Long) : Command
    data class Expect(val kind: Expectation, val text: String) : Command
    data class Say(val text: String) : Command
    data class Ask(val text: String) : Command
    /** Replies to a question, where nothing needs doing. */
    data class Answer(val text: String) : Command
    data class Done(val text: String) : Command
    data class Fail(val text: String) : Command
    /** The words weren't meant for Spaceleap. */
    data object Ignore : Command
    /** Something about Spaceleap itself. */
    data class Own(val action: OwnAction) : Command
    /** Keeps or drops something for later tasks. */
    data class Memorize(val action: MemoryAction) : Command
    /** Personal details to keep, once the user has said yes. */
    data class Save(val details: List<PersonalDetail>) : Command
    /** Asks for the values of the saved personal details, or for what is remembered about something. */
    data class Recall(val words: String?) : Command
    /** Shows something over the screen, or takes it away. */
    data class Show(val mark: Mark) : Command
    data object Clear : Command
    /** Waits until the user has done the step they were shown. */
    data object Watch : Command
    /** The user wants something drawn, which has its own tool. */
    data object Draw : Command
    /** One smooth line on the canvas of the app in front, with the tool that is selected there. */
    data class Stroke(val points: List<Point>) : Command
    /** Fills the area inside these corners with that tool. `gap` is the distance between its lines. */
    data class Shade(val corners: List<Point>, val gap: Double) : Command

    val targets: List<Target>
        get() = when (this) {
            is Tap -> listOf(target)
            is Drag -> listOf(from, to)
            is Scroll -> listOfNotNull(target)
            is Type -> listOfNotNull(into?.let(Target::Element))
            is Fill -> listOf(Target.Element(into))
            else -> emptyList()
        }

    /** After these a different app in front is expected rather than a surprise. */
    val canSwitchApp get() = this is Open || this is Url || this is Tap || this is Key

    /** Short text for the pill. Typed content is left out on purpose. */
    fun summary(snapshot: Snapshot): String {
        fun name(target: Target) = when (target) {
            // A row's name comes first, and its details after a comma.
            is Target.Element -> snapshot.element(target.id)?.let { it.label.substringBefore(", ").ifEmpty { it.role } }?.take(40) ?: target.id
            is Target.Spot -> target.label
        }
        return when (this) {
            is Tap -> when (kind) { TapKind.HOLD -> "Holding "; else -> "Tapping " } + name(target)
            is Drag -> "Dragging ${name(from)}"
            is Scroll -> "Scrolling ${direction.name.lowercase()}"
            is Type, is Fill -> "Typing"
            is Key -> key.title
            is Open -> "Opening $app"
            is Url -> "Opening ${Site.name(address) ?: "link"}"
            is Look -> "Looking closer"
            is Wait, is Expect -> "Waiting"
            is Say -> text
            is Ask -> text
            is Answer -> text
            is Done -> text
            is Fail -> text
            is Memorize -> if (action is MemoryAction.Forget) "Forgetting" else "Remembering"
            is Save -> "Remembering"
            is Recall -> if (words == null) "Looking up your details" else "Thinking back"
            is Show -> mark.summary()
            Clear -> "Clearing"
            Watch -> "Your turn. I’ll watch."
            Draw -> "Drawing"
            is Stroke, is Shade -> "Drawing in ${snapshot.appName}"
            Ignore -> "Ignoring"
            is Own -> when (action) { is OwnAction.Change -> "Changing my settings"; is OwnAction.OpenPage -> "Opening my settings"; OwnAction.Update -> "Looking for a new version" }
        }
    }
}

class CommandError(message: String) : Exception(message) {
    override val message: String get() = super.message!!
}

data class ParsedLine(val source: String, val command: Command?, val error: String?)

object CommandParser {
    private data class Token(val text: String, val isQuoted: Boolean)

    fun parse(line: String): Command {
        val tokens = ArrayDeque(tokenize(line))
        val name = tokens.removeFirstOrNull()?.takeIf { !it.isQuoted }?.text?.lowercase() ?: throw CommandError("expected a command")

        fun word() = tokens.removeFirstOrNull()?.takeIf { !it.isQuoted }?.text ?: throw CommandError("$name: missing value")
        fun text() = tokens.removeFirstOrNull()?.takeIf { it.isQuoted }?.text ?: throw CommandError("$name: expected quoted text")
        fun target(): Target {
            val value = word()
            if (isElement(value)) return Target.Element(value)
            val place = numbers(value)?.takeIf { it.size == 2 } ?: throw CommandError("$name: unknown target $value")
            val label = tokens.firstOrNull()?.takeIf { it.isQuoted && it.text.isNotBlank() } ?: throw CommandError("$name: positions need a quoted description")
            tokens.removeFirst()
            return Target.Spot(Point(place[0], place[1]), label.text)
        }

        val command = when (name) {
            "tap", "click" -> Command.Tap(TapKind.TAP, target())
            "double" -> Command.Tap(TapKind.DOUBLE, target())
            "hold", "longpress" -> Command.Tap(TapKind.HOLD, target())
            "drag" -> {
                val from = target()
                if (tokens.firstOrNull() == Token("to", false)) tokens.removeFirst()
                Command.Drag(from, target())
            }
            "scroll" -> {
                val way = word().uppercase()
                val direction = Direction.entries.firstOrNull { it.name == way } ?: throw CommandError("scroll: use up, down, left or right")
                val times = tokens.firstOrNull()?.takeIf { !it.isQuoted }?.text?.toIntOrNull()?.also { tokens.removeFirst() } ?: 1
                Command.Scroll(direction, times.coerceIn(1, 10), if (tokens.isEmpty()) null else target())
            }
            "type" -> {
                val id = tokens.firstOrNull()?.takeIf { !it.isQuoted }?.text
                if (id != null) { if (!isElement(id)) throw CommandError("type: unknown target $id"); tokens.removeFirst() }
                Command.Type(text(), id)
            }
            "fill" -> {
                val id = word()
                if (!isElement(id)) throw CommandError("fill: unknown target $id")
                Command.Fill(text(), id)
            }
            "key" -> {
                val value = word().lowercase().let { if (it == "return") "enter" else it }
                Command.Key(PhoneKey.entries.firstOrNull { it.word == value } ?: throw CommandError("key: use ${PhoneKey.entries.joinToString(", ") { it.word }}"))
            }
            "open" -> Command.Open(text())
            "url" -> Command.Url(text())
            "look" -> Command.Look(if (tokens.isEmpty()) null else area(word()) ?: throw CommandError("look: use X,Y,X2,Y2"))
            "wait" -> Command.Wait(word().toLongOrNull()?.takeIf { it > 0 }?.coerceAtMost(5000) ?: throw CommandError("wait: use milliseconds"))
            "expect" -> {
                val kind = word().uppercase()
                Command.Expect(Expectation.entries.firstOrNull { it.name == kind } ?: throw CommandError("expect: use screen, text or gone"), text())
            }
            "say" -> Command.Say(text())
            "ask" -> Command.Ask(text())
            "answer" -> Command.Answer(text())
            "done" -> Command.Done(if (tokens.isEmpty()) "Done" else text())
            "fail" -> Command.Fail(text())
            "ignore" -> Command.Ignore
            "remember" -> Command.Memorize(MemoryAction.Remember(text(), if (tokens.isEmpty()) "" else text()))
            "forget" -> Command.Memorize(MemoryAction.Forget(text()))
            "learn" -> {
                val task = text()
                Command.Memorize(MemoryAction.Learn(task, generateSequence { if (tokens.isEmpty()) null else text() }.flatMap { it.split(';', '\n') }.map(String::trim).toList()))
            }
            "save" -> Command.Save(PersonalDetail.checked(generateSequence { if (tokens.isEmpty()) null else PersonalDetail(text(), text()) }.toList()))
            "recall" -> Command.Recall(if (tokens.isEmpty()) null else text())
            "point", "circle", "box" -> {
                val shape = Mark.Shape.valueOf(name.uppercase()); val value = word()
                val place = if (isElement(value)) Mark.Place.Element(value) else Mark.Place.Area(area(value) ?: throw CommandError("$name: use an id, or the edges X,Y,X2,Y2"))
                Command.Show(Mark.Around(shape, place, text()))
            }
            "grid" -> {
                val size = word().lowercase().split('x').mapNotNull(String::toIntOrNull)
                if (size.size != 2 || size.any { it !in 1..20 }) throw CommandError("grid: use columns and rows, such as grid 3x3")
                Command.Show(Mark.Grid(size[0], size[1]))
            }
            "write" -> {
                val (grid, cell) = word().split('.').let { it.first() to it.getOrNull(1)?.toIntOrNull() }
                Command.Show(Mark.Write(grid, cell ?: throw CommandError("write: use a square such as g1.5"), text().take(12)))
            }
            "erase" -> Command.Show(Mark.Erase(word()))
            "clear" -> Command.Clear
            "watch" -> Command.Watch
            // Whatever follows would be guesswork. The drawing tool works positions out.
            "draw" -> { tokens.clear(); Command.Draw }
            "stroke", "shade" -> {
                val gap = if (name == "shade") word().toDoubleOrNull()?.takeIf { it > 0 } ?: throw CommandError("shade: begin with the distance between the lines, such as shade 12 X,Y X,Y X,Y") else 0.0
                val points = generateSequence { if (tokens.isEmpty()) null else word() }.map { spot -> numbers(spot)?.takeIf { it.size == 2 }?.let { Point(it[0], it[1]) } ?: throw CommandError("$name: use points such as 300,220") }.toList()
                val least = if (name == "shade") 3 else 2
                if (points.size !in least..200) throw CommandError("$name: give $least to 200 points as X,Y")
                if (name == "shade") Command.Shade(points, gap) else Command.Stroke(points)
            }
            "set" -> Command.Own(OwnAction.Change(word().lowercase(), (if (tokens.firstOrNull()?.isQuoted == true) text() else word()).take(60)))
            "settings" -> Command.Own(OwnAction.OpenPage(tokens.firstOrNull()?.text?.lowercase()?.takeIf(OwnSettings.pages::contains)?.also { tokens.removeFirst() } ?: "general"))
            "update" -> Command.Own(OwnAction.Update)
            else -> throw CommandError("not a command. Reply only with commands, one per line")
        }
        if (tokens.isNotEmpty()) throw CommandError("$name: unexpected extra text")
        return command
    }

    private fun isElement(value: String) = value.length > 1 && value[0] == 'e' && value.drop(1).all { it in '0'..'9' }

    private fun area(value: String) = numbers(value)?.takeIf { it.size == 4 && it[2] > it[0] && it[3] > it[1] }?.let { (left, top, right, bottom) -> Rect(left, top, right, bottom) }

    private fun numbers(value: String): List<Double>? {
        val parts = value.split(",").map { it.toDoubleOrNull()?.takeIf(Double::isFinite) }
        return if (parts.any { it == null }) null else parts.filterNotNull()
    }

    private fun tokenize(line: String): List<Token> {
        val tokens = mutableListOf<Token>()
        val word = StringBuilder()
        fun flush() { if (word.isNotEmpty()) { tokens += Token(word.toString(), false); word.clear() } }
        var at = 0
        while (at < line.length) {
            val character = line[at++]
            when {
                character == '"' -> {
                    flush()
                    val text = StringBuilder()
                    while (true) {
                        if (at >= line.length) throw CommandError("unfinished text")
                        val next = line[at++]
                        if (next == '"') break
                        if (next != '\\') { text.append(next); continue }
                        if (at >= line.length) throw CommandError("unfinished text")
                        text.append(when (val escaped = line[at++]) { 'n' -> '\n'; 't' -> '\t'; else -> escaped })
                    }
                    tokens += Token(text.toString(), true)
                }
                character.isWhitespace() -> flush()
                else -> word.append(character)
            }
        }
        flush()
        return tokens
    }
}

/** Turns streamed text into commands. A line is released only once its line break arrives, or when the reply ended normally. */
class CommandStream {
    private var buffer = ""

    fun feed(text: String): List<ParsedLine> {
        buffer += text
        val parts = buffer.split('\n')
        buffer = parts.last()
        return parts.dropLast(1).mapNotNull(::line)
    }

    fun finish(): List<ParsedLine> = listOfNotNull(line(buffer)).also { buffer = "" }

    private fun line(raw: String): ParsedLine? {
        val source = raw.trim()
        if (source.isEmpty() || source.startsWith("```")) return null
        return try { ParsedLine(source, CommandParser.parse(source), null) } catch (error: CommandError) { ParsedLine(source, null, error.message) }
    }
}

/** Text as it goes inside a command's quotes. */
fun quoted(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\t", "\\t") + "\""

internal fun hostOf(address: String) = runCatching { URI(address).host?.lowercase() }.getOrNull()

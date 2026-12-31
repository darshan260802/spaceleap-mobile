package app.spaceleap.core

import kotlin.math.hypot

/** Requests to be shown something, or to have something drawn. */
internal object Showing {
    /** Whether the user expects to see where something is, not only to read about it. */
    fun wantsPlace(request: String) = split(request).any { it in setOf("where", "where's", "point", "circle", "highlight", "locate") } || Instant.normal(request).let { "show me where" in it || "show me how" in it || "which button" in it }

    private fun split(request: String) = Instant.normal(request).split(" ")

    /** Words that say nothing about what is being pointed at. */
    private val filler = setOf(
        "this", "that", "one", "here", "there", "it", "is", "it's", "the", "a", "an", "your", "you", "my", "me", "to", "on", "in", "at", "of", "for", "and", "or", "then", "now", "first", "second",
        "third", "next", "last", "step", "click", "press", "tap", "choose", "select", "open", "use", "go", "look", "see", "found", "yes", "button", "icon", "link", "tab", "menu", "field", "box",
        "area", "section", "window", "text", "word", "item", "app", "image", "picture", "with", "1", "2", "3", "4", "5",
    )
    private fun words(text: String) = text.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}']+")).filter { it.isNotEmpty() && it !in filler }
    private fun content(text: String) = words(text).mapTo(HashSet()) { word -> listOf("ing", "ed", "es", "s").firstOrNull { word.length > it.length + 3 && word.endsWith(it) }?.let(word::removeSuffix) ?: word }

    /** A label without the words that say nothing: "OK button here" is about "ok". */
    fun core(label: String) = words(label).joinToString(" ")

    /** True when a label names something and the chosen element shares not one word with it. Small models often write the right label next to the wrong id. */
    fun contradicts(label: String, element: ScreenElement): Boolean {
        val named = content(label)
        val own = content("${element.label} ${element.value} ${element.role}")
        return named.isNotEmpty() && named.none { word -> own.any { it == word || (it.length >= 4 && word.length >= 4 && (it.startsWith(word) || word.startsWith(it))) } }
    }

    /** Something on the list inside the area whose name fits the label. Its outline is exact, a model's is a guess. */
    fun known(label: String, area: Rect, elements: List<ScreenElement>): ScreenElement? {
        val named = content(label)
        val reach = area.grow(maxOf(area.width, area.height) * 0.25 + 24)
        return elements.filter { element ->
            element.frame.center in reach && !element.frame.isEmpty && element.frame.width * element.frame.height <= maxOf(reach.width * reach.height * 1.6, 20_000.0) && content("${element.label} ${element.role}").any(named::contains)
        }.minByOrNull { hypot(it.frame.center.x - area.center.x, it.frame.center.y - area.center.y) }
    }
}

/**
 * Noughts and crosses on a drawn 3x3 board. The user is X. Played here rather than by the model, so moves are instant and the rules are always right.
 */
object Noughts {
    private val lines = listOf(listOf(1, 2, 3), listOf(4, 5, 6), listOf(7, 8, 9), listOf(1, 4, 7), listOf(2, 5, 8), listOf(3, 6, 9), listOf(1, 5, 9), listOf(3, 5, 7))
    private val numbers = mapOf("one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9)
    private val again = setOf("again", "play again", "new game", "one more", "another game", "another round", "restart", "start again", "start over", "rematch")
    private val filler = setOf("x", "ex", "put", "place", "draw", "write", "mark", "it", "my", "an", "a", "in", "on", "at", "the", "to", "of", "one", "square", "box", "cell", "spot", "position", "number", "corner", "side", "row",
        "column", "and", "go", "cross", "i", "want", "i'll", "take", "for", "me", "there", "edge", "board", "play", "choose", "pick", "please")

    /** The user's move and the reply to it, if the words clearly name an empty square of a board that is up. */
    fun plan(request: String, drawings: List<Drawing>): LocalPlan? {
        val board = drawings.lastOrNull { it.columns == 3 && it.rows == 3 }?.takeIf { board -> board.cells.values.all { it in setOf("X", "O") } } ?: return null
        val words = Instant.normal(request)
        if (words in again) return LocalPlan(listOf(Step("erase ${board.id}"), Step("grid 3x3")), "You’re X. Where do you want it?")
        val cells = board.cells.toMutableMap()
        if (winner(cells) != null || cells.size == 9) return null
        val square = square(words.split(" ")) ?: return null
        cells[square]?.let { return LocalPlan(emptyList(), "$it is already there. Pick another square.") }

        cells[square] = "X"
        val steps = mutableListOf(Step("write ${board.id}.$square \"X\""))
        if (winner(cells) != null) return LocalPlan(steps, "You win! Say “again” for another game.")
        val mine = best(cells) ?: return LocalPlan(steps, DRAW)
        cells[mine] = "O"
        steps += Step("write ${board.id}.$mine \"O\"")
        return LocalPlan(steps, if (winner(cells) != null) "I win this one. Say “again” for another game." else if (cells.size == 9) DRAW else "Your turn.")
    }

    private const val DRAW = "It’s a draw. Say “again” for another game."

    /** Words such as "X in the top left", "put it in the centre" or "square 7". Anything longer is left to the model. */
    internal fun square(words: List<String>): Int? {
        var row: Int? = null; var column: Int? = null; var isMiddle = false; var number: Int? = null
        for (word in words) when (word) {
            "top", "upper", "above", "first" -> row = 0
            "bottom", "lower", "down", "last" -> row = 2
            "left" -> column = 0
            "right" -> column = 2
            "middle", "center", "centre", "mid" -> isMiddle = true
            else -> {
                val found = word.toIntOrNull() ?: numbers[word].takeIf { word != "one" }
                if (found != null) { if (number != null) return null; number = found } else if (word !in filler) return null
            }
        }
        number?.let { return it.takeIf { row == null && column == null && !isMiddle && it in 1..9 } }
        return if (isMiddle || (row != null && column != null)) (row ?: 1) * 3 + (column ?: 1) + 1 else null
    }

    private fun winner(cells: Map<Int, String>) = lines.firstNotNullOfOrNull { line -> cells[line[0]]?.takeIf { mark -> line.all { cells[it] == mark } } }

    /** Looks through every way the game can go. There are few enough for that. */
    internal fun best(cells: Map<Int, String>): Int? {
        val empty = listOf(5, 1, 3, 7, 9, 2, 4, 6, 8).filter { it !in cells }
        return if (cells.size == 1) empty.first() else empty.maxByOrNull { worth(cells + (it to "O"), isMine = false, depth = 1) }
    }

    private fun worth(cells: Map<Int, String>, isMine: Boolean, depth: Int): Int {
        winner(cells)?.let { return if (it == "O") 20 - depth else depth - 20 }
        val results = (1..9).filter { it !in cells }.map { worth(cells + (it to if (isMine) "O" else "X"), !isMine, depth + 1) }
        return (if (isMine) results.maxOrNull() else results.minOrNull()) ?: 0
    }
}

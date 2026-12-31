package app.spaceleap.core

import java.net.URLDecoder
import java.net.URLEncoder
import kotlinx.serialization.Serializable

/** One thing the runner did, with the element it was done to, so the same one can be found again. */
data class TrailStep(val command: Command, val target: ScreenElement?)

/** A request that worked, kept so the next one like it needs no model. */
@Serializable data class Lesson(
    /** The request in plain lowercase words, with `SLOT` where the changing part goes. */
    val pattern: String,
    val steps: List<Step>,
    val summary: String,
    /** The app the request was made in, when it only makes sense there. */
    val startApp: String? = null,
    /** Likewise the site. "Search for cats" depends on the one in front. */
    val startSite: String? = null,
    val endApp: String? = null,
) {
    val id get() = pattern + startSite?.let { " @ $it" }.orEmpty()
    val title get() = pattern.replace(SLOT, "…").replaceFirstChar(Char::uppercase) + startSite?.let { " (on $it)" }.orEmpty()

    /** Whether the request itself names every app and site it leads to. "Search for cats" may have meant YouTube once because of what came before, but it must not mean YouTube for ever. */
    val isSelfContained: Boolean
        get() {
            val said = pattern.replace(SLOT, " ").filter(Char::isLetterOrDigit)
            return steps.all { step ->
                when (val command = runCatching { CommandParser.parse(step.line) }.getOrNull()) {
                    is Command.Open -> command.app.lowercase().split(" ").any { word -> word.filter(Char::isLetterOrDigit).let { it.isNotEmpty() && it in said } }
                    is Command.Url -> {
                        val site = Site.name(command.address.replace(ENCODED_SLOT, "x")).orEmpty()
                        site == startSite || site.split(".").dropLast(1).any { it.length >= 3 && it in said }
                    }
                    null -> !step.line.startsWith("open ") && !step.line.startsWith("url ")
                    else -> true
                }
            }
        }

    /** The steps for a new request, if it fits the pattern. */
    fun plan(request: String): LocalPlan? {
        val words = Instant.normal(request)
        var value = ""
        if (SLOT in pattern) {
            val start = pattern.substringBefore(SLOT); val end = pattern.substringAfter(SLOT)
            if (words.length <= start.length + end.length || !words.startsWith(start) || !words.endsWith(end)) return null
            value = words.substring(start.length, words.length - end.length)
            // A joined-on second request would otherwise be typed as if it were part of the first.
            if (value.split(" ").let { it.size > 10 || "then" in it || "and" in it }) return null
        } else if (words != pattern) return null
        val filled = steps.map { it.copy(line = it.line.replace(SLOT, quoted(value).drop(1).dropLast(1)).replace(ENCODED_SLOT, encoded(value))) }
        return LocalPlan(filled, summary, startSite, isOpenEnded = SLOT in pattern, startApp = startApp, endApp = endApp, lessonId = id)
    }

    companion object {
        private const val SLOT = "⟦x⟧"
        private const val ENCODED_SLOT = "⟦x+⟧"

        /** Returns null when repeating the steps blindly could be wrong, or when they contain text the user didn't say. */
        fun make(request: String, trail: List<TrailStep>, startApp: String, startSite: String?, endApp: String, summary: String): Lesson? {
            val words = Instant.normal(request)
            if (trail.isEmpty() || trail.size > 12 || words.length > 160) return null

            // The longest typed or searched text that also appears in the request becomes the changing part.
            val value = trail.mapNotNull { (command) -> when (command) { is Command.Type -> command.text; is Command.Fill -> command.text; is Command.Url -> query(command.address)?.second; else -> null } }
                .map(Instant::normal).filter { it.length >= 2 && words.split(it).size == 2 }.maxByOrNull(String::length)
            val pattern = if (value == null) words else words.replace(value, SLOT)
            // "play X" is too open to trust. "search X on youtube" is not.
            if (value != null && pattern.replace(SLOT, " ").split(" ").count(String::isNotEmpty) < 2) return null

            val steps = trail.mapNotNull { (command, target) ->
                fun at(line: String) = target?.takeIf { it.label.isNotEmpty() }?.let { Step(line, role = it.role, label = it.label) }
                when (command) {
                    is Command.Open -> Step("open ${quoted(command.app)}")
                    is Command.Key -> Step("key ${command.key.word}")
                    is Command.Scroll -> if (command.target == null) Step("scroll ${command.direction.name.lowercase()} ${command.times}") else return null
                    is Command.Tap -> if (command.target is Target.Element) at("${command.kind.word} e0") ?: return null else return null
                    // Text the user didn't say isn't kept.
                    is Command.Type -> if (value != null && Instant.normal(command.text) == value) (if (command.into == null) Step("type \"$SLOT\"") else at("type e0 \"$SLOT\"")) ?: return null else return null
                    is Command.Fill -> if (value != null && Instant.normal(command.text) == value) at("fill e0 \"$SLOT\"") ?: return null else return null
                    is Command.Url -> Step("url ${quoted(kept(command.address, value) ?: return null)}")
                    else -> null
                }
            }
            if (steps.isEmpty()) return null
            val isAnywhere = steps.first().line.let { it.startsWith("open ") || it.startsWith("url ") }
            val lesson = Lesson(pattern, steps, if (value == null) summary else "Done", if (isAnywhere) null else startApp, endApp = endApp)
            return listOf(lesson, lesson.copy(startSite = startSite)).firstOrNull(Lesson::isSelfContained)
        }

        private fun kept(address: String, value: String?): String? {
            if ('@' in address.substringAfter("://").substringBefore('/')) return null
            val found = query(address)
            if (found == null) return address.substringBefore('#').takeIf { '?' !in it && it.substringAfter("://").split('/').count(String::isNotEmpty) <= 2 }
            return if (value != null && Instant.normal(found.second) == value) "${address.substringBefore('?')}?${found.first}=$ENCODED_SLOT" else null
        }

        /** The name and text of an address's only search field. */
        private fun query(address: String): Pair<String, String>? {
            val item = address.substringAfter('?', "").substringBefore('#').takeIf { '&' !in it && '=' in it } ?: return null
            return runCatching { item.substringBefore('=') to URLDecoder.decode(item.substringAfter('='), "UTF-8") }.getOrNull()
        }

        private fun encoded(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")
    }
}

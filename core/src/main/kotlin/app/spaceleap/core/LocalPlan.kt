package app.spaceleap.core

import java.net.URLEncoder
import kotlinx.serialization.Serializable

/** Steps Spaceleap can take without asking the model. The runner still applies every safety check to each one. */
data class LocalPlan(
    val steps: List<Step>,
    val summary: String,
    /** Set when the steps only make sense on a particular site. */
    val startSite: String? = null,
    /** Part of the request is free text, so more of it may still be on the way. */
    val isOpenEnded: Boolean = false,
    /** Doing it again with more words does no harm, so there is little need to wait for them. */
    val isEasyToRedo: Boolean = false,
    /** Set when the steps only make sense in a particular app, and when they have to end in one. */
    val startApp: String? = null,
    val endApp: String? = null,
    /** The learned shortcut it came from. */
    val lessonId: String? = null,
)

/** A command line in which `e0` stands for an element: the one that best fits `target`, the user's own words, or the only one with this `role` and `label`. */
@Serializable data class Step(val line: String, val target: String? = null, val role: String? = null, val label: String? = null) {
    val hasTarget get() = target != null || label != null

    /** The runnable line, or null when the target can't be identified with confidence. */
    fun resolved(snapshot: Snapshot): String? {
        val found = when {
            label != null -> snapshot.elements.singleOrNull { it.role == role && it.label == label && it.isEnabled }
            target != null -> Reflex.pick(target, snapshot.elements)
            else -> return line
        } ?: return null
        return line.replaceFirst(" e0", " ${found.id}")
    }
}

/** Requests with exactly one sensible meaning. */
object Instant {
    private val phrases: Map<String, Pair<String, String>> = buildMap {
        fun add(line: String, summary: String, vararg said: String) = said.forEach { put(it, line to summary) }
        add("key back", "Went back", "go back", "back", "press back")
        add("key home", "Here’s your home screen", "go home", "home", "home screen", "go to home", "go to the home screen", "go to home screen", "press home")
        add("key recents", "Here are your recent apps", "recent apps", "show recent apps", "open recents", "show recents", "open recent apps")
        add("key notifications", "Here are your notifications", "notifications", "open notifications", "show notifications", "show my notifications", "show me my notifications")
        add("key quicksettings", "Quick settings are open", "quick settings", "open quick settings", "show quick settings")
        add("key hidekeyboard", "Hid the keyboard", "hide keyboard", "hide the keyboard", "close the keyboard")
        add("key enter", "Pressed Enter", "press enter")
        add("scroll down", "Scrolled down", "scroll down", "scroll more", "scroll", "scroll down a bit", "next", "swipe up")
        add("scroll up", "Scrolled up", "scroll up", "scroll up a bit", "swipe down")
        add("scroll up 10", "Went to the top", "scroll to the top", "scroll to top", "go to the top")
        add("scroll down 10", "Went to the bottom", "scroll to the bottom", "scroll to bottom", "go to the bottom")
        add("clear", "All clear", "clear", "clear the screen", "clear it", "clear that", "clear the drawing", "clear the drawings", "remove the drawing", "remove the drawings", "erase the drawing", "erase everything")
        add("grid 3x3", "You’re X. Where do you want it?", "tic tac toe", "play tic tac toe", "let's play tic tac toe", "draw a tic tac toe board", "noughts and crosses", "play noughts and crosses")
        add("scroll right", "Moved along", "swipe left", "scroll right")
        add("scroll left", "Moved back", "swipe right", "scroll left")
    }
    private val openers = listOf("open the ", "open up ", "open ", "launch the ", "launch ", "start the ", "switch to the ", "switch to ", "go to the ", "go to ", "bring up ")
    private val pressers = listOf("click on the ", "click on ", "click the ", "click ", "press on the ", "press on ", "press the ", "press ", "tap on the ", "tap on ", "tap the ", "tap ",
        "select the ", "choose the ", "hit the ")

    /** `app` returns an installed app's name when the words clearly mean that app. */
    fun plan(request: String, app: (String) -> String?): LocalPlan? {
        val text = normal(request)
        phrases[text]?.let { (line, summary) -> return LocalPlan(listOf(Step(line)), summary) }
        (OwnRequest.plan(text) ?: WordRules.plan(text))?.let { return it }
        openers.firstOrNull(text::startsWith)?.let { opener ->
            val name = text.removePrefix(opener).removeSuffix(" app")
            if (name.isEmpty()) return null
            app(name)?.let { return LocalPlan(listOf(Step("open ${quoted(it)}")), "$it is open") }
            // Not an app, so it may be a link or button in front. If none fits, the model decides.
            val shown = name.removeSuffix(" page").removeSuffix(" section").removeSuffix(" screen").removeSuffix(" tab")
            return if (isShort(shown)) LocalPlan(listOf(Step("tap e0", shown)), "Opened $shown") else null
        }
        pressers.firstOrNull(text::startsWith)?.let { presser ->
            val name = text.removePrefix(presser)
            if (isShort(name)) return LocalPlan(listOf(Step("tap e0", name)), "Tapped $name")
        }
        return null
    }

    /** Longer requests usually describe more than one step. */
    private fun isShort(name: String): Boolean {
        val words = name.split(" ")
        return name.isNotBlank() && words.size <= 5 && words.none { it in setOf("and", "then", "on") } && "." !in name
    }

    private val separators = Regex("[^\\p{L}\\p{M}\\p{N}'+\\-.&/]+")
    private val polite = setOf("please", "hey", Brand.spoken, "ok", "okay", "um", "uh", "just", "now", "and", "so")
    private val leads = listOf(listOf("can", "you"), listOf("could", "you"), listOf("would", "you"), listOf("i", "want", "you", "to"))

    fun normal(text: String): String {
        var words = Brand.joined(text.lowercase()).replace('’', '\'').split(separators).map { it.trim('.', '-', '\'') }.filter(String::isNotEmpty)
        words = words.dropWhile { it in polite }.dropLastWhile { it in setOf("please", "now", "thanks") }
        for (lead in leads) if (words.take(lead.size) == lead) words = words.drop(lead.size)
        if (words.firstOrNull() == "please") words = words.drop(1)
        return words.joinToString(" ")
    }
}

/**
 * Finds the control a few spoken words refer to. Each candidate is scored on its own, so the order of the list can't
 * change the answer, and a near tie counts as not knowing.
 */
object Reflex {
    private const val THRESHOLD = 0.82
    private const val LEAD = 0.12
    private val roleWords = mapOf(
        "button" to setOf("button"), "link" to setOf("link"), "tab" to setOf("tab"), "checkbox" to setOf("checkbox", "switch"), "switch" to setOf("switch", "checkbox"),
        "field" to setOf("field", "search", "textarea"), "box" to setOf("field", "search", "textarea", "checkbox"), "icon" to setOf("button", "image", "link"),
    )

    fun pick(words: String, elements: List<ScreenElement>): ScreenElement? {
        var query = tokens(words)
        val roles = if (query.size > 1) roleWords[query.last()] else null
        if (roles != null) query = query.dropLast(1)
        if (query.isEmpty()) return null
        val ranked = elements.filter { it.isEnabled && !it.isSecure && !it.frame.isEmpty }.map { it to score(query, roles, it) }.sortedByDescending { it.second }
        val best = ranked.firstOrNull()?.takeIf { it.second >= THRESHOLD } ?: return null
        val rival = ranked.getOrNull(1)
        return if (rival != null && best.second - rival.second < LEAD) null else best.first
    }

    private fun score(query: List<String>, roles: Set<String>?, element: ScreenElement): Double {
        val label = tokens(element.label)
        if (label.isEmpty()) return 0.0
        val shared = query.toSet().intersect(label.toSet()).size
        var score = when {
            label == query || label.joinToString("") == query.joinToString("") -> 1.0
            // All the words are there. Extra words in the label make it a weaker match.
            shared == query.toSet().size -> 0.72 + 0.2 * query.size / label.size
            else -> 0.6 * shared / maxOf(query.size, label.size)
        }
        if (roles != null) score += if (element.role in roles) 0.04 else -0.2
        if (element.role !in Snapshot.CONTROLS) score -= 0.15
        return score
    }

    private val separators = Regex("[^\\p{L}\\p{M}\\p{N}]+")
    private fun tokens(text: String) = text.lowercase().split(separators).filter { it.isNotEmpty() && it !in setOf("the", "a", "an", "my") }
        // "models" and "model" name the same thing.
        .map { if (it.length > 3 && it.endsWith("s") && !it.endsWith("ss")) it.dropLast(1) else it }
}

/** Requests about well-known sites, which need no model. */
object Web {
    private class Known(val name: String, val home: String, val search: String?)

    private val sites = mapOf(
        "youtube" to Known("YouTube", "https://www.youtube.com/", "https://www.youtube.com/results?search_query="),
        "google" to Known("Google", "https://www.google.com/", "https://www.google.com/search?q="),
        "github" to Known("GitHub", "https://github.com/", "https://github.com/search?q="),
        "wikipedia" to Known("Wikipedia", "https://en.wikipedia.org/", "https://en.wikipedia.org/w/index.php?search="),
        "reddit" to Known("Reddit", "https://www.reddit.com/", "https://www.reddit.com/search/?q="),
        "google maps" to Known("Google Maps", "https://www.google.com/maps", "https://www.google.com/maps/search/?api=1&query="),
        "netflix" to Known("Netflix", "https://www.netflix.com/", "https://www.netflix.com/search?q="),
        "flipkart" to Known("Flipkart", "https://www.flipkart.com/", "https://www.flipkart.com/search?q="),
    )
    private val leads = listOf("search for ", "search of ", "search ", "look up ", "look for ")
    private val openers = listOf("open the ", "open up ", "open ", "go to ", "launch ", "take me to ")
    private val verbs = setOf("play", "open", "click", "tap", "send", "show", "tell", "find", "select", "download", "copy", "sort", "filter", "add", "buy", "close", "scroll", "then")

    /** `isApp` tells whether the words name an installed app, which is then the better place to go. */
    fun plans(request: String, isApp: (String) -> Boolean): List<LocalPlan> {
        var text = Instant.normal(request)
        openers.firstOrNull(text::startsWith)?.let { opener ->
            val name = text.removePrefix(opener).removeSuffix(" website").removeSuffix(" site").removeSuffix(".com")
            val site = sites[name]?.takeIf { !isApp(name) } ?: return emptyList()
            return listOf(LocalPlan(listOf(Step("url ${quoted(site.home)}")), "${site.name} is open"))
        }
        if (text.startsWith("google ") && !text.startsWith("google maps")) text = "search google for " + text.drop(7)
        val rest = text.removePrefix(leads.firstOrNull(text::startsWith) ?: return emptyList())

        // "search youtube for cats" and "search for cats on youtube" name the site themselves.
        for ((key, site) in sites.entries.sortedByDescending { it.key.length }) for (name in listOf(key, "$key.com")) {
            if (rest.startsWith("$name for ")) return listOfNotNull(plan(site, rest.drop(name.length + 5)))
            for (joint in listOf(" on ", " in ")) if (rest.endsWith(joint + name)) return listOfNotNull(plan(site, rest.dropLast(joint.length + name.length)))
        }
        // Otherwise it means the site in front, whichever of these that is.
        return sites.values.filter { it.name != "Google Maps" }.mapNotNull { site -> plan(site, rest)?.copy(startSite = Site.name(site.home)) }
    }

    private fun plan(site: Known, words: String): LocalPlan? {
        val search = site.search ?: return null
        val wanted = listOf("the ", "some ", "a ").fold(words) { text, start -> text.removePrefix(start) }
        val parts = wanted.split(" ")
        // A second instruction would otherwise be searched for as if it were part of the first.
        if (wanted.isBlank() || parts.size > 12 || parts.zipWithNext().any { (one, two) -> one in setOf("and", "then") && two in verbs }) return null
        val address = search + URLEncoder.encode(wanted, "UTF-8").replace("+", "%20")
        return LocalPlan(listOf(Step("url ${quoted(address)}")), "Searched ${site.name} for $wanted", isOpenEnded = true, isEasyToRedo = true)
    }

    /** Whether an address looks made up from the user's words: "go to models" is about the page in front, not models.com. */
    fun isGuess(address: String, request: String, page: String?): Boolean {
        val site = Site.name(address) ?: return false
        val here = page?.let(Site::name) ?: return false
        if (site == here || address.substringAfter("://").substringAfter('/', "").isNotEmpty()) return false
        val words = Instant.normal(request)
        if ("." in words || "website" in words || " site" in words) return false
        if (sites.values.any { Site.name(it.home) == site }) return false
        return !site.endsWith(here.split(".").takeLast(2).joinToString("."))
    }
}

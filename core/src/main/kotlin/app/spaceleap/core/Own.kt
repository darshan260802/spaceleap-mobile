package app.spaceleap.core

/** What Spaceleap knows about itself, so "you" and "your settings" mean this app whichever model is in use. */
data class OwnSettings(
    val settings: List<Setting> = emptyList(),
    /** Facts that can be told but not changed here, such as the version. */
    val facts: List<String> = emptyList(),
) {
    data class Setting(
        /** The name used in commands, such as "opening". */
        val name: String,
        val about: String,
        val value: String,
        /** What it can be set to. Empty when any words will do. */
        val choices: List<String>,
        /** Values that loosen a protection. The user approves those by hand. */
        val guarded: Set<String> = emptySet(),
    )

    internal val lines: List<String>
        get() = if (settings.isEmpty()) emptyList() else buildList {
            add("YOURSELF (${Brand.NAME}, this app)")
            addAll(facts)
            settings.forEach { add("${it.name} = ${it.value}  (${it.choices.joinToString(", ").ifEmpty { "any words, in quotes" }}) ${it.about}") }
            add("")
        }

    /** The setting and the value as it is written here, or why it can't be done. */
    fun checked(name: String, value: String): Pair<Setting, String> {
        val setting = settings.firstOrNull { it.name == name } ?: throw CommandError("you have no setting called $name. For anything not listed, open your settings with settings")
        if (setting.choices.isEmpty()) return setting to value
        return setting to (setting.choices.firstOrNull { it.equals(value, ignoreCase = true) } ?: throw CommandError("$name can be ${setting.choices.joinToString(", ")}"))
    }

    companion object { val pages = listOf("general", "voice", "memory", "model", "control", "privacy") }
}

sealed interface OwnAction {
    data class Change(val name: String, val value: String) : OwnAction
    data class OpenPage(val page: String) : OwnAction
    data object Update : OwnAction
}

/** Requests about Spaceleap itself with exactly one sensible meaning. They need no model. */
internal object OwnRequest {
    private val own = setOf("your", "own", "yourself", Brand.spoken, "${Brand.spoken}'s")
    private val polite = setOf("the", "to", "me", "up", "window", "menu", "page", "please", "app", "of", "for", "mode", "a", "an", "back")
    private val openers = setOf("open", "show", "go", "bring", "launch", "see")
    private val starters = setOf("switch", "turn", "use", "enable", "start", "go", "set", "change", "activate", "on", "yourself", "you")
    private val enders = setOf("turn", "off", "disable", "stop", "leave", "using", "exit")
    private val settings = setOf("settings", "setting", "preferences")
    private val updates = setOf("update yourself", "check for updates for yourself", "check for your updates", "check your updates", "are you up to date", "update ${Brand.spoken}", "check for ${Brand.spoken} updates")
    private val live = setOf("switch to live mode", "switch to live listening", "switch to live voice", "go to live mode", "use live mode", "turn on live mode", "switch to live", "go live", "switch back to live mode")

    fun plan(request: String): LocalPlan? {
        // "Push-to-talk" and "push to talk" are the same words.
        val words = request.replace('-', ' ').split(" ").filter(String::isNotEmpty)
        val set = words.toSet()
        val text = words.joinToString(" ")
        if (words.isEmpty() || words.size > 9) return null

        if (set.any(own::contains) && set.any(settings::contains)) {
            val page = OwnSettings.pages.firstOrNull(set::contains) ?: "general"
            if ((own + openers + settings + OwnSettings.pages + polite).containsAll(set) && (set.any(openers::contains) || words.size <= 3)) return plan("settings $page", "My settings are open")
        }
        if (text in updates) return plan("update", "Looking for a new version")
        if ("push to talk" in text) {
            val rest = text.replace("push to talk", "").split(" ").filter(String::isNotEmpty).toSet()
            if (rest.any { it in setOf("off", "disable", "stop", "leave", "exit") } && (polite + enders).containsAll(rest)) return plan("set opening listen", "I’ll listen as soon as I open")
            if ((polite + starters).containsAll(rest)) return plan("set opening push-to-talk", "I’ll listen only while you hold the microphone")
        }
        return if (text in live) plan("set opening listen", "I’ll listen as soon as I open") else null
    }

    private fun plan(line: String, summary: String) = LocalPlan(listOf(Step(line)), summary)
}

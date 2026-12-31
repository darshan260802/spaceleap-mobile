package app.spaceleap.core

sealed interface Risk {
    data object Safe : Risk
    data class Confirm(val reason: String) : Risk
    data class Blocked(val reason: String) : Risk
}

/** Checks made on the phone that never rely on the model's judgement. Labels are matched in English for now. */
class RiskRules(private val blockedApps: Set<String> = emptySet(), private val space: CoordinateSpace = CoordinateSpace.PIXELS) {
    fun assess(command: Command, snapshot: Snapshot): Risk {
        when (command) {
            is Command.Url -> {
                val isWeb = command.address.substringBefore("://", "").lowercase() in setOf("http", "https") && hostOf(command.address) != null
                return if (isWeb) Risk.Safe else Risk.Blocked("Only web links can be opened")
            }
            is Command.Tap, is Command.Drag, is Command.Scroll, is Command.Type, is Command.Fill, is Command.Key, is Command.Stroke, is Command.Shade -> Unit
            else -> return Risk.Safe
        }
        // Leaving a blocked app is always fine.
        if (command is Command.Key && command.key != PhoneKey.ENTER) return Risk.Safe
        if (snapshot.appId in blockedApps) return Risk.Blocked("${snapshot.appName} is on your blocked list")

        return when (command) {
            is Command.Tap -> when {
                snapshot.appId in INSTALLERS -> Risk.Confirm("Allow this in ${snapshot.appName}")
                snapshot.appId in SETTINGS && changesSomething(command.target, snapshot) -> Risk.Confirm("Change “${name(command.target, snapshot)}” in Settings")
                else -> pointer(command.target, snapshot)
            }
            is Command.Drag -> pointer(command.to, snapshot).takeIf { it is Risk.Confirm } ?: pointer(command.from, snapshot)
            is Command.Type -> typing(command.into?.let(snapshot::element) ?: snapshot.focused)
            is Command.Fill -> typing(snapshot.element(command.into))
            is Command.Key -> submit(snapshot)
            // Where the finger goes down decides what is pressed.
            is Command.Stroke -> pointer(Target.Spot(command.points[0], "canvas"), snapshot)
            is Command.Shade -> pointer(Target.Spot(command.corners[0], "canvas"), snapshot)
            else -> Risk.Safe
        }
    }

    private fun name(target: Target, snapshot: Snapshot) = when (target) {
        is Target.Element -> snapshot.element(target.id)?.label.orEmpty()
        is Target.Spot -> target.label
    }.take(60)

    /** Moving around in Settings is harmless. Switches, buttons and unnamed places are not. */
    private fun changesSomething(target: Target, snapshot: Snapshot): Boolean {
        val element = when (target) {
            is Target.Element -> snapshot.element(target.id)
            is Target.Spot -> snapshot.screenPoint(target.at, space)?.let(snapshot::elementAt)
        } ?: return true
        return element.role in setOf("switch", "checkbox", "radio", "button")
    }

    private fun pointer(target: Target, snapshot: Snapshot): Risk {
        val labels = when (target) {
            // Fields are only focused by a tap, so their name doesn't matter.
            is Target.Element -> listOfNotNull(snapshot.element(target.id)?.takeIf { !it.isTextInput }?.label)
            is Target.Spot -> listOfNotNull(target.label, snapshot.screenPoint(target.at, space)?.let(snapshot::elementAt)?.takeIf { !it.isTextInput }?.label)
        }
        // Long labels are content such as a message preview, not a button's name.
        return labels.firstOrNull { it.length <= 60 && isRisky(it) }?.let { Risk.Confirm("Tap “$it”") } ?: Risk.Safe
    }

    private fun typing(element: ScreenElement?) = if (element?.isSecure == true) Risk.Blocked("Passwords are yours to type") else Risk.Safe

    private fun submit(snapshot: Snapshot): Risk {
        val focused = snapshot.focused
        return when {
            focused?.isSecure == true -> Risk.Blocked("Passwords are yours to type")
            snapshot.appId in TERMINALS -> Risk.Confirm("Run a command in ${snapshot.appName}")
            focused != null && words(focused.label).any { it in MESSAGE_WORDS } -> Risk.Confirm("Send from ${snapshot.appName}")
            else -> Risk.Safe
        }
    }

    companion object {
        private val RISKY_WORDS = setOf(
            "send", "post", "publish", "submit", "reply", "tweet", "buy", "pay", "purchase", "order", "checkout", "subscribe", "donate",
            "transfer", "delete", "remove", "erase", "trash", "discard", "uninstall", "install", "share", "invite", "authorize", "allow",
            "grant", "sign", "confirm", "accept", "agree", "book", "reserve", "reset", "format", "replace", "overwrite", "unsubscribe",
            "deactivate", "disable", "upload", "call", "dial", "block", "report", "recharge", "withdraw", "update",
        )
        private val RISKY_PHRASES = listOf("place order", "check out", "empty bin", "move to bin", "don't save", "log out", "power off", "restart", "clear data", "clear all", "force stop")
        private val MESSAGE_WORDS = setOf("message", "reply", "comment", "chat", "compose", "tweet", "post", "whatsapp", "sms", "caption")
        val SETTINGS = setOf("com.android.settings", "com.samsung.android.settings", "com.samsung.accessibility", "com.samsung.android.lool")
        private val INSTALLERS = setOf("com.android.packageinstaller", "com.google.android.packageinstaller", "com.samsung.android.packageinstaller",
            "com.android.permissioncontroller", "com.google.android.permissioncontroller", "com.samsung.android.permissioncontroller")
        private val TERMINALS = setOf("com.termux")

        private fun words(text: String) = text.lowercase().split(Regex("[^\\p{L}']+")).filter(String::isNotEmpty).toSet()

        fun isRisky(label: String): Boolean {
            val lower = label.lowercase().replace('’', '\'')
            return words(lower).any { it in RISKY_WORDS } || RISKY_PHRASES.any { it in lower }
        }
    }
}

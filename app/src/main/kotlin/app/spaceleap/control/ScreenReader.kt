package app.spaceleap.control

import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import app.spaceleap.core.Rect
import app.spaceleap.core.ScreenElement
import app.spaceleap.core.Site

/** What the screen says about itself. `nodes` leads from an element's id back to the real control. */
class Reading(
    val appId: String,
    val title: String,
    val windowId: Int,
    val frame: Rect,
    val elements: List<ScreenElement>,
    val nodes: Map<String, AccessibilityNodeInfo>,
    val page: String?,
    val isKeyboardUp: Boolean,
)

/** Turns Android's tree of views into a short list: things that can be used, and text that can be read. */
object ScreenReader {
    private const val LIMIT = 300

    /** Listed front to back. Spaceleap's own pill is an accessibility overlay, so it is never read. */
    private fun shown(windows: List<AccessibilityWindowInfo>) = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION || it.type == AccessibilityWindowInfo.TYPE_SYSTEM }

    fun front(windows: List<AccessibilityWindowInfo>): AccessibilityWindowInfo? =
        shown(windows).let { shown -> shown.firstOrNull { it.isActive } ?: shown.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } }

    /** Null when nothing is in front yet, or when Android keeps it private. */
    fun read(windows: List<AccessibilityWindowInfo>): Reading? {
        val shown = shown(windows)
        val front = front(windows) ?: return null
        val root = front.getRoot(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID) ?: return null
        val frame = front.bounds()
        val walk = Walk(frame)
        walk.visit(root, false, 0)
        // A menu or a message in front leaves the app behind it in view.
        val screen = shown.maxOf { it.bounds().area }
        if (frame.area < screen * 0.6) for (window in shown) {
            if (window == front || window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            window.root?.let { walk.limit = window.bounds(); walk.visit(it, false, 0) }
        }
        return Reading(root.packageName?.toString().orEmpty(), front.title?.toString().orEmpty(), front.id, frame, walk.elements, walk.nodes, walk.page,
            windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD })
    }

    private fun AccessibilityWindowInfo.bounds() = android.graphics.Rect().also(::getBoundsInScreen).toRect()

    private class Walk(var limit: Rect) {
        val elements = mutableListOf<ScreenElement>()
        val nodes = mutableMapOf<String, AccessibilityNodeInfo>()
        var page: String? = null
        private val spokenFor = mutableSetOf<AccessibilityNodeInfo>()

        /** `isInside` is true below something that can be tapped, whose name already holds the text in it. */
        fun visit(node: AccessibilityNodeInfo, isInside: Boolean, depth: Int) {
            if (elements.size >= LIMIT || depth > 80 || !node.isVisibleToUser) return
            val frame = node.frame().intersect(limit)
            // The switch at the end of a row is part of the row, which already speaks for it.
            if (node in spokenFor) return
            val isUsable = isUsable(node) && !isBackdrop(node, frame) && !isWrapper(node)
            if (!frame.isEmpty && frame.width >= 4 && frame.height >= 4 && (isUsable || (!isInside && hasOwnWords(node)))) add(node, frame, isUsable)
            // What a control says is read together with it. Only further controls inside it count on their own.
            if (isUsable && !node.isCheckable) unnamedSwitchIn(node)?.let(spokenFor::add)
            for (index in 0 until node.childCount) node.getChild(index)?.let { visit(it, isInside || isUsable, depth + 1) }
        }

        private fun add(node: AccessibilityNodeInfo, frame: Rect, isUsable: Boolean) {
            // Tapping a row turns its switch, so to the safety rules the row has to be a switch as well.
            val switch = if (isUsable && !node.isCheckable) unnamedSwitchIn(node) else null
            val role = role(switch ?: node, isUsable)
            val isField = node.isEditable
            val text = node.text?.toString().orEmpty()
            val id = "e${elements.size + 1}"
            val label = when {
                isField -> listOf(node.hintText, node.contentDescription, node.labeledBy?.text).firstOrNull { !it.isNullOrBlank() }?.toString() ?: idName(node)
                else -> ownWords(node).ifEmpty { if (isUsable) wordsInside(node).ifEmpty { idName(node) } else "" }
            }
            if (isField && idName(node).replace(" ", "") in ADDRESS_BARS && text.isNotBlank()) page = Site.shown(text) ?: page
            elements += ScreenElement(
                id, role, label.trim(), frame, value = if (isField) { if (node.isShowingHintText || node.isPassword) "" else text } else state(switch ?: node),
                isEnabled = node.isEnabled, isFocused = node.isFocused && isField, isSecure = node.isPassword,
                destination = node.extras?.getCharSequence("AccessibilityNodeInfo.targetUrl")?.toString(),
            )
            nodes[id] = node
        }
    }

    /** Browsers name their address bars this way: Chrome, Brave and Edge, Samsung Internet, Firefox. */
    private val ADDRESS_BARS = setOf("urlbar", "locationbaredittext", "mozacbrowsertoolbarurlview")

    private fun isUsable(node: AccessibilityNodeInfo) = node.isClickable || node.isLongClickable || node.isCheckable || node.isEditable

    /** Whole pages are sometimes tappable, for example to hide the keyboard. Taking one for a button would swallow everything on it. */
    private fun isBackdrop(node: AccessibilityNodeInfo, frame: Rect) =
        !node.isEditable && !node.isCheckable && node.childCount > 0 && node.window?.let { frame.area > it.bounds().area * 0.5 } == true

    /** A tappable box around one tappable thing, with nothing to say for itself. */
    private fun isWrapper(node: AccessibilityNodeInfo) =
        node.childCount == 1 && !node.isEditable && !node.isCheckable && ownWords(node).isBlank() && node.getChild(0)?.let { isUsable(it) && it.frame().area >= node.frame().area * 0.8 } == true

    private fun isUnnamedSwitch(node: AccessibilityNodeInfo) = node.isCheckable && !hasOwnWords(node)

    /** Null as well when there are several, since the row can't stand for all of them. */
    private fun unnamedSwitchIn(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val found = mutableListOf<AccessibilityNodeInfo>()
        fun search(from: AccessibilityNodeInfo, depth: Int) {
            for (index in 0 until from.childCount) from.getChild(index)?.takeIf { it.isVisibleToUser }?.let { if (isUnnamedSwitch(it)) found += it else if (depth < 6) search(it, depth + 1) }
        }
        search(node, 0)
        return found.singleOrNull()
    }

    private fun hasOwnWords(node: AccessibilityNodeInfo) = ownWords(node).isNotBlank()

    private fun ownWords(node: AccessibilityNodeInfo) =
        node.contentDescription?.toString()?.takeIf(String::isNotBlank) ?: node.text?.toString().orEmpty()

    private fun wordsInside(node: AccessibilityNodeInfo): String {
        val found = mutableListOf<String>()
        fun gather(from: AccessibilityNodeInfo, depth: Int) {
            for (index in 0 until from.childCount) {
                val child = from.getChild(index) ?: continue
                if (found.size >= 12 || depth > 12 || !child.isVisibleToUser || (isUsable(child) && !child.isLongClickable)) continue
                val words = ownWords(child).trim()
                if (words.isNotEmpty() && words !in found) found += words
                gather(child, depth + 1)
            }
        }
        gather(node, 0)
        return found.joinToString(", ")
    }

    /** Developers name controls even when they forget to describe them: "com.app:id/send_button" says enough. */
    private fun idName(node: AccessibilityNodeInfo) = node.viewIdResourceName?.substringAfterLast('/')?.replace('_', ' ').orEmpty()

    private fun role(node: AccessibilityNodeInfo, isUsable: Boolean): String {
        val kind = node.className?.toString()?.substringAfterLast('.').orEmpty()
        val described = node.extras?.getCharSequence("AccessibilityNodeInfo.roleDescription")?.toString()?.lowercase().orEmpty()
        val web = node.extras?.getCharSequence("AccessibilityNodeInfo.chromeRole")?.toString()?.lowercase().orEmpty()
        return when {
            node.isEditable -> if ("search" in idName(node) || "search" in web) "search" else if (node.isMultiLine) "textarea" else "field"
            "Switch" in kind || "Toggle" in kind -> "switch"
            "CheckBox" in kind || "CheckedText" in kind -> "checkbox"
            "RadioButton" in kind -> "radio"
            "link" in web || "link" in described -> "link"
            "tab" == described || "Tab" in kind -> "tab"
            node.isCheckable -> "switch"
            isUsable && ("Button" in kind || "button" in web || "button" in described) -> "button"
            isUsable && kind.startsWith("Image") -> "button"
            isUsable -> "item"
            node.isHeading || "heading" in web -> "heading"
            kind.startsWith("Image") -> "image"
            else -> "text"
        }
    }

    private fun state(node: AccessibilityNodeInfo): String {
        node.stateDescription?.toString()?.takeIf(String::isNotBlank)?.let { return it }
        return when {
            node.isCheckable -> if (@Suppress("DEPRECATION") node.isChecked) "on" else "off"
            node.isSelected -> "selected"
            node.rangeInfo != null -> node.rangeInfo.let { "${it.current.toInt()} of ${it.max.toInt()}" }
            else -> ""
        }
    }
}

internal val Rect.area get() = if (isEmpty) 0.0 else width * height
internal fun android.graphics.Rect.toRect() = Rect(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())
internal fun AccessibilityNodeInfo.frame() = android.graphics.Rect().also(::getBoundsInScreen).toRect()

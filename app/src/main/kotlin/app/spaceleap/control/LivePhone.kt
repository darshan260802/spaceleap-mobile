package app.spaceleap.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Path
import android.os.BatteryManager
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import androidx.core.net.toUri
import app.spaceleap.core.Command
import app.spaceleap.core.CommandError
import app.spaceleap.core.CoordinateSpace
import app.spaceleap.core.Direction
import app.spaceleap.core.Expectation
import app.spaceleap.core.Mark
import app.spaceleap.core.Phone
import app.spaceleap.core.PhoneKey
import app.spaceleap.core.PictureUse
import app.spaceleap.core.Point
import app.spaceleap.core.Rect
import app.spaceleap.core.ScreenElement
import app.spaceleap.core.Snapshot
import app.spaceleap.core.Strokes
import app.spaceleap.core.TapKind
import app.spaceleap.core.Target
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The real phone, read and used through the accessibility service. */
class LivePhone(private val service: ControlService, private val apps: AppIndex) : Phone {
    private val pictures = Pictures(service)
    private val box = DrawingBox(service)
    private var nodes: Map<String, AccessibilityNodeInfo> = emptyMap()
    private var actedAt = 0L

    // Reading

    override suspend fun settle() {
        val start = SystemClock.uptimeMillis()
        // Videos and spinners never settle, so there is a limit.
        while (true) {
            val now = SystemClock.uptimeMillis()
            if ((now - service.changedAt > 140 && now - actedAt > 160) || now - start > 1500) return
            delay(20)
        }
    }

    override suspend fun snapshot(closeUp: Rect?, picture: PictureUse): Snapshot = withContext(Dispatchers.Default) {
        val reading = read()
        nodes = reading.nodes
        val base = Snapshot(apps.nameOf(reading.appId), reading.appId, reading.title, reading.elements, page = reading.page, facts = facts(), isKeyboardUp = reading.isKeyboardUp, drawings = withContext(Dispatchers.Main) { service.ink?.drawings.orEmpty() })
        if (picture == PictureUse.NONE || (picture == PictureUse.IF_NEEDED && base.isWellDescribed)) return@withContext base
        when (val shot = pictures.take(reading.windowId)) {
            is Pictures.Shot.Taken -> base.copy(overview = Pictures.overview(shot.bitmap, reading.frame), closeUp = closeUp?.let { Pictures.closeUp(shot.bitmap, reading.frame, it) })
            Pictures.Shot.Protected -> base.copy(isProtected = true)
            is Pictures.Shot.Failed -> base
        }
    }

    /** While a large app starts there may be nothing to read for several seconds. */
    private suspend fun read(): Reading = withTimeoutOrNull(12_000) {
        val start = SystemClock.uptimeMillis()
        var reading = ScreenReader.read(service.windows)
        // A screen that is just opening is empty at first. Some stay that way, such as games.
        while (reading == null || (reading.elements.isEmpty() && SystemClock.uptimeMillis() - start < 2000)) {
            // Android keeps permission questions and similar screens to itself. That protects the user, so a picture must not get round it.
            if (reading == null && SystemClock.uptimeMillis() - start > 4000 && frontWindow() != null) throw CommandError("Android keeps this screen private. Please do this step yourself, then ask me again.")
            delay(80)
            reading = ScreenReader.read(service.windows)
        }
        reading
    } ?: throw CommandError("I can’t read this screen.")

    override suspend fun refresh(snapshot: Snapshot): Snapshot = withContext(Dispatchers.Default) {
        // Something private came up, such as a permission question. What is underneath can still be pressed, but must not be.
        val front = front() ?: return@withContext snapshot.copy(appId = "", appName = "A private screen")
        val appId = front.packageName?.toString().orEmpty()
        val focused = front.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        var elements = snapshot.elements.filter { it.id != LIVE_FOCUS }.map { it.copy(isFocused = focused != null && nodes[it.id] == focused) }
        // The cursor may have moved to something that wasn't on the list, such as a password field.
        if (focused != null && focused.isEditable && elements.none { it.isFocused })
            elements = elements + ScreenElement(LIVE_FOCUS, "field", focused.hintText?.toString().orEmpty(), focused.frame(), isFocused = true, isSecure = focused.isPassword)
        snapshot.copy(appId = appId, appName = if (appId == snapshot.appId) snapshot.appName else apps.nameOf(appId), elements = elements)
    }

    private fun front(): AccessibilityNodeInfo? = frontWindow()?.root
    private fun frontWindow(): AccessibilityWindowInfo? = ScreenReader.front(service.windows)

    override suspend fun holds(kind: Expectation, text: String): Boolean = withContext(Dispatchers.Default) {
        val reading = ScreenReader.read(service.windows) ?: return@withContext false
        if (kind == Expectation.SCREEN) {
            val titles = listOf(apps.nameOf(reading.appId), reading.title) + reading.elements.filter { it.role in setOf("heading", "text") }.map { it.label }
            return@withContext titles.any { it.contains(text, ignoreCase = true) }
        }
        val isThere = reading.elements.any { it.label.contains(text, ignoreCase = true) || it.value.contains(text, ignoreCase = true) }
        if (kind == Expectation.TEXT) isThere else !isThere
    }

    private fun facts(): String {
        val battery = service.getSystemService(BatteryManager::class.java)
        val time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm", Locale.ENGLISH))
        return "$time; battery ${battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%" + if (battery.isCharging) ", charging" else ""
    }

    // Acting

    override suspend fun perform(command: Command, snapshot: Snapshot, space: CoordinateSpace) {
        // What only pointed something out has done its job once it is really tapped.
        if (command !is Command.Show && command != Command.Clear) service.ink?.clearPassing()
        try {
            when (command) {
                is Command.Tap -> tap(command.kind, command.target, snapshot, space)
                is Command.Drag -> drag(place(command.from, snapshot, space), place(command.to, snapshot, space))
                is Command.Scroll -> scroll(command, snapshot, space)
                is Command.Type -> type(command.text, command.into, replaces = false)
                is Command.Fill -> type(command.text, command.into, replaces = true)
                is Command.Key -> press(command.key)
                is Command.Open -> open(command.app)
                is Command.Url -> open(command.address.toUri())
                is Command.Show -> show(command.mark)
                Command.Clear -> service.ink?.clear()
                is Command.Stroke -> draw(listOf(command.points.map { spot(it, snapshot, space) }), isSmooth = true)
                is Command.Shade -> {
                    val corners = command.corners.map { spot(it, snapshot, space) }
                    // The distance is in the model's numbers too.
                    val first = command.corners[0]
                    val gap = spot(first, snapshot, space).let { from -> snapshot.screenPoint(Point(first.x + command.gap, first.y), space)?.let { abs(it.x - from.x) } } ?: (command.gap * screen.second)
                    draw(Strokes.shade(corners, gap.coerceAtLeast(2.0)), isSmooth = false)
                }
                else -> Unit
            }
        } finally { if (command !is Command.Show && command != Command.Clear) actedAt = SystemClock.uptimeMillis() }
    }

    override val screen get() = (service.ink?.screen ?: Rect(0.0, 0.0, 1080.0, 2340.0)) to service.resources.displayMetrics.density.toDouble()

    override suspend fun evaluate(script: String) = box.run(script)

    private fun show(mark: Mark) {
        val ink = service.ink ?: throw CommandError("nothing can be drawn now")
        val node = ((mark as? Mark.Around)?.place as? Mark.Place.Element)?.let { node(it.id) }
        ink.show(mark, node, node?.frame())
    }

    private fun spot(point: Point, snapshot: Snapshot, space: CoordinateSpace) = snapshot.screenPoint(point, space) ?: throw CommandError("that point is outside the image")

    /** Moves the app's own brush. The lines follow each other in one go, as a hand would draw them. */
    private suspend fun draw(lines: List<List<Point>>, isSmooth: Boolean) {
        for (group in lines.filter(List<Point>::isNotEmpty).chunked(GestureDescription.getMaxStrokeCount().coerceAtMost(8))) {
            var start = 0L
            val strokes = group.map { points ->
                val line = if (isSmooth) Strokes.smooth(points) else points
                val path = Path().apply { line.forEachIndexed { index, point -> if (index == 0) moveTo(point.x.toFloat(), point.y.toFloat()) else lineTo(point.x.toFloat(), point.y.toFloat()) } }
                val length = line.zipWithNext { one, other -> hypot(other.x - one.x, other.y - one.y) }.sum()
                // Slow enough for a brush to keep up with.
                val time = (length / screen.second * 1.6).toLong().coerceIn(70, 8000)
                StrokeDescription(path, start, time).also { start += time + 30 }
            }
            service.alongside(group.flatten(), start) { gesture(*strokes.toTypedArray()) }
        }
    }

    /** The control as it is now. Throws instead of using an old position. */
    private fun node(id: String): AccessibilityNodeInfo {
        val node = nodes[id]
        if (node == null || !node.refresh() || !node.isVisibleToUser) throw CommandError("$id is no longer on screen")
        if (!node.isEnabled) throw CommandError("$id is disabled")
        return node
    }

    private fun place(target: Target, snapshot: Snapshot, space: CoordinateSpace): Point = when (target) {
        is Target.Element -> {
            val live = node(target.id).frame()
            // Only the part that can be seen. A long paragraph may run far beyond its window.
            val seen = snapshot.element(target.id)?.frame?.intersect(live)?.takeIf { !it.isEmpty } ?: live
            seen.center
        }
        is Target.Spot -> {
            if (snapshot.overview == null) throw CommandError("there was no picture this turn, so use an id, or look first")
            snapshot.screenPoint(target.at, space) ?: throw CommandError("that point is outside the image")
        }
    }

    private suspend fun tap(kind: TapKind, target: Target, snapshot: Snapshot, space: CoordinateSpace) {
        service.pointAt(place(target, snapshot, space))
        // The screen may have moved while the pointer was on its way.
        val point = place(target, snapshot, space)
        // Pressing the control itself can't miss. A touch is for everything else.
        val node = (target as? Target.Element)?.let { node(it.id) }
        val isDone = when (kind) {
            TapKind.TAP -> node?.isClickable == true && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            TapKind.HOLD -> node?.isLongClickable == true && node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
            TapKind.DOUBLE -> false
        }
        if (isDone) return
        val path = Path().apply { moveTo(point.x.toFloat(), point.y.toFloat()) }
        gesture(*when (kind) {
            TapKind.TAP -> arrayOf(StrokeDescription(path, 0, 60))
            TapKind.HOLD -> arrayOf(StrokeDescription(path, 0, 750))
            TapKind.DOUBLE -> arrayOf(StrokeDescription(path, 0, 50), StrokeDescription(path, 140, 50))
        })
    }

    /** Holds first, because most things have to be picked up before they can be moved. */
    private suspend fun drag(from: Point, to: Point) {
        val hold = StrokeDescription(Path().apply { moveTo(from.x.toFloat(), from.y.toFloat()) }, 0, 600, true)
        gesture(hold)
        val move = Path().apply { moveTo(from.x.toFloat(), from.y.toFloat()); lineTo(to.x.toFloat(), to.y.toFloat()) }
        gesture(hold.continueStroke(move, 0, 600, false))
    }

    private suspend fun scroll(command: Command.Scroll, snapshot: Snapshot, space: CoordinateSpace) {
        val list = scrollable(command.target)
        val area = list?.frame()?.takeIf { it.area > 0 } ?: front()?.frame() ?: throw CommandError("there is nothing to scroll")
        val action = when (command.direction) {
            Direction.DOWN -> AccessibilityAction.ACTION_SCROLL_DOWN
            Direction.UP -> AccessibilityAction.ACTION_SCROLL_UP
            Direction.LEFT -> AccessibilityAction.ACTION_SCROLL_LEFT
            Direction.RIGHT -> AccessibilityAction.ACTION_SCROLL_RIGHT
        }
        repeat(command.times) { round ->
            if (round > 0) delay(if (command.times > 3) 180 else 320)
            if (list != null) {
                list.refresh()
                if (action in list.actionList && list.performAction(action.id)) return@repeat
                // It could move this way before and can't any more, so this is the end.
                if (round > 0 && !list.isScrollable) return
            }
            swipe(command.direction, area, isQuick = command.times > 3)
        }
    }

    private fun scrollable(target: Target?): AccessibilityNodeInfo? {
        if (target is Target.Element) {
            var node: AccessibilityNodeInfo? = node(target.id)
            while (node != null) { if (node.isScrollable) return node; node = node.parent }
        }
        var best: AccessibilityNodeInfo? = null
        fun search(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 40 || !node.isVisibleToUser) return
            if (node.isScrollable && node.frame().area > (best?.frame()?.area ?: 0.0)) best = node
            for (index in 0 until node.childCount) node.getChild(index)?.let { search(it, depth + 1) }
        }
        front()?.let { search(it, 0) }
        return best
    }

    private suspend fun swipe(direction: Direction, area: Rect, isQuick: Boolean) {
        val middle = area.center
        val high = area.top + area.height * 0.25; val low = area.top + area.height * 0.75
        val left = area.left + area.width * 0.15; val right = area.left + area.width * 0.85
        val (from, to) = when (direction) {
            Direction.DOWN -> Point(middle.x, low) to Point(middle.x, high)
            Direction.UP -> Point(middle.x, high) to Point(middle.x, low)
            Direction.RIGHT -> Point(right, middle.y) to Point(left, middle.y)
            Direction.LEFT -> Point(left, middle.y) to Point(right, middle.y)
        }
        val path = Path().apply { moveTo(from.x.toFloat(), from.y.toFloat()); lineTo(to.x.toFloat(), to.y.toFloat()) }
        gesture(StrokeDescription(path, 0, if (isQuick) 110 else 420))
    }

    private suspend fun gesture(vararg strokes: StrokeDescription) = service.withoutPill {
        val gesture = GestureDescription.Builder().apply { strokes.forEach(::addStroke) }.build()
        val isDone = suspendCancellableCoroutine { waiting ->
            val callback = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(description: GestureDescription?) { if (waiting.isActive) waiting.resume(true) }
                override fun onCancelled(description: GestureDescription?) { if (waiting.isActive) waiting.resume(false) }
            }
            if (!service.dispatchGesture(gesture, callback, null)) waiting.resume(false)
        }
        if (!isDone) throw CommandError("the touch was interrupted")
    }

    private suspend fun type(text: String, id: String?, replaces: Boolean) {
        if (id != null) focus(node(id))
        val field = service.windows.firstNotNullOfOrNull { window ->
            window.takeIf { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }?.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } ?: throw CommandError("no field has the cursor. Tap one first")
        // Focus may have moved to a password box since the last check.
        if (field.isPassword) throw CommandError("a password field has the cursor; the user must fill it in")
        if (replaces) {
            if (set(field, text)) return
            throw CommandError("this field can't be changed that way. Tap it and use type")
        }
        val keyboard = service.inputMethod?.takeIf { it.currentInputStarted }?.currentInputConnection
        if (keyboard != null) { keyboard.commitText(text, 1, null); return }
        val before = if (field.isShowingHintText) "" else field.text?.toString().orEmpty()
        if (!set(field, before + text)) throw CommandError("this field doesn't take text")
    }

    private suspend fun focus(node: AccessibilityNodeInfo) {
        if (node.isFocused) return
        service.pointAt(node.frame().center)
        if (!node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        // Search boxes often open a new screen with the real field on it.
        withTimeoutOrNull(1200) { while (front()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.isEditable != true) delay(40) }
        delay(80)
    }

    private fun set(field: AccessibilityNodeInfo, text: String) =
        field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) })

    private suspend fun press(key: PhoneKey) {
        fun global(action: Int) { if (!service.performGlobalAction(action)) throw CommandError("${key.word} didn't work here") }
        when (key) {
            PhoneKey.BACK -> global(AccessibilityService.GLOBAL_ACTION_BACK)
            PhoneKey.HOME -> global(AccessibilityService.GLOBAL_ACTION_HOME)
            PhoneKey.RECENTS -> global(AccessibilityService.GLOBAL_ACTION_RECENTS)
            PhoneKey.NOTIFICATIONS -> global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            PhoneKey.QUICK_SETTINGS -> global(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
            // Back closes the keyboard first when there is one.
            PhoneKey.HIDE_KEYBOARD -> if (ScreenReader.read(service.windows)?.isKeyboardUp == true) global(AccessibilityService.GLOBAL_ACTION_BACK)
            PhoneKey.ENTER -> {
                val field = front()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: throw CommandError("no field has the cursor")
                if (!field.performAction(AccessibilityAction.ACTION_IME_ENTER.id)) {
                    val method = service.inputMethod
                    val action = method?.currentInputEditorInfo?.imeOptions?.and(EditorInfo.IME_MASK_ACTION)
                    val keyboard = method?.currentInputConnection
                    if (keyboard == null || action == null) throw CommandError("Enter didn't work here. Look for a button instead")
                    keyboard.performEditorAction(action)
                }
            }
        }
        delay(60)
    }

    private suspend fun open(name: String) {
        val id = apps.find(name) ?: throw CommandError("no app named $name was found")
        service.startActivity(apps.launch(id) ?: throw CommandError("$name can't be opened"))
        withTimeoutOrNull(12_000) { while (front()?.packageName != id) delay(50) } ?: throw CommandError("$name did not come to the front")
    }

    private suspend fun open(address: android.net.Uri) {
        val before = front()?.packageName
        try { service.startActivity(Intent(Intent.ACTION_VIEW, address).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: ActivityNotFoundException) { throw CommandError("no app can open that address") }
        // Already in the browser, nothing changes that could be waited for.
        withTimeoutOrNull(1500) { while (front()?.packageName == before) delay(50) }
        delay(250)
    }

    private companion object { const val LIVE_FOCUS = "live-focus" }
}

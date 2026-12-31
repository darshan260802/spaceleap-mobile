package app.spaceleap.ui

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect as Bounds
import android.os.SystemClock
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.rememberTextMeasurer
import app.spaceleap.core.Artwork
import app.spaceleap.core.CommandError
import app.spaceleap.core.Drawing
import app.spaceleap.core.Mark
import app.spaceleap.core.Point
import app.spaceleap.core.Rect
import kotlin.math.abs
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One thing drawn over the screen. Positions are in the screen's pixels. */
data class InkItem(
    /** "g1", "d1" or "s1", the name the model knows it by. */
    val name: String,
    val shape: Shape,
    val frame: Rect,
    val label: String = "",
    /** Stays until it is cleared, instead of fading after a while. */
    val lasts: Boolean = false,
    /** The control it belongs to. The drawing then follows it. */
    val node: AccessibilityNodeInfo? = null,
    val born: Long = SystemClock.uptimeMillis(),
    val leaving: Long? = null,
    /** Its control is out of sight for the moment. */
    val isHidden: Boolean = false,
    /** What to keep clear of when the label is placed. */
    val avoiding: List<Rect> = emptyList(),
) {
    sealed interface Shape {
        data class Around(val shape: Mark.Shape) : Shape
        data class Grid(val columns: Int, val rows: Int, val cells: Map<Int, String> = emptyMap()) : Shape
        data class Picture(val art: Artwork) : Shape
    }
}

/** Keeps drawings attached to what they point at, and takes them away once they have done their job. They only show, and every touch goes through them. */
class Ink(private val service: AccessibilityService, private val scope: CoroutineScope, private val obstacle: () -> Rect?, private val isBusy: () -> Boolean) {
    private val manager = service.getSystemService(WindowManager::class.java)
    private val density = service.resources.displayMetrics.density.toDouble()
    var items by mutableStateOf(emptyList<InkItem>()); private set
    private var sheet: Overlay? = null
    private var tracking: Job? = null

    val screen get() = manager.currentWindowMetrics.bounds.let { Rect(it.left.toDouble(), it.top.toDouble(), it.right.toDouble(), it.bottom.toDouble()) }

    /** What is up now, for the model, which can't see it. */
    val drawings get() = items.filter { it.leaving == null }.map { item ->
        when (val shape = item.shape) {
            is InkItem.Shape.Grid -> Drawing(item.name, "grid", item.frame, columns = shape.columns, rows = shape.rows, cells = shape.cells)
            is InkItem.Shape.Picture -> Drawing(item.name, "picture", item.frame, source = shape.art.source)
            is InkItem.Shape.Around -> Drawing(item.name, when (shape.shape) { Mark.Shape.POINT -> "arrow to"; Mark.Shape.CIRCLE -> "circle"; Mark.Shape.BOX -> "box" }, item.frame, item.label)
        }
    }

    /** `node` and `frame` belong to the control a mark is around. */
    fun show(mark: Mark, node: AccessibilityNodeInfo? = null, frame: Rect? = null) {
        when (mark) {
            is Mark.Around -> add("d", InkItem.Shape.Around(mark.shape), frame ?: (mark.place as? Mark.Place.Area)?.rect ?: throw CommandError("there is nothing to point at"), mark.label, node = node)
            is Mark.Grid -> board(mark.columns / mark.rows.toDouble(), 0.8).let { add("g", InkItem.Shape.Grid(mark.columns, mark.rows), it, lasts = true) }
            is Mark.Write -> {
                val grid = items.firstOrNull { it.name == mark.grid && it.leaving == null }
                val shape = grid?.shape as? InkItem.Shape.Grid ?: throw CommandError("there is no grid ${mark.grid}")
                if (mark.cell !in 1..shape.columns * shape.rows) throw CommandError("${mark.grid} has no square ${mark.cell}")
                replace(grid, grid.copy(shape = shape.copy(cells = shape.cells + (mark.cell to mark.text))))
            }
            is Mark.Erase -> erase(mark.name)
            is Mark.Picture -> {
                // A new drawing takes the old one's place. Asked for an addition, the model draws both again.
                leave { it.shape is InkItem.Shape.Picture }
                add("s", InkItem.Shape.Picture(mark.art), if (mark.art.isOnScreen) screen else board(mark.art.width / mark.art.height, 0.86), lasts = true)
            }
        }
    }

    /** The largest place for something with this shape, a little above the middle so the bar stays clear. */
    private fun board(ratio: Double, share: Double): Rect {
        val all = screen
        val wide = min(all.width * share, all.height * 0.56 * ratio)
        val tall = wide / ratio
        val top = (all.height * 0.44 - tall / 2).coerceAtLeast(64 * density)
        return Rect(all.center.x - wide / 2, top, all.center.x + wide / 2, top + tall)
    }

    private fun add(letter: String, shape: InkItem.Shape, frame: Rect, label: String = "", lasts: Boolean = false, node: AccessibilityNodeInfo? = null) {
        val used = items.filter { it.leaving == null }.map(InkItem::name).toSet()
        val name = generateSequence(1) { it + 1 }.map { "$letter$it" }.first { it !in used }
        val others = items.filter { it.leaving == null && (it.shape as? InkItem.Shape.Picture)?.art?.isOnScreen != true }.map(InkItem::frame) + listOfNotNull(obstacle())
        items = items.takeLast(60) + InkItem(name, shape, frame, label, lasts, node, avoiding = others.map { it.grow(8 * density) })
        if (sheet == null) sheet = Overlay(service) { SpaceleapTheme(isNight = true) { InkView(items) } }.also { manager.addView(it, Overlay.sheet("Spaceleap drawings")) }
        if (tracking == null) tracking = scope.launch { while (follow()) delay(90); finish() }
    }

    private fun erase(name: String) {
        val grid = items.firstOrNull { it.leaving == null && name.startsWith(it.name + ".") }
        val shape = grid?.shape as? InkItem.Shape.Grid
        val cell = name.substringAfter('.', "").toIntOrNull()
        if (shape != null && cell != null) return replace(grid, grid.copy(shape = shape.copy(cells = shape.cells - cell)))
        if (items.none { it.name == name && it.leaving == null }) throw CommandError("there is no drawing $name")
        leave { it.name == name }
    }

    /** A board or a picture is up, which stays until the user is done with it. */
    val hasLasting get() = items.any { it.lasts && it.leaving == null }

    fun clear() = leave { true }

    /** For a new request, or once something is really tapped: what only pointed something out has done its job. Boards and pictures stay. */
    fun clearPassing() = leave { !it.lasts }

    fun close() { items = emptyList(); tracking?.cancel(); finish() }

    private fun leave(which: (InkItem) -> Boolean) {
        val now = SystemClock.uptimeMillis()
        items = items.map { if (it.leaving == null && which(it)) it.copy(leaving = now) else it }
    }

    private fun replace(old: InkItem, new: InkItem) { items = items.map { if (it === old) new else it } }

    /** Returns false once nothing is left. */
    private suspend fun follow(): Boolean {
        val nodes = items.mapNotNull { item -> item.node?.let { item.name to it } }
        val frames = withContext(Dispatchers.Default) { nodes.associate { (name, node) -> name to if (node.refresh() && node.isVisibleToUser) Bounds().also(node::getBoundsInScreen) else null } }
        val now = SystemClock.uptimeMillis()
        items = items.mapNotNull { item ->
            if (item.leaving != null) return@mapNotNull item.takeIf { now - it.leaving!! < LEAVING }
            if (!item.lasts && !isBusy() && now - item.born > STAY) return@mapNotNull item.copy(leaving = now)
            if (item.node == null || item.name !in frames) return@mapNotNull item
            val found = frames[item.name]
            when {
                // Another screen came up, or it was scrolled out of view. It may come back.
                found == null || found.width() < 4 || found.height() < 4 -> item.copy(isHidden = true)
                !item.isHidden && abs(found.exactCenterX() - item.frame.center.x) + abs(found.exactCenterY() - item.frame.center.y) < 1 -> item
                else -> item.copy(isHidden = false, frame = Rect(found.left.toDouble(), found.top.toDouble(), found.right.toDouble(), found.bottom.toDouble()))
            }
        }
        return items.isNotEmpty()
    }

    private fun finish() {
        tracking = null
        val old = sheet ?: return
        sheet = null
        old.end()
        manager.removeView(old)
    }

    companion object {
        /** Milliseconds a passing mark stays, and how long one takes to fade. */
        private const val STAY = 25_000L
        const val LEAVING = 250L
    }
}

@Composable internal fun InkView(items: List<InkItem>, clock: () -> Long = SystemClock::uptimeMillis) {
    val measurer = rememberTextMeasurer(32)
    val isStill = rememberIsStill()
    var now by remember { mutableLongStateOf(clock()) }
    // Only arrows keep moving. A finished board costs nothing.
    val isMoving = items.any { it.leaving != null || now - it.born < 1400 || (it.shape as? InkItem.Shape.Around)?.shape == Mark.Shape.POINT }
    LaunchedEffect(items, isMoving) { now = clock(); while (isMoving) withFrameNanos { now = clock() } }
    val words = labelStyle()
    Canvas(Modifier.fillMaxSize()) {
        val art = InkArt(this, measurer, words, isStill)
        for (item in items) if (!item.isHidden) art.draw(item, now)
    }
}

internal fun Rect.toCompose() = androidx.compose.ui.geometry.Rect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
internal fun Point.toOffset() = androidx.compose.ui.geometry.Offset(x.toFloat(), y.toFloat())

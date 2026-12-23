package dev.varapp.materialterm.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.KeyEvent
import dev.varapp.materialterm.core.KeyModifiers
import dev.varapp.materialterm.core.TerminalFrame
import dev.varapp.materialterm.core.TerminalSelection
import dev.varapp.materialterm.core.TextPosition

/** What the user has selected in a [Terminal], for a menu of your own. Every session needs its own state. */
@Stable
class TerminalState {
    var selection by mutableStateOf<TerminalSelection?>(null)
        internal set

    /** Whether a finger is still changing the [selection], so that a menu would be in the way. */
    var isSelecting by mutableStateOf(false)
        internal set

    internal var frame by mutableStateOf<TerminalFrame?>(null)
    internal var metrics by mutableStateOf<CellMetrics?>(null)

    /** The part of the [selection] in view, in the pixels of the terminal. Null if there is none. */
    val selectionBounds: Rect? by derivedStateOf {
        val selected = selection ?: return@derivedStateOf null
        val frame = frame ?: return@derivedStateOf null
        val metrics = metrics ?: return@derivedStateOf null
        val columns = frame.size.columns
        frame.lines.indices.mapNotNull { row ->
            val cells = selected.columnsIn(frame.topLine + row, columns)
            if (cells.isEmpty()) return@mapNotNull null
            Rect(cells.first * metrics.width, row * metrics.height, (cells.last + 1) * metrics.width, (row + 1) * metrics.height)
        }.reduceOrNull { a, b -> Rect(minOf(a.left, b.left), a.top, maxOf(a.right, b.right), b.bottom) }
    }

    fun clearSelection() {
        selection = null
    }

    /** Selects everything, with the history. */
    fun selectAll() {
        val frame = frame ?: return
        val last = frame.screenLine + frame.size.rows - 1
        selection = TerminalSelection(TextPosition(frame.firstLine, 0), TextPosition(last, frame.size.columns))
    }
}

/**
 * What fingers do besides scrolling: a long press selects text and shows handles to change the selection, a quick
 * swipe keeps scrolling, and two fingers zoom. Swipes to the side are left to what is around the terminal.
 */
class TouchGestures(
    /** The user has tapped the terminal, and the program doesn't want to know. A good time to show the keyboard. */
    val onTap: () -> Unit = {},
    /** Two fingers have moved apart by this factor since the last call. */
    val onZoom: (factor: Float) -> Unit = {},
    /** Whether tapping a link opens it. */
    val opensLinks: Boolean = false,
)

/** Takes part in the input of a [Terminal] on Android, for keys of your own on the screen. */
interface TerminalInputInterceptor {
    /** Whether text goes to the terminal letter by letter. Needed by keyboards that hold it back otherwise. */
    val isCharacterBased: Boolean get() = false

    /** The modifiers that are held on the screen, for the next key or character. This is the time to release them. */
    fun takeModifiers(): KeyModifiers = KeyModifiers.None

    /** Gets each event of a key first. Returns whether that was for itself. */
    fun onKey(event: KeyEvent): Boolean = false

    /** Gets text of the input method first. Returns whether that was for itself. */
    fun onText(text: String, modifiers: KeyModifiers): Boolean = false
}

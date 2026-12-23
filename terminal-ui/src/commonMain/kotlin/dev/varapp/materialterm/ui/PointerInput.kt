package dev.varapp.materialterm.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isBackPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isForwardPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import dev.varapp.materialterm.core.KeyModifiers
import dev.varapp.materialterm.core.MouseAction
import dev.varapp.materialterm.core.MouseButton
import dev.varapp.materialterm.core.TerminalFrame
import dev.varapp.materialterm.core.TerminalMouseEvent
import dev.varapp.materialterm.core.TerminalSelection
import dev.varapp.materialterm.core.TerminalSession
import dev.varapp.materialterm.core.TextPosition
import kotlin.math.abs

/**
 * Selects text with the mouse and opens links while Ctrl is held, or passes the mouse on if the program wants it
 * and Shift isn't held. Fingers scroll.
 */
internal class PointerHandler(
    private val session: TerminalSession,
    private val metrics: CellMetrics,
    private val select: (TerminalSelection?) -> Unit,
    /** Called when the user has selected something. */
    private val selected: () -> Unit,
    private val pasteSelected: () -> Unit,
    private val requestFocus: () -> Unit,
    /** Takes the cell whose link the user could open, as column and row. */
    private val hover: (Pair<Int, Int>?) -> Unit,
    private val openLink: (String) -> Unit,
    /** Otherwise it leaves fingers to [TouchHandler]. */
    private val scrollsWithFingers: Boolean = true,
) {
    private val frame: TerminalFrame get() = session.frames.value

    private var anchor: TextPosition? = null
    private var pressedLink: VisibleLink? = null
    private var isMiddlePressed = false

    /** The buttons that the program knows to be down, the latest one last. */
    private val reportedButtons = ArrayList<MouseButton>()
    private var reportedPosition: Any? = null

    private var clicks = 0
    private var lastClick = 0L
    private var lastClickCell: Pair<Int, Int>? = null

    /** What has been scrolled, but isn't a whole row or step of the wheel yet. */
    private var scrolled = 0f
    private var wheelSteps = Offset.Zero

    suspend fun PointerInputScope.handle() = awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.first()
            val position = change.position
            if (change.type == PointerType.Touch) {
                if (!scrollsWithFingers) continue
                when (event.type) {
                    PointerEventType.Press -> {
                        scrolled = 0f
                        requestFocus()
                    }
                    PointerEventType.Move -> scroll(change.previousPosition.y - position.y, position, event)
                }
            } else {
                when (event.type) {
                    PointerEventType.Press -> {
                        requestFocus()
                        press(event, position, change.uptimeMillis, viewConfiguration.doubleTapTimeoutMillis)
                    }
                    PointerEventType.Move -> move(event, position)
                    PointerEventType.Release -> release(event, position)
                    PointerEventType.Scroll -> wheel(change.scrollDelta, position, event)
                }
                val canOpen = event.type != PointerEventType.Exit && anchor == null && !isReported(event)
                hover(if (canOpen) cell(position) else null)
            }
            event.changes.forEach { it.consume() }
        }
    }

    private fun press(event: PointerEvent, position: Offset, time: Long, doubleClickTime: Long) {
        if (isReported(event)) {
            select(null)
            for (button in event.buttons.pressed() - reportedButtons.toSet()) {
                reportedButtons += button
                report(MouseAction.Press, button, event, position)
            }
            return
        }
        if (event.buttons.isTertiaryPressed && !isMiddlePressed) {
            isMiddlePressed = true
            return pasteSelected()
        }
        if (!event.buttons.isPrimaryPressed || anchor != null) return
        val cell = cell(position)
        if (event.keyboardModifiers.run { isCtrlPressed || isMetaPressed }) {
            pressedLink = frame.linkAt(cell.first, cell.second)
            if (pressedLink != null) return
        }
        clicks = if (time - lastClick < doubleClickTime && cell == lastClickCell) clicks % 3 + 1 else 1
        lastClick = time
        lastClickCell = cell
        anchor = textPosition(position)
        when (clicks) {
            1 -> select(null)
            2 -> select(wordAt(cell))
            3 -> select(lineSelection(cell.second))
        }
    }

    private fun move(event: PointerEvent, position: Offset) {
        val start = anchor
        if (start != null && event.buttons.isPrimaryPressed) {
            if (clicks != 1) return
            if (position.y < 0) session.scrollHistory(-1)
            if (position.y > frame.size.rows * metrics.height) session.scrollHistory(1)
            select(TerminalSelection.between(start, textPosition(position)).takeIf { !it.isEmpty })
        } else if ((reportedButtons.isNotEmpty() || isReported(event)) && reportable(position) != reportedPosition) {
            report(MouseAction.Move, reportedButtons.lastOrNull() ?: MouseButton.None, event, position)
        }
    }

    private fun release(event: PointerEvent, position: Offset) {
        val pressed = event.buttons.pressed()
        if (MouseButton.Middle !in pressed) isMiddlePressed = false
        if (MouseButton.Left !in pressed) {
            if (anchor != null) selected()
            anchor = null
            val [column, row] = cell(position)
            pressedLink?.let { if (frame.linkAt(column, row)?.uri == it.uri) openLink(it.uri) }
            pressedLink = null
        }
        for (button in reportedButtons - pressed.toSet()) {
            reportedButtons -= button
            report(MouseAction.Release, button, event, position)
        }
    }

    private fun wheel(delta: Offset, position: Offset, event: PointerEvent) {
        if (!isReported(event)) {
            wheelSteps = Offset.Zero
            // Compose turns the wheel sideways while Shift is held.
            val isShifted = event.keyboardModifiers.isShiftPressed
            val pixels = (if (isShifted && delta.y == 0f) delta.x else delta.y) * WHEEL_ROWS * metrics.height
            // Shift keeps the mouse from the program.
            if (isShifted && frame.isMouseTracked) scrollRows(pixels) { session.scrollHistory(it) } else scroll(pixels, position, event)
            return
        }
        wheelSteps += delta
        val right = wheelSteps.x.toInt()
        val down = wheelSteps.y.toInt()
        wheelSteps -= Offset(right.toFloat(), down.toFloat())
        val sideways = if (right < 0) MouseButton.WheelLeft else MouseButton.WheelRight
        val vertical = if (down < 0) MouseButton.WheelUp else MouseButton.WheelDown
        repeat(abs(right)) { report(MouseAction.Press, sideways, event, position) }
        repeat(abs(down)) { report(MouseAction.Press, vertical, event, position) }
    }

    private fun scroll(pixels: Float, position: Offset, event: PointerEvent) = scrollRows(pixels) { rows ->
        val [column, row] = cell(position)
        session.scroll(rows, column, row, event.modifiers())
    }

    private inline fun scrollRows(pixels: Float, scroll: (rows: Int) -> Unit) {
        scrolled += pixels
        val rows = (scrolled / metrics.height).toInt()
        if (rows == 0) return
        scrolled -= rows * metrics.height
        scroll(rows)
    }

    private fun report(action: MouseAction, button: MouseButton, event: PointerEvent, position: Offset) {
        reportedPosition = reportable(position)
        val [column, row] = cell(position)
        val [x, y] = pixel(position)
        session.mouse(TerminalMouseEvent(action, button, column, row, event.modifiers(), x, y))
    }

    /** The position as exactly as the program wants to know it. */
    private fun reportable(position: Offset): Any = if (frame.isMouseTrackedInPixels) pixel(position) else cell(position)

    private fun isReported(event: PointerEvent) = frame.isMouseTracked && !event.keyboardModifiers.isShiftPressed

    private fun pixel(position: Offset): Pair<Int, Int> = Pair(
        position.x.toInt().coerceIn(0, (frame.size.columns * metrics.width).toInt() - 1),
        position.y.toInt().coerceIn(0, (frame.size.rows * metrics.height).toInt() - 1),
    )

    private fun cell(position: Offset): Pair<Int, Int> =
        metrics.columnAt(position, frame.size.columns) to metrics.rowAt(position, frame.size.rows)

    private fun textPosition(position: Offset) = frame.textPosition(position, metrics)

    private fun wordAt(cell: Pair<Int, Int>): TerminalSelection? = frame.wordAt(cell.first, cell.second)

    private fun lineSelection(row: Int) =
        TerminalSelection(TextPosition(frame.topLine + row, 0), TextPosition(frame.topLine + row, frame.size.columns))

    private companion object {
        const val WHEEL_ROWS = 3
    }
}

private fun PointerButtons.pressed(): List<MouseButton> = listOfNotNull(
    MouseButton.Left.takeIf { isPrimaryPressed },
    MouseButton.Middle.takeIf { isTertiaryPressed },
    MouseButton.Right.takeIf { isSecondaryPressed },
    MouseButton.Back.takeIf { isBackPressed },
    MouseButton.Forward.takeIf { isForwardPressed },
)

private fun PointerEvent.modifiers() = with(keyboardModifiers) { KeyModifiers(isShiftPressed, isAltPressed, isCtrlPressed) }

/** The gap between two characters that is closest to [position]. */
internal fun TerminalFrame.textPosition(position: Offset, metrics: CellMetrics) =
    TextPosition(topLine + metrics.rowAt(position, size.rows), metrics.boundaryAt(position, size.columns))

/** The word at that cell, or null if there is only a blank or some punctuation. */
internal fun TerminalFrame.wordAt(column: Int, row: Int): TerminalSelection? {
    val line = lines[row]
    fun isWord(column: Int): Boolean {
        if (line.isWideTail(column)) return true
        val text = line.textAt(column)
        return text.isNotBlank() && (text.length > 1 || text[0].isLetterOrDigit() || text[0] in WORD_PUNCTUATION || text[0] > '\u007F')
    }
    if (column >= line.length || !isWord(column)) return null
    var start = column
    while (start > 0 && isWord(start - 1)) start--
    var end = column + 1
    while (end < line.length && isWord(end)) end++
    return TerminalSelection(TextPosition(topLine + row, start), TextPosition(topLine + row, end))
}

/** Together with letters and digits, so that a double click selects a whole path or address. */
private const val WORD_PUNCTUATION = "_-./~:@%+#?&="

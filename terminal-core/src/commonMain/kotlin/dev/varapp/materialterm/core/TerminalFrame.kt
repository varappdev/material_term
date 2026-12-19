package dev.varapp.materialterm.core

data class TerminalSize(val columns: Int, val rows: Int) {
    init {
        require(columns > 0 && rows > 0) { "A terminal needs at least one cell, got $columns×$rows" }
    }
}

enum class CursorShape { Block, Underline, Bar }

data class CursorStyle(val shape: CursorShape = CursorShape.Block, val blinking: Boolean = false)

enum class PointerShape { Arrow, Text, Hand, Crosshair }

/** Where the cursor is in a [TerminalFrame]. */
data class TerminalCursor(val row: Int, val column: Int, val shape: CursorShape, val blinking: Boolean)

/**
 * A place between two characters. [line] counts from the first row the terminal ever had, so it stays right
 * while the terminal scrolls. It doesn't survive a change of the terminal's size.
 */
data class TextPosition(val line: Long, val column: Int) : Comparable<TextPosition> {
    override fun compareTo(other: TextPosition): Int = compareValuesBy(this, other, { it.line }, { it.column })
}

/** The text from [start] until [end]. */
data class TerminalSelection(val start: TextPosition, val end: TextPosition) {
    val isEmpty: Boolean get() = start == end

    /** The selected columns of that line, which has [columns] of them. */
    fun columnsIn(line: Long, columns: Int): IntRange {
        if (line < start.line || line > end.line) return IntRange.EMPTY
        val first = if (line == start.line) start.column else 0
        val until = if (line == end.line) end.column else columns
        return first until until
    }

    companion object {
        fun between(a: TextPosition, b: TextPosition) = TerminalSelection(minOf(a, b), maxOf(a, b))
    }
}

/** What there is to draw at one moment. Nothing in it ever changes, so any thread can use it. */
class TerminalFrame internal constructor(
    val size: TerminalSize,
    /** One for each row of [size]. */
    val lines: List<TerminalLine>,
    /** The number of the first row in [lines], see [TextPosition]. */
    val topLine: Long,
    /** The oldest row in the history. */
    val firstLine: Long,
    /** The value of [topLine] when the terminal isn't scrolled back. */
    val screenLine: Long,
    /** Null if it is hidden or scrolled out of view. */
    val cursor: TerminalCursor?,
    val palette: TerminalPalette,
    /** The default foreground and background are swapped. */
    val isReversed: Boolean,
    val isAlternateScreen: Boolean,
    /** The program wants to get the events of the mouse. */
    val isMouseTracked: Boolean,
    /** It wants to know of every pixel that the mouse moves, and not only of every cell. */
    val isMouseTrackedInPixels: Boolean,
    /** What the program wants the pointer of the mouse to look like, or null if it doesn't care. */
    val pointerShape: PointerShape?,
)

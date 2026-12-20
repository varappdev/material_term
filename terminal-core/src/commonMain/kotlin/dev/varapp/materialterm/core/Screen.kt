package dev.varapp.materialterm.core

internal data class CellPosition(val row: Int, val column: Int)

/** The rows of the main or the alternate screen, and those that have scrolled off its top. */
internal class Screen(var size: TerminalSize, maxHistory: Int, val graphics: Graphics) {
    private var lines = Array(size.rows) { MutableLine(size.columns) }
    private val history = ArrayDeque<TerminalLine>()

    var maxHistory = maxHistory
        set(value) {
            field = value
            trimHistory()
        }

    /** How many rows the history has dropped. Counting them keeps the numbers of the others stable. */
    var firstLine = 0L
        private set

    /** The number of the first row of the screen itself. */
    val screenLine: Long get() = firstLine + history.size

    operator fun get(row: Int): MutableLine = lines[row]

    /** The row with that number, whether it is in the history or on the screen. */
    fun line(number: Long): TerminalLine {
        val index = number - firstLine
        return when {
            index < 0 || index >= history.size + lines.size -> TerminalLine.Empty
            index < history.size -> history[index.toInt()]
            else -> lines[(index - history.size).toInt()].snapshot()
        }
    }

    /**
     * Moves the rows from [top] to [bottom] up. What leaves the top of the screen goes to the history. Without [keep]
     * it doesn't, and images stay where they are.
     */
    fun scrollUp(top: Int, bottom: Int, count: Int, style: CellStyle, keep: Boolean = true) {
        val before = screenLine
        repeat(count.coerceAtMost(bottom - top + 1)) {
            val line = lines[top]
            if (keep && top == 0) addToHistory(line.snapshot())
            lines.copyInto(lines, top, top + 1, bottom + 1)
            lines[bottom] = line
            line.clear(style)
        }
        if (keep && !graphics.isEmpty) graphics.scrolled(top, bottom, -count.coerceAtMost(bottom - top + 1), before, screenLine, size)
    }

    fun scrollDown(top: Int, bottom: Int, count: Int, style: CellStyle, moveImages: Boolean = true) {
        repeat(count.coerceAtMost(bottom - top + 1)) {
            val line = lines[bottom]
            lines.copyInto(lines, top + 1, top, bottom)
            lines[top] = line
            line.clear(style)
        }
        if (moveImages && !graphics.isEmpty) {
            graphics.scrolled(top, bottom, count.coerceAtMost(bottom - top + 1), screenLine, screenLine, size)
        }
    }

    fun clear(style: CellStyle) = lines.forEach { it.clear(style) }

    fun clearHistory() {
        firstLine += history.size
        history.clear()
    }

    private fun addToHistory(line: TerminalLine) {
        if (maxHistory == 0) return
        history.addLast(line)
        trimHistory()
    }

    private fun trimHistory() {
        while (history.size > maxHistory) {
            history.removeFirst()
            firstLine++
        }
    }

    /** Cuts or pads the rows. For the alternate screen, whose programs draw everything again. */
    fun resizeWithoutReflow(newSize: TerminalSize, cursor: CellPosition): CellPosition {
        val hidden = (cursor.row - newSize.rows + 1).coerceAtLeast(0)
        val old = lines
        lines = Array(newSize.rows) { row ->
            old.getOrNull(row + hidden)?.apply { resize(newSize.columns) } ?: MutableLine(newSize.columns)
        }
        size = newSize
        graphics.moveAnchors { line, column -> line - hidden to column }
        return CellPosition(cursor.row - hidden, cursor.column.coerceAtMost(newSize.columns - 1))
    }

    /** Wraps all text again for the new width. Returns where the cursor ends up. */
    fun resize(newSize: TerminalSize, cursor: CellPosition): CellPosition {
        val used = maxOf(lines.indexOfLast { it.snapshot().length > 0 }, cursor.row) + 1
        val hadSpaceBelow = used < size.rows
        val old = history + lines.take(used).map { it.snapshot() }
        val oldCursorLine = history.size + cursor.row
        val oldFirstLine = firstLine
        val newPositions = HashMap<Pair<Long, Int>, Pair<Int, Int>>()
        graphics.moveAnchors { line, column ->
            newPositions[line to column] = 0 to 0
            line to column
        }
        val imageColumns = newPositions.keys.groupBy({ it.first }, { it.second })

        val reflow = Reflow(newSize.columns)
        var newScreenLine = 0
        var newCursor = CellPosition(0, 0)
        for ([index, line] in old.withIndex()) {
            if (index == history.size) newScreenLine = reflow.position(0).row
            if (index == oldCursorLine) newCursor = reflow.position(cursor.column)
            for (column in imageColumns[oldFirstLine + index].orEmpty()) {
                // Text in front of an image moves it, and empty space doesn't.
                val offset = column.coerceAtMost(line.length)
                val position = reflow.position(offset)
                newPositions[oldFirstLine + index to column] = position.row to position.column + column - offset
            }
            reflow.add(line, next = old.getOrNull(index + 1))
        }
        reflow.finish()
        val rows = reflow.rows
        while (rows.size <= newCursor.row) rows += TerminalLine.Empty

        // Stay at the same row if everything fits. Only a screen that was full gets rows of the history back.
        val lowest = (rows.size - newSize.rows).coerceAtLeast(0)
        val start = (if (hadSpaceBelow) maxOf(lowest, newScreenLine) else lowest).coerceAtMost(newCursor.row)

        // The rows have new numbers, so don't reuse the old ones.
        firstLine = screenLine + lines.size
        history.clear()
        for (index in 0 until start) addToHistory(rows[index])
        lines = Array(newSize.rows) { row ->
            MutableLine(newSize.columns).apply { rows.getOrNull(start + row)?.let(::load) }
        }
        size = newSize
        graphics.moveAnchors { line, column ->
            val index = line - oldFirstLine
            val newFirstLine = screenLine - start
            when {
                index < 0 -> newFirstLine + index to column
                index >= old.size -> newFirstLine + rows.size + index - old.size to column
                else -> newPositions.getValue(line to column).let { [row, newColumn] -> newFirstLine + row to newColumn }
            }
        }
        return CellPosition(newCursor.row - start, newCursor.column.coerceAtMost(newSize.columns - 1))
    }
}

/** Joins the rows that were wrapped, and splits them again at another width. */
private class Reflow(private val columns: Int) {
    val rows = ArrayList<TerminalLine>()
    private var codePoints = IntArray(256)
    private var styles = LongArray(256)
    private var clusters = arrayOfNulls<String>(256)
    private var extras = arrayOfNulls<CellExtras>(256)
    private var length = 0

    /** Where the cell that is [offset] after what has been added so far will be. */
    fun position(offset: Int): CellPosition {
        var row = rows.size
        var start = 0
        while (start + columns <= length + offset) {
            start = endOfFullRow(start)
            row++
        }
        return CellPosition(row, length + offset - start)
    }

    fun add(line: TerminalLine, next: TerminalLine?) {
        if (length == 0 && !line.wrapped && line.length <= columns) {
            rows += line
            return
        }
        // The last cell stayed empty if a wide character didn't fit in it. That isn't part of the text.
        val isPadded = line.wrapped && line.length > 0 && line.codePointAt(line.length - 1) == 0 &&
            next != null && next.isWideTail(1)
        append(line, if (isPadded) line.length - 1 else line.length)
        if (!line.wrapped) finish()
    }

    fun finish() {
        if (columns == 1) blankWideCharacters()
        var start = 0
        while (start < length) {
            val end = endOfRow(start)
            rows += TerminalLine(
                codePoints.copyOfRange(start, end),
                styles.copyOfRange(start, end),
                clusters.copyOfRange(start, end).takeIf { cells -> cells.any { it != null } },
                extras.copyOfRange(start, end).takeIf { cells -> cells.any { it != null } },
                wrapped = end < length,
            )
            start = end
        }
        length = 0
    }

    /** There is no room for them if the terminal is that narrow. */
    private fun blankWideCharacters() {
        for (index in 1 until length) if (codePoints[index] == WIDE_TAIL) codePoints.fill(0, index - 1, index + 1)
    }

    private fun endOfRow(start: Int): Int = endOfFullRow(start).coerceAtMost(length)

    /** A row ends a cell early if a wide character doesn't fit. */
    private fun endOfFullRow(start: Int): Int {
        val end = start + columns
        return if (end < length && codePoints[end] == WIDE_TAIL && end - 1 > start) end - 1 else end
    }

    private fun append(line: TerminalLine, count: Int) {
        if (length + count > codePoints.size) {
            val capacity = maxOf(codePoints.size * 2, length + count)
            codePoints = codePoints.copyOf(capacity)
            styles = styles.copyOf(capacity)
            clusters = clusters.copyOf(capacity)
            extras = extras.copyOf(capacity)
        }
        line.codePoints.copyInto(codePoints, length, 0, count)
        line.styles.copyInto(styles, length, 0, count)
        if (line.clusters != null) line.clusters.copyInto(clusters, length, 0, count)
        else clusters.fill(null, length, length + count)
        if (line.extras != null) line.extras.copyInto(extras, length, 0, count)
        else extras.fill(null, length, length + count)
        length += count
    }
}

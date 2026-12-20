package dev.varapp.materialterm.core

/** The code point of the second cell of a wide character. */
internal const val WIDE_TAIL = -1

/** What few cells have, and [CellStyle] has no room for. Cells that were written together share it. */
internal class CellExtras(val link: TerminalLink?, val underlineColor: TerminalColor)

/**
 * One row of the terminal. It never changes, so whoever draws it can cache by identity: a row that the
 * program hasn't touched is the same object in the next [TerminalFrame].
 *
 * Empty cells at the end are left out. Reading past [length] gives an empty cell.
 */
class TerminalLine internal constructor(
    internal val codePoints: IntArray,
    internal val styles: LongArray,
    internal val clusters: Array<String?>?,
    internal val extras: Array<CellExtras?>?,
    /** The text goes on in the next row, because it didn't fit in this one. */
    val wrapped: Boolean,
) {
    val length: Int get() = codePoints.size

    /** 0 if the cell is empty. */
    fun codePointAt(column: Int): Int = if (column < length) codePoints[column] else 0

    fun styleAt(column: Int): CellStyle = CellStyle(if (column < length) styles[column] else 0)

    fun linkAt(column: Int): TerminalLink? = if (column < length) extras?.get(column)?.link else null

    /** The default colour stands for that of the text. */
    fun underlineColorAt(column: Int): TerminalColor =
        (if (column < length) extras?.get(column)?.underlineColor else null) ?: TerminalColor.Default

    /** The cell belongs to the wide character that starts in the cell before it. */
    fun isWideTail(column: Int): Boolean = codePointAt(column) == WIDE_TAIL

    fun widthAt(column: Int): Int = if (isWideTail(column + 1)) 2 else 1

    /** The character with everything that combines with it. Empty for an empty cell. */
    fun textAt(column: Int): String {
        val codePoint = codePointAt(column)
        if (codePoint <= 0) return ""
        clusters?.get(column)?.let { return it }
        if (codePoint < ASCII_STRINGS.size) return ASCII_STRINGS[codePoint]
        return StringBuilder(2).appendCodePoint(codePoint).toString()
    }

    /** The text of the columns from [from] until [to], without the empty cells at the end of the row. */
    fun text(from: Int = 0, to: Int = length): String = buildString {
        for (column in from.coerceAtLeast(0) until to.coerceAtMost(this@TerminalLine.length)) {
            when (val codePoint = codePoints[column]) {
                WIDE_TAIL -> {}
                // The last cell of a wrapped row is only empty if a wide character didn't fit in it.
                0 -> if (!wrapped || column < this@TerminalLine.length - 1) append(' ')
                else -> clusters?.get(column)?.let(::append) ?: appendCodePoint(codePoint)
            }
        }
    }

    internal companion object {
        val Empty = TerminalLine(IntArray(0), LongArray(0), null, null, false)
        private val ASCII_STRINGS = Array(128) { it.toChar().toString() }
    }
}

/** A row of the screen that the program is writing to. */
internal class MutableLine(columns: Int) {
    private var codePoints = IntArray(columns)
    private var styles = LongArray(columns)
    private var clusters: Array<String?>? = null
    private var extras: Array<CellExtras?>? = null
    private var hasWide = false
    private var snapshot: TerminalLine? = null

    val columns: Int get() = codePoints.size

    var wrapped = false
        set(value) {
            if (field != value) snapshot = null
            field = value
        }

    fun set(column: Int, codePoint: Int, width: Int, style: CellStyle, extra: CellExtras? = null) {
        snapshot = null
        if (width == 1 && !hasWide && extra == null && clusters == null && extras == null) {
            codePoints[column] = codePoint
            styles[column] = style.bits
            return
        }
        splitWide(column)
        splitWide(column + width)
        if (extra != null && extras == null) extras = arrayOfNulls(columns)
        put(column, codePoint, style.bits, extra)
        if (width == 2) {
            hasWide = true
            put(column + 1, WIDE_TAIL, style.bits, extra)
        }
    }

    /** Adds a code point without a width of its own to the character at [column]. */
    fun combine(column: Int, codePoint: Int) {
        val lead = leadOf(column)
        if (codePoints[lead] <= 0) return
        snapshot = null
        val all = clusters ?: arrayOfNulls<String>(columns).also { clusters = it }
        val text = all[lead] ?: StringBuilder(2).appendCodePoint(codePoints[lead]).toString()
        // Nothing legitimate is this long, and a stream of combining marks mustn't eat all memory.
        if (text.length < 32) all[lead] = StringBuilder(text).appendCodePoint(codePoint).toString()
    }

    /** The cell where the character at [column] starts. */
    fun leadOf(column: Int): Int = if (column > 0 && codePoints[column] == WIDE_TAIL) column - 1 else column

    /** Null unless the character has several code points. */
    fun clusterAt(column: Int): String? = clusters?.get(column)

    /** The same as [TerminalLine.textAt]. */
    fun textAt(column: Int): String {
        val codePoint = codePoints[column]
        if (codePoint <= 0) return ""
        return clusters?.get(column) ?: StringBuilder(2).appendCodePoint(codePoint).toString()
    }

    fun codePointAt(column: Int): Int = codePoints[column]

    fun isWide(column: Int): Boolean = column + 1 < columns && codePoints[column + 1] == WIDE_TAIL

    /** Lets the character at [column] take the next cell too. */
    fun widen(column: Int) {
        snapshot = null
        splitWide(column + 2)
        hasWide = true
        put(column + 1, WIDE_TAIL, styles[column], extras?.get(column))
    }

    /** Puts the character at [sourceColumn] of [source] here, in two cells. */
    fun setWide(column: Int, source: MutableLine, sourceColumn: Int) {
        val text = source.textAt(sourceColumn)
        val style = CellStyle(source.styles[sourceColumn])
        set(column, source.codePoints[sourceColumn], 2, style, source.extras?.get(sourceColumn))
        val all = clusters ?: arrayOfNulls<String>(columns).also { clusters = it }
        all[column] = text
    }

    fun erase(from: Int, to: Int, style: CellStyle) {
        if (from >= to) return
        snapshot = null
        splitWide(from)
        splitWide(to)
        codePoints.fill(0, from, to)
        styles.fill(style.erased.bits, from, to)
        clusters?.fill(null, from, to)
        extras?.fill(null, from, to)
    }

    fun clear(style: CellStyle) {
        erase(0, columns, style)
        clusters = null
        extras = null
        hasWide = false
        wrapped = false
    }

    fun insertCells(column: Int, count: Int, style: CellStyle) {
        val shifted = count.coerceAtMost(columns - column)
        splitWide(column)
        splitWide(columns - shifted)
        move(from = column, to = column + shifted, count = columns - column - shifted)
        // The cells are stale copies now. Don't let erase() find half a character at their edges.
        codePoints.fill(0, column, column + shifted)
        erase(column, column + shifted, style)
    }

    fun deleteCells(column: Int, count: Int, style: CellStyle) {
        val removed = count.coerceAtMost(columns - column)
        splitWide(column)
        splitWide(column + removed)
        move(from = column + removed, to = column, count = columns - column - removed)
        codePoints.fill(0, columns - removed, columns)
        erase(columns - removed, columns, style)
    }

    fun resize(columns: Int) {
        if (columns == this.columns) return
        snapshot = null
        splitWide(columns)
        codePoints = codePoints.copyOf(columns)
        styles = styles.copyOf(columns)
        clusters = clusters?.copyOf(columns)
        extras = extras?.copyOf(columns)
        wrapped = false
    }

    fun load(line: TerminalLine) {
        val count = line.length.coerceAtMost(columns)
        codePoints.fill(0)
        styles.fill(0)
        line.codePoints.copyInto(codePoints, 0, 0, count)
        line.styles.copyInto(styles, 0, 0, count)
        clusters = line.clusters?.copyOf(columns)
        extras = line.extras?.copyOf(columns)
        hasWide = line.codePoints.any { it == WIDE_TAIL }
        wrapped = line.wrapped
        snapshot = null
    }

    fun snapshot(): TerminalLine = snapshot ?: createSnapshot().also { snapshot = it }

    private fun createSnapshot(): TerminalLine {
        var length = columns
        if (!wrapped) while (length > 0 && codePoints[length - 1] == 0 && styles[length - 1] == 0L) length--
        if (length == 0) return TerminalLine.Empty
        return TerminalLine(
            codePoints.copyOf(length),
            styles.copyOf(length),
            clusters?.copyOf(length),
            extras?.copyOf(length),
            wrapped,
        )
    }

    private fun put(column: Int, codePoint: Int, style: Long, extra: CellExtras? = null) {
        codePoints[column] = codePoint
        styles[column] = style
        clusters?.set(column, null)
        extras?.set(column, extra)
    }

    /** Blanks the wide character that the boundary before [column] cuts in two. */
    private fun splitWide(column: Int) {
        if (column <= 0 || column >= columns || codePoints[column] != WIDE_TAIL) return
        put(column - 1, 0, styles[column - 1])
        put(column, 0, styles[column])
    }

    private fun move(from: Int, to: Int, count: Int) {
        snapshot = null
        codePoints.copyInto(codePoints, to, from, from + count)
        styles.copyInto(styles, to, from, from + count)
        clusters?.let { it.copyInto(it, to, from, from + count) }
        extras?.let { it.copyInto(it, to, from, from + count) }
    }
}

package dev.varapp.materialterm.core

import kotlin.io.encoding.Base64
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * Applies the output of a program to the screen. It is an xterm without its rarer features, so programs
 * should run with `TERM=xterm-256color`. Not safe for use by several threads, [TerminalSession] sees to that.
 */
internal class Emulator(
    size: TerminalSize,
    palette: TerminalPalette,
    maxHistory: Int,
    private val listener: Listener,
    maxImageBytes: Long = DEFAULT_MAX_IMAGE_BYTES,
    timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) : VtHandler {
    interface Listener {
        fun reply(text: String)
        fun titleChanged(title: String)

        /** Null if there is nothing to report any more. */
        fun progressChanged(progress: TerminalProgress?)
        fun bell()

        /** The program wants that text to be in the clipboard. */
        fun copy(text: String)

        /** The program has started an update, or finished it. */
        fun synchronizedUpdateChanged(active: Boolean)

        /** See [TerminalConnection.readImage]. */
        fun readImage(location: ImageLocation, name: String, offset: Long, maxLength: Int): ByteArray? = null

        /** Optional native zlib decoder. */
        fun inflateZlib(data: ByteArray, offset: Int, length: Int, limit: Int, expected: Int): ByteArray =
            inflate(data, limit, expected, length, offset)
    }

    private class SavedCursor(
        val position: CellPosition,
        val style: CellStyle,
        val underlineColor: TerminalColor,
        val originMode: Boolean,
        val wrapPending: Boolean,
        val lineDrawing: BooleanArray,
        val charset: Int,
    )

    private val parser = VtParser(this)
    private val graphicsHost = object : Graphics.Host {
        override val maxImageBytes = maxImageBytes
        override val timeSource = timeSource
        override fun reply(text: String) = listener.reply(text)
        override fun readImage(location: ImageLocation, name: String, offset: Long, maxLength: Int) =
            listener.readImage(location, name, offset, maxLength)

        override fun inflateZlib(data: ByteArray, offset: Int, length: Int, limit: Int, expected: Int) =
            listener.inflateZlib(data, offset, length, limit, expected)
    }
    private val mainScreen = Screen(size, maxHistory, Graphics(graphicsHost))
    private val alternateScreen = Screen(size, 0, Graphics(graphicsHost))
    private var screen = mainScreen
    private var savedMain: SavedCursor? = null
    private var savedAlternate: SavedCursor? = null
    private val mainKeyboard = KeyboardModes()
    private val alternateKeyboard = KeyboardModes()
    private val keyboard get() = if (screen === mainScreen) mainKeyboard else alternateKeyboard

    var size = size
        private set
    private val columns get() = size.columns
    private val rows get() = size.rows

    private var row = 0
    private var column = 0

    /** The last column was written to. The next character goes to the next row, but the cursor isn't there yet. */
    private var wrapPending = false
    private var style = CellStyle.Default
    private var link: TerminalLink? = null
        set(value) {
            field = value
            updateExtras()
        }
    private var underlineColor = TerminalColor.Default
        set(value) {
            if (field == value) return
            field = value
            updateExtras()
        }

    /** Null as long as there is nothing in it. */
    private var extras: CellExtras? = null
    private var top = 0
    private var bottom = size.rows - 1
    private var tabStops = defaultTabStops(size.columns)

    /** Whether G0 and G1 are the line drawing characters of DEC instead of ASCII. */
    private var lineDrawing = BooleanArray(2)
    private var charset = 0
    private var isLineDrawing = false
    private var lastPrinted = 0

    /**
     * Characters of several code points, such as flags, share their cells. Only if the program asks for it, because
     * others count the width of each code point, and would lose track of the cursor.
     */
    private var graphemeClusters = false
    private var autoWrap = true
    private var originMode = false
    private var insertMode = false
    private var reversed = false
    private var cursorVisible = true

    /** These are null as long as the program hasn't chosen, and [defaultCursor] applies. */
    private var cursorShape: CursorShape? = null
    private var cursorBlinking: Boolean? = null
    private var sgrMouse = false
    private var pixelMouse = false
    private var pointerShape: PointerShape? = null
    private var progress: TerminalProgress? = null
        set(value) {
            field = value
            listener.progressChanged(value)
        }
    private var alternateScroll = true

    private var newLineMode = false
    private var applicationCursor = false
    var bracketedPaste = false
        private set
    var focusReporting = false
        private set
    var mouseTracking = MouseTracking.Off
        private set

    /** The program is in the middle of an update, and nothing should be drawn until it is done. */
    var synchronizedUpdate = false
        private set

    /** What the user of the library chose. Programs may change [palette], and go back to this. */
    private var basePalette = palette
    private var palette = palette
    var defaultCursor = CursorStyle()

    /** The family and the size in points, only for programs that ask, such as fastfetch. */
    var fontName: String? = null
    var fontPoints: Float? = null

    /** The first row in view while the terminal is scrolled back. */
    private var viewLine: Long? = null

    fun feed(bytes: ByteArray, length: Int = bytes.size) = parser.feed(bytes, length)

    fun frame(): TerminalFrame {
        val screenLine = screen.screenLine
        // The history may have dropped the rows that were in view.
        val topLine = viewLine?.coerceAtLeast(screen.firstLine) ?: screenLine
        val cursorRow = screenLine + row - topLine
        val lines = List(rows) { screen.line(topLine + it) }
        return TerminalFrame(
            size = size,
            lines = lines,
            topLine = topLine,
            firstLine = screen.firstLine,
            screenLine = screenLine,
            cursor = if (cursorVisible && cursorRow < rows) {
                TerminalCursor(cursorRow.toInt(), column, cursorShape ?: defaultCursor.shape, isCursorBlinking)
            } else {
                null
            },
            images = if (screen.graphics.hasImages) {
                screen.graphics.visible(topLine, site(), lines, ImageColors(palette, reversed))
            } else {
                emptyList()
            },
            palette = palette,
            isReversed = reversed,
            isAlternateScreen = screen === alternateScreen,
            isMouseTracked = mouseTracking != MouseTracking.Off,
            isMouseTrackedInPixels = mouseTracking != MouseTracking.Off && pixelMouse,
            pointerShape = pointerShape,
            isKeyboardEnhanced = isKeyboardEnhanced,
        )
    }

    fun setPalette(palette: TerminalPalette) {
        basePalette = palette
        this.palette = palette
    }

    fun setMaxHistory(rows: Int) {
        mainScreen.maxHistory = rows
    }

    private val isCursorBlinking get() = cursorBlinking ?: defaultCursor.blinking

    fun endSynchronizedUpdate() {
        synchronizedUpdate = false
    }

    /** Moves the view by [lines], back in time if it is negative. */
    fun scrollView(lines: Int) {
        val line = ((viewLine ?: screen.screenLine) + lines).coerceAtLeast(screen.firstLine)
        viewLine = line.takeIf { it < screen.screenLine }
    }

    fun followOutput() {
        viewLine = null
    }

    fun text(selection: TerminalSelection): String = buildString {
        // Not more than there is, however large the selection.
        val first = maxOf(selection.start.line, screen.firstLine)
        val last = minOf(selection.end.line, screen.screenLine + rows - 1)
        for (number in first..last) {
            val line = screen.line(number)
            val range = selection.columnsIn(number, columns)
            append(line.text(range.first, range.last + 1).let { if (line.wrapped) it else it.trimEnd() })
            if (number < last && !line.wrapped) append('\n')
        }
    }

    val isKeyboardEnhanced: Boolean get() = KeyboardModes.isEnhanced(keyboard.flags)

    /** Empty if the program doesn't want to know. */
    fun encodeKey(event: TerminalKeyEvent): String =
        InputEncoder.key(event, keyboard.flags, applicationCursor, newLineMode)

    fun encodeText(text: String): String = InputEncoder.text(text, keyboard.flags)

    fun encodeMouse(event: TerminalMouseEvent): ByteArray? = InputEncoder.mouse(
        event,
        mouseTracking,
        if (pixelMouse) MouseEncoding.SgrPixels else if (sgrMouse) MouseEncoding.Sgr else MouseEncoding.Old,
    )

    /** Programs that fill the screen but don't know about the mouse get arrow keys when its wheel turns. */
    val wheelSendsArrows: Boolean get() = screen === alternateScreen && alternateScroll

    fun resize(newSize: TerminalSize) {
        if (newSize == size) return
        if (newSize.columns == columns && newSize.rows == rows) {
            size = newSize
            mainScreen.size = newSize
            alternateScreen.size = newSize
            return
        }
        val cursor = CellPosition(row, column)
        val newCursor = if (screen === mainScreen) {
            alternateScreen.resizeWithoutReflow(newSize, CellPosition(0, 0))
            mainScreen.resize(newSize, cursor)
        } else {
            // The cursor of the main screen was saved on the way here.
            val saved = savedMain
            val position = mainScreen.resize(newSize, saved?.position ?: CellPosition(0, 0))
            savedMain = saved?.run { SavedCursor(position, style, underlineColor, originMode, false, lineDrawing, charset) }
            alternateScreen.resizeWithoutReflow(newSize, cursor)
        }
        size = newSize
        row = newCursor.row
        column = newCursor.column
        wrapPending = false
        top = 0
        bottom = rows - 1
        tabStops = defaultTabStops(columns)
        viewLine = null
    }

    // Images

    private fun site() = Graphics.Site(screen.screenLine, screen.firstLine, row, column, size)

    override fun apc(bytes: ByteArray, start: Int, end: Int) {
        if (end <= start || bytes[start] != 'G'.code.toByte()) return
        val extent = screen.graphics.execute(bytes, start + 1, end, site()) ?: return
        // To the last row of the image, right behind it.
        repeat(extent.rows - 1) { index() }
        column += extent.columns
        if (column >= columns) {
            column = 0
            index()
        }
        wrapPending = false
    }

    /** Goes on with animations. Returns whether that changed anything. */
    fun animate(): Boolean = screen.graphics.animate()

    /** When to call [animate] again, or null if nothing moves. */
    fun untilNextImage(): Duration? = screen.graphics.untilNextFrame()

    // Text

    override fun print(codePoint: Int) {
        val character = if (isLineDrawing && codePoint in 0x60..0x7E) DEC_GRAPHICS[codePoint - 0x60].code else codePoint
        val width = cellWidth(character)
        if (width == 0) {
            val target = if (wrapPending) column else column - 1
            if (target >= 0) {
                screen[row].combine(target, character)
                if (character == EMOJI_VARIATION && graphemeClusters) showAsEmoji(target)
            }
            return
        }
        if (graphemeClusters && character >= 0x300 && joinCluster(character)) return
        if (wrapPending && autoWrap) wrap()
        if (width > columns - column) {
            if (!autoWrap || width > columns) return
            screen[row].erase(column, columns, style)
            wrap()
        }
        val line = screen[row]
        if (insertMode) line.insertCells(column, width, style)
        line.set(column, character, width, style, extras)
        lastPrinted = character
        if (column + width < columns) {
            column += width
            wrapPending = false
        } else {
            column = columns - 1
            wrapPending = true
        }
    }

    /** Adds the character to the one before the cursor if they belong together. */
    private fun joinCluster(character: Int): Boolean {
        val target = if (wrapPending) column else column - 1
        if (target < 0) return false
        val line = screen[row]
        val lead = line.leadOf(target)
        val first = line.codePointAt(lead)
        if (first <= 0 || !joins(first, line.clusterAt(lead), character)) return false
        line.combine(lead, character)
        if (character in FLAG_LETTERS) widen(lead)
        return true
    }

    private fun showAsEmoji(target: Int) {
        val line = screen[row]
        val lead = line.leadOf(target)
        val text = line.textAt(lead)
        // Only right behind a single character that has both looks.
        if (text.length < 2 || text.last().code != EMOJI_VARIATION) return
        val codePoint = line.codePointAt(lead)
        if (text.length - 1 == (if (codePoint < 0x10000) 1 else 2) && NARROW_EMOJI_RANGES.containsInRange(codePoint)) widen(lead)
    }

    /** Gives the character right before the cursor a second cell. */
    private fun widen(lead: Int) {
        val line = screen[row]
        if (line.isWide(lead)) return
        if (lead + 1 < columns) {
            if (insertMode) line.insertCells(lead + 1, 1, style)
            line.widen(lead)
            if (lead + 2 < columns) column = lead + 2 else {
                column = columns - 1
                wrapPending = true
            }
        } else if (autoWrap && columns >= 2) {
            // It has to move to the next row, as if it had been wide from the beginning.
            val moved = MutableLine(2).apply { setWide(0, line, lead) }
            line.erase(lead, columns, style)
            wrap()
            if (insertMode) screen[row].insertCells(0, 2, style)
            screen[row].setWide(0, moved, 0)
            column = if (columns > 2) 2 else 1
            wrapPending = columns == 2
        }
    }

    /** Repeats the last character, with everything that has joined it. */
    private fun repeatLast(count: Int) {
        if (lastPrinted == 0) return
        val target = if (wrapPending) column else column - 1
        val line = screen[row]
        val lead = if (target >= 0) line.leadOf(target) else 0
        val cluster = if (target >= 0 && line.codePointAt(lead) == lastPrinted) line.textAt(lead) else null
        repeat(count.coerceAtMost(columns * rows)) { cluster?.forEachCodePoint(::print) ?: print(lastPrinted) }
    }

    private fun wrap() {
        screen[row].wrapped = true
        column = 0
        wrapPending = false
        index()
    }

    override fun control(code: Int) {
        when (code) {
            0x07 -> listener.bell()
            0x08 -> moveTo(row, column - 1)
            0x09 -> tab(1)
            0x0A, 0x0B, 0x0C -> {
                index()
                if (newLineMode) column = 0
                wrapPending = false
            }
            0x0D -> moveTo(row, 0)
            0x0E -> {
                charset = 1
                isLineDrawing = lineDrawing[1]
            }
            0x0F -> {
                charset = 0
                isLineDrawing = lineDrawing[0]
            }
        }
    }

    /** Moves down, and scrolls if that isn't possible. */
    private fun index() {
        if (row == bottom) screen.scrollUp(top, bottom, 1, style) else if (row < rows - 1) row++
    }

    private fun reverseIndex() {
        wrapPending = false
        if (row == top) screen.scrollDown(top, bottom, 1, style) else if (row > 0) row--
    }

    private fun tab(count: Int) {
        repeat(count.coerceAtMost(columns)) {
            do column++ while (column < columns - 1 && !tabStops[column])
            column = column.coerceAtMost(columns - 1)
        }
        wrapPending = false
    }

    private fun backTab(count: Int) {
        repeat(count.coerceAtMost(columns)) {
            do column-- while (column > 0 && !tabStops[column])
            column = column.coerceAtLeast(0)
        }
        wrapPending = false
    }

    private fun moveTo(row: Int, column: Int) {
        this.row = row.coerceIn(0, rows - 1)
        this.column = column.coerceIn(0, columns - 1)
        wrapPending = false
    }

    /** Moves to a row that counts from the top of the scrolling region in origin mode. */
    private fun address(row: Int, column: Int) =
        if (originMode) moveTo((row + top).coerceIn(top, bottom), column) else moveTo(row, column)

    /** Moves up or down, and not out of the scrolling region. */
    private fun moveVertically(count: Int, column: Int = this.column) {
        val first = if (row >= top) top else 0
        val last = if (row <= bottom) bottom else rows - 1
        moveTo((row + count).coerceIn(first, last), column)
    }

    // Escape sequences

    override fun escape(intermediate: Char?, final: Char) {
        when (intermediate) {
            null -> when (final) {
                '7' -> saveCursor()
                '8' -> restoreCursor()
                'D' -> {
                    index()
                    wrapPending = false
                }
                'E' -> {
                    index()
                    moveTo(row, 0)
                }
                'H' -> tabStops[column] = true
                'M' -> reverseIndex()
                'c' -> reset()
            }
            '(' -> {
                lineDrawing[0] = final == '0'
                isLineDrawing = lineDrawing[charset]
            }
            ')' -> {
                lineDrawing[1] = final == '0'
                isLineDrawing = lineDrawing[charset]
            }
            '#' -> if (final == '8') {
                for (row in 0 until rows) {
                    screen[row].wrapped = false
                    for (column in 0 until columns) screen[row].set(column, 'E'.code, 1, CellStyle.Default)
                }
                top = 0
                bottom = rows - 1
                moveTo(0, 0)
            }
        }
    }

    private fun saveCursor() {
        val saved = SavedCursor(
            CellPosition(row, column), style, underlineColor, originMode, wrapPending, lineDrawing.copyOf(), charset,
        )
        if (screen === mainScreen) savedMain = saved else savedAlternate = saved
    }

    private fun restoreCursor() {
        val saved = if (screen === mainScreen) savedMain else savedAlternate
        style = saved?.style ?: CellStyle.Default
        underlineColor = saved?.underlineColor ?: TerminalColor.Default
        originMode = saved?.originMode ?: false
        lineDrawing = saved?.lineDrawing?.copyOf() ?: BooleanArray(2)
        charset = saved?.charset ?: 0
        isLineDrawing = lineDrawing[charset]
        moveTo(saved?.position?.row ?: 0, saved?.position?.column ?: 0)
        wrapPending = saved?.wrapPending ?: false
    }

    private fun reset() {
        switchScreen(alternate = false)
        mainScreen.clear(CellStyle.Default)
        mainScreen.clearHistory()
        mainScreen.graphics.clear()
        alternateScreen.graphics.clear()
        savedMain = null
        savedAlternate = null
        mainKeyboard.clear()
        alternateKeyboard.clear()
        softReset()
        autoWrap = true
        graphemeClusters = false
        reversed = false
        newLineMode = false
        bracketedPaste = false
        focusReporting = false
        mouseTracking = MouseTracking.Off
        sgrMouse = false
        pixelMouse = false
        pointerShape = null
        progress = null
        link = null
        alternateScroll = true
        synchronizedUpdate = false
        cursorShape = null
        cursorBlinking = null
        palette = basePalette
        tabStops = defaultTabStops(columns)
        viewLine = null
        moveTo(0, 0)
    }

    private fun softReset() {
        resetStyle()
        top = 0
        bottom = rows - 1
        originMode = false
        insertMode = false
        applicationCursor = false
        cursorVisible = true
        lineDrawing = BooleanArray(2)
        charset = 0
        isLineDrawing = false
    }

    private fun switchScreen(alternate: Boolean) {
        val target = if (alternate) alternateScreen else mainScreen
        if (screen === target) return
        screen = target
        viewLine = null
    }

    // Control sequences

    override fun csi(prefix: Char?, parameters: CsiParameters, intermediate: Char?, final: Char) {
        when {
            intermediate != null -> csiWithIntermediate(prefix, parameters, intermediate, final)
            prefix == '?' -> privateCsi(parameters, final)
            prefix == '>' -> when (final) {
                'c' -> listener.reply("\u001B[>0;100;0c")
                'q' -> listener.reply("\u001BP>|material-term\u001B\\")
                'u' -> keyboard.push(parameters.get(0))
            }
            prefix == '<' -> if (final == 'u') keyboard.pop(parameters.get(0, 1))
            prefix == '=' -> if (final == 'u') keyboard.change(parameters.get(0), parameters.get(1, 1))
            prefix == null -> plainCsi(parameters, final)
        }
    }

    private fun csiWithIntermediate(prefix: Char?, parameters: CsiParameters, intermediate: Char, final: Char) {
        when {
            prefix == null && intermediate == ' ' && final == 'q' -> {
                val shape = parameters.get(0)
                cursorShape = when (shape) {
                    0 -> null
                    3, 4 -> CursorShape.Underline
                    5, 6 -> CursorShape.Bar
                    else -> CursorShape.Block
                }
                cursorBlinking = if (shape == 0) null else shape % 2 == 1
            }
            prefix == null && intermediate == '!' && final == 'p' -> softReset()
            intermediate == '$' && final == 'p' -> {
                val mode = parameters.get(0)
                val isSet = if (prefix == '?') privateMode(mode) else if (prefix == null) ansiMode(mode) else return
                val state = when (isSet) {
                    null -> 0
                    true -> 1
                    false -> 2
                }
                listener.reply("\u001B[${prefix ?: ""}$mode;$state\$y")
            }
        }
    }

    private fun privateCsi(parameters: CsiParameters, final: Char) {
        when (final) {
            'h', 'l' -> for (index in 0 until parameters.count) setPrivateMode(parameters.get(index), final == 'h')
            'J' -> eraseInDisplay(parameters.get(0))
            'K' -> eraseInLine(parameters.get(0))
            'n' -> if (parameters.get(0) == 6) reportCursor("?")
            'u' -> listener.reply("\u001B[?${keyboard.flags}u")
        }
    }

    private fun plainCsi(parameters: CsiParameters, final: Char) {
        val count = parameters.get(0, 1)
        val line = screen[row]
        when (final) {
            '@' -> {
                line.insertCells(column, count, style)
                wrapPending = false
            }
            'A' -> moveVertically(-count)
            'B', 'e' -> moveVertically(count)
            'C', 'a' -> moveTo(row, column + count)
            'D' -> moveTo(row, column - count)
            'E' -> moveVertically(count, column = 0)
            'F' -> moveVertically(-count, column = 0)
            'G', '`' -> moveTo(row, count - 1)
            'H', 'f' -> address(count - 1, parameters.get(1, 1) - 1)
            'I' -> tab(count)
            'J' -> eraseInDisplay(parameters.get(0))
            'K' -> eraseInLine(parameters.get(0))
            'L' -> if (row in top..bottom) {
                screen.scrollDown(row, bottom, count, style, moveImages = false)
                moveTo(row, 0)
            }
            'M' -> if (row in top..bottom) {
                screen.scrollUp(row, bottom, count, style, keep = false)
                moveTo(row, 0)
            }
            'P' -> {
                line.deleteCells(column, count, style)
                wrapPending = false
            }
            'S' -> screen.scrollUp(top, bottom, count, style)
            // With more numbers it is about highlighting the mouse.
            'T' -> if (parameters.count <= 1) screen.scrollDown(top, bottom, count, style)
            'X' -> {
                line.erase(column, (column + count).coerceAtMost(columns), style)
                wrapPending = false
            }
            'Z' -> backTab(count)
            'b' -> repeatLast(count)
            'c' -> listener.reply("\u001B[?62;22;52c")
            'd' -> address(count - 1, column)
            'g' -> when (parameters.get(0)) {
                0 -> tabStops[column] = false
                3 -> tabStops.fill(false)
            }
            'h', 'l' -> for (index in 0 until parameters.count) when (parameters.get(index)) {
                4 -> insertMode = final == 'h'
                20 -> newLineMode = final == 'h'
            }
            'm' -> selectGraphicRendition(parameters)
            'n' -> when (parameters.get(0)) {
                5 -> listener.reply("\u001B[0n")
                6 -> reportCursor("")
            }
            'r' -> {
                val newTop = count - 1
                val newBottom = parameters.get(1, rows).coerceAtMost(rows) - 1
                if (newTop < newBottom) {
                    top = newTop
                    bottom = newBottom
                    address(0, 0)
                }
            }
            's' -> saveCursor()
            't' -> when (parameters.get(0)) {
                14 -> if (size.hasPixels) listener.reply("\u001B[4;${rows * size.cellHeight};${columns * size.cellWidth}t")
                16 -> if (size.hasPixels) listener.reply("\u001B[6;${size.cellHeight};${size.cellWidth}t")
                18 -> listener.reply("\u001B[8;$rows;${columns}t")
            }
            'u' -> restoreCursor()
        }
    }

    private fun reportCursor(prefix: String) {
        val reportedRow = if (originMode) row - top else row
        listener.reply("\u001B[$prefix${reportedRow + 1};${column + 1}R")
    }

    private fun eraseInLine(part: Int) {
        val line = screen[row]
        when (part) {
            0 -> {
                line.erase(column, columns, style)
                line.wrapped = false
            }
            1 -> line.erase(0, column + 1, style)
            2 -> line.clear(style)
        }
        wrapPending = false
    }

    private fun eraseInDisplay(part: Int) {
        when (part) {
            0 -> {
                eraseInLine(0)
                for (below in row + 1 until rows) screen[below].clear(style)
            }
            1 -> {
                for (above in 0 until row) screen[above].clear(style)
                eraseInLine(1)
            }
            2 -> {
                screen.clear(style)
                screen.graphics.clearScreen(site())
            }
            3 -> {
                screen.clearHistory()
                viewLine = null
            }
        }
        wrapPending = false
    }

    private fun updateExtras() {
        extras = if (link == null && underlineColor.isDefault) null else CellExtras(link, underlineColor)
    }

    private fun resetStyle() {
        style = CellStyle.Default
        underlineColor = TerminalColor.Default
    }

    private fun selectGraphicRendition(parameters: CsiParameters) {
        if (parameters.count == 0) resetStyle()
        var index = 0
        while (index < parameters.count) {
            when (val code = parameters.get(index)) {
                0 -> resetStyle()
                1 -> style = style.with(CellStyle.BOLD)
                2 -> style = style.with(CellStyle.DIM)
                3 -> style = style.with(CellStyle.ITALIC)
                4 -> style = style.withUnderline(
                    if (parameters.isSub(index + 1)) {
                        UnderlineStyle.entries.getOrElse(parameters.get(index + 1)) { UnderlineStyle.Single }
                    } else {
                        UnderlineStyle.Single
                    },
                )
                7 -> style = style.with(CellStyle.INVERSE)
                8 -> style = style.with(CellStyle.HIDDEN)
                9 -> style = style.with(CellStyle.STRIKETHROUGH)
                21 -> style = style.withUnderline(UnderlineStyle.Double)
                22 -> style = style.without(CellStyle.BOLD or CellStyle.DIM)
                23 -> style = style.without(CellStyle.ITALIC)
                24 -> style = style.withUnderline(UnderlineStyle.None)
                27 -> style = style.without(CellStyle.INVERSE)
                28 -> style = style.without(CellStyle.HIDDEN)
                29 -> style = style.without(CellStyle.STRIKETHROUGH)
                in 30..37 -> style = style.withForeground(TerminalColor.indexed(code - 30))
                39 -> style = style.withForeground(TerminalColor.Default)
                in 40..47 -> style = style.withBackground(TerminalColor.indexed(code - 40))
                49 -> style = style.withBackground(TerminalColor.Default)
                59 -> underlineColor = TerminalColor.Default
                in 90..97 -> style = style.withForeground(TerminalColor.indexed(code - 82))
                in 100..107 -> style = style.withBackground(TerminalColor.indexed(code - 92))
                38, 48, 58 -> {
                    val colorBits = extendedColorBits(parameters, index + 1)
                    if (colorBits >= 0) {
                        val color = TerminalColor(colorBits)
                        when (code) {
                            38 -> style = style.withForeground(color)
                            48 -> style = style.withBackground(color)
                            else -> underlineColor = color
                        }
                    }
                    if (!parameters.isSub(index + 1)) index += if (parameters.get(index + 1) == 2) 4 else 2
                }
            }
            index++
            while (parameters.isSub(index)) index++
        }
    }

    /** Reads `5;n` or `2;r;g;b` as [TerminalColor.bits], or -1 if invalid. Avoids boxing nullable [TerminalColor]. */
    private fun extendedColorBits(parameters: CsiParameters, start: Int): Int = when (parameters.get(start)) {
        5 -> TerminalColor.indexed(parameters.get(start + 1)).bits
        2 -> {
            val red = if (parameters.isSub(start) && parameters.isSub(start + 4)) start + 2 else start + 1
            val r = parameters.get(red).coerceAtMost(255)
            val g = parameters.get(red + 1).coerceAtMost(255)
            val b = parameters.get(red + 2).coerceAtMost(255)
            TerminalColor.rgb((r shl 16) or (g shl 8) or b).bits
        }
        else -> -1
    }

    // Modes

    private fun setPrivateMode(mode: Int, on: Boolean) {
        when (mode) {
            1 -> applicationCursor = on
            5 -> reversed = on
            6 -> {
                originMode = on
                address(0, 0)
            }
            7 -> {
                autoWrap = on
                if (!on) wrapPending = false
            }
            // Programs turn this off whenever they show the cursor, because terminfo says so. They hardly mean it.
            12 -> cursorBlinking = if (on) true else null
            25 -> cursorVisible = on
            47, 1047 -> {
                if (!on && mode == 1047 && screen === alternateScreen) {
                    alternateScreen.clear(CellStyle.Default)
                    alternateScreen.graphics.clear()
                }
                switchScreen(on)
            }
            1000 -> mouseTracking = if (on) MouseTracking.Clicks else MouseTracking.Off
            1002 -> mouseTracking = if (on) MouseTracking.Drags else MouseTracking.Off
            1003 -> mouseTracking = if (on) MouseTracking.Moves else MouseTracking.Off
            1004 -> focusReporting = on
            1006 -> sgrMouse = on
            1007 -> alternateScroll = on
            1016 -> pixelMouse = on
            1048 -> if (on) saveCursor() else restoreCursor()
            1049 -> if (on != (screen === alternateScreen)) {
                alternateScreen.graphics.clear()
                if (on) {
                    saveCursor()
                    switchScreen(true)
                    alternateScreen.clear(style)
                } else {
                    switchScreen(false)
                    restoreCursor()
                }
            }
            2004 -> bracketedPaste = on
            2026 -> if (on != synchronizedUpdate) {
                synchronizedUpdate = on
                listener.synchronizedUpdateChanged(on)
            }
            2027 -> graphemeClusters = on
        }
    }

    /** Null if the mode is unknown. */
    private fun privateMode(mode: Int): Boolean? = when (mode) {
        1 -> applicationCursor
        5 -> reversed
        6 -> originMode
        7 -> autoWrap
        12 -> isCursorBlinking
        25 -> cursorVisible
        47, 1047, 1049 -> screen === alternateScreen
        1000 -> mouseTracking == MouseTracking.Clicks
        1002 -> mouseTracking == MouseTracking.Drags
        1003 -> mouseTracking == MouseTracking.Moves
        1004 -> focusReporting
        1006 -> sgrMouse
        1007 -> alternateScroll
        1016 -> pixelMouse
        2004 -> bracketedPaste
        2026 -> synchronizedUpdate
        2027 -> graphemeClusters
        else -> null
    }

    private fun ansiMode(mode: Int): Boolean? = when (mode) {
        4 -> insertMode
        20 -> newLineMode
        else -> null
    }

    // Titles, colours, links and the clipboard

    override fun osc(text: String) {
        val command = text.substringBefore(';').toIntOrNull() ?: return
        val value = text.substringAfter(';', "")
        when (command) {
            0, 2 -> listener.titleChanged(value.take(MAX_TITLE))
            4 -> value.split(';').chunked(2).forEach { pair ->
                val index = pair[0].toIntOrNull()?.takeIf { it in 0..255 }
                if (index != null && pair.size == 2) {
                    setOrReport("4;$index", pair[1], palette.indexed[index]) { color ->
                        val indexed = palette.indexed.toMutableList().also { it[index] = color }
                        palette = palette.copy(indexed = indexed)
                    }
                }
            }
            8 -> openLink(value)
            9 -> if (value.startsWith("4;")) setProgress(value.split(';'))
            10 -> setOrReport("10", value, palette.foreground) { palette = palette.copy(foreground = it) }
            11 -> setOrReport("11", value, palette.background) { palette = palette.copy(background = it) }
            12 -> setOrReport("12", value, palette.cursor) { palette = palette.copy(cursor = it) }
            22 -> setPointerShape(value)
            52 -> copy(value.substringAfter(';', ""))
            104 -> {
                val indexes = value.split(';').mapNotNull { it.toIntOrNull() }.filter { it in 0..255 }
                palette = palette.copy(
                    indexed = if (value.isEmpty()) {
                        basePalette.indexed
                    } else {
                        palette.indexed.mapIndexed { index, color -> if (index in indexes) basePalette.indexed[index] else color }
                    },
                )
            }
            110 -> palette = palette.copy(foreground = basePalette.foreground)
            111 -> palette = palette.copy(background = basePalette.background)
            112 -> palette = palette.copy(cursor = basePalette.cursor)
        }
    }

    /** Reads `key=value:key=value;uri`. Without a URI the link ends. */
    private fun openLink(value: String) {
        val uri = value.substringAfter(';', "")
        val id = value.substringBefore(';').split(':').firstOrNull { it.startsWith("id=") }?.drop(3)
        link = if (uri.isEmpty() || uri.length > MAX_URI) null else TerminalLink(uri, id?.ifEmpty { null })
    }

    /** Reads `4;status;percent`. Other uses of OSC 9 are notifications. */
    private fun setProgress(parts: List<String>) {
        val fraction = parts.getOrNull(2)?.toIntOrNull()?.let { it.coerceIn(0, 100) / 100f }
        progress = when (parts[1]) {
            "0" -> null
            "1" -> TerminalProgress(fraction ?: 0f)
            // These may leave out how far it is, which then stays as it was.
            "2" -> TerminalProgress(fraction ?: progress?.fraction, TerminalProgress.Status.Failed)
            "3" -> TerminalProgress(null)
            "4" -> TerminalProgress(fraction ?: progress?.fraction, TerminalProgress.Status.Paused)
            else -> return
        }
    }

    /** Ignores `?`, with which programs ask for what is in the clipboard. */
    private fun copy(base64: String) {
        val bytes = try {
            BASE64.decode(base64)
        } catch (_: IllegalArgumentException) {
            return
        }
        if (bytes.isNotEmpty()) listener.copy(bytes.decodeToString())
    }

    /** Takes the names of CSS and those of X11. */
    private fun setPointerShape(name: String) {
        pointerShape = when (name) {
            "" -> null
            "default", "left_ptr", "arrow" -> PointerShape.Arrow
            "text", "xterm" -> PointerShape.Text
            "pointer", "hand", "hand1", "hand2" -> PointerShape.Hand
            "crosshair", "cross", "tcross" -> PointerShape.Crosshair
            else -> return
        }
    }

    override fun dcs(text: String) {
        when {
            text.startsWith("+q") -> reportCapabilities(text.drop(2).split(';'))
            // Programs set a style and ask for it, to find out whether the terminal knows it.
            text == "\$qm" -> listener.reply("\u001BP1\$r${graphicRendition()}m\u001B\\")
            text.startsWith("\$q") -> listener.reply("\u001BP0\$r\u001B\\")
        }
    }

    /** The current style in the way that [selectGraphicRendition] reads it. */
    private fun graphicRendition(): String = buildList {
        add("0")
        if (style.bold) add("1")
        if (style.dim) add("2")
        if (style.italic) add("3")
        when (style.underline) {
            UnderlineStyle.None -> {}
            UnderlineStyle.Single -> add("4")
            else -> add("4:${style.underline.ordinal}")
        }
        if (style.inverse) add("7")
        if (style.hidden) add("8")
        if (style.strikethrough) add("9")
        for ((code, color) in listOf(38 to style.foreground, 48 to style.background, 58 to underlineColor)) {
            val value = color.value
            if (color.isIndexed) add("$code:5:$value")
            else if (!color.isDefault) add("$code:2::${value shr 16}:${(value shr 8) and 0xFF}:${value and 0xFF}")
        }
    }.joinToString(";")

    /** The names and the values are in hexadecimal. */
    private fun reportCapabilities(names: List<String>) {
        for (name in names) {
            if (name.isEmpty() || !name.all { it.isLetterOrDigit() }) continue
            val value = capability(name)
            listener.reply(if (value == null) "\u001BP0+r$name\u001B\\" else "\u001BP1+r$name=$value\u001B\\")
        }
    }

    private fun capability(hexName: String): String? {
        val name = try {
            hexName.hexToByteArray().decodeToString()
        } catch (_: IllegalArgumentException) {
            return null
        }
        val value = when (name) {
            "TN", "name" -> TERMINAL_NAME
            "Co", "colors" -> "256"
            "RGB" -> "8/8/8"
            // This is how Neovim finds out that it can use the clipboard through SSH.
            "Ms" -> CLIPBOARD_SEQUENCE
            // Those of kitty.
            "kitty-query-font_family" -> fontName
            "kitty-query-font_size" -> fontPoints?.toString()
            else -> null
        }
        return value?.encodeToByteArray()?.toHexString()
    }

    private inline fun setOrReport(command: String, value: String, current: Int, set: (Int) -> Unit) {
        if (value == "?") {
            val color = listOf(current shr 16, current shr 8, current)
                .joinToString("/") { (it and 0xFF).toString(16).padStart(2, '0').repeat(2) }
            listener.reply("\u001B]$command;rgb:$color\u001B\\")
        } else {
            parseColor(value)?.let(set)
        }
    }

    /** Reads `#rrggbb` and `rgb:r/g/b` with one to four digits for each. */
    private fun parseColor(text: String): Int? {
        val components = when {
            text.startsWith("#") && text.length == 7 -> text.drop(1).chunked(2)
            text.startsWith("rgb:") -> text.drop(4).split('/')
            else -> return null
        }
        if (components.size != 3) return null
        return components.fold(0) { color, component ->
            if (component.length !in 1..4) return null
            val value = component.toIntOrNull(16)?.takeIf { it >= 0 } ?: return null
            (color shl 8) or (value * 255 / ((1 shl (4 * component.length)) - 1))
        }
    }

    private companion object {
        const val DEC_GRAPHICS = "◆▒␉␌␍␊°±␤␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·"

        const val MAX_TITLE = 4096
        const val MAX_URI = 8192
        val BASE64 = Base64.Default.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)

        /** The `TERM` that programs should have. */
        const val TERMINAL_NAME = "xterm-256color"
        const val CLIPBOARD_SEQUENCE = "\u001B]52;%p1%s;%p2%s\u0007"

        fun defaultTabStops(columns: Int) = BooleanArray(columns) { it % 8 == 0 }
    }
}

package dev.varapp.materialterm.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ESC = "\u001B"

class EmulatorTest {
    private val replies = mutableListOf<String>()
    private var title = ""
    private var progress: TerminalProgress? = null
    private val copied = mutableListOf<String>()

    private fun terminal(columns: Int = 10, rows: Int = 4, history: Int = 100) = Emulator(
        TerminalSize(columns, rows),
        TerminalPalette.Dark,
        history,
        object : Emulator.Listener {
            override fun reply(text: String) {
                replies += text
            }

            override fun titleChanged(title: String) {
                this@EmulatorTest.title = title
            }

            override fun progressChanged(progress: TerminalProgress?) {
                this@EmulatorTest.progress = progress
            }

            override fun bell() {}
            override fun copy(text: String) {
                copied += text
            }

            override fun synchronizedUpdateChanged(active: Boolean) {}
        },
    )

    private fun Emulator.feed(text: String) = apply { feed(text.encodeToByteArray()) }
    private fun Emulator.rows() = frame().lines.map { it.text() }
    private fun Emulator.cursor() = frame().cursor!!.let { it.row to it.column }
    private fun Emulator.everything() =
        frame().let { text(TerminalSelection(TextPosition(it.firstLine, 0), TextPosition(it.screenLine + 99, 0))) }.trimEnd()

    @Test
    fun wrapsOnlyWhenTheNextCharacterComes() {
        val terminal = terminal(columns = 5).feed("abcde")
        assertEquals(0 to 4, terminal.cursor())
        terminal.feed("\r\nx")
        assertEquals(listOf("abcde", "x", "", ""), terminal.rows())
        assertEquals(listOf("abcde", "fg", "", ""), terminal(columns = 5).feed("abcdefg").rows())
    }

    @Test
    fun scrollsIntoTheHistory() {
        val terminal = terminal(rows = 2).feed("1\r\n2\r\n3\r\n4")
        assertEquals(listOf("3", "4"), terminal.rows())
        terminal.scrollView(-1)
        assertEquals(listOf("2", "3"), terminal.rows())
        // New output doesn't move what is in view.
        terminal.feed("\r\n5")
        assertEquals(listOf("2", "3"), terminal.rows())
        assertNull(terminal.frame().cursor)
        terminal.scrollView(100)
        assertEquals(listOf("4", "5"), terminal.rows())
    }

    @Test
    fun forgetsTheOldestHistory() {
        val terminal = terminal(rows = 2, history = 3).feed((1..20).joinToString("\r\n"))
        terminal.scrollView(-100)
        assertEquals(listOf("16", "17"), terminal.rows())
        terminal.feed("\r\n21")
        assertEquals(listOf("17", "18"), terminal.rows())
    }

    @Test
    fun scrollsOnlyInsideTheRegion() {
        val terminal = terminal().feed("a\r\nb\r\nc\r\nd$ESC[2;3r$ESC[3;1H\nx")
        assertEquals(listOf("a", "c", "x", "d"), terminal.rows())
        terminal.feed("$ESC[2;1H${ESC}My")
        assertEquals(listOf("a", "y", "c", "d"), terminal.rows())
        assertEquals(terminal.frame().firstLine, terminal.frame().screenLine)
    }

    @Test
    fun insertsAndDeletes() {
        assertEquals("ab  cdef", terminal().feed("abcdef$ESC[1;3H$ESC[2@").rows()[0])
        assertEquals("abef", terminal().feed("abcdef$ESC[1;3H$ESC[2P").rows()[0])
        assertEquals("ab  ef", terminal().feed("abcdef$ESC[1;3H$ESC[2X").rows()[0])
        assertEquals(listOf("a", "", "b", "c"), terminal().feed("a\r\nb\r\nc\r\nd$ESC[2;1H$ESC[L").rows())
        assertEquals(listOf("a", "c", "d", ""), terminal().feed("a\r\nb\r\nc\r\nd$ESC[2;1H$ESC[M").rows())
    }

    @Test
    fun keepsWideCharactersWhole() {
        val terminal = terminal(columns = 5).feed("漢字漢")
        assertEquals(listOf("漢字", "漢", "", ""), terminal.rows())
        assertEquals("漢字漢", terminal.everything())
        // Overwriting one half removes the other.
        terminal.feed("$ESC[1;2Hx")
        assertEquals(" x字", terminal.rows()[0])
        assertEquals("  漢", terminal(columns = 5).feed("漢漢$ESC[1;2H$ESC[1K").rows()[0])
    }

    @Test
    fun combinesCharacters() {
        val line = terminal().feed("e\u0301x👍🏽").frame().lines[0]
        assertEquals("e\u0301", line.textAt(0))
        assertEquals("x", line.textAt(1))
        assertEquals(2, line.widthAt(2))
    }

    /** The characters of the first row, each with its width. */
    private fun Emulator.cells() = frame().lines[0].let { line ->
        (0 until line.length).filter { !line.isWideTail(it) }.map { line.textAt(it) to line.widthAt(it) }
    }

    private val family = "👩\u200D👩\u200D👧"
    private val flag = "🇳🇱"
    private val heart = "❤\uFE0F"

    @Test
    fun joinsClustersIfAsked() {
        fun cells(text: String) = terminal(columns = 20).feed("$ESC[?2027h$text").cells()
        assertEquals(listOf(family to 2, "a" to 1), cells(family + "a"))
        assertEquals(listOf("👍🏽" to 2, "👍" to 2), cells("👍🏽👍"))
        assertEquals(listOf(flag to 2, "🇧🇪" to 2, "🇩" to 1), cells("$flag🇧🇪🇩"))
        assertEquals(listOf(heart to 2, "❤" to 1, "1\uFE0F\u20E3" to 2, "x\uFE0F" to 1), cells("$heart❤1\uFE0F\u20E3x\uFE0F"))
        assertEquals(listOf("각" to 2, "가" to 2), cells("각가"))
        assertEquals(listOf("क्षि" to 1, "क" to 1), cells("क्षिक"))
        // A joiner only joins emoji.
        assertEquals(listOf("a\u200D" to 1, "👩" to 2), cells("a\u200D👩"))
        assertEquals(listOf("🇳" to 1, "🇱" to 1), terminal().feed(flag).cells())
    }

    @Test
    fun movesTheCursorWithTheWidthOfAClusterThatGrows() {
        fun terminal(columns: Int = 5) = this.terminal(columns).feed("$ESC[?2027h")
        assertEquals(0 to 2, terminal().feed(heart).cursor())
        val full = terminal().feed("abc$heart")
        assertEquals(0 to 4, full.cursor())
        assertEquals(listOf("abc$heart", "d"), full.feed("d").rows().take(2))
        // It is in the last cell when it turns out to be wide.
        val moved = terminal().feed("$ESC[31mabcd$heart$ESC[m")
        assertEquals(listOf("abcd", heart), moved.rows().take(2))
        assertEquals(1 to 2, moved.cursor())
        assertEquals(moved.frame().lines[0].styleAt(0), moved.frame().lines[1].styleAt(1))
        assertEquals("abcd$heart", moved.everything())
        assertEquals("abcd$flag", terminal().feed("$ESC[?7l").feed("abcd$flag").rows()[0])
        assertEquals(listOf(heart, "x"), terminal(2).feed("${heart}x").rows().take(2))
        assertEquals("❤\uFE0F", terminal(1).feed(heart).rows()[0])
        // What was there goes away, and moves on when inserting.
        assertEquals("$heart c", terminal().feed("x漢c$ESC[H$heart").rows()[0])
        assertEquals("${heart}abc", terminal().feed("abc$ESC[H$ESC[4h$heart").rows()[0])
    }

    @Test
    fun repeatsWholeClusters() {
        assertEquals("$flag$flag$flag", terminal().feed("$ESC[?2027h$flag$ESC[2b").rows()[0])
        assertEquals("e\u0301e\u0301", terminal().feed("e\u0301$ESC[b").rows()[0])
        assertEquals("aaa", terminal().feed("a$ESC[2b").rows()[0])
    }

    @Test
    fun reportsWhetherItJoinsClusters() {
        terminal().feed("$ESC[?2027\$p$ESC[?2027h$ESC[?2027\$p${ESC}c$ESC[?2027\$p")
        assertEquals(listOf("$ESC[?2027;2\$y", "$ESC[?2027;1\$y", "$ESC[?2027;2\$y"), replies)
    }

    @Test
    fun readsUtf8InPieces() {
        val terminal = terminal()
        for (byte in "é漢👍".encodeToByteArray()) terminal.feed(byteArrayOf(byte))
        assertEquals("é漢👍", terminal.rows()[0])
        val broken = terminal()
        broken.feed(byteArrayOf(0xE6.toByte(), 'a'.code.toByte(), 0xFF.toByte()))
        assertEquals("\uFFFDa\uFFFD", broken.rows()[0])
    }

    @Test
    fun readsColors() {
        val line = terminal()
            .feed("$ESC[1;31ma$ESC[38;5;200mb$ESC[38;2;1;2;3;4mc$ESC[38:2::1:2:3md$ESC[38:2:1:2:3me$ESC[0;4:3;48;5;7mf$ESC[mg")
            .frame().lines[0]
        assertEquals(TerminalColor.indexed(1), line.styleAt(0).foreground)
        assertTrue(line.styleAt(0).bold)
        assertEquals(TerminalColor.indexed(200), line.styleAt(1).foreground)
        for (column in 2..4) assertEquals(TerminalColor.rgb(0x010203), line.styleAt(column).foreground)
        assertEquals(UnderlineStyle.Single, line.styleAt(2).underline)
        assertEquals(UnderlineStyle.Curly, line.styleAt(5).underline)
        assertEquals(TerminalColor.indexed(7), line.styleAt(5).background)
        assertEquals(CellStyle.Default, line.styleAt(6))
    }

    @Test
    fun ignoresWhatLooksLikeColorsButIsNot() {
        // This is how vim and others switch on the extended keys of xterm.
        val line = terminal().feed("$ESC[>4;2m$ESC[?4ma").frame().lines[0]
        assertEquals(CellStyle.Default, line.styleAt(0))
        assertEquals("ok", terminal().feed("${ESC}P+q544e$ESC\\${ESC}_secret$ESC\\$ESC[?ua$ESC[1Dok").rows()[0])
    }

    @Test
    fun restoresTheScreenAfterFullScreenPrograms() {
        val terminal = terminal().feed("shell$ESC[?1049h$ESC[Hvim")
        assertEquals("vim", terminal.rows()[0])
        assertTrue(terminal.frame().isAlternateScreen)
        terminal.feed("$ESC[?1049l!")
        assertEquals("shell!", terminal.rows()[0])
    }

    @Test
    fun wrapsAgainWhenTheWidthChanges() {
        val terminal = terminal(columns = 10, rows = 4).feed("one\r\nabcdefghijklmno\r\n$ ")
        terminal.resize(TerminalSize(5, 4))
        assertEquals(listOf("abcde", "fghij", "klmno", "$ "), terminal.rows())
        assertEquals(3 to 2, terminal.cursor())
        terminal.resize(TerminalSize(20, 4))
        assertEquals(listOf("one", "abcdefghijklmno", "$ ", ""), terminal.rows())
        assertEquals(2 to 2, terminal.cursor())
    }

    @Test
    fun wrapsWideCharactersAgain() {
        val terminal = terminal(columns = 6, rows = 6).feed("漢字漢字漢字")
        for (columns in listOf(5, 3, 7, 4, 12)) {
            terminal.resize(TerminalSize(columns, 6))
            assertEquals("漢字漢字漢字", terminal.everything(), "at $columns columns")
        }
        assertEquals("漢字漢字漢字", terminal.rows()[0])
    }

    @Test
    fun keepsTheCursorOnItsCharacterWhenTheWidthChanges() {
        val terminal = terminal(columns = 10, rows = 6).feed("abcdefghijklmnopqr$ESC[1;8H")
        for (columns in listOf(3, 4, 7, 20, 5)) {
            terminal.resize(TerminalSize(columns, 6))
            val (row, column) = terminal.cursor()
            assertEquals("h", terminal.frame().lines[row].textAt(column), "at $columns columns")
        }
    }

    @Test
    fun keepsTheBottomInViewWhenTheHeightChanges() {
        val terminal = terminal(rows = 4).feed("1\r\n2\r\n3\r\n4\r\n5")
        terminal.resize(TerminalSize(10, 2))
        assertEquals(listOf("4", "5"), terminal.rows())
        terminal.resize(TerminalSize(10, 4))
        assertEquals(listOf("2", "3", "4", "5"), terminal.rows())
        // After a `clear` the old rows must not come back.
        terminal.feed("$ESC[H$ESC[2J$ ")
        terminal.resize(TerminalSize(10, 6))
        assertEquals(listOf("$ ", "", "", "", "", ""), terminal.rows())
    }

    @Test
    fun resizesTheShellBehindAFullScreenProgram() {
        val terminal = terminal(columns = 10).feed("abcdefgh$ESC[?1049h")
        terminal.resize(TerminalSize(4, 4))
        terminal.feed("$ESC[?1049l!")
        assertEquals(listOf("abcd", "efgh", "!", ""), terminal.rows())
    }

    @Test
    fun answersQueries() {
        terminal().feed("ab$ESC[c$ESC[6n$ESC[?2026\$p$ESC[?9999\$p$ESC]11;?\u0007")
        assertEquals(
            listOf("$ESC[?62;22;52c", "$ESC[1;3R", "$ESC[?2026;2\$y", "$ESC[?9999;0\$y", "$ESC]11;rgb:1212/1313/1818$ESC\\"),
            replies,
        )
    }

    @Test
    fun reportsProgress() {
        fun after(text: String) = terminal().let { progress = null; it.feed(text); progress }
        fun osc(value: String) = "$ESC]9;$value$ESC\\"
        assertEquals(TerminalProgress(0.25f), after(osc("4;1;25")))
        assertEquals(TerminalProgress(1f), after(osc("4;1;250")))
        assertEquals(TerminalProgress(0f), after(osc("4;1")))
        assertEquals(TerminalProgress(null), after(osc("4;3;0")))
        assertEquals(TerminalProgress(0.5f, TerminalProgress.Status.Failed), after(osc("4;2;50")))
        assertEquals(TerminalProgress(0.25f, TerminalProgress.Status.Failed), after(osc("4;1;25") + osc("4;2")))
        assertEquals(TerminalProgress(0.25f, TerminalProgress.Status.Paused), after(osc("4;1;25") + osc("4;4;")))
        assertEquals(TerminalProgress(null, TerminalProgress.Status.Paused), after(osc("4;4")))
        for (end in listOf(osc("4;0"), osc("4;0;"), "${ESC}c")) assertNull(after(osc("4;1;25") + end))
        for (other in listOf("4;9;1", "4;", "4", "Build finished", "42;1;50")) {
            assertEquals(TerminalProgress(0.25f), after(osc("4;1;25") + osc(other)))
        }
    }

    @Test
    fun changesTitleAndColors() {
        val terminal = terminal().feed("$ESC]0;a;b$ESC\\$ESC]4;1;#010203;2;rgb:f/0/8\u0007x")
        assertEquals("a;b", title)
        assertEquals("x", terminal.rows()[0])
        assertEquals(0x010203, terminal.frame().palette.indexed[1])
        assertEquals(0xFF0088, terminal.frame().palette.indexed[2])
        terminal.feed("$ESC]104;1\u0007")
        assertEquals(TerminalPalette.Dark.indexed[1], terminal.frame().palette.indexed[1])
        assertEquals(0xFF0088, terminal.frame().palette.indexed[2])
    }

    @Test
    fun copiesWrappedRowsAsOne() {
        val terminal = terminal(columns = 5).feed("abcdefg  \r\nx")
        val top = terminal.frame().topLine
        assertEquals("cdefg\nx", terminal.text(TerminalSelection(TextPosition(top, 2), TextPosition(top + 2, 5))))
    }

    @Test
    fun reusesRowsThatDidNotChange() {
        val terminal = terminal().feed("a\r\nb")
        val before = terminal.frame().lines
        val after = terminal.feed("c").frame().lines
        assertTrue(before[0] === after[0])
        assertFalse(before[1] === after[1])
    }

    @Test
    fun drawsLines() {
        assertEquals("┌─┐x", terminal().feed("$ESC(0lqk${ESC}(Bx").rows()[0])
    }

    @Test
    fun colorsUnderlines() {
        val terminal = terminal(columns = 12)
            .feed("$ESC[4:3;58:2::1:2:3ma$ESC[58;5;9;1mb$ESC[58;2;1;2;3mc$ESC[59md$ESC[58;5;9m$ESC[me$ESC]8;;a:b\u0007$ESC[58;5;9mf$ESC[mg")
        val line = terminal.frame().lines[0]
        val rgb = TerminalColor.rgb(0x010203)
        val indexed = TerminalColor.indexed(9)
        val none = TerminalColor.Default
        assertEquals(listOf(rgb, indexed, rgb, none, none, indexed, none), (0..6).map { line.underlineColorAt(it) })
        assertTrue(line.styleAt(1).bold)
        // Links and colours don't disturb each other.
        assertEquals(listOf(null, "a:b", "a:b"), (4..6).map { line.linkAt(it)?.uri })
        assertEquals(line.linkAt(5), line.linkAt(6))
    }

    @Test
    fun tellsTheCurrentStyle() {
        val style = "0;1;4:3;38:5:200;48:2::1:2:3;58:2::4:5:6"
        terminal().feed("${ESC}P\$qm$ESC\\$ESC[${style}m${ESC}P\$qm$ESC\\${ESC}P\$qr$ESC\\")
        assertEquals(listOf("${ESC}P1\$r0m$ESC\\", "${ESC}P1\$r${style}m$ESC\\", "${ESC}P0\$r$ESC\\"), replies)
    }

    @Test
    fun attachesLinksToText() {
        val terminal = terminal().feed("a$ESC]8;;https://x.y/?a;b$ESC\\漢c$ESC[m$ESC]8;;$ESC\\d$ESC]8;;https://x.y/?a;b\u0007e")
        val line = terminal.frame().lines[0]
        assertEquals("a漢cde", line.text())
        assertEquals("https://x.y/?a;b", line.linkAt(1)?.uri)
        for (column in 2..3) assertEquals(line.linkAt(1), line.linkAt(column))
        for (column in listOf(0, 4, 6)) assertNull(line.linkAt(column))
        // The same address again, but another link.
        assertTrue(line.linkAt(1) != line.linkAt(5))
        // What replaces the text of a link isn't part of it.
        terminal.feed("$ESC]8;;\u0007\rxyz$ESC[1X")
        for (column in 0..3) assertNull(terminal.frame().lines[0].linkAt(column))
    }

    @Test
    fun keepsLinksWhenTheWidthChanges() {
        val terminal = terminal(columns = 10).feed("ab$ESC]8;id=1;https://x.y$ESC\\cdefgh$ESC]8;;$ESC\\ij")
        terminal.resize(TerminalSize(5, 4))
        val lines = terminal.frame().lines
        assertNull(lines[0].linkAt(1))
        assertEquals("https://x.y", lines[0].linkAt(2)?.uri)
        assertEquals(lines[0].linkAt(2), lines[1].linkAt(2))
        assertNull(lines[1].linkAt(3))
        terminal.feed("$ESC]8;id=1;https://x.y$ESC\\k")
        assertEquals(lines[0].linkAt(2), terminal.frame().lines[1].linkAt(4))
    }

    @Test
    fun copiesForThePrograms() {
        terminal().feed("$ESC]52;c;aMOp$ESC\\$ESC]52;;YQ==\u0007$ESC]52;p;YQ\u0007")
        assertEquals(listOf("hé", "a", "a"), copied)
        // Neither broken text nor a question changes anything, or gets an answer.
        terminal().feed("$ESC]52;c;*\u0007$ESC]52;c;?\u0007$ESC]52;c;\u0007")
        assertEquals(3, copied.size)
        assertEquals(emptyList(), replies)
        val long = "x".repeat(300_000)
        terminal().feed("$ESC]52;c;${kotlin.io.encoding.Base64.encode(long.encodeToByteArray())}\u0007")
        assertEquals(long, copied.last())
    }

    @Test
    fun tellsThatItCanCopy() {
        val terminal = terminal().feed("${ESC}P+q4d73;78797a$ESC\\ok")
        assertEquals("ok", terminal.rows()[0])
        val value = "1b5d35323b25703125733b257032257307"
        assertEquals(listOf("${ESC}P1+r4d73=$value$ESC\\", "${ESC}P0+r78797a$ESC\\"), replies)
    }

    @Test
    fun tellsItsNameColoursAndFont() {
        fun hex(text: String) = text.encodeToByteArray().toHexString()
        val names = listOf("TN", "Co", "RGB", "kitty-query-font_family", "kitty-query-font_size", "xyz")
        val query = "${ESC}P+q${names.joinToString(";") { hex(it) }}$ESC\\"
        val terminal = terminal().feed(query)
        assertEquals(
            listOf("1+r${hex("TN")}=${hex("xterm-256color")}", "1+r${hex("Co")}=${hex("256")}", "1+r${hex("RGB")}=${hex("8/8/8")}") +
                names.drop(3).map { "0+r${hex(it)}" },
            replies.map { it.removePrefix("${ESC}P").removeSuffix("$ESC\\") },
        )
        replies.clear()
        terminal.fontName = "JetBrains Mono"
        terminal.fontPoints = 10.5f
        terminal.feed(query)
        assertEquals("1+r${hex(names[3])}=${hex("JetBrains Mono")}", replies[3].removePrefix("${ESC}P").removeSuffix("$ESC\\"))
        assertEquals("1+r${hex(names[4])}=${hex("10.5")}", replies[4].removePrefix("${ESC}P").removeSuffix("$ESC\\"))
    }

    @Test
    fun tellsAboutPixelsAndPointerShape() {
        val terminal = terminal(columns = 10, rows = 4)
        terminal.resize(TerminalSize(10, 4, 9, 20))
        terminal.feed("$ESC[14t$ESC[16t$ESC[?1003h$ESC[?1016h$ESC[?1016\$p$ESC]22;pointer$ESC\\")
        assertEquals(listOf("$ESC[4;80;90t", "$ESC[6;20;9t", "$ESC[?1016;1\$y"), replies)
        assertTrue(terminal.frame().isMouseTrackedInPixels)
        assertEquals(PointerShape.Hand, terminal.frame().pointerShape)
        val move = TerminalMouseEvent(MouseAction.Move, MouseButton.None, column = 1, row = 1, x = 12, y = 34)
        assertEquals("$ESC[<35;13;35M", terminal.encodeMouse(move)?.decodeToString())
        assertNull(terminal.feed("$ESC]22;$ESC\\").frame().pointerShape)
    }

    /** Random bytes must not crash it, whatever the sizes. */
    @Test
    fun survivesNoise() {
        val random = kotlin.random.Random(1)
        val pieces = listOf("$ESC[", "$ESC", ";", "?", "漢", "\u0301", "\n", "\r", "\t", "a", "bc", "$ESC]", "\u0007", "$ESC[?1049h", "$ESC[?1049l", "$ESC]8;;a:b\u0007", "$ESC]8;;\u0007", "$ESC[?6h", "$ESC[4h", "$ESC[?2027h", "$ESC[?2027l", "🇳", "❤", "\uFE0F", "👩", "\u200D", "🏽")
        val finals = "@ABCDEFGHIJKLMPSTXZ`abcdefghlmnrsu78M"
        repeat(300) {
            val terminal = terminal(1 + random.nextInt(12), 1 + random.nextInt(6), history = 20)
            repeat(200) {
                terminal.feed(
                    when (random.nextInt(4)) {
                        0 -> random.nextInt(0, 30).toString()
                        1 -> finals.random(random).toString()
                        2 -> "$ESC[${random.nextInt(0, 15)};${random.nextInt(0, 15)}${finals.random(random)}"
                        else -> pieces.random(random)
                    },
                )
                if (random.nextInt(20) == 0) {
                    terminal.resize(TerminalSize(1 + random.nextInt(12), 1 + random.nextInt(6)))
                }
                if (random.nextInt(20) == 0) terminal.scrollView(random.nextInt(-10, 10))
                val frame = terminal.frame()
                assertEquals(frame.size.rows, frame.lines.size)
                for (line in frame.lines) {
                    assertTrue(line.length <= frame.size.columns)
                    for (column in 0 until line.length) {
                        // Both halves of a wide character are always there.
                        if (line.isWideTail(column)) assertTrue(line.codePointAt(column - 1) > 0)
                        if (line.codePointAt(column) > 0 && cellWidth(line.codePointAt(column)) == 2) {
                            assertTrue(line.isWideTail(column + 1))
                        }
                    }
                }
            }
        }
    }

    @Test
    fun usesTheDefaultCursorUnlessTheProgramChooses() {
        val terminal = terminal()
        fun style() = terminal.frame().cursor!!.run { CursorStyle(shape, blinking) }
        val default = CursorStyle(CursorShape.Bar, blinking = true)
        assertEquals(CursorStyle(CursorShape.Block, blinking = false), style())
        terminal.defaultCursor = default
        assertEquals(default, style())
        // What ncurses sends to show the cursor.
        assertEquals(default, terminal.feed("$ESC[?12l$ESC[?25h").run { style() })
        terminal.feed("$ESC[4 q")
        assertEquals(CursorStyle(CursorShape.Underline, blinking = false), style())
        terminal.defaultCursor = CursorStyle()
        assertEquals(CursorStyle(CursorShape.Underline, blinking = false), style())
        terminal.defaultCursor = default
        assertEquals(default, terminal.feed("$ESC[0 q").run { style() })
        assertEquals(default, terminal.feed("$ESC[2 q${ESC}c").run { style() })
    }

    @Test
    fun forgetsTheOldestRowsWhenTheHistoryShrinks() {
        val terminal = terminal(rows = 2).feed("1\r\n2\r\n3\r\n4\r\n5")
        terminal.scrollView(-3)
        assertEquals(listOf("1", "2"), terminal.rows())
        terminal.setMaxHistory(1)
        assertEquals(listOf("3", "4"), terminal.rows())
        assertEquals("3\n4\n5", terminal.everything())
        terminal.setMaxHistory(0)
        assertEquals("4\n5", terminal.feed("").everything())
        terminal.setMaxHistory(5)
        assertEquals("4\n5\n6", terminal.feed("\r\n6").everything())
    }

    @Test
    fun parsesSequencesIdenticallyInWholeOrInPieces() {
        val sample = "$ESC[38;2;12;34;56;48:2::78:90:12mAé▀$ESC[?25l$ESC[2;4H$ESC[1;4:3mX$ESC[m".encodeToByteArray()
        val whole = terminal(columns = 20, rows = 4).apply { feed(sample) }.frame()
        val byByte = terminal(columns = 20, rows = 4).apply {
            for (byte in sample) feed(byteArrayOf(byte))
        }.frame()
        assertEquals(whole.cursor, byByte.cursor)
        for (row in whole.lines.indices) {
            val a = whole.lines[row]
            val b = byByte.lines[row]
            assertEquals(a.text(), b.text())
            for (column in 0 until maxOf(a.length, b.length)) {
                assertEquals(a.codePointAt(column), b.codePointAt(column))
                assertEquals(a.styleAt(column), b.styleAt(column))
                assertEquals(a.underlineColorAt(column), b.underlineColorAt(column))
            }
        }
    }

    @Test
    fun keepsTheKeyboardModesOfEachScreenOnAStack() {
        val terminal = terminal()
        fun flags(): String {
            replies.clear()
            terminal.feed("$ESC[?u")
            return replies.single()
        }
        assertEquals("$ESC[?0u", flags())
        terminal.feed("$ESC[>1u$ESC[>5u")
        assertEquals("$ESC[?5u", flags())
        terminal.feed("$ESC[=2;2u")
        assertEquals("$ESC[?7u", flags())
        terminal.feed("$ESC[=1;3u")
        assertEquals("$ESC[?6u", flags())
        terminal.feed("$ESC[=8u")
        assertEquals("$ESC[?8u", flags())
        terminal.feed("$ESC[?1049h")
        assertEquals("$ESC[?0u", flags())
        terminal.feed("$ESC[>3u$ESC[?1049l")
        assertEquals("$ESC[?8u", flags())
        terminal.feed("$ESC[<u")
        assertEquals("$ESC[?1u", flags())
        terminal.feed("$ESC[<99u")
        assertEquals("$ESC[?0u", flags())
        terminal.feed("$ESC[>1u${ESC}c")
        assertEquals("$ESC[?0u", flags())
        // The sequence without a prefix still is about the cursor.
        terminal.feed("$ESC[2;3H$ESC[s$ESC[H$ESC[u")
        assertEquals(1 to 2, terminal.cursor())
    }
}

class InputEncoderTest {
    private val ctrl = KeyModifiers(ctrl = true)
    private val shift = KeyModifiers(shift = true)
    private val a = TerminalKeyEvent(codePoint = 'a'.code, baseCodePoint = 'a'.code)

    private fun encode(flags: Int, event: TerminalKeyEvent, application: Boolean = false) =
        InputEncoder.key(event, flags, application, newLineMode = false)

    private fun encode(flags: Int, key: TerminalKey, modifiers: KeyModifiers = KeyModifiers.None, action: KeyAction = KeyAction.Press) =
        encode(flags, TerminalKeyEvent(key, modifiers = modifiers, action = action))

    @Test
    fun disambiguatesKeys() {
        assertEquals("a", encode(1, a.copy(text = "a")))
        assertEquals("$ESC[97;5u", encode(1, a.copy(modifiers = ctrl)))
        assertEquals("$ESC[97;6u", encode(1, a.copy(shiftedCodePoint = 'A'.code, modifiers = ctrl.copy(shift = true))))
        assertEquals("$ESC[27u", encode(1, TerminalKey.Escape))
        assertEquals("\r", encode(1, TerminalKey.Enter))
        assertEquals("$ESC[13;2u", encode(1, TerminalKey.Enter, shift))
        assertEquals("$ESC[9;5u", encode(1, TerminalKey.Tab, ctrl))
        assertEquals("$ESC[57414u", encode(1, TerminalKey.KeypadEnter))
        assertEquals("$ESC[A", encode(1, TerminalKeyEvent(TerminalKey.Up), application = true))
        assertEquals("$ESC[P", encode(1, TerminalKey.F1))
        assertEquals("$ESC[13;2~", encode(1, TerminalKey.F3, shift))
        assertEquals("", encode(1, TerminalKey.ShiftLeft, shift))
        assertEquals("", encode(1, a.copy(modifiers = ctrl, action = KeyAction.Release)))
        // The keys that stay on don't get in the way of shortcuts and Enter.
        val locks = KeyModifiers(capsLock = true, numLock = true)
        assertEquals("$ESC[97;5u", encode(1, a.copy(modifiers = locks.copy(ctrl = true))))
        assertEquals("\r", encode(1, TerminalKey.Enter, locks))
        assertEquals("$ESC[1;193A", encode(1, TerminalKey.Up, locks))
    }

    @Test
    fun reportsRepeatsAndReleases() {
        assertEquals("a", encode(3, a.copy(text = "a", action = KeyAction.Repeat)))
        assertEquals("$ESC[97;1:3u", encode(3, a.copy(action = KeyAction.Release)))
        assertEquals("$ESC[97;5:2u", encode(3, a.copy(modifiers = ctrl, action = KeyAction.Repeat)))
        assertEquals("$ESC[1;1:3A", encode(3, TerminalKey.Up, action = KeyAction.Release))
        assertEquals("", encode(3, TerminalKey.Enter, action = KeyAction.Release))
        assertEquals("$ESC[13;1:3u", encode(10, TerminalKey.Enter, action = KeyAction.Release))
        // Without the flag for it, what is ambiguous stays so.
        assertEquals("\u0001", encode(2, a.copy(modifiers = ctrl)))
        assertEquals("$ESC", encode(2, TerminalKey.Escape))
    }

    @Test
    fun reportsAllKeysWithTheirText() {
        assertEquals("$ESC[97u", encode(8, a.copy(text = "a")))
        assertEquals("$ESC[97;;97u", encode(24, a.copy(text = "a")))
        val upper = a.copy(shiftedCodePoint = 'A'.code, modifiers = shift, text = "A")
        assertEquals("$ESC[97:65;2;65u", encode(28, upper))
        assertEquals("$ESC[97:65;2:3u", encode(30, upper.copy(action = KeyAction.Release, text = "")))
        assertEquals("$ESC[57441;2u", encode(8, TerminalKey.ShiftLeft, shift))
        assertEquals("$ESC[13u", encode(8, TerminalKey.Enter))
        assertEquals("$ESC[57404;129;53u", encode(24, TerminalKeyEvent(TerminalKey.Keypad5, '5'.code, modifiers = KeyModifiers(numLock = true), text = "5")))
        val cyrillic = TerminalKeyEvent(codePoint = 0x441, baseCodePoint = 'c'.code, modifiers = ctrl)
        assertEquals("$ESC[1089::99;5u", encode(5, cyrillic))
        assertEquals("\u0003", encode(0, cyrillic))
        assertEquals("$ESC[0;;128077u", InputEncoder.text("👍", 24))
        assertEquals("👍", InputEncoder.text("👍", 8))
    }

    @Test
    fun encodesKeys() {
        fun key(key: TerminalKey, modifiers: KeyModifiers = KeyModifiers.None, application: Boolean = false) =
            InputEncoder.classicKey(TerminalKeyEvent(key, modifiers = modifiers), application, newLineMode = false)
        assertEquals("$ESC[A", key(TerminalKey.Up))
        assertEquals("${ESC}OA", key(TerminalKey.Up, application = true))
        assertEquals("$ESC[1;5C", key(TerminalKey.Right, KeyModifiers(ctrl = true), application = true))
        assertEquals("$ESC[3;2~", key(TerminalKey.Delete, KeyModifiers(shift = true)))
        assertEquals("\u0003", InputEncoder.character('c', KeyModifiers(ctrl = true)))
        assertEquals("${ESC}b", InputEncoder.character('b', KeyModifiers(alt = true)))
    }

    @Test
    fun doesNotLetPastedTextEndTheBrackets() {
        assertEquals("a\rb\r", InputEncoder.paste("a\r\nb\n", bracketed = false))
        assertEquals("$ESC[200~a[201~rm$ESC[201~", InputEncoder.paste("a$ESC[201~rm", bracketed = true))
    }

    @Test
    fun reportsTheMouse() {
        val press = TerminalMouseEvent(MouseAction.Press, MouseButton.Left, column = 2, row = 1)
        assertNull(InputEncoder.mouse(press, MouseTracking.Off, MouseEncoding.Sgr))
        assertEquals("$ESC[<0;3;2M", InputEncoder.mouse(press, MouseTracking.Clicks, MouseEncoding.Sgr)?.decodeToString())
        assertContentEquals("$ESC[M #\"".encodeToByteArray(), InputEncoder.mouse(press, MouseTracking.Clicks, MouseEncoding.Old))
        val drag = press.copy(action = MouseAction.Move)
        assertNull(InputEncoder.mouse(drag, MouseTracking.Clicks, MouseEncoding.Sgr))
        assertEquals("$ESC[<32;3;2M", InputEncoder.mouse(drag, MouseTracking.Drags, MouseEncoding.Sgr)?.decodeToString())
    }
}

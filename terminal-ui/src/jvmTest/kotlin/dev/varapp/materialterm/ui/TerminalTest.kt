@file:OptIn(ExperimentalTestApi::class)
@file:Suppress("DEPRECATION")

package dev.varapp.materialterm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.ScrollWheel
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performMultiModalInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.varapp.materialterm.core.TerminalConnection
import dev.varapp.materialterm.core.TerminalFrame
import dev.varapp.materialterm.core.TerminalImage
import dev.varapp.materialterm.core.TerminalPalette
import dev.varapp.materialterm.core.TerminalSession
import dev.varapp.materialterm.core.TerminalSize
import kotlin.io.encoding.Base64
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo

private class FakeConnection : TerminalConnection {
    val output = Channel<String>(Channel.UNLIMITED)

    @Volatile
    var written = ""

    override suspend fun read(buffer: ByteArray): Int {
        val bytes = output.receiveCatching().getOrNull()?.encodeToByteArray() ?: return -1
        bytes.copyInto(buffer)
        return bytes.size
    }

    override suspend fun write(bytes: ByteArray) {
        written += bytes.decodeToString()
    }

    override fun close() {
        output.close()
    }
}

private class FakeClipboard(private var content: String = "") : ClipboardManager {
    override fun setText(annotatedString: AnnotatedString) {
        content = annotatedString.text
    }

    override fun getText() = AnnotatedString(content)
}

private class FakePrimarySelection : PrimarySelection {
    override var text: String? = null
}

private const val ESC = "\u001B"

class TerminalTest {
    private val connection = FakeConnection()
    private val clipboard = FakeClipboard("pasted")
    private val primarySelection = FakePrimarySelection()
    private val opened = mutableListOf<String>()

    private inner class Scope(test: ComposeUiTest, val session: TerminalSession) : ComposeUiTest by test {
        val terminal get() = onNodeWithTag("terminal")
        val input get() = onNode(hasSetTextAction())
        val frame: TerminalFrame get() = session.frames.value
        val cellWidth get() = 400f / frame.size.columns
        val cellHeight get() = 200f / frame.size.rows

        fun cell(column: Int, row: Int) = Offset((column + 0.3f) * cellWidth, (row + 0.5f) * cellHeight)

        fun show(text: String, lastLine: String) {
            connection.output.trySend(text)
            waitUntil { frame.lines.any { it.text() == lastLine } }
            waitForIdle()
        }

        fun awaitWritten(text: String) {
            try {
                waitUntil { connection.written == text }
            } catch (_: Throwable) {
                assertEquals(text, connection.written)
            }
        }
    }

    private fun terminalTest(
        backgroundOpacity: Float = 1f,
        backgroundColor: (Color) -> Color = { it },
        imageBitmap: (TerminalImage) -> ImageBitmap = ::defaultImageBitmap,
        block: Scope.() -> Unit,
    ) = runComposeUiTest {
        val scope = CoroutineScope(Dispatchers.Default)
        val session = TerminalSession(scope, { connection })
        setContent {
            CompositionLocalProvider(LocalClipboardManager provides clipboard) {
                Box(Modifier.size(400.dp, 200.dp).background(Color.Red)) {
                    Terminal(
                        session,
                        Modifier.size(400.dp, 200.dp).testTag("terminal"),
                        backgroundOpacity = backgroundOpacity,
                        backgroundColor = backgroundColor,
                        primarySelection = primarySelection,
                        onOpenLink = { opened += it },
                        imageBitmap = imageBitmap,
                    )
                }
            }
        }
        waitUntil { session.frames.value.size != TerminalSize(80, 24) }
        try {
            Scope(this, session).block()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun keepsTheOrderOfTextAndKeys() = terminalTest {
        input.performTextInput("é")
        input.performTextInput("b")
        input.performKeyInput { pressKey(Key.Enter) }
        input.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.C) } }
        input.performKeyInput { pressKey(Key.DirectionUp) }
        awaitWritten("éb\r\u0003\u001B[A")
    }

    @Test
    fun reportsKeysInTheProtocolOfKitty() = terminalTest {
        show("$ESC[>11ux", "x")
        waitUntil { frame.isKeyboardEnhanced }
        input.performKeyInput { keyDown(Key.CtrlLeft) }
        input.performKeyInput { keyDown(Key.I) }
        input.performKeyInput { keyUp(Key.I) }
        input.performKeyInput { keyUp(Key.CtrlLeft) }
        input.performKeyInput { pressKey(Key.Tab) }
        awaitWritten("$ESC[57442;5u$ESC[105;5u$ESC[105;5:3u$ESC[57442;1:3u$ESC[9u$ESC[9;1:3u")
    }

    @Test
    fun connectsTextWithItsKey() = terminalTest {
        show("$ESC[>27ux", "x")
        input.performKeyInput { keyDown(Key.A) }
        input.performTextInput("a")
        input.performKeyInput { keyUp(Key.A) }
        input.performTextInput("漢")
        awaitWritten("$ESC[97;;97u$ESC[97;1:3u$ESC[0;;28450u")
    }

    @Test
    fun keepsItsOwnShortcutsFromThePrograms() = terminalTest {
        show("$ESC[>3ux", "x")
        waitUntil { frame.isKeyboardEnhanced }
        input.performKeyInput {
            withKeyDown(Key.CtrlLeft) { withKeyDown(Key.ShiftLeft) { pressKey(Key.V) } }
        }
        input.performKeyInput { pressKey(Key.Escape) }
        awaitWritten("pasted$ESC[27u$ESC[27;1:3u")
    }

    @Test
    fun copiesAndPastes() = terminalTest {
        show("hello big world", "hello big world")
        terminal.performMouseInput {
            moveTo(cell(6, 0))
            press()
            moveTo(cell(9, 0))
            release()
        }
        fun shortcut(key: Key) = input.performKeyInput {
            withKeyDown(Key.CtrlLeft) { withKeyDown(Key.ShiftLeft) { pressKey(key) } }
        }
        shortcut(Key.C)
        waitUntil { clipboard.getText().text == "big" }
        terminal.performMouseInput { doubleClick(cell(12, 0)) }
        shortcut(Key.C)
        waitUntil { clipboard.getText().text == "world" }
        shortcut(Key.V)
        awaitWritten("world")
    }

    @Test
    fun pastesWhatWasSelectedWithTheMiddleButton() = terminalTest {
        show("hello big world", "hello big world")
        terminal.performMouseInput { doubleClick(cell(7, 0)) }
        waitUntil { primarySelection.text == "big" }
        terminal.performMouseInput { click(cell(0, 2), MouseButton.Tertiary) }
        awaitWritten("big")
        primarySelection.text = "other"
        terminal.performMouseInput { click(cell(0, 2), MouseButton.Tertiary) }
        awaitWritten("bigother")
    }

    @Test
    fun passesTheMouseOnWhenAsked() = terminalTest {
        show("\u001B[?1000h\u001B[?1006hx", "x")
        terminal.performMouseInput { click(cell(4, 2)) }
        awaitWritten("\u001B[<0;5;3M\u001B[<0;5;3m")
    }

    @Test
    fun passesOnEveryButtonAndTheWheel() = terminalTest {
        show("\u001B[?1002h\u001B[?1006hx", "x")
        terminal.performMouseInput {
            moveTo(cell(0, 0))
            press(MouseButton.Primary)
            press(MouseButton.Secondary)
            release(MouseButton.Primary)
            moveTo(cell(1, 0))
            release(MouseButton.Secondary)
            scroll(1f)
            scroll(-1f, ScrollWheel.Horizontal)
        }
        val buttons = "\u001B[<0;1;1M\u001B[<2;1;1M\u001B[<0;1;1m\u001B[<34;2;1M\u001B[<2;2;1m"
        awaitWritten("$buttons\u001B[<65;2;1M\u001B[<66;2;1M")
    }

    @Test
    fun opensLinks() = terminalTest {
        val link = "\u001B]8;;https://a.b/c\u001B\\here\u001B]8;;\u001B\\"
        val bad = "\u001B]8;;evil:run\u001B\\bad\u001B]8;;\u001B\\"
        show("$link $bad (see https://d.e/f_(g)).", "here bad (see https://d.e/f_(g)).")
        terminal.performMouseInput { click(cell(1, 0)) }
        fun ctrlClick(column: Int) = terminal.performMultiModalInput {
            key { keyDown(Key.CtrlLeft) }
            mouse { click(cell(column, 0)) }
            key { keyUp(Key.CtrlLeft) }
        }
        for (column in listOf(1, 6, 10, 20, 32)) ctrlClick(column)
        waitForIdle()
        assertEquals(listOf("https://a.b/c", "https://d.e/f_(g)"), opened)
    }

    @Test
    fun findsAddressesThatGoOnInTheNextRow() = terminalTest {
        val columns = frame.size.columns
        val address = "https://example.org/" + "x".repeat(columns)
        show("at $address, ok", address.drop(columns - 3) + ", ok")
        val link = frame.linkAt(2, 1)!!
        assertEquals(address, link.uri)
        assertEquals(listOf(CellRange(0, 3, columns), CellRange(1, 0, address.length + 3 - columns)), link.cells)
        assertEquals(link, frame.linkAt(columns - 1, 0))
        assertEquals(null, frame.linkAt(0, 0))
    }

    @Test
    fun letsProgramsCopy() = terminalTest {
        show("\u001B]52;c;aGk=\u0007x", "x")
        waitUntil { clipboard.getText().text == "hi" }
    }

    @Test
    fun scrollsWithWheelAndFingers() = terminalTest {
        show((1..99).joinToString("\r\n"), "99")
        val bottom = frame.topLine
        terminal.performMouseInput { scroll(-1f) }
        waitUntil { frame.topLine == bottom - 3 }
        terminal.performMouseInput { scroll(1f) }
        waitUntil { frame.topLine == bottom }
        terminal.performTouchInput {
            down(Offset(50f, 50f))
            repeat(10) { moveBy(Offset(0f, cellHeight / 2)) }
            up()
        }
        waitUntil { frame.topLine in bottom - 5..bottom - 4 }
        // Typing goes back to the prompt.
        input.performTextInput("a")
        waitUntil { frame.topLine == bottom }
    }

    @Test
    fun paintsUnderlinesInTheirColor() = terminalTest {
        show("\u001B[?25l\u001B[4;32;58;2;255;0;0mxx\u001B[59mxx\u001B[m.", "xxxx.")
        val pixels = terminal.captureToImage().toPixelMap()
        // The line is blended with the background where it covers only a part of a pixel.
        fun underline(column: Int) = (cellHeight * 0.75f).toInt().until(cellHeight.toInt())
            .map { pixels[((column + 0.5f) * cellWidth).toInt(), it] }
            .maxBy { maxOf(it.red, it.green) }
        for (column in 0..1) assertTrue(underline(column).run { red > 0.4f && green < 0.1f })
        for (column in 2..3) assertTrue(underline(column).run { green > 0.4f && green > red })
    }

    @Test
    fun paintsCellsWithoutGaps() = terminalTest {
        show("\u001B[?25l\u001B[41m    \u001B[m\r\n████\r\n▀▀▀▀ok", "▀▀▀▀ok")
        val pixels = terminal.captureToImage().toPixelMap()
        fun color(rgb: Int) = Color(0xFF000000.toInt() or rgb)
        val width = (cellWidth * 4 * 0.9f).toInt()
        val palette = TerminalPalette.Dark
        for (x in 0 until width) {
            assertEquals(color(palette.indexed[1]), pixels[x, (cellHeight * 0.5f).toInt()], "background at $x")
            assertEquals(color(palette.foreground), pixels[x, (cellHeight * 1.5f).toInt()], "block at $x")
            assertEquals(color(palette.background), pixels[x, (cellHeight * 2.75f).toInt()], "half block at $x")
        }
        assertEquals(color(palette.background), pixels[399, 199])
    }

    @Test
    fun paintsSeparatorsAsHighAsTheRow() = terminalTest {
        show("\u001B[?25l\u001B[31m\uE0B0\uE0B4\uE0B6\u001B[41m \u001B[m", "\uE0B0\uE0B4\uE0B6 ")
        val pixels = terminal.captureToImage().toPixelMap()
        val red = Color(0xFF000000.toInt() or TerminalPalette.Dark.indexed[1])
        val background = Color(0xFF000000.toInt() or TerminalPalette.Dark.background)
        val edges = listOf(0, (cellWidth + 0.5f).toInt(), (3 * cellWidth - 0.5f).toInt())
        // Where the background of a cell ends.
        val bottom = (0 until 2 * cellHeight.toInt()).last { pixels[(3.5f * cellWidth).toInt(), it] == red }
        // Where each touches the cell before or after it, it does from the top of the row to the bottom.
        for (x in edges) {
            for (y in 1 until bottom) assertTrue(abs(pixels[x, y].green - red.green) < 0.05f, "at $x, $y")
            // Only a part of the pixels at the corners, which are points.
            for (y in listOf(0, bottom)) assertNotEquals(background, pixels[x, y], "at $x, $y")
        }
        assertEquals(red, pixels[(cellWidth - 2.5f).toInt(), (bottom + 1) / 2], "tip of the triangle")
    }

    @Test
    fun paintsEmojiAsLargeAsTheirCells() = terminalTest {
        show("😀", lastLine = "😀")
        val pixels = terminal.captureToImage().toPixelMap()
        val background = Color(0xFF000000.toInt() or TerminalPalette.Dark.background)
        val painted = (0 until (4 * cellWidth).toInt()).filter { x -> (0 until cellHeight.toInt()).any { pixels[x, it] != background } }
        // Without the cursor, which is behind it.
        val emoji = painted.filter { it < 2 * cellWidth }
        assertTrue(emoji.last() - emoji.first() > 1.6f * cellWidth, "from ${emoji.first()} to ${emoji.last()} of ${2 * cellWidth}")
    }

    @Test
    fun letsOnlyTheDefaultBackgroundShowThrough() = terminalTest(backgroundOpacity = 0.5f) {
        show("\u001B[?25l\u001B[41m \u001B[m█ \u001B[7m \u001B[m.", " █  .")
        val pixels = terminal.captureToImage().toPixelMap()
        fun at(column: Int) = pixels[((column + 0.5f) * cellWidth).toInt(), (cellHeight / 2).toInt()]
        fun color(rgb: Int) = Color(0xFF000000.toInt() or rgb)
        val palette = TerminalPalette.Dark
        for ((column, rgb) in mapOf(0 to palette.indexed[1], 1 to palette.foreground, 3 to palette.foreground)) {
            assertEquals(color(rgb), at(column), "column $column")
        }
        // Half of the red that is behind the terminal.
        val background = color(palette.background)
        assertTrue(abs(at(2).red - (1 + background.red) / 2) < 0.02f && abs(at(2).blue - background.blue / 2) < 0.02f, "${at(2)}")
    }

    @Test
    fun drawsAnotherDefaultBackground() {
        val own = Color(0xFF000000.toInt() or TerminalPalette.Dark.background)
        var instead by mutableStateOf(Color.Green)
        terminalTest(backgroundColor = { if (it == own) instead else it }) {
            show("\u001B[?25l\u001B[41m \u001B[m .", "  .")
            fun at(column: Int) =
                terminal.captureToImage().toPixelMap()[((column + 0.5f) * cellWidth).toInt(), (cellHeight / 2).toInt()]
            assertEquals(Color(0xFF000000.toInt() or TerminalPalette.Dark.indexed[1]), at(0))
            assertEquals(Color.Green, at(1))
            instead = Color.Blue
            assertEquals(Color.Blue, at(1))
        }
    }

    @Test
    fun paintsImagesBelowAndAboveText() = terminalTest {
        fun image(red: Int, green: Int, blue: Int, alpha: Int, keys: String): String {
            val data = Base64.encode(byteArrayOf(red.toByte(), green.toByte(), blue.toByte(), alpha.toByte()))
            return "\u001B_Ga=T,s=1,v=1,c=2,r=1,C=1,$keys;$data\u001B\\"
        }
        // A background hides only the lowest, text is above the middle one, and the last one covers everything.
        show(
            "\u001B[?25l" + image(255, 0, 0, 255, "z=-2000000000") + "\u001B[44m \u001B[m  " +
                image(255, 0, 0, 255, "z=-1") + "█  " + image(255, 0, 0, 255, "") + "█  " +
                image(255, 255, 255, 128, "z=-1") + "\r\nend",
            "end",
        )
        var pixels = terminal.captureToImage().toPixelMap()
        fun at(column: Int) = pixels[((column + 0.5f) * cellWidth).toInt(), (cellHeight / 2).toInt()]
        fun color(rgb: Int) = Color(0xFF000000.toInt() or rgb)
        val palette = TerminalPalette.Dark
        val expected = listOf(palette.indexed[4], 0xFF0000, palette.background, palette.foreground, 0xFF0000, palette.background, 0xFF0000, 0xFF0000)
        // Images are prepared on another thread, and the frame waits for them.
        waitUntil {
            pixels = terminal.captureToImage().toPixelMap()
            at(1) == Color.Red
        }
        assertEquals(expected.map(::color), (0..7).map(::at))
        // Half white, in the order of the channels that BMP has, and with an alpha that isn't multiplied yet.
        val background = color(palette.background)
        assertTrue(abs(at(9).red - (1 + background.red) / 2) < 0.02f && abs(at(9).blue - (1 + background.blue) / 2) < 0.02f, "${at(9)}")
    }

    @Test
    fun paintsImagesWithDirectBitmapFactory() = terminalTest(
        imageBitmap = { image ->
            val bytes = ByteArray(image.width * image.height * 4)
            image.copyRgbaTo(bytes)
            val info = ImageInfo(image.width, image.height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL, ColorSpace.sRGB)
            Bitmap().apply {
                installPixels(info, bytes, image.width * 4)
                setImmutable()
            }.asComposeImageBitmap()
        },
    ) {
        val opaque = Base64.encode(byteArrayOf(-1, 0, 0, -1))
        val blue = Base64.encode(byteArrayOf(0, 0, -1, -1))
        val halfWhite = Base64.encode(byteArrayOf(-1, -1, -1, 128.toByte()))
        show(
            "\u001B[?25l\u001B_Ga=T,s=1,v=1,c=1,r=1;$opaque\u001B\\" +
                "\u001B_Ga=T,s=1,v=1,c=1,r=1;$blue\u001B\\" +
                "\u001B_Ga=T,s=1,v=1,c=1,r=1;$halfWhite\u001B\\\r\nend",
            "end",
        )
        var pixels = terminal.captureToImage().toPixelMap()
        fun at(column: Int) = pixels[((column + 0.5f) * cellWidth).toInt(), (cellHeight / 2).toInt()]
        waitUntil {
            pixels = terminal.captureToImage().toPixelMap()
            at(0) == Color.Red
        }
        assertEquals(Color.Blue, at(1))
        val background = Color(0xFF000000.toInt() or TerminalPalette.Dark.background)
        assertTrue(abs(at(2).red - (1 + background.red) / 2) < 0.02f && abs(at(2).blue - (1 + background.blue) / 2) < 0.02f, "${at(2)}")
    }

    @Test
    fun paintsManyColoredLetters() = terminalTest {
        // Enough style changes in one row to exercise the glyph atlas path.
        val row = buildString {
            append("\u001B[?25l")
            for (i in 0 until 20) {
                val color = if (i % 2 == 0) "255;0;0" else "0;255;0"
                append("\u001B[38;2;").append(color).append('m').append('M')
            }
            append("\u001B[m\r\ndone")
        }
        show(row, "done")
        val pixels = terminal.captureToImage().toPixelMap()
        fun peakColor(column: Int): Pair<Float, Float> {
            var maxRed = 0f
            var maxGreen = 0f
            val x0 = (column * cellWidth).toInt()
            val x1 = ((column + 1) * cellWidth).toInt().coerceAtMost(pixels.width)
            for (y in 0 until cellHeight.toInt()) {
                for (x in x0 until x1) {
                    val p = pixels[x, y]
                    if (p.red > maxRed) maxRed = p.red
                    if (p.green > maxGreen) maxGreen = p.green
                }
            }
            return maxRed to maxGreen
        }
        val (r0, g0) = peakColor(0)
        val (r1, g1) = peakColor(1)
        assertTrue(r0 > 0.7f && g0 < 0.2f, "col 0 expected red, got r=$r0 g=$g0")
        assertTrue(g1 > 0.7f && r1 < 0.2f, "col 1 expected green, got r=$r1 g=$g1")
    }
}

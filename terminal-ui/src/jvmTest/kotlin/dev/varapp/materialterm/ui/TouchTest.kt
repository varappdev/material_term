@file:OptIn(ExperimentalTestApi::class)
@file:Suppress("DEPRECATION")

package dev.varapp.materialterm.ui

import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import dev.varapp.materialterm.core.TerminalConnection
import dev.varapp.materialterm.core.TerminalSession
import dev.varapp.materialterm.core.TerminalSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking

class TouchTest {
    private val output = Channel<String>(Channel.UNLIMITED)

    @Volatile
    private var written = ""
    private var taps = 0
    private var zoom = 1f
    private val opened = mutableListOf<String>()
    private val state = TerminalState()

    private inner class Scope(test: ComposeUiTest, val session: TerminalSession) : ComposeUiTest by test {
        val frame get() = session.frames.value
        val cellWidth get() = 400f / frame.size.columns
        val cellHeight get() = 200f / frame.size.rows
        val selected get() = state.selection?.let { runBlocking { session.text(it) } }

        fun cell(column: Int, row: Int) = Offset((column + 0.3f) * cellWidth, (row + 0.5f) * cellHeight)
        fun touch(block: TouchInjectionScope.() -> Unit) = onNodeWithTag("terminal").performTouchInput(block)

        fun show(text: String, lastLine: String) {
            output.trySend(text)
            waitUntil { frame.lines.any { it.text() == lastLine } }
            waitForIdle()
        }
    }

    private fun touchTest(block: Scope.() -> Unit) = runComposeUiTest {
        val scope = CoroutineScope(Dispatchers.Default)
        val connection = object : TerminalConnection {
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
        val session = TerminalSession(scope, { connection })
        setContent {
            Terminal(
                session,
                Modifier.size(400.dp, 200.dp).testTag("terminal"),
                onOpenLink = { opened += it },
                state = state,
                touchGestures = TouchGestures(onTap = { taps++ }, onZoom = { zoom *= it }, opensLinks = true),
            )
        }
        waitUntil { session.frames.value.size != TerminalSize(80, 24) }
        try {
            Scope(this, session).block()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun tellsAboutTapsAndOpensLinks() = touchTest {
        show("see https://example.org now", "see https://example.org now")
        touch { click(cell(0, 0)) }
        waitForIdle()
        assertEquals(1, taps)
        touch { click(cell(8, 0)) }
        waitForIdle()
        assertEquals(1, taps)
        assertEquals(listOf("https://example.org"), opened)
    }

    @Test
    fun passesTapsOnWhenAsked() = touchTest {
        show("\u001B[?1000;1006hx", "x")
        waitUntil { frame.isMouseTracked }
        touch { click(cell(2, 1)) }
        waitUntil { written.endsWith("m") }
        assertEquals("\u001B[<0;3;2M\u001B[<0;3;2m", written)
        assertEquals(0, taps)
    }

    @Test
    fun selectsWordsWithALongPress() = touchTest {
        show("one two/three four", "one two/three four")
        touch { longClick(cell(6, 0)) }
        waitForIdle()
        assertEquals("two/three", selected)
        assertEquals(false, state.isSelecting)
        assertEquals(4 * cellWidth, assertNotNull(state.selectionBounds).left)
        // The next tap only takes it away.
        touch { click(cell(1, 3)) }
        waitForIdle()
        assertNull(state.selection)
        assertEquals(0, taps)
    }

    @Test
    fun extendsTheSelectionWhileTheFingerIsDown() = touchTest {
        show("one two three four", "one two three four")
        touch {
            down(cell(5, 0))
            advanceEventTime(1000)
            moveTo(cell(13, 0))
            up()
        }
        waitForIdle()
        assertEquals("two three", selected)
    }

    @Test
    fun movesBothEndsWithHandles() = touchTest {
        show("one two three four", "one two three four")
        touch { longClick(cell(5, 0)) }
        waitForIdle()
        assertEquals("two", selected)
        fun drag(from: Int, to: Int) = touch {
            // Below the row, where the handles are.
            down(Offset(from * cellWidth, cellHeight * 1.5f))
            repeat(20) { moveBy(Offset((to - from) * cellWidth / 20, 0f)) }
            repeat(4) { moveBy(Offset(0f, 0f)) }
            up()
        }
        drag(7, 13)
        waitForIdle()
        assertTrue(assertNotNull(selected).startsWith("two th"), selected)
        val end = assertNotNull(state.selection).end
        drag(4, 0)
        waitForIdle()
        assertTrue(assertNotNull(state.selection).start.column < 4)
        assertEquals(end, state.selection?.end)
    }

    @Test
    fun keepsScrollingAfterASwipe() = touchTest {
        show((1..500).joinToString("\r\n"), "500")
        val bottom = frame.topLine
        val distance = cellHeight * 6
        touch { swipe(Offset(100f, 20f), Offset(100f, 20f + distance), durationMillis = 60) }
        waitUntil { frame.topLine < bottom - 12 }
    }

    @Test
    fun leavesSwipesToTheSide() = touchTest {
        show((1..99).joinToString("\r\n"), "99")
        val bottom = frame.topLine
        touch { swipe(Offset(20f, 100f), Offset(300f, 110f)) }
        waitForIdle()
        assertEquals(bottom, frame.topLine)
        assertNull(state.selection)
        assertEquals(0, taps)
    }

    @Test
    fun zoomsWithTwoFingers() = touchTest {
        touch { pinch(Offset(180f, 100f), Offset(100f, 100f), Offset(220f, 100f), Offset(300f, 100f)) }
        waitForIdle()
        assertTrue(zoom > 2f, "$zoom")
        assertEquals(0, taps)
    }

    @Test
    fun keepsTheMouseAsItIs() = touchTest {
        show("one two three", "one two three")
        onNodeWithTag("terminal").performMouseInput {
            moveTo(cell(4, 0))
            press()
            moveTo(cell(7, 0))
            release()
        }
        waitForIdle()
        assertEquals("two", selected)
    }
}

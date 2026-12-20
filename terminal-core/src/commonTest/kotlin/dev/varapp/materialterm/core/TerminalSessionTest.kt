package dev.varapp.materialterm.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

private class FakeConnection : TerminalConnection {
    val output = Channel<String>(Channel.UNLIMITED)
    val written = Channel<String>(Channel.UNLIMITED)
    val sizes = Channel<TerminalSize>(Channel.UNLIMITED)
    val closed = Channel<Unit>(Channel.CONFLATED)

    override suspend fun read(buffer: ByteArray): Int {
        val bytes = output.receiveCatching().also { result -> result.exceptionOrNull()?.let { throw it } }
            .getOrNull()?.encodeToByteArray() ?: return -1
        bytes.copyInto(buffer)
        return bytes.size
    }

    override suspend fun write(bytes: ByteArray) {
        written.send(bytes.decodeToString())
    }

    override suspend fun resize(size: TerminalSize) {
        sizes.send(size)
    }

    override fun close() {
        closed.trySend(Unit)
    }
}

class TerminalSessionTest {
    private val connection = FakeConnection()
    private val size = TerminalSize(20, 3)

    private fun sessionTest(
        connector: TerminalConnector = TerminalConnector { connection },
        block: suspend CoroutineScope.(TerminalSession) -> Unit,
    ) = runTest {
        // Real time, since the session has threads of its own.
        withContext(Dispatchers.Default) {
            withTimeout(10.seconds) {
                coroutineScope {
                    val session = TerminalSession(this, connector)
                    block(session)
                    session.close()
                }
            }
        }
    }

    private suspend fun TerminalSession.awaitLine(text: String) = frames.first { frame -> frame.lines.any { it.text() == text } }

    @Test
    fun connectsWithTheFirstSize() {
        val connectedWith = Channel<TerminalSize>(1)
        sessionTest({ connectedWith.send(it); connection }) { session ->
            assertEquals(SessionState.Connecting, session.state.value)
            session.resize(size)
            assertEquals(size, connectedWith.receive())
            connection.output.send("hello")
            assertEquals(size, session.awaitLine("hello").size)
            session.resize(TerminalSize(30, 5))
            do { val latest = connection.sizes.receive() } while (latest != TerminalSize(30, 5))
        }
    }

    @Test
    fun encodesInputForTheCurrentModes() = sessionTest { session ->
        session.resize(size)
        connection.output.send("\u001B[?1h\u001B[?2004hx")
        session.awaitLine("x")
        session.press(TerminalKey.Up)
        session.paste("a\nb")
        assertEquals("\u001BOA", connection.written.receive())
        assertEquals("\u001B[200~a\rb\u001B[201~", connection.written.receive())
    }

    @Test
    fun staysReadableAfterTheEnd() = sessionTest { session ->
        session.resize(size)
        connection.output.send("1\r\n2\r\n3\r\n4\r\nbye")
        connection.output.close()
        assertEquals(SessionState.Closed(null), session.state.first { it is SessionState.Closed })
        connection.closed.receive()
        session.awaitLine("bye")
        session.scrollHistory(-2)
        val top = session.awaitLine("1").topLine
        assertEquals("1\n2", session.text(TerminalSelection(TextPosition(top, 0), TextPosition(top + 1, 9))))
    }

    @Test
    fun forgetsTheProgressAtTheEnd() = sessionTest { session ->
        session.resize(size)
        connection.output.send("\u001B]9;4;1;40\u0007")
        assertEquals(TerminalProgress(0.4f), session.progress.first { it != null })
        connection.output.close()
        session.state.first { it is SessionState.Closed }
        assertEquals(null, session.progress.value)
    }

    @Test
    fun tellsWhyItCouldNotConnect() = sessionTest({ error("no such shell") }) { session ->
        session.resize(size)
        val state = assertIs<SessionState.Closed>(session.state.first { it is SessionState.Closed })
        assertEquals("no such shell", state.cause?.message)
    }

    @Test
    fun tellsWhyTheConnectionBroke() = sessionTest { session ->
        session.resize(size)
        connection.output.close(IllegalStateException("unplugged"))
        val state = assertIs<SessionState.Closed>(session.state.first { it is SessionState.Closed })
        assertEquals("unplugged", state.cause?.message)
    }

    @Test
    fun closesTheConnection() = sessionTest { session ->
        session.resize(size)
        session.state.first { it == SessionState.Connected }
        session.close()
        connection.closed.receive()
        session.state.first { it is SessionState.Closed }
        assertEquals("", session.text(TerminalSelection(TextPosition(0, 0), TextPosition(9, 0))))
    }

    /** The updates never end where a read ends, but every frame has to be a whole one. */
    @Test
    fun showsWholeUpdatesDuringAFlood() = sessionTest { session ->
        session.resize(size)
        connection.output.send("ready")
        session.awaitLine("ready")
        delay(200.milliseconds)
        repeat(50) {
            val digit = it % 10
            connection.output.send("$digit\u001B[?2026l\u001B[?2026h\u001B[H\u001B[2J${(digit + 1) % 10}")
            session.frameShown()
            delay(2.milliseconds)
            val text = session.frames.value.lines[0].text()
            assertTrue(text == "ready" || text.length == 2 && text[0] == text[1], "showed $text")
        }
        assertTrue(session.frames.value.lines[0].text() != "ready")
    }

    /** Output often comes in pieces with short breaks, and nobody sees a frame for each of them. */
    @Test
    fun makesNoMoreFramesThanTheDisplayShows() = sessionTest { session ->
        session.resize(size)
        connection.output.send("ready")
        session.awaitLine("ready")
        val start = TimeSource.Monotonic.markNow()
        var frames = 0
        val counter = launch { session.frames.collect { frames++ } }
        repeat(200) {
            connection.output.send("\r\u001B[K$it")
            delay(1.milliseconds)
        }
        session.awaitLine("199")
        counter.cancelAndJoin()
        val most = start.elapsedNow().inWholeMilliseconds / 16 + 2
        assertTrue(frames <= most, "made $frames frames instead of at most $most")
    }

    @Test
    fun doesNotShowHalfAnUpdate() = sessionTest { session ->
        session.resize(size)
        connection.output.send("\u001B[?2026hhalf")
        connection.output.send("\r\u001B[Kwhole\u001B[?2026l")
        val texts = mutableListOf<String>()
        session.frames.first { frame -> frame.lines[0].text().also(texts::add) == "whole" }
        assertTrue("half" !in texts)
        // A program that never finishes its update doesn't freeze the terminal.
        connection.output.send("\r\n\u001B[?2026hstuck")
        session.awaitLine("stuck")
    }
}

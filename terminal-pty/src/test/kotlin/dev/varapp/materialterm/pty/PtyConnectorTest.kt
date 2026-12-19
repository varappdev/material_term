package dev.varapp.materialterm.pty

import dev.varapp.materialterm.core.KeyModifiers
import dev.varapp.materialterm.core.SessionState
import dev.varapp.materialterm.core.TerminalFrame
import dev.varapp.materialterm.core.TerminalKey
import dev.varapp.materialterm.core.TerminalSession
import dev.varapp.materialterm.core.TerminalSize
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** Runs real programs, so it needs a Unix. */
class PtyConnectorTest {
    private fun ptyTest(vararg command: String, block: suspend CoroutineScope.(TerminalSession) -> Unit) =
        runBlocking(Dispatchers.Default) {
            withTimeout(20.seconds) {
                val session = TerminalSession(this, PtyConnector(command.toList()))
                session.resize(TerminalSize(80, 24))
                block(session)
                session.close()
            }
        }

    private fun TerminalFrame.text() = lines.joinToString("\n") { it.text() }
    private suspend fun TerminalSession.awaitText(text: String) =
        withTimeoutOrNull(10.seconds) { frames.first { text in it.text() } }
            ?: fail("Expected \"$text\", but the terminal shows:\n${frames.value.text().trimEnd()}")
    private suspend fun TerminalSession.awaitEnd() = state.first { it is SessionState.Closed }

    @Test
    fun runsAProgramInATerminal() = ptyTest("/bin/sh", "-c", "tty; echo \$TERM; stty size; read x; stty size; echo got \$x") { session ->
        val text = session.awaitText("24 80").text()
        assertTrue("/dev/pts/" in text || "/dev/tty" in text, text)
        assertTrue("xterm-256color" in text, text)
        session.resize(TerminalSize(100, 30))
        session.type("ünïcode")
        session.awaitText("ünïcode")
        delay(200)
        session.press(TerminalKey.Enter)
        session.awaitText("got ünïcode")
        session.awaitText("30 100")
        assertEquals(SessionState.Closed(null), session.awaitEnd())
    }

    @Test
    fun doesNotWaitForProgramsInTheBackground() {
        val time = measureTime {
            ptyTest("/bin/sh", "-c", "sleep 15 & echo done") { session ->
                assertEquals(SessionState.Closed(null), session.awaitEnd())
                session.awaitText("done")
            }
        }
        assertTrue(time < 10.seconds, "took $time")
    }

    @Test
    fun endsTheProgramWithTheSession() = ptyTest("/bin/sh", "-c", "echo pid=\$\$; exec sleep 60") { session ->
        val pid = Regex("pid=(\\d+)").find(session.awaitText("pid=").text())!!.groupValues[1].toLong()
        assertNotNull(ProcessHandle.of(pid).orElse(null))
        session.close()
        while (ProcessHandle.of(pid).map { it.isAlive }.orElse(false)) delay(20)
    }

    @Test
    fun interruptsAFlood() = ptyTest("/bin/sh", "-c", "trap 'exit 0' INT; while :; do echo flood; done") { session ->
        session.awaitText("flood")
        delay(300)
        session.type('c', KeyModifiers(ctrl = true))
        assertTrue(measureTime { session.awaitEnd() } < 3.seconds)
    }

    @Test
    fun showsAllOutputInOrder() = ptyTest("/bin/sh", "-c", "seq 1 200000") { session ->
        session.awaitEnd()
        assertTrue(session.awaitText("200000").text().startsWith("199978"), session.frames.value.text())
    }

    @Test
    fun runsFullScreenPrograms() {
        if (!File("/usr/bin/vim").exists()) return
        ptyTest("/usr/bin/vim", "-u", "NONE", "-N") { session ->
            session.frames.first { it.isAlternateScreen && "~" in it.text() }
            session.type("ihello")
            session.press(TerminalKey.Escape)
            session.awaitText("hello")
            session.type(":q!")
            session.press(TerminalKey.Enter)
            assertEquals(SessionState.Closed(null), session.awaitEnd())
        }
    }
}

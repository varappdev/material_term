package dev.varapp.materialterm.pty

import dev.varapp.materialterm.core.ImageLocation
import dev.varapp.materialterm.core.KeyModifiers
import dev.varapp.materialterm.core.SessionState
import dev.varapp.materialterm.core.TerminalFrame
import dev.varapp.materialterm.core.TerminalKey
import dev.varapp.materialterm.core.TerminalSession
import dev.varapp.materialterm.core.TerminalSize
import java.io.File
import java.nio.file.Path
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.createTempDirectory
import kotlin.io.path.createTempFile
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.milliseconds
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
        delay(200.milliseconds)
        session.press(TerminalKey.Enter)
        session.awaitText("got ünïcode")
        session.awaitText("30 100")
        assertEquals(SessionState.Closed(null), session.awaitEnd())
    }

    @Test
    fun tellsTheSizeInPixels() {
        if (!File("/usr/bin/python3").exists()) return
        val script = "import fcntl, struct, termios; print(struct.unpack('4H', fcntl.ioctl(0, termios.TIOCGWINSZ, bytes(8))))"
        ptyTest("/bin/sh", "-c", "read x; python3 -c \"$script\"") { session ->
            session.resize(TerminalSize(90, 20, 9, 18))
            delay(200.milliseconds)
            session.press(TerminalKey.Enter)
            session.awaitText("(20, 90, 810, 360)")
        }
    }

    @Test
    fun readsImagesFromFiles() {
        val directory = createTempDirectory("tty-graphics-protocol")
        val file = directory.resolve("image").apply { writeBytes(ByteArray(10) { it.toByte() }) }
        fun read(path: Any, location: ImageLocation = ImageLocation.File, offset: Long = 0, length: Int = 100) =
            ImageFiles.read(location, path.toString(), offset, length)
        assertContentEquals(byteArrayOf(2, 3, 4), read(file, offset = 2, length = 3))
        assertEquals(10, read(file)?.size)
        val link = directory.resolve("link").createSymbolicLinkPointingTo(Path.of("/proc/version"))
        for (path in listOf(link, directory, "/dev/zero", "/proc/version", "image", "/nothing", "\u0000")) assertNull(read(path), "$path")
        assertNull(read("../../etc/hostname", ImageLocation.SharedMemory))

        val other = createTempFile("other").apply { writeBytes(ByteArray(1)) }
        assertNotNull(read(other, ImageLocation.TemporaryFile))
        assertTrue(other.exists(), "Deleted a file that wasn't made for this")
        assertNotNull(read(file, ImageLocation.TemporaryFile))
        assertFalse(file.exists())
        other.deleteExisting()
        link.deleteExisting()
        directory.deleteExisting()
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
        while (ProcessHandle.of(pid).filter { it.isAlive }.isPresent) delay(20.milliseconds)
    }

    @Test
    fun interruptsAFlood() = ptyTest("/bin/sh", "-c", "trap 'exit 0' INT; while :; do echo flood; done") { session ->
        session.awaitText("flood")
        delay(300.milliseconds)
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

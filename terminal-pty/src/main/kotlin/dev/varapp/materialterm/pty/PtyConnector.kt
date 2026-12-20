package dev.varapp.materialterm.pty

import com.pty4j.PtyProcess
import com.pty4j.PtyProcessBuilder
import dev.varapp.materialterm.core.ImageLocation
import dev.varapp.materialterm.core.TerminalConnection
import dev.varapp.materialterm.core.TerminalConnector
import dev.varapp.materialterm.core.TerminalSize
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Runs a program on this computer in a pseudo-terminal. */
class PtyConnector(
    private val command: List<String> = defaultShell(),
    private val directory: String = System.getProperty("user.home"),
    private val environment: Map<String, String> = System.getenv(),
) : TerminalConnector {
    override suspend fun connect(size: TerminalSize): TerminalConnection {
        var connection: PtyConnection? = null
        try {
            withContext(Dispatchers.IO) { connection = PtyConnection(start(size)) }
        } catch (e: CancellationException) {
            // Nobody is going to get the process that may have been started in the meantime.
            connection?.close()
            throw e
        }
        return connection!!
    }

    private fun start(size: TerminalSize): PtyProcess = PtyProcessBuilder(commandWithSize(size).toTypedArray())
        .setDirectory(directory)
        .setEnvironment(environment + mapOf("TERM" to "xterm-256color", "COLORTERM" to "truecolor"))
        .setInitialColumns(size.columns)
        .setInitialRows(size.rows)
        .start()
        .apply { resize(size) }

    /**
     * pty4j sets the size right after the program has started, which may be too late. On Unix a shell can do it
     * first, and then become the program.
     */
    private fun commandWithSize(size: TerminalSize): List<String> {
        if (isWindows) return command
        val script = "stty rows ${size.rows} cols ${size.columns}; exec \"\$@\""
        return listOf("/bin/sh", "-c", script, "sh") + command
    }

    companion object {
        private val system = System.getProperty("os.name").lowercase()
        private val isWindows = system.startsWith("windows")

        /** The shell of the user. */
        fun defaultShell(): List<String> = when {
            isWindows -> listOf("powershell.exe", "-NoLogo")
            // Apps on macOS don't start with the environment that a login shell sets up.
            system.startsWith("mac") -> listOf(System.getenv("SHELL") ?: "/bin/zsh", "-l")
            else -> listOf(System.getenv("SHELL") ?: "/bin/sh")
        }
    }
}

private class PtyConnection(private val process: PtyProcess) : TerminalConnection {
    private val output = process.inputStream
    private val input = process.outputStream

    init {
        // Programs in the background keep the pseudo-terminal open after the shell has ended. Don't wait for
        // them, only for what the shell has written last.
        val later = CompletableFuture.delayedExecutor(200, TimeUnit.MILLISECONDS)
        process.onExit().thenRunAsync(::close, later)
    }

    override suspend fun read(buffer: ByteArray): Int = withContext(Dispatchers.IO) {
        try {
            output.read(buffer)
        } catch (e: IOException) {
            // That is how Linux reports the end of a pseudo-terminal.
            if (process.waitFor(1, TimeUnit.SECONDS)) -1 else throw e
        }
    }

    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        input.write(bytes)
        input.flush()
    }

    override suspend fun resize(size: TerminalSize) = withContext(Dispatchers.IO) {
        if (process.isAlive) process.resize(size)
    }

    override fun readImage(location: ImageLocation, name: String, offset: Long, maxLength: Int): ByteArray? =
        ImageFiles.read(location, name, offset, maxLength)

    override fun close() {
        process.destroy()
        // Ends a read that is still waiting.
        for (stream in listOf(output, input)) {
            try {
                stream.close()
            } catch (_: IOException) {
                // The other end was faster.
            }
        }
    }
}

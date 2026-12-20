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
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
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
        .setEnvironment(
            // The last one tells cargo and others that they can report their progress.
            environment + mapOf("TERM" to "xterm-256color", "COLORTERM" to "truecolor", "TERM_FEATURES" to "P"),
        )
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

    // Coalesces small kernel PTY reads on a dedicated thread so bursts don't pay a coroutine switch per 4 KiB.
    private val lock = ReentrantLock()
    private val hasSpace = lock.newCondition()
    private val staging = ByteArray(STAGING_SIZE)
    private var stagedStart = 0
    private var stagedEnd = 0
    private var eof = false
    private var failure: Throwable? = null
    private var waiter: CancellableContinuation<Unit>? = null

    private val readerThread = Thread(::readLoop, "pty-reader").apply {
        isDaemon = true
        start()
    }

    init {
        // Programs in the background keep the pseudo-terminal open after the shell has ended. Don't wait for
        // them, only for what the shell has written last.
        val later = CompletableFuture.delayedExecutor(200, TimeUnit.MILLISECONDS)
        process.onExit().thenRunAsync(::close, later)
    }

    private fun readLoop() {
        val chunk = ByteArray(READ_SIZE)
        while (true) {
            val n = try {
                output.read(chunk)
            } catch (e: IOException) {
                val ended = try {
                    // That is how Linux reports the end of a pseudo-terminal.
                    process.waitFor(1, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    true
                }
                val wake = lock.withLock {
                    if (ended) eof = true else failure = e
                    waiter.also { waiter = null }
                }
                wake?.resume(Unit)
                return
            }
            if (n < 0) {
                val wake = lock.withLock {
                    eof = true
                    waiter.also { waiter = null }
                }
                wake?.resume(Unit)
                return
            }
            if (n == 0) continue
            var offset = 0
            while (offset < n) {
                val wake = lock.withLock {
                    while (stagedEnd - stagedStart == staging.size && !eof) {
                        try {
                            hasSpace.await()
                        } catch (_: InterruptedException) {
                            return
                        }
                    }
                    if (eof) return
                    if (stagedEnd == staging.size) {
                        val remaining = stagedEnd - stagedStart
                        if (remaining > 0) staging.copyInto(staging, 0, stagedStart, stagedEnd)
                        stagedStart = 0
                        stagedEnd = remaining
                    }
                    val take = minOf(staging.size - stagedEnd, n - offset)
                    chunk.copyInto(staging, stagedEnd, offset, offset + take)
                    stagedEnd += take
                    offset += take
                    waiter.also { waiter = null }
                }
                wake?.resume(Unit)
            }
        }
    }

    override suspend fun read(buffer: ByteArray): Int {
        while (true) {
            var ready = 0
            var error: Throwable? = null
            var isEof = false
            lock.withLock {
                val available = stagedEnd - stagedStart
                if (available > 0) {
                    ready = minOf(available, buffer.size)
                    staging.copyInto(buffer, 0, stagedStart, stagedStart + ready)
                    stagedStart += ready
                    if (stagedStart == stagedEnd) {
                        stagedStart = 0
                        stagedEnd = 0
                    }
                    hasSpace.signalAll()
                } else if (failure != null) {
                    error = failure
                } else if (eof) {
                    isEof = true
                }
            }
            if (ready > 0) return ready
            if (error != null) throw error
            if (isEof) return -1
            suspendCancellableCoroutine<Unit> { cont ->
                val resumeNow = lock.withLock {
                    if (stagedEnd > stagedStart || eof || failure != null) {
                        true
                    } else {
                        waiter = cont
                        false
                    }
                }
                if (resumeNow) {
                    cont.resume(Unit)
                } else {
                    cont.invokeOnCancellation {
                        lock.withLock {
                            if (waiter === cont) waiter = null
                        }
                    }
                }
            }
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
        val wake = lock.withLock {
            eof = true
            hasSpace.signalAll()
            waiter.also { waiter = null }
        }
        wake?.resume(Unit)
        process.destroy()
        // Ends a read that is still waiting.
        for (stream in listOf(output, input)) {
            try {
                stream.close()
            } catch (_: IOException) {
                // The other end was faster.
            }
        }
        readerThread.interrupt()
    }

    private companion object {
        const val READ_SIZE = 64 * 1024
        const val STAGING_SIZE = 256 * 1024
    }
}

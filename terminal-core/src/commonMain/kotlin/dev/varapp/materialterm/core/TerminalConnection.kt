package dev.varapp.materialterm.core

/**
 * The other end of a terminal: a shell in a pseudo-terminal, the console of a virtual machine, an SSH channel.
 *
 * [read] and [write] may run at the same time, but never two of the same.
 */
interface TerminalConnection {
    /** Waits for output, and puts it at the start of [buffer]. Returns its length, or -1 if there won't be more. */
    suspend fun read(buffer: ByteArray): Int

    suspend fun write(bytes: ByteArray)

    /** Does nothing if the other end has no notion of a size. */
    suspend fun resize(size: TerminalSize) {}

    /** Ends the connection. A [read] that is waiting has to return or throw. May be called more than once. */
    fun close()
}

/** Opens the connection once the size of the terminal is known, so that programs start with the right one. */
fun interface TerminalConnector {
    suspend fun connect(size: TerminalSize): TerminalConnection
}

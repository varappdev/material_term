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

    /**
     * Reads an image that the program hasn't sent, but left at [name]. Returns at most [maxLength] bytes from
     * [offset] on, or null if that isn't possible. This is only for programs on the same computer.
     *
     * [name] may come from anywhere, so be careful with what it leads to. Output waits until this returns.
     */
    fun readImage(location: ImageLocation, name: String, offset: Long, maxLength: Int): ByteArray? = null

    /** Ends the connection. A [read] that is waiting has to return or throw. May be called more than once. */
    fun close()
}

/** Opens the connection once the size of the terminal is known, so that programs start with the right one. */
fun interface TerminalConnector {
    suspend fun connect(size: TerminalSize): TerminalConnection
}

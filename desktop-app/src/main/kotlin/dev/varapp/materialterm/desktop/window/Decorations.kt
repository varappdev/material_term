package dev.varapp.materialterm.desktop.window

import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.nio.file.Path

/** Whether the window has to draw its own title bar and edges. Windows, macOS and X11 do that for every window. */
internal fun needsOwnTitleBar(videoDriver: String?): Boolean {
    System.getenv("MATERIAL_TERM_TITLE_BAR")?.let { return it != "0" }
    if (videoDriver != "wayland") return false
    return try {
        WaylandProbe().use { !it.isDecoratedByCompositor() }
    } catch (e: IOException) {
        // A window without a title bar is better than one with two.
        false
    }
}

/**
 * Asks the compositor who draws the title bars. SDL knows that, but doesn't tell.
 *
 * The answer is for a window, so this makes one that is never shown, on a connection of its own. The protocol is
 * simple enough to write it directly: every message is an object, an opcode with the length, and the arguments.
 */
private class WaylandProbe : AutoCloseable {
    private val channel = SocketChannel.open(StandardProtocolFamily.UNIX)
    private val selector = Selector.open()
    private val input = ByteBuffer.allocate(1 shl 16).order(ByteOrder.nativeOrder()).limit(0)
    private val deadline = System.nanoTime() + TIMEOUT_MILLIS * 1_000_000

    init {
        try {
            channel.connect(UnixDomainSocketAddress.of(socket()))
            channel.configureBlocking(false)
            channel.register(selector, SelectionKey.OP_READ)
        } catch (e: IOException) {
            close()
            throw e
        }
    }

    fun isDecoratedByCompositor(): Boolean {
        send(DISPLAY, GET_REGISTRY) { putInt(REGISTRY) }
        send(DISPLAY, SYNC) { putInt(CALLBACK) }
        val globals = HashMap<String, Int>()
        while (true) {
            val message = receive()
            if (message.sender == CALLBACK) break
            if (message.sender == REGISTRY && message.opcode == GLOBAL) {
                val name = message.arguments.getInt()
                globals[message.arguments.getString()] = name
            }
        }
        // GNOME doesn't have this at all.
        val decorationManager = globals["zxdg_decoration_manager_v1"] ?: return false
        bind("wl_compositor", globals.getValue("wl_compositor"), COMPOSITOR)
        bind("xdg_wm_base", globals.getValue("xdg_wm_base"), WM_BASE)
        bind("zxdg_decoration_manager_v1", decorationManager, DECORATION_MANAGER)
        send(COMPOSITOR, CREATE_SURFACE) { putInt(SURFACE) }
        send(WM_BASE, GET_XDG_SURFACE) { putInt(XDG_SURFACE).putInt(SURFACE) }
        send(XDG_SURFACE, GET_TOPLEVEL) { putInt(TOPLEVEL) }
        send(DECORATION_MANAGER, GET_TOPLEVEL_DECORATION) { putInt(DECORATION).putInt(TOPLEVEL) }
        send(DECORATION, SET_MODE) { putInt(SERVER_SIDE) }
        send(SURFACE, COMMIT) {}
        while (true) {
            val message = receive()
            if (message.sender == DECORATION && message.opcode == CONFIGURE) return message.arguments.getInt() == SERVER_SIDE
        }
    }

    private fun bind(type: String, name: Int, id: Int) = send(REGISTRY, BIND) {
        putInt(name).putString(type).putInt(1).putInt(id)
    }

    private fun send(receiver: Int, opcode: Int, arguments: ByteBuffer.() -> Unit) {
        val message = ByteBuffer.allocate(128).order(ByteOrder.nativeOrder())
        message.position(HEADER_SIZE)
        message.arguments()
        message.flip()
        message.putInt(0, receiver).putInt(4, message.limit() shl 16 or opcode)
        while (message.hasRemaining()) channel.write(message)
    }

    private fun receive(): Message {
        while (input.remaining() < HEADER_SIZE || input.remaining() < input.getInt(input.position() + 4) ushr 16) {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) throw IOException("The compositor doesn't answer")
            selector.select(left)
            selector.selectedKeys().clear()
            input.compact()
            val count = channel.read(input)
            input.flip()
            if (count < 0) throw IOException("The compositor has closed the connection")
        }
        val start = input.position()
        val sender = input.getInt()
        val opcodeAndSize = input.getInt()
        val size = opcodeAndSize ushr 16
        if (size < HEADER_SIZE) throw IOException("Not a message of Wayland")
        val message = Message(sender, opcodeAndSize and 0xFFFF, input.slice(start + HEADER_SIZE, size - HEADER_SIZE).order(ByteOrder.nativeOrder()))
        input.position(start + size)
        if (sender == DISPLAY && message.opcode == ERROR) throw IOException("The compositor reports an error")
        return message
    }

    override fun close() {
        selector.close()
        channel.close()
    }

    private class Message(val sender: Int, val opcode: Int, val arguments: ByteBuffer)

    private companion object {
        const val TIMEOUT_MILLIS = 500L
        const val HEADER_SIZE = 8

        // Objects. Wayland has given the first its number, and the others are in the order in which they are made.
        const val DISPLAY = 1
        const val REGISTRY = 2
        const val CALLBACK = 3
        const val COMPOSITOR = 4
        const val WM_BASE = 5
        const val DECORATION_MANAGER = 6
        const val SURFACE = 7
        const val XDG_SURFACE = 8
        const val TOPLEVEL = 9
        const val DECORATION = 10

        // What to ask of them.
        const val SYNC = 0
        const val GET_REGISTRY = 1
        const val BIND = 0
        const val CREATE_SURFACE = 0
        const val GET_XDG_SURFACE = 2
        const val GET_TOPLEVEL = 1
        const val GET_TOPLEVEL_DECORATION = 1
        const val SET_MODE = 1
        const val COMMIT = 6

        // What they answer.
        const val ERROR = 0
        const val GLOBAL = 0
        const val CONFIGURE = 0

        const val SERVER_SIDE = 2

        fun socket(): Path {
            val name = System.getenv("WAYLAND_DISPLAY") ?: "wayland-0"
            // Stays as it is if it is a whole path already.
            return Path.of(System.getenv("XDG_RUNTIME_DIR") ?: "/").resolve(name)
        }

        /** Strings have their length in front, a zero at the end, and fill up whole words. */
        fun ByteBuffer.putString(text: String): ByteBuffer {
            val bytes = text.encodeToByteArray()
            putInt(bytes.size + 1).put(bytes).put(0)
            while (position() % 4 != 0) put(0)
            return this
        }

        fun ByteBuffer.getString(): String {
            val length = getInt()
            val bytes = ByteArray(length).also { get(it) }
            return bytes.decodeToString(0, (length - 1).coerceAtLeast(0))
        }
    }
}

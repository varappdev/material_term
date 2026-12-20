package dev.varapp.materialterm.pty

import com.pty4j.PtyProcess
import com.pty4j.WinSize
import com.pty4j.unix.UnixPtyProcess
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Platform
import dev.varapp.materialterm.core.TerminalSize

/** pty4j can't set the size in pixels, and programs don't show images without it. */
internal fun PtyProcess.resize(size: TerminalSize) {
    val hasPixels = size.cellWidth > 0 && size.cellHeight > 0
    if (!hasPixels || this !is UnixPtyProcess || !setWindowSize(pty.masterFD, size)) winSize = WinSize(size.columns, size.rows)
}

private interface CLibrary : Library {
    @Suppress("FunctionName")
    fun ioctl(descriptor: Int, request: NativeLong, vararg arguments: Any): Int
}

private val library by lazy { Native.load(Platform.C_LIBRARY_NAME, CLibrary::class.java) }

/** TIOCSWINSZ, which has another number on each system. */
private val setWindowSizeRequest = if (Platform.isLinux()) 0x5414L else 0x80087467L

private fun setWindowSize(descriptor: Int, size: TerminalSize): Boolean {
    val numbers = listOf(size.rows, size.columns, size.columns * size.cellWidth, size.rows * size.cellHeight)
    val structure = ShortArray(4) { numbers[it].coerceAtMost(0xFFFF).toShort() }
    return try {
        library.ioctl(descriptor, NativeLong(setWindowSizeRequest), structure) == 0
    } catch (_: LinkageError) {
        false
    }
}

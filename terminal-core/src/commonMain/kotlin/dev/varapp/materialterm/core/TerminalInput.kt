package dev.varapp.materialterm.core

/** The keys that don't simply stand for a character. */
enum class TerminalKey {
    Enter, Tab, Backspace, Escape,
    Up, Down, Right, Left, Home, End, Insert, Delete, PageUp, PageDown,
    F1, F2, F3, F4, F5, F6, F7, F8, F9, F10, F11, F12,
}

data class KeyModifiers(val shift: Boolean = false, val alt: Boolean = false, val ctrl: Boolean = false) {
    /** The way xterm counts them. */
    internal val code: Int get() = (if (shift) 1 else 0) + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)

    companion object {
        val None = KeyModifiers()
    }
}

enum class MouseButton(internal val code: Int) {
    Left(0), Middle(1), Right(2), None(3),
    WheelUp(64), WheelDown(65), WheelLeft(66), WheelRight(67),
    Back(128), Forward(129),
}

enum class MouseAction { Press, Release, Move }

/** An event of the mouse. [column] and [row] count from 0, and so do the pixels [x] and [y] of the terminal. */
data class TerminalMouseEvent(
    val action: MouseAction,
    val button: MouseButton,
    val column: Int,
    val row: Int,
    val modifiers: KeyModifiers = KeyModifiers.None,
    val x: Int = 0,
    val y: Int = 0,
)

internal enum class MouseTracking { Off, Clicks, Drags, Moves }

/** How to write the events. The old way can't count further than 223, and [SgrPixels] has pixels instead of cells. */
internal enum class MouseEncoding { Old, Sgr, SgrPixels }

internal object InputEncoder {
    private const val ESC = "\u001B"

    fun key(key: TerminalKey, modifiers: KeyModifiers, applicationCursor: Boolean, newLineMode: Boolean): String {
        val alt = if (modifiers.alt) ESC else ""
        return when (key) {
            TerminalKey.Enter -> alt + if (newLineMode) "\r\n" else "\r"
            TerminalKey.Tab -> if (modifiers.shift) "$ESC[Z" else "$alt\t"
            TerminalKey.Backspace -> alt + if (modifiers.ctrl) "\b" else "\u007F"
            TerminalKey.Escape -> alt + ESC
            TerminalKey.Up -> cursorKey('A', modifiers, applicationCursor)
            TerminalKey.Down -> cursorKey('B', modifiers, applicationCursor)
            TerminalKey.Right -> cursorKey('C', modifiers, applicationCursor)
            TerminalKey.Left -> cursorKey('D', modifiers, applicationCursor)
            TerminalKey.Home -> cursorKey('H', modifiers, applicationCursor)
            TerminalKey.End -> cursorKey('F', modifiers, applicationCursor)
            TerminalKey.F1 -> cursorKey('P', modifiers, true)
            TerminalKey.F2 -> cursorKey('Q', modifiers, true)
            TerminalKey.F3 -> cursorKey('R', modifiers, true)
            TerminalKey.F4 -> cursorKey('S', modifiers, true)
            TerminalKey.Insert -> numberedKey(2, modifiers)
            TerminalKey.Delete -> numberedKey(3, modifiers)
            TerminalKey.PageUp -> numberedKey(5, modifiers)
            TerminalKey.PageDown -> numberedKey(6, modifiers)
            TerminalKey.F5 -> numberedKey(15, modifiers)
            TerminalKey.F6 -> numberedKey(17, modifiers)
            TerminalKey.F7 -> numberedKey(18, modifiers)
            TerminalKey.F8 -> numberedKey(19, modifiers)
            TerminalKey.F9 -> numberedKey(20, modifiers)
            TerminalKey.F10 -> numberedKey(21, modifiers)
            TerminalKey.F11 -> numberedKey(23, modifiers)
            TerminalKey.F12 -> numberedKey(24, modifiers)
        }
    }

    private fun cursorKey(final: Char, modifiers: KeyModifiers, application: Boolean): String = when {
        modifiers.code != 0 -> "$ESC[1;${modifiers.code + 1}$final"
        application -> "${ESC}O$final"
        else -> "$ESC[$final"
    }

    private fun numberedKey(number: Int, modifiers: KeyModifiers): String =
        if (modifiers.code != 0) "$ESC[$number;${modifiers.code + 1}~" else "$ESC[$number~"

    /** A character that was typed while Ctrl or Alt was held. */
    fun character(character: Char, modifiers: KeyModifiers): String {
        val typed = if (modifiers.ctrl) control(character) else character
        return if (modifiers.alt) "$ESC$typed" else typed.toString()
    }

    private fun control(character: Char): Char = when (character) {
        in 'a'..'z' -> character - 0x60
        in '@'..'_' -> character - 0x40
        ' ' -> '\u0000'
        '/' -> '\u001F'
        '?' -> '\u007F'
        else -> character
    }

    fun paste(text: String, bracketed: Boolean): String {
        val lines = text.replace("\r\n", "\r").replace('\n', '\r')
        if (!bracketed) return lines
        // Without its escape characters the text can't end the brackets early and go on as if it was typed.
        return "$ESC[200~${lines.replace(ESC, "")}$ESC[201~"
    }

    /** Null if the program didn't ask for this event. */
    fun mouse(event: TerminalMouseEvent, tracking: MouseTracking, encoding: MouseEncoding): ByteArray? {
        val isWanted = when {
            tracking == MouseTracking.Off -> false
            event.action != MouseAction.Move -> true
            event.button == MouseButton.None -> tracking == MouseTracking.Moves
            else -> tracking >= MouseTracking.Drags
        }
        if (!isWanted) return null
        val flags = (event.modifiers.code shl 2) + if (event.action == MouseAction.Move) 32 else 0
        if (encoding != MouseEncoding.Old) {
            val final = if (event.action == MouseAction.Release) 'm' else 'M'
            val (x, y) = if (encoding == MouseEncoding.SgrPixels) event.x to event.y else event.column to event.row
            return "$ESC[<${event.button.code + flags};${x + 1};${y + 1}$final".encodeToByteArray()
        }
        // The old encoding has one byte for each number, and doesn't tell which button was released.
        if (event.column > 222 || event.row > 222) return null
        val button = if (event.action == MouseAction.Release) MouseButton.None.code else event.button.code
        return "$ESC[M".encodeToByteArray() +
            byteArrayOf((32 + button + flags).toByte(), (33 + event.column).toByte(), (33 + event.row).toByte())
    }
}

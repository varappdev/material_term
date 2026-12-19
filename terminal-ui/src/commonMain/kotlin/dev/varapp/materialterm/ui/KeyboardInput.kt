package dev.varapp.materialterm.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import dev.varapp.materialterm.core.KeyModifiers
import dev.varapp.materialterm.core.TerminalKey
import dev.varapp.materialterm.core.TerminalSession

internal val TERMINAL_KEYS = mapOf(
    Key.Enter to TerminalKey.Enter,
    Key.NumPadEnter to TerminalKey.Enter,
    Key.Tab to TerminalKey.Tab,
    Key.Backspace to TerminalKey.Backspace,
    Key.Escape to TerminalKey.Escape,
    Key.DirectionUp to TerminalKey.Up,
    Key.DirectionDown to TerminalKey.Down,
    Key.DirectionRight to TerminalKey.Right,
    Key.DirectionLeft to TerminalKey.Left,
    Key.MoveHome to TerminalKey.Home,
    Key.MoveEnd to TerminalKey.End,
    Key.Insert to TerminalKey.Insert,
    Key.Delete to TerminalKey.Delete,
    Key.PageUp to TerminalKey.PageUp,
    Key.PageDown to TerminalKey.PageDown,
    Key.F1 to TerminalKey.F1,
    Key.F2 to TerminalKey.F2,
    Key.F3 to TerminalKey.F3,
    Key.F4 to TerminalKey.F4,
    Key.F5 to TerminalKey.F5,
    Key.F6 to TerminalKey.F6,
    Key.F7 to TerminalKey.F7,
    Key.F8 to TerminalKey.F8,
    Key.F9 to TerminalKey.F9,
    Key.F10 to TerminalKey.F10,
    Key.F11 to TerminalKey.F11,
    Key.F12 to TerminalKey.F12,
)

/** The keys that mean something together with Ctrl. The events don't carry the character then. */
private val CONTROL_CHARACTERS = listOf(
    Key.A, Key.B, Key.C, Key.D, Key.E, Key.F, Key.G, Key.H, Key.I, Key.J, Key.K, Key.L, Key.M,
    Key.N, Key.O, Key.P, Key.Q, Key.R, Key.S, Key.T, Key.U, Key.V, Key.W, Key.X, Key.Y, Key.Z,
).zip('a'..'z').toMap() + mapOf(
    Key.Spacebar to ' ',
    Key.LeftBracket to '[',
    Key.Backslash to '\\',
    Key.RightBracket to ']',
    Key.Slash to '/',
    Key.Minus to '_',
    Key.Two to '@',
)

/** What the terminal does with keys itself, instead of passing them on. */
internal interface TerminalActions {
    /** Sends the text that the input method has delivered, because it was typed before this key. */
    fun flushText()
    fun copy()
    fun paste()
    fun scrollPage(direction: Int)
}

/** Returns false for keys that type a character. Those take the way through the input method. */
internal fun TerminalSession.handleKey(event: KeyEvent, actions: TerminalActions): Boolean {
    val modifiers = KeyModifiers(event.isShiftPressed, event.isAltPressed, event.isCtrlPressed)
    val isAltGr = modifiers.ctrl && modifiers.alt
    // On desktop the character follows in an event of its own. Drop it if the key has been used already.
    if (event.type == KeyEventType.Unknown) return (modifiers.ctrl || modifiers.alt || event.isMetaPressed) && !isAltGr
    if (event.type != KeyEventType.KeyDown) return false

    val isShortcut = (modifiers.ctrl && modifiers.shift && !modifiers.alt) || event.isMetaPressed
    when {
        isShortcut && event.key == Key.C -> actions.copy()
        isShortcut && event.key == Key.V -> actions.paste()
        modifiers.shift && event.key == Key.Insert -> actions.paste()
        modifiers.shift && event.key == Key.PageUp -> actions.scrollPage(-1)
        modifiers.shift && event.key == Key.PageDown -> actions.scrollPage(1)
        // Leave these to the window.
        event.isMetaPressed -> return false
        else -> {
            val key = TERMINAL_KEYS[event.key]
            val character = when {
                isAltGr -> null
                modifiers.ctrl -> CONTROL_CHARACTERS[event.key]
                modifiers.alt -> event.utf16CodePoint.takeIf { it in 0x20..0xFFFD && it != 0x7F }?.toChar()
                else -> null
            }
            if (key == null && character == null) return false
            actions.flushText()
            if (key != null) press(key, modifiers) else if (character != null) type(character, modifiers)
        }
    }
    return true
}

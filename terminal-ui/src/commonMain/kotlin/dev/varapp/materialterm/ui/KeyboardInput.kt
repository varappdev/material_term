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
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.isCapsLockOn
import androidx.compose.ui.input.pointer.isNumLockOn
import dev.varapp.materialterm.core.KeyAction
import dev.varapp.materialterm.core.KeyModifiers
import dev.varapp.materialterm.core.TerminalKey
import dev.varapp.materialterm.core.TerminalKeyEvent
import dev.varapp.materialterm.core.TerminalSession

internal val TERMINAL_KEYS = mapOf(
    Key.Enter to TerminalKey.Enter,
    Key.NumPadEnter to TerminalKey.KeypadEnter,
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
    Key.NumPad0 to TerminalKey.Keypad0,
    Key.NumPad1 to TerminalKey.Keypad1,
    Key.NumPad2 to TerminalKey.Keypad2,
    Key.NumPad3 to TerminalKey.Keypad3,
    Key.NumPad4 to TerminalKey.Keypad4,
    Key.NumPad5 to TerminalKey.Keypad5,
    Key.NumPad6 to TerminalKey.Keypad6,
    Key.NumPad7 to TerminalKey.Keypad7,
    Key.NumPad8 to TerminalKey.Keypad8,
    Key.NumPad9 to TerminalKey.Keypad9,
    Key.NumPadDot to TerminalKey.KeypadDecimal,
    Key.NumPadDivide to TerminalKey.KeypadDivide,
    Key.NumPadMultiply to TerminalKey.KeypadMultiply,
    Key.NumPadSubtract to TerminalKey.KeypadSubtract,
    Key.NumPadAdd to TerminalKey.KeypadAdd,
    Key.Menu to TerminalKey.Menu,
    Key.PrintScreen to TerminalKey.PrintScreen,
    Key.Break to TerminalKey.Pause,
    Key.CapsLock to TerminalKey.CapsLock,
    Key.ScrollLock to TerminalKey.ScrollLock,
    Key.NumLock to TerminalKey.NumLock,
    Key.ShiftLeft to TerminalKey.ShiftLeft,
    Key.ShiftRight to TerminalKey.ShiftRight,
    Key.CtrlLeft to TerminalKey.CtrlLeft,
    Key.CtrlRight to TerminalKey.CtrlRight,
    Key.AltLeft to TerminalKey.AltLeft,
    Key.AltRight to TerminalKey.AltRight,
    Key.MetaLeft to TerminalKey.MetaLeft,
    Key.MetaRight to TerminalKey.MetaRight,
)

/** What keys type on an American keyboard. The events often don't carry the character while Ctrl is held. */
private val BASE_CHARACTERS = listOf(
    Key.A, Key.B, Key.C, Key.D, Key.E, Key.F, Key.G, Key.H, Key.I, Key.J, Key.K, Key.L, Key.M,
    Key.N, Key.O, Key.P, Key.Q, Key.R, Key.S, Key.T, Key.U, Key.V, Key.W, Key.X, Key.Y, Key.Z,
).zip('a'..'z').toMap() + listOf(
    Key.Zero, Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine,
).zip('0'..'9') + mapOf(
    Key.Spacebar to ' ',
    Key.Minus to '-',
    Key.Equals to '=',
    Key.LeftBracket to '[',
    Key.RightBracket to ']',
    Key.Backslash to '\\',
    Key.Semicolon to ';',
    Key.Apostrophe to '\'',
    Key.Grave to '`',
    Key.Comma to ',',
    Key.Period to '.',
    Key.Slash to '/',
)

/** What the terminal does with keys itself, instead of passing them on. */
internal interface TerminalActions {
    /** Sends the text that the input method has delivered, because it was typed before this key. */
    fun flushText()
    fun clearSelection()
    fun copy()
    fun paste()
    fun scrollPage(direction: Int)
}

/** Follows the keys that are held, because the events of Compose don't tell whether a key repeats. */
internal class KeyboardHandler(private val session: TerminalSession) {
    /** With the event that told the program about it. */
    private val pressed = mutableMapOf<Key, TerminalKeyEvent>()

    /** The key that is about to deliver text through the input method. */
    private var typing: Pair<Key, TerminalKeyEvent>? = null

    /** Returns false for keys that type a character. Those take the way through the input method. */
    fun handle(
        event: KeyEvent,
        locks: PointerKeyboardModifiers,
        actions: TerminalActions,
        /** Those that are held somewhere else, such as on the screen. */
        held: KeyModifiers = KeyModifiers.None,
    ): Boolean {
        val modifiers = KeyModifiers(
            event.isShiftPressed || held.shift, event.isAltPressed || held.alt,
            event.isCtrlPressed || held.ctrl, event.isMetaPressed || held.meta,
            locks.isCapsLockOn, locks.isNumLockOn,
        )
        return when (event.type) {
            KeyEventType.KeyDown -> press(event, modifiers, actions)
            KeyEventType.KeyUp -> {
                actions.flushText()
                typing = null
                pressed.remove(event.key)?.let { release(it, modifiers) }
                false
            }
            // On desktop the character follows in an event of its own. Drop it if the key has been used already.
            else -> (modifiers.ctrl || modifiers.alt || modifiers.meta) && typing == null
        }
    }

    private fun press(event: KeyEvent, modifiers: KeyModifiers, actions: TerminalActions): Boolean {
        actions.flushText()
        typing = null
        val isShortcut = (modifiers.ctrl && modifiers.shift && !modifiers.alt) || modifiers.meta
        when {
            isShortcut && event.key == Key.C -> actions.copy()
            isShortcut && event.key == Key.V -> actions.paste()
            modifiers.shift && event.key == Key.Insert -> actions.paste()
            modifiers.shift && event.key == Key.PageUp -> actions.scrollPage(-1)
            modifiers.shift && event.key == Key.PageDown -> actions.scrollPage(1)
            else -> return pressForProgram(event, modifiers, actions)
        }
        return true
    }

    private fun pressForProgram(event: KeyEvent, modifiers: KeyModifiers, actions: TerminalActions): Boolean {
        val key = TERMINAL_KEYS[event.key]
        val base = BASE_CHARACTERS[event.key]?.code ?: 0
        val typed = event.utf16CodePoint.takeIf { isPrintable(it) } ?: 0
        // Windows has Ctrl and Alt for AltGr, which types something else than the key alone.
        val isAltGr = modifiers.ctrl && modifiers.alt && typed != 0 && lowercase(typed) != base
        val typesText = (key == null || key.isCharacter) &&
            (isAltGr || !modifiers.ctrl && !modifiers.alt && !modifiers.meta)
        val codePoint = when {
            key != null && !key.isCharacter -> 0
            typed == 0 -> base
            lowercase(typed) != typed -> lowercase(typed)
            // Typed with Shift or AltGr. The events don't tell about the latter on Linux.
            base != 0 && !typed.toChar().isLetter() && (modifiers.shift || base.toChar().isLetter()) -> base
            else -> typed
        }
        val pressedEvent = TerminalKeyEvent(
            key = key,
            codePoint = codePoint,
            shiftedCodePoint = if (modifiers.shift && typed != codePoint) typed else 0,
            baseCodePoint = base,
            modifiers = if (isAltGr) modifiers.copy(ctrl = false, alt = false) else modifiers.with(key),
            action = if (event.key in pressed) KeyAction.Repeat else KeyAction.Press,
        )
        if (typesText) {
            typing = event.key to pressedEvent
            return false
        }
        // Leave what the program can't get to the window.
        if (!session.frames.value.isKeyboardEnhanced && (modifiers.meta || !pressedEvent.hasClassicForm)) return false
        if (key == null && codePoint == 0) return false
        if (key?.isModifier != true) actions.clearSelection()
        send(event.key, pressedEvent)
        return key?.isModifier != true
    }

    /** Sends what the input method has made of the last key, or of something else. */
    fun type(text: String) {
        val [key, event] = typing ?: return session.type(text)
        typing = null
        if (text.any { it.isISOControl() }) session.type(text) else send(key, event.copy(text = text))
    }

    /** The input method has begun to collect keys, so its text won't belong to a single one. */
    fun compositionStarted() {
        typing = null
    }

    /** Nobody tells when keys are released while something else has the focus. */
    fun releaseAll() {
        typing = null
        pressed.values.forEach { release(it, KeyModifiers.None) }
        pressed.clear()
    }

    private fun send(key: Key, event: TerminalKeyEvent) {
        if (key != Key.Unknown) pressed[key] = event
        session.key(event)
    }

    private fun release(event: TerminalKeyEvent, modifiers: KeyModifiers) =
        session.key(event.copy(modifiers = modifiers, action = KeyAction.Release, text = ""))
}

/** A modifier counts for its own event, which not every platform says. */
private fun KeyModifiers.with(key: TerminalKey?): KeyModifiers = when (key) {
    TerminalKey.ShiftLeft, TerminalKey.ShiftRight -> copy(shift = true)
    TerminalKey.CtrlLeft, TerminalKey.CtrlRight -> copy(ctrl = true)
    TerminalKey.AltLeft, TerminalKey.AltRight -> copy(alt = true)
    TerminalKey.MetaLeft, TerminalKey.MetaRight -> copy(meta = true)
    else -> this
}

/** Not for control characters, the private numbers of some platforms, and the accents that dead keys stand for. */
private fun isPrintable(codePoint: Int) =
    codePoint in 0x20..0x7E || codePoint in 0xA0..0x2FF || codePoint in 0x370..0xD7FF || codePoint in 0xF900..0xFFFD

private fun lowercase(codePoint: Int) = codePoint.toChar().lowercaseChar().code

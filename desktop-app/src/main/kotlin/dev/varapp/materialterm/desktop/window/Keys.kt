@file:OptIn(InternalComposeUiApi::class)

package dev.varapp.materialterm.desktop.window

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import org.lwjgl.sdl.SDLKeyboard.SDL_GetKeyFromScancode
import org.lwjgl.sdl.SDLKeycode.*
import org.lwjgl.sdl.SDL_KeyboardEvent

internal fun SDL_KeyboardEvent.toComposeEvent(): KeyEvent {
    val modifiers = mod().toInt()
    return KeyEvent(
        key = key(key(), isNumLockOn = modifiers has SDL_KMOD_NUM),
        type = if (down()) KeyEventType.KeyDown else KeyEventType.KeyUp,
        codePoint = character(),
        isCtrlPressed = modifiers has SDL_KMOD_CTRL,
        isMetaPressed = modifiers has SDL_KMOD_GUI,
        isAltPressed = modifiers has SDL_KMOD_ALT,
        isShiftPressed = modifiers has SDL_KMOD_SHIFT,
    )
}

/** What the key types with Shift and such. Keys that don't type a character have big numbers. */
private fun SDL_KeyboardEvent.character(): Int =
    SDL_GetKeyFromScancode(scancode(), mod(), false).takeIf { it in 0x20..Character.MAX_CODE_POINT } ?: 0

internal fun pointerModifiers(modifiers: Int) = PointerKeyboardModifiers(
    isCtrlPressed = modifiers has SDL_KMOD_CTRL,
    isMetaPressed = modifiers has SDL_KMOD_GUI,
    isAltPressed = modifiers has SDL_KMOD_ALT,
    isShiftPressed = modifiers has SDL_KMOD_SHIFT,
    isAltGraphPressed = modifiers has SDL_KMOD_MODE,
    isCapsLockOn = modifiers has SDL_KMOD_CAPS,
    isScrollLockOn = modifiers has SDL_KMOD_SCROLL,
    isNumLockOn = modifiers has SDL_KMOD_NUM,
)

private infix fun Int.has(mask: Int) = this and mask != 0

private fun key(code: Int, isNumLockOn: Boolean): Key =
    (if (isNumLockOn) null else NUMBER_PAD_WITHOUT_NUM_LOCK[code]) ?: KEYS[code] ?: otherKey(code)

/** Compose has no name for the key, such as one for ö, but it still has to differ from other keys. */
private fun otherKey(code: Int): Key = if (code == SDLK_UNKNOWN) Key.Unknown else Key(OTHER_KEYS or code.toLong())

private const val OTHER_KEYS = 1L shl 62

private val NUMBER_PAD_WITHOUT_NUM_LOCK = mapOf(
    SDLK_KP_0 to Key.Insert,
    SDLK_KP_1 to Key.MoveEnd,
    SDLK_KP_2 to Key.DirectionDown,
    SDLK_KP_3 to Key.PageDown,
    SDLK_KP_4 to Key.DirectionLeft,
    SDLK_KP_6 to Key.DirectionRight,
    SDLK_KP_7 to Key.MoveHome,
    SDLK_KP_8 to Key.DirectionUp,
    SDLK_KP_9 to Key.PageUp,
    SDLK_KP_PERIOD to Key.Delete,
)

private val KEYS = mapOf(
    SDLK_A to Key.A, SDLK_B to Key.B, SDLK_C to Key.C, SDLK_D to Key.D, SDLK_E to Key.E, SDLK_F to Key.F,
    SDLK_G to Key.G, SDLK_H to Key.H, SDLK_I to Key.I, SDLK_J to Key.J, SDLK_K to Key.K, SDLK_L to Key.L,
    SDLK_M to Key.M, SDLK_N to Key.N, SDLK_O to Key.O, SDLK_P to Key.P, SDLK_Q to Key.Q, SDLK_R to Key.R,
    SDLK_S to Key.S, SDLK_T to Key.T, SDLK_U to Key.U, SDLK_V to Key.V, SDLK_W to Key.W, SDLK_X to Key.X,
    SDLK_Y to Key.Y, SDLK_Z to Key.Z,
    SDLK_0 to Key.Zero, SDLK_1 to Key.One, SDLK_2 to Key.Two, SDLK_3 to Key.Three, SDLK_4 to Key.Four,
    SDLK_5 to Key.Five, SDLK_6 to Key.Six, SDLK_7 to Key.Seven, SDLK_8 to Key.Eight, SDLK_9 to Key.Nine,
    SDLK_SPACE to Key.Spacebar,
    SDLK_MINUS to Key.Minus,
    SDLK_EQUALS to Key.Equals,
    SDLK_LEFTBRACKET to Key.LeftBracket,
    SDLK_RIGHTBRACKET to Key.RightBracket,
    SDLK_BACKSLASH to Key.Backslash,
    SDLK_SEMICOLON to Key.Semicolon,
    SDLK_APOSTROPHE to Key.Apostrophe,
    SDLK_GRAVE to Key.Grave,
    SDLK_COMMA to Key.Comma,
    SDLK_PERIOD to Key.Period,
    SDLK_SLASH to Key.Slash,

    SDLK_RETURN to Key.Enter,
    SDLK_TAB to Key.Tab,
    // Some layouts have a key of its own for Shift+Tab.
    SDLK_LEFT_TAB to Key.Tab,
    SDLK_BACKSPACE to Key.Backspace,
    SDLK_ESCAPE to Key.Escape,
    SDLK_UP to Key.DirectionUp,
    SDLK_DOWN to Key.DirectionDown,
    SDLK_LEFT to Key.DirectionLeft,
    SDLK_RIGHT to Key.DirectionRight,
    SDLK_HOME to Key.MoveHome,
    SDLK_END to Key.MoveEnd,
    SDLK_INSERT to Key.Insert,
    SDLK_DELETE to Key.Delete,
    SDLK_PAGEUP to Key.PageUp,
    SDLK_PAGEDOWN to Key.PageDown,
    SDLK_F1 to Key.F1, SDLK_F2 to Key.F2, SDLK_F3 to Key.F3, SDLK_F4 to Key.F4, SDLK_F5 to Key.F5,
    SDLK_F6 to Key.F6, SDLK_F7 to Key.F7, SDLK_F8 to Key.F8, SDLK_F9 to Key.F9, SDLK_F10 to Key.F10,
    SDLK_F11 to Key.F11, SDLK_F12 to Key.F12,

    SDLK_KP_0 to Key.NumPad0, SDLK_KP_1 to Key.NumPad1, SDLK_KP_2 to Key.NumPad2, SDLK_KP_3 to Key.NumPad3,
    SDLK_KP_4 to Key.NumPad4, SDLK_KP_5 to Key.NumPad5, SDLK_KP_6 to Key.NumPad6, SDLK_KP_7 to Key.NumPad7,
    SDLK_KP_8 to Key.NumPad8, SDLK_KP_9 to Key.NumPad9,
    SDLK_KP_PERIOD to Key.NumPadDot,
    SDLK_KP_PLUS to Key.NumPadAdd,
    SDLK_KP_MINUS to Key.NumPadSubtract,
    SDLK_KP_MULTIPLY to Key.NumPadMultiply,
    SDLK_KP_DIVIDE to Key.NumPadDivide,
    SDLK_KP_ENTER to Key.NumPadEnter,

    SDLK_APPLICATION to Key.Menu,
    SDLK_PRINTSCREEN to Key.PrintScreen,
    SDLK_PAUSE to Key.Break,
    SDLK_CAPSLOCK to Key.CapsLock,
    SDLK_SCROLLLOCK to Key.ScrollLock,
    SDLK_NUMLOCKCLEAR to Key.NumLock,
    SDLK_LSHIFT to Key.ShiftLeft, SDLK_RSHIFT to Key.ShiftRight,
    SDLK_LCTRL to Key.CtrlLeft, SDLK_RCTRL to Key.CtrlRight,
    SDLK_LALT to Key.AltLeft, SDLK_RALT to Key.AltRight,
    SDLK_LGUI to Key.MetaLeft, SDLK_RGUI to Key.MetaRight,
)

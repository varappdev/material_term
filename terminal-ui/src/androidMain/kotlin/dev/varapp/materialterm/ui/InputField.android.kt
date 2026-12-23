package dev.varapp.materialterm.ui

import android.os.Build
import android.text.InputType
import android.view.KeyCharacterMap
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputModifierNode
import androidx.compose.ui.platform.establishTextInputSession
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import dev.varapp.materialterm.core.KeyModifiers
import dev.varapp.materialterm.core.TerminalKey
import dev.varapp.materialterm.core.TerminalSelection
import dev.varapp.materialterm.core.TerminalSession
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Talks to the input method itself. A text field that is always empty has nothing to delete, so Backspace would
 * get lost with the keyboards that ask for that instead of sending the key.
 */
@Composable
internal actual fun InputField(
    session: TerminalSession,
    isFocused: Boolean,
    selection: () -> TerminalSelection?,
    clearSelection: () -> Unit,
    interceptor: TerminalInputInterceptor?,
    style: TextStyle,
    modifier: Modifier,
) {
    val scope = rememberCoroutineScope()
    val windowInfo = LocalWindowInfo.current
    val currentInterceptor by rememberUpdatedState(interceptor)

    @Suppress("DEPRECATION") // Its successor has no common way to read or write text.
    val clipboard = LocalClipboardManager.current

    val input = remember(session, clipboard) {
        val actions = object : TerminalActions {
            // Everything goes on to the terminal at once.
            override fun flushText() {}
            override fun clearSelection() = clearSelection.invoke()

            override fun copy() {
                val selected = selection() ?: return
                scope.launch { clipboard.setText(AnnotatedString(session.text(selected))) }
            }

            override fun paste() {
                clearSelection()
                clipboard.getText()?.let { session.paste(it.text) }
            }

            override fun scrollPage(direction: Int) =
                session.scrollHistory(direction * (session.frames.value.size.rows - 1).coerceAtLeast(1))
        }
        AndroidInput(session, actions) { currentInterceptor }
    }
    LaunchedEffect(input, isFocused) { if (!isFocused) input.releaseAll() }

    Box(
        modifier
            .onPreviewKeyEvent { input.key(it, windowInfo.keyboardModifiers) }
            .then(InputMethodElement(input, interceptor?.isCharacterBased == true))
            .focusable()
            .size(1.dp),
    )
}

/** Canvas.drawVertices does nothing before that when the hardware draws. */
internal actual val drawsVertices: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

private class AndroidInput(
    private val session: TerminalSession,
    private val actions: TerminalActions,
    private val interceptor: () -> TerminalInputInterceptor?,
) {
    private val keyboard = KeyboardHandler(session)

    /** The accent that waits for its letter, or 0. */
    private var accent = 0

    fun key(event: KeyEvent, locks: PointerKeyboardModifiers): Boolean {
        if (interceptor()?.onKey(event) == true) return true
        val native = event.nativeKeyEvent
        @Suppress("DEPRECATION") // Some keyboards still send text like this.
        if (native.action == android.view.KeyEvent.ACTION_MULTIPLE && native.keyCode == android.view.KeyEvent.KEYCODE_UNKNOWN) {
            native.characters?.let(::text)
            return true
        }
        val key = TERMINAL_KEYS[event.key]
        val character = native.unicodeChar
        val isDown = event.type == KeyEventType.KeyDown
        // Not those of the system, such as Back or the volume, nor modifiers.
        val isForTerminal = character != 0 || key != null && !key.isModifier
        val held = if (isDown && isForTerminal) interceptor()?.takeModifiers() ?: KeyModifiers.None else KeyModifiers.None
        if (keyboard.handle(event, locks, actions, held)) return true
        if (!isDown || character == 0) return false
        if (character and KeyCharacterMap.COMBINING_ACCENT != 0) {
            accent = character and KeyCharacterMap.COMBINING_ACCENT_MASK
            return true
        }
        val combined = if (accent != 0) KeyCharacterMap.getDeadChar(accent, character) else 0
        accent = 0
        actions.clearSelection()
        val typed = String(Character.toChars(if (combined != 0) combined else character))
        keyboard.type(if (held.shift) typed.uppercase() else typed)
        return true
    }

    fun text(text: String) {
        if (text.isEmpty()) return
        val held = interceptor()?.takeModifiers() ?: KeyModifiers.None
        if (interceptor()?.onText(text, held) == true) return
        actions.clearSelection()
        // Some keyboards have Enter as text.
        val typed = text.replace('\n', '\r').let { if (held.shift) it.uppercase() else it }
        if (typed.length == 1 && (held.ctrl || held.alt)) session.type(typed[0], held) else session.type(typed)
    }

    fun delete(before: Int, after: Int) {
        val held = interceptor()?.takeModifiers() ?: KeyModifiers.None
        actions.clearSelection()
        // Keyboards may ask for far more than there could be, to clear a field.
        repeat(before.coerceAtMost(MAX_DELETED)) { session.press(TerminalKey.Backspace, held) }
        repeat(after.coerceAtMost(MAX_DELETED)) { session.press(TerminalKey.Delete, held) }
    }

    fun releaseAll() {
        accent = 0
        keyboard.releaseAll()
    }

    private companion object {
        const val MAX_DELETED = 256
    }
}

private data class InputMethodElement(val input: AndroidInput, val isCharacterBased: Boolean) :
    ModifierNodeElement<InputMethodNode>() {
    override fun create() = InputMethodNode(input, isCharacterBased)
    override fun update(node: InputMethodNode) = node.update(input, isCharacterBased)
}

private class InputMethodNode(private var input: AndroidInput, private var isCharacterBased: Boolean) :
    Modifier.Node(), FocusEventModifierNode, PlatformTextInputModifierNode {
    private var isFocused = false
    private var job: Job? = null

    override fun onFocusEvent(focusState: FocusState) {
        if (focusState.isFocused == isFocused) return
        isFocused = focusState.isFocused
        restart()
    }

    fun update(input: AndroidInput, isCharacterBased: Boolean) {
        this.input = input
        this.isCharacterBased = isCharacterBased
        restart()
    }

    override fun onDetach() {
        isFocused = false
        job = null
    }

    private fun restart() {
        job?.cancel()
        job = null
        if (!isFocused) return
        job = coroutineScope.launch {
            establishTextInputSession {
                startInputMethod(
                    PlatformTextInputMethodRequest { info ->
                        info.inputType = if (isCharacterBased) {
                            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
                                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        } else {
                            InputType.TYPE_NULL
                        }
                        info.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN
                        TerminalInputConnection(view, input)
                    },
                )
            }
        }
    }
}

/** Keeps what the input method composes, and passes it on when that is done. */
private class TerminalInputConnection(view: View, private val input: AndroidInput) : BaseInputConnection(view, true) {
    override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
        super.commitText(text, newCursorPosition)
        send()
        return true
    }

    override fun finishComposingText(): Boolean {
        super.finishComposingText()
        send()
        return true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        input.delete(beforeLength, afterLength)
        return true
    }

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
        deleteSurroundingText(beforeLength, afterLength)

    private fun send() {
        val content = editable ?: return
        val text = content.toString()
        content.clear()
        input.text(text)
    }
}

@file:OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)

package dev.varapp.materialterm.desktop.window

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInput
import kotlinx.coroutines.awaitCancellation
import org.lwjgl.sdl.SDLKeyboard.*
import org.lwjgl.sdl.SDLMouse.*
import org.lwjgl.sdl.SDLProperties.*
import org.lwjgl.sdl.SDL_Rect
import org.lwjgl.system.MemoryStack.stackPush
import kotlin.math.ceil

/** Connects Compose with the window. */
internal class WindowContext(private val surface: Surface) : PlatformContext.Empty() {
    override val windowInfo = WindowState()
    override val clipboard: Clipboard get() = SdlClipboard
    val textInput = TextInput(surface.window)

    val back = BackInput().also { architectureComponentsOwner.navigationEventDispatcherOwner.navigationEventDispatcher.addInput(it) }

    private val cursors = HashMap<Int, Long>()

    init {
        updateSize()
    }

    fun updateSize() {
        val size = surface.size
        val density = surface.density
        windowInfo.containerSize = size
        windowInfo.containerDpSize = DpSize((size.width / density).dp, (size.height / density).dp)
    }

    override fun setPointerIcon(pointerIcon: PointerIcon) {
        val shape = when (pointerIcon) {
            PointerIcon.Text -> SDL_SYSTEM_CURSOR_TEXT
            PointerIcon.Hand -> SDL_SYSTEM_CURSOR_POINTER
            PointerIcon.Crosshair -> SDL_SYSTEM_CURSOR_CROSSHAIR
            else -> SDL_SYSTEM_CURSOR_DEFAULT
        }
        SDL_SetCursor(cursors.getOrPut(shape) { SDL_CreateSystemCursor(shape) })
    }

    override suspend fun startInputMethod(request: PlatformTextInputMethodRequest): Nothing = textInput.run(request)
}

/** Closes the menu or dialog that is open, if there is one. */
internal class BackInput : NavigationEventInput() {
    fun go() = dispatchOnBackCompleted()
}

internal class WindowState : WindowInfo {
    override var isWindowFocused by mutableStateOf(false)
    override var keyboardModifiers by mutableStateOf(PointerKeyboardModifiers())
    override var containerSize by mutableStateOf(IntSize.Zero)
    override var containerDpSize by mutableStateOf(DpSize.Zero)
}

/** Passes text from the keyboard and the input method to the text field that has the focus. */
internal class TextInput(private val window: Long) {
    private var request: PlatformTextInputMethodRequest? = null
    private var area: List<Int>? = null

    /** Whether there is text that isn't final yet, such as Latin letters that will become Chinese ones. */
    var isComposing = false
        private set

    suspend fun run(request: PlatformTextInputMethodRequest): Nothing {
        this.request = request
        isComposing = false
        area = null
        val properties = SDL_CreateProperties()
        // Nobody wants a command corrected.
        SDL_SetBooleanProperty(properties, SDL_PROP_TEXTINPUT_AUTOCORRECT_BOOLEAN, false)
        SDL_SetNumberProperty(properties, SDL_PROP_TEXTINPUT_CAPITALIZATION_NUMBER, SDL_CAPITALIZE_NONE.toLong())
        SDL_StartTextInputWithProperties(window, properties)
        SDL_DestroyProperties(properties)
        try {
            awaitCancellation()
        } finally {
            // Not if another text field has taken over already.
            if (this.request === request) {
                this.request = null
                isComposing = false
                SDL_StopTextInput(window)
            }
        }
    }

    /** Returns false if nothing takes text. */
    fun commit(text: String): Boolean {
        val request = request ?: return false
        isComposing = false
        request.editText { commitText(text, 1) }
        return true
    }

    /** Shows [text], which isn't final yet. [cursor] is in code points, or negative. */
    fun compose(text: String, cursor: Int) {
        val request = request ?: return
        if (text.isEmpty() && !isComposing) return
        isComposing = text.isNotEmpty()
        val length = text.codePointCount(0, text.length)
        request.editText {
            // Compose counts from the end of the text if it is positive, and from the start otherwise.
            if (cursor < 0 || cursor >= length) setComposingText(text, 1) else setComposingText(text, text.offsetByCodePoints(0, cursor) - text.length + 1)
        }
    }

    /** Tells the input method where the text goes, so that its window is beside it. */
    fun updateArea(surface: Surface) {
        val rectangle = request?.focusedRectInRoot?.invoke() ?: return
        val scale = surface.pixelsPerUnit
        val area = listOf(
            (rectangle.left / scale).toInt(),
            (rectangle.top / scale).toInt(),
            ceil(rectangle.width / scale).toInt().coerceAtLeast(1),
            ceil(rectangle.height / scale).toInt().coerceAtLeast(1),
        )
        if (area == this.area) return
        this.area = area
        stackPush().use { stack ->
            val (x, y, width, height) = area
            SDL_SetTextInputArea(window, SDL_Rect.malloc(1, stack).x(x).y(y).w(width).h(height), 0)
        }
    }
}

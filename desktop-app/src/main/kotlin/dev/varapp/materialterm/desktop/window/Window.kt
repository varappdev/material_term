@file:OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
@file:Suppress("DEPRECATION") // LocalClipboardManager, which Terminal uses.

package dev.varapp.materialterm.desktop.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.SingleComposeSceneRenderingScope
import androidx.compose.ui.unit.Density
import dev.varapp.materialterm.ui.PrimarySelection
import org.lwjgl.sdl.SDLError.SDL_GetError
import org.lwjgl.sdl.SDLEvents.*
import org.lwjgl.sdl.SDLHints.*
import org.lwjgl.sdl.SDLInit.*
import org.lwjgl.sdl.SDLKeyboard.SDL_GetModState
import org.lwjgl.sdl.SDLKeycode.SDL_KMOD_ALT
import org.lwjgl.sdl.SDLKeycode.SDL_KMOD_CTRL
import org.lwjgl.sdl.SDLKeycode.SDL_KMOD_GUI
import org.lwjgl.sdl.SDLMouse.*
import org.lwjgl.sdl.SDLVideo.*
import org.lwjgl.sdl.SDL_Event
import org.lwjgl.sdl.SDL_HitTest
import org.lwjgl.sdl.SDL_MouseWheelEvent
import org.lwjgl.sdl.SDL_Point

/** What the content of a window can do with it. */
internal interface WindowScope {
    /** Follows the settings of the desktop. */
    val isDark: Boolean
    val primarySelection: PrimarySelection
    var title: String

    /** Whether the content has to draw the title bar. */
    val needsTitleBar: Boolean
    val isMaximised: Boolean
    fun minimise()
    fun toggleMaximised()
    fun close()

    /** Marks the window as wanting the user, in the taskbar for example, unless it has the focus. */
    fun requestAttention()

    /** Since [requestAttention], until the window gets the focus. */
    val wantsAttention: Boolean

    /** Makes this the place to move the window by. The right mouse button opens the menu of the desktop there. */
    fun Modifier.movesWindow(): Modifier
}

/**
 * Shows a window with [content], and returns once it is closed. Call it on the first thread of the program.
 *
 * Compose's own windows go through AWT, which only knows X11 on Linux. This one is made by SDL, which speaks
 * Wayland itself. [id] is what the desktop knows the window by. The size is in dp.
 */
internal fun runWindow(id: String, title: String, width: Int, height: Int, content: @Composable WindowScope.() -> Unit) {
    SDL_SetAppMetadata(title, null, id)
    // SDL itself would rather use X11 if the compositor lacks a protocol that only matters to games.
    if (System.getProperty("os.name") == "Linux") {
        SDL_SetHint(SDL_HINT_VIDEO_DRIVER, "wayland,x11")
        // On X11 too, because Skia crashes with the functions that GLX hands out.
        SDL_SetHint(SDL_HINT_VIDEO_FORCE_EGL, "1")
    }
    SDL_SetHint(SDL_HINT_VIDEO_X11_NET_WM_BYPASS_COMPOSITOR, "0")
    // Shows every frame right away and waits afterwards, instead of keeping it for one refresh.
    SDL_SetHint(SDL_HINT_VIDEO_DOUBLE_BUFFER, "1")
    SDL_SetHint(SDL_HINT_IME_IMPLEMENTED_UI, "composition")
    // The click that gives a window the focus counts too, for a button of the title bar for example.
    SDL_SetHint(SDL_HINT_MOUSE_FOCUS_CLICKTHROUGH, "1")
    // Where the desktop has no title bars, SDL would add some with a library that has GTK in it.
    SDL_SetHint(SDL_HINT_VIDEO_WAYLAND_ALLOW_LIBDECOR, "0")
    SDL_SetHint(SDL_HINT_NO_SIGNAL_HANDLERS, "1")
    checkSdl(SDL_Init(SDL_INIT_VIDEO))
    // Only the windows of Compose do this themselves.
    registerSkikoComposeImplementation()
    try {
        // SDL is made for games, and keeps the screen on by itself.
        SDL_EnableScreenSaver()
        val needsTitleBar = needsOwnTitleBar(SDL_GetCurrentVideoDriver())
        Surface(title, width, height, hasBorder = !needsTitleBar).use { surface ->
            Window(surface, title, needsTitleBar, content).use { it.run() }
        }
    } finally {
        SDL_Quit()
    }
}

internal fun checkSdl(succeeded: Boolean) = check(succeeded) { "SDL: ${SDL_GetError()}" }

private class Window(
    private val surface: Surface,
    title: String,
    override val needsTitleBar: Boolean,
    content: @Composable WindowScope.() -> Unit,
) : WindowScope, AutoCloseable {
    private val dispatcher = EventLoopDispatcher()
    private val context = WindowContext(surface)
    private val input = context.textInput

    @Volatile
    private var needsFrame = true
    private var isOccluded = false
    private var isClosed = false
    private var lastFrame = 0L

    private var pointer = Offset.Zero
    private var pressedButtons = 0

    override var isDark by mutableStateOf(isDesktopDark())
        private set
    override val primarySelection get() = SdlPrimarySelection

    private val titleState = mutableStateOf(title)
    override var title: String
        get() = titleState.value
        set(value) {
            titleState.value = value
            SDL_SetWindowTitle(surface.window, value)
        }
    override var isMaximised by mutableStateOf(false)
        private set
    override var wantsAttention by mutableStateOf(false)
        private set
    private var moveArea = Rect.Zero
    private val hitTest = if (needsTitleBar) SDL_HitTest.create { _, point, _ -> hitTest(point) } else null

    private val recomposer = FrameRecomposer(dispatcher, ::requestFrame)
    private val rendering = SingleComposeSceneRenderingScope(::requestFrame)
    private val scene = CanvasLayersComposeScene(
        frameRecomposer = recomposer,
        density = Density(surface.density),
        size = surface.size,
        platformContext = context,
        invalidateLayout = rendering::onSceneInvalidation,
        invalidateDraw = rendering::onSceneInvalidation,
    )

    init {
        SDL_SetWindowMinimumSize(surface.window, MINIMUM_WIDTH, MINIMUM_HEIGHT)
        if (hitTest != null) SDL_SetWindowHitTest(surface.window, hitTest, 0)
        scene.setContent(recomposer.compositionContext) {
            CompositionLocalProvider(LocalClipboardManager provides SdlClipboardManager) { content() }
        }
    }

    override fun minimise() {
        SDL_MinimizeWindow(surface.window)
    }

    override fun toggleMaximised() {
        if (isMaximised) SDL_RestoreWindow(surface.window) else SDL_MaximizeWindow(surface.window)
    }

    override fun close() {
        isClosed = true
    }

    override fun requestAttention() {
        if (SDL_GetWindowFlags(surface.window) and SDL_WINDOW_INPUT_FOCUS != 0L) return
        wantsAttention = true
        SDL_FlashWindow(surface.window, SDL_FLASH_UNTIL_FOCUSED)
    }

    override fun Modifier.movesWindow() = this
        .onGloballyPositioned { moveArea = it.boundsInWindow() }
        .pointerInput(Unit) {
            // SDL keeps the left button, and moves the window itself.
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.type != PointerEventType.Press || !event.buttons.isSecondaryPressed) continue
                    val position = pointer / surface.pixelsPerUnit
                    SDL_ShowWindowSystemMenu(surface.window, position.x.toInt(), position.y.toInt())
                }
            }
        }

    /** Tells SDL what the left mouse button does at [point]. It leaves out the edges that can't be resized now. */
    private fun hitTest(point: Long): Int {
        val (x, y) = SDL_Point.create(point).run { x() to y() }
        val scale = surface.pixelsPerUnit
        val position = Offset(x * scale, y * scale)
        if (!isMaximised) {
            val edge = EDGE * surface.density
            val isLeft = position.x < edge
            val isRight = position.x >= surface.size.width - edge
            val isTop = position.y < edge
            val isBottom = position.y >= surface.size.height - edge
            when {
                isTop && isLeft -> return SDL_HITTEST_RESIZE_TOPLEFT
                isTop && isRight -> return SDL_HITTEST_RESIZE_TOPRIGHT
                isBottom && isLeft -> return SDL_HITTEST_RESIZE_BOTTOMLEFT
                isBottom && isRight -> return SDL_HITTEST_RESIZE_BOTTOMRIGHT
                isTop -> return SDL_HITTEST_RESIZE_TOP
                isBottom -> return SDL_HITTEST_RESIZE_BOTTOM
                isLeft -> return SDL_HITTEST_RESIZE_LEFT
                isRight -> return SDL_HITTEST_RESIZE_RIGHT
            }
        }
        return if (moveArea.contains(position)) SDL_HITTEST_DRAGGABLE else SDL_HITTEST_NORMAL
    }

    /** Takes turns with the events, the coroutines and the frames, all on this thread. */
    fun run() {
        SDL_Event.malloc().use { event ->
            while (!isClosed) {
                if (SDL_WaitEventTimeout(event, waitMillis())) {
                    do handle(event) while (SDL_PollEvent(event))
                }
                dispatcher.runTasks()
                if (needsFrame && (!isOccluded || waitMillis() == 0)) draw()
            }
        }
        scene.close()
        recomposer.close()
        dispatcher.close()
        if (hitTest != null) {
            SDL_SetWindowHitTest(surface.window, null, 0)
            hitTest.free()
        }
    }

    /** How long there is nothing to do, unless an event comes. */
    private fun waitMillis(): Int = when {
        dispatcher.hasTasks -> 0
        !needsFrame -> FOREVER
        // Nobody sees the frames, but the content has to go on, to notice that the program has ended for example.
        isOccluded -> (OCCLUDED_FRAME_MILLIS - (System.nanoTime() - lastFrame) / 1_000_000).coerceAtLeast(0).toInt()
        else -> 0
    }

    private fun requestFrame() {
        needsFrame = true
        dispatcher.wake()
    }

    private fun draw() {
        needsFrame = false
        lastFrame = System.nanoTime()
        context.updateSize()
        scene.size = surface.size
        scene.density = Density(surface.density)
        surface.draw(show = !isOccluded) { canvas ->
            with(rendering) { scene.render(recomposer, canvas.asComposeCanvas(), lastFrame) }
            input.updateArea(surface)
        }
    }

    private fun handle(event: SDL_Event) {
        when (event.type()) {
            SDL_EVENT_QUIT, SDL_EVENT_WINDOW_CLOSE_REQUESTED -> close()
            SDL_EVENT_WINDOW_PIXEL_SIZE_CHANGED, SDL_EVENT_WINDOW_DISPLAY_SCALE_CHANGED -> needsFrame = true
            SDL_EVENT_WINDOW_EXPOSED, SDL_EVENT_WINDOW_SHOWN, SDL_EVENT_WINDOW_RESTORED -> {
                isOccluded = false
                needsFrame = true
                isMaximised = SDL_GetWindowFlags(surface.window) and SDL_WINDOW_MAXIMIZED != 0L
            }
            SDL_EVENT_WINDOW_MAXIMIZED -> isMaximised = true
            SDL_EVENT_WINDOW_OCCLUDED, SDL_EVENT_WINDOW_HIDDEN, SDL_EVENT_WINDOW_MINIMIZED -> isOccluded = true
            SDL_EVENT_WINDOW_FOCUS_GAINED -> {
                context.windowInfo.isWindowFocused = true
                wantsAttention = false
            }
            SDL_EVENT_WINDOW_FOCUS_LOST -> context.windowInfo.isWindowFocused = false
            SDL_EVENT_SYSTEM_THEME_CHANGED -> isDark = isDesktopDark()

            SDL_EVENT_KEY_DOWN, SDL_EVENT_KEY_UP -> {
                val key = event.key()
                context.windowInfo.keyboardModifiers = pointerModifiers(key.mod().toInt())
                // While the input method composes, the keys are for that.
                if (!key.down() || !input.isComposing) sendKeyEvent(key.toComposeEvent())
            }
            SDL_EVENT_TEXT_INPUT -> {
                val modifiers = SDL_GetModState().toInt()
                val isAltGr = modifiers and SDL_KMOD_CTRL != 0 && modifiers and SDL_KMOD_ALT != 0
                // Not the characters of shortcuts, which the key event has been for.
                if (isAltGr || input.isComposing || modifiers and (SDL_KMOD_CTRL or SDL_KMOD_ALT or SDL_KMOD_GUI) == 0) {
                    event.text().textString()?.let(::type)
                }
            }
            SDL_EVENT_TEXT_EDITING -> input.compose(event.edit().textString().orEmpty(), event.edit().start())

            SDL_EVENT_MOUSE_MOTION -> {
                movePointer(event.motion().x(), event.motion().y())
                sendPointerEvent(PointerEventType.Move)
            }
            SDL_EVENT_MOUSE_BUTTON_DOWN, SDL_EVENT_MOUSE_BUTTON_UP -> {
                val button = event.button()
                val mask = 1 shl button.button().toInt()
                movePointer(button.x(), button.y())
                pressedButtons = if (button.down()) pressedButtons or mask else pressedButtons and mask.inv()
                sendPointerEvent(
                    if (button.down()) PointerEventType.Press else PointerEventType.Release,
                    button = button.button().toInt().toPointerButton(),
                )
            }
            SDL_EVENT_MOUSE_WHEEL -> {
                val wheel = event.wheel()
                movePointer(wheel.mouse_x(), wheel.mouse_y())
                sendPointerEvent(PointerEventType.Scroll, scroll = wheel.distance())
            }
            SDL_EVENT_WINDOW_MOUSE_LEAVE -> sendPointerEvent(PointerEventType.Exit)
        }
    }

    private fun sendKeyEvent(event: KeyEvent) {
        val isUsed = scene.sendKeyEvent(event)
        if (!isUsed && event.key == Key.Escape && event.type == KeyEventType.KeyDown) context.back.go()
    }

    private fun type(text: String) {
        // Compose has no text input while no text field has the focus. Pass it on as keys then.
        if (input.commit(text)) return
        text.codePoints().forEach {
            scene.sendKeyEvent(KeyEvent(Key.Unknown, KeyEventType.Unknown, codePoint = it))
        }
    }

    private fun movePointer(x: Float, y: Float) {
        pointer = Offset(x, y) * surface.pixelsPerUnit
    }

    private fun sendPointerEvent(type: PointerEventType, scroll: Offset = Offset.Zero, button: PointerButton? = null) {
        scene.sendPointerEvent(
            eventType = type,
            position = pointer,
            scrollDelta = scroll,
            buttons = PointerButtons(
                isPrimaryPressed = isPressed(SDL_BUTTON_LEFT),
                isSecondaryPressed = isPressed(SDL_BUTTON_RIGHT),
                isTertiaryPressed = isPressed(SDL_BUTTON_MIDDLE),
                isBackPressed = isPressed(SDL_BUTTON_X1),
                isForwardPressed = isPressed(SDL_BUTTON_X2),
            ),
            keyboardModifiers = pointerModifiers(SDL_GetModState().toInt()),
            button = button,
        )
    }

    private fun isPressed(button: Int) = pressedButtons and (1 shl button) != 0

    private companion object {
        const val FOREVER = -1
        const val MINIMUM_WIDTH = 240
        const val MINIMUM_HEIGHT = 120

        /** How far from the edge the mouse resizes the window, in dp. */
        const val EDGE = 5
        const val OCCLUDED_FRAME_MILLIS = 100L
    }
}

private fun isDesktopDark() = SDL_GetSystemTheme() != SDL_SYSTEM_THEME_LIGHT

private fun Int.toPointerButton(): PointerButton? = when (this) {
    SDL_BUTTON_LEFT -> PointerButton.Primary
    SDL_BUTTON_RIGHT -> PointerButton.Secondary
    SDL_BUTTON_MIDDLE -> PointerButton.Tertiary
    SDL_BUTTON_X1 -> PointerButton.Back
    SDL_BUTTON_X2 -> PointerButton.Forward
    else -> null
}

/** In steps of the wheel, to the right and down. SDL counts up instead of down. */
private fun SDL_MouseWheelEvent.distance() = Offset(x(), -y())

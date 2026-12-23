package dev.varapp.materialterm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.varapp.materialterm.core.PointerShape
import dev.varapp.materialterm.core.TerminalImage
import dev.varapp.materialterm.core.TerminalPalette
import dev.varapp.materialterm.core.TerminalSelection
import dev.varapp.materialterm.core.TerminalSession
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Holds the text that was selected last, in any program. The middle mouse button pastes it. */
interface PrimarySelection {
    var text: String?
}

/**
 * Shows [session], and sends what the user does to it. The size of the terminal follows the size of this.
 *
 * The colours come from the palette of the session. [fontFamily] should be monospaced. [platformStyle] is how the
 * platform draws the text, such as its hinting. [onOpenLink] gets the
 * address when the user clicks a link while holding Ctrl. It starts with `http:`, `https:`, `mailto:` or `file:`.
 * [primarySelection] is for systems that have one. [backgroundOpacity], from 0 to 1, lets what is behind this show
 * through. Text stays opaque, and so do backgrounds that programs choose. [backgroundColor] gets the default
 * background and returns what to draw for it, for example on the way there from another one. It is called while
 * drawing, so a state that it reads only draws the terminal again.
 *
 * Without [touchGestures] fingers only scroll. [state] tells what is selected. [inputInterceptor] is for Android, and
 * gets keys and text before the terminal.
 */
@Composable
fun Terminal(
    session: TerminalSession,
    modifier: Modifier = Modifier,
    fontFamily: FontFamily = FontFamily.Monospace,
    fontSize: TextUnit = 14.sp,
    platformStyle: PlatformTextStyle? = null,
    backgroundOpacity: Float = 1f,
    backgroundColor: (Color) -> Color = { it },
    focusRequester: FocusRequester = remember { FocusRequester() },
    primarySelection: PrimarySelection? = null,
    onOpenLink: (String) -> Unit = LocalUriHandler.current::openUri,
    imageBitmap: (TerminalImage) -> ImageBitmap = ::defaultImageBitmap,
    state: TerminalState = remember(session) { TerminalState() },
    touchGestures: TouchGestures? = null,
    inputInterceptor: TerminalInputInterceptor? = null,
    cursorBlink: Duration = CURSOR_BLINK,
) {
    val frame = remember(session) { mutableStateOf(session.frames.value) }
    val images = remember(session, imageBitmap) { ImageBitmaps(imageBitmap) }
    LaunchedEffect(session, images, state) {
        session.frames.collect { latest ->
            if (latest.images.isNotEmpty() || !images.isEmpty) images.load(latest.images)
            // Waits for the display, so that the session makes as many frames as it can show.
            withFrameNanos {
                frame.value = latest
                state.frame = latest
            }
            session.frameShown()
        }
    }
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 512)
    val metrics = remember(measurer, density, fontFamily, fontSize, platformStyle) {
        CellMetrics(measurer, TextStyle(fontFamily = fontFamily, fontSize = fontSize, platformStyle = platformStyle), density)
    }
    val renderer = remember(measurer, metrics, images) { TerminalRenderer(measurer, metrics, images) }

    SideEffect { state.metrics = metrics }

    var isInputFocused by remember { mutableStateOf(false) }
    val isFocused = isInputFocused && LocalWindowInfo.current.isWindowFocused
    var isCursorOn by remember { mutableStateOf(true) }
    var size by remember { mutableStateOf(IntSize.Zero) }

    var hoveredCell by remember(session) { mutableStateOf<Pair<Int, Int>?>(null) }
    // Follows the output, so that the link is always the one that is under the mouse now.
    val hoveredLink by remember(session) {
        derivedStateOf { hoveredCell?.let { [column, row] -> frame.value.linkAt(column, row) } }
    }
    val pointerShape by remember(session) {
        derivedStateOf {
            frame.value.pointerShape ?: if (frame.value.isMouseTracked) PointerShape.Arrow else PointerShape.Text
        }
    }
    val openLink by rememberUpdatedState(onOpenLink)
    val scope = rememberCoroutineScope()

    @Suppress("DEPRECATION") // Its successor has no common way to read or write text.
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(session, clipboard) { session.copiedTexts.collect { clipboard.setText(AnnotatedString(it)) } }
    LaunchedEffect(session, metrics, size) { metrics.terminalSize(size)?.let(session::resize) }
    LaunchedEffect(session, isFocused) { session.focusChanged(isFocused) }
    LaunchedEffect(session, state) {
        // The selected rows are gone, or have other numbers.
        session.frames.map { it.size to it.isAlternateScreen }.distinctUntilChanged().drop(1).collect { state.selection = null }
    }
    LaunchedEffect(session, cursorBlink) {
        session.frames.map { it.cursor }.distinctUntilChanged().collectLatest { cursor ->
            isCursorOn = true
            while (cursor?.blinking == true) {
                delay(cursorBlink)
                isCursorOn = !isCursorOn
            }
        }
    }
    LaunchedEffect(focusRequester) { focusRequester.requestFocus() }

    val currentGestures by rememberUpdatedState(touchGestures)
    val hasGestures = touchGestures != null
    val touchHandler = remember(session, state, metrics, scope) {
        TouchHandler(
            session,
            state,
            metrics,
            scope,
            gestures = { currentGestures ?: TouchGestures() },
            requestFocus = { focusRequester.requestFocus() },
            openLink = { openLink(it) },
        )
    }

    Box(
        modifier
            .clipToBounds()
            .onSizeChanged { size = it }
            .pointerHoverIcon(if (hoveredLink != null) PointerIcon.Hand else pointerShape.icon)
            .pointerInput(session, metrics, primarySelection, state, hasGestures) {
                val handler = PointerHandler(
                    session,
                    metrics,
                    select = { state.selection = it },
                    selected = {
                        val selected = state.selection
                        if (selected != null && primarySelection != null) {
                            scope.launch { primarySelection.text = session.text(selected) }
                        }
                    },
                    pasteSelected = { primarySelection?.text?.let(session::paste) },
                    requestFocus = { focusRequester.requestFocus() },
                    hover = { hoveredCell = it },
                    openLink = { openLink(it) },
                    scrollsWithFingers = !hasGestures,
                )
                with(handler) { handle() }
            },
    ) {
        Spacer(
            Modifier.fillMaxSize().drawBehind {
                val showCursor = isCursorOn || !isFocused
                with(renderer) { draw(frame.value, state.selection, hoveredLink, isFocused, showCursor, backgroundOpacity, backgroundColor) }
            },
        )
        InputField(
            session = session,
            isFocused = isFocused,
            selection = { state.selection },
            clearSelection = { state.selection = null },
            interceptor = inputInterceptor,
            style = metrics.style.copy(color = Color(0xFF000000.toInt() or frame.value.palette.foreground)),
            modifier = Modifier
                .offset {
                    val cursor = frame.value.cursor
                    IntOffset(
                        ((cursor?.column ?: 0) * metrics.width).toInt(),
                        ((cursor?.row ?: 0) * metrics.height).toInt(),
                    )
                }
                .focusRequester(focusRequester)
                .onFocusChanged { isInputFocused = it.isFocused },
        )
        if (hasGestures) {
            // Above the input field, which would keep the touches around the cursor for itself.
            Box(Modifier.fillMaxSize().pointerInput(touchHandler) { with(touchHandler) { handle() } })
            SelectionHandles(state, metrics, touchHandler) { Color(0xFF000000.toInt() or frame.value.palette.cursor) }
        }
        hoveredLink?.takeIf { it.isHidden }?.let { link ->
            // Not where the link itself may be.
            val alignment = if (link.cells.any { it.row >= frame.value.size.rows - 2 }) Alignment.TopStart else Alignment.BottomStart
            LinkTarget(link.uri, frame.value.palette, metrics.style, Modifier.align(alignment))
        }
    }
}

/** Shows where a link leads, because its text can claim anything. */
@Composable
private fun LinkTarget(uri: String, palette: TerminalPalette, style: TextStyle, modifier: Modifier) {
    BasicText(
        uri,
        modifier.background(Color(0xFF000000.toInt() or palette.selection)).padding(horizontal = 8.dp, vertical = 2.dp),
        style = style.copy(color = Color(0xFF000000.toInt() or palette.foreground)),
        overflow = TextOverflow.MiddleEllipsis,
        maxLines = 1,
    )
}

private val PointerShape.icon: PointerIcon
    get() = when (this) {
        PointerShape.Arrow -> PointerIcon.Default
        PointerShape.Text -> PointerIcon.Text
        PointerShape.Hand -> PointerIcon.Hand
        PointerShape.Crosshair -> PointerIcon.Crosshair
    }

/**
 * Takes the keyboard. Text goes through a text field that is always empty, because only those work with dead
 * keys, input methods and the keyboards of phones. It sits at the cursor, where those show what they compose.
 */
@Composable
internal fun TextFieldInput(
    session: TerminalSession,
    isFocused: Boolean,
    selection: () -> TerminalSelection?,
    clearSelection: () -> Unit,
    style: TextStyle,
    modifier: Modifier,
) {
    val state = rememberTextFieldState()
    val scope = rememberCoroutineScope()
    val windowInfo = LocalWindowInfo.current
    val keyboard = remember(session) { KeyboardHandler(session) }

    @Suppress("DEPRECATION") // Its successor has no common way to read or write text.
    val clipboard = LocalClipboardManager.current

    val actions = remember(session, clipboard) {
        object : TerminalActions {
            override fun clearSelection() = clearSelection.invoke()

            override fun flushText() {
                if (state.composition != null || state.text.isEmpty()) return
                val text = state.text.toString()
                state.clearText()
                clearSelection()
                // Some keyboards have Enter as text.
                keyboard.type(text.replace('\n', '\r'))
            }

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
    }

    LaunchedEffect(state, actions) {
        snapshotFlow { state.text.isNotEmpty() && state.composition == null }.collect { if (it) actions.flushText() }
    }

    LaunchedEffect(state, keyboard) {
        snapshotFlow { state.composition != null }.collect { if (it) keyboard.compositionStarted() }
    }
    LaunchedEffect(keyboard, isFocused) { if (!isFocused) keyboard.releaseAll() }

    BasicTextField(
        state = state,
        modifier = modifier.onPreviewKeyEvent { keyboard.handle(it, windowInfo.keyboardModifiers, actions) },
        textStyle = style,
        cursorBrush = SolidColor(Color.Transparent),
        lineLimits = TextFieldLineLimits.SingleLine,
        // Keeps phones from correcting, predicting and learning what is typed.
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
    )
}

private val CURSOR_BLINK = 530.milliseconds

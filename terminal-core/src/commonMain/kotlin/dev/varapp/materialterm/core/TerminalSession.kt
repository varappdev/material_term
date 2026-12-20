package dev.varapp.materialterm.core

import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.onFailure
import kotlinx.coroutines.channels.onSuccess
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

sealed interface SessionState {
    /** Nobody has called [TerminalSession.resize] yet, or the connection is being opened. */
    data object Connecting : SessionState
    data object Connected : SessionState

    /** The other end is gone, because of [cause] if it isn't null. What it wrote can still be read. */
    data class Closed(val cause: Throwable?) : SessionState
}

/**
 * A terminal and its connection. Connects at the first call of [resize], and lives until [scope] or [close]
 * ends it.
 *
 * All functions may be called from any thread and return at once. A single coroutine does the work in order,
 * and publishes the result in [frames].
 */
class TerminalSession(
    scope: CoroutineScope,
    private val connector: TerminalConnector,
    palette: TerminalPalette = TerminalPalette.Dark,
    /** How many rows to remember after they have left the screen. */
    maxHistory: Int = 10_000,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** How much memory images may take. The main and the alternate screen have this much each. */
    maxImageBytes: Long = DEFAULT_MAX_IMAGE_BYTES,
    /** Optional zlib (RFC 1950) decoder returning at most `limit` bytes, or null on corrupt input. */
    inflate: ((data: ByteArray, offset: Int, length: Int, limit: Int, expected: Int) -> ByteArray?)? = null,
) {
    private val commands = Channel<() -> Unit>(Channel.UNLIMITED)
    private val input = Channel<ByteArray>(Channel.UNLIMITED)
    private val firstSize = CompletableDeferred<TerminalSize>()
    private val sizes = Channel<TerminalSize>(Channel.CONFLATED)

    @Volatile
    private var connection: TerminalConnection? = null

    private val _title = MutableStateFlow("")
    private val _progress = MutableStateFlow<TerminalProgress?>(null)
    private val _state = MutableStateFlow<SessionState>(SessionState.Connecting)
    private val _bells = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private val _copiedTexts = MutableSharedFlow<String>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private val emulator = Emulator(
        TerminalSize(80, 24),
        palette,
        maxHistory,
        object : Emulator.Listener {
            override fun reply(text: String) = send(text)
            override fun titleChanged(title: String) {
                _title.value = title
            }

            override fun progressChanged(progress: TerminalProgress?) {
                _progress.value = progress
            }

            override fun bell() {
                _bells.tryEmit(Unit)
            }

            override fun copy(text: String) {
                _copiedTexts.tryEmit(text)
            }

            override fun synchronizedUpdateChanged(active: Boolean) {
                // Programs may write the next update right after this one, so this is the moment to draw.
                if (active) updateStart = TimeSource.Monotonic.markNow() else if (isFrameDue()) publish()
            }

            override fun readImage(location: ImageLocation, name: String, offset: Long, maxLength: Int) = try {
                connection?.readImage(location, name, offset, maxLength)
            } catch (_: Exception) {
                null
            }

            override fun inflateZlib(data: ByteArray, offset: Int, length: Int, limit: Int, expected: Int): ByteArray {
                if (inflate == null) return inflate(data, limit, expected, length, offset)
                return inflate.invoke(data, offset, length, limit, expected)
                    ?: throw CorruptDataException("Not in the zlib format")
            }
        },
        maxImageBytes,
    )

    private val _frames = MutableStateFlow(emulator.frame())

    // These belong to the coroutine that processes everything.
    private var lastFrame = TimeSource.Monotonic.markNow()
    private var updateStart = lastFrame
    private var isDisplayReady = false
    private var isDirty = false
    private val shownFrames = Channel<Unit>(Channel.CONFLATED)

    /**
     * What the terminal shows. Skips what nobody could have seen: while output keeps coming there is a new frame
     * after each call of [frameShown], and about 60 in a second without such calls.
     */
    val frames: StateFlow<TerminalFrame> = _frames.asStateFlow()

    /** The title that the program has chosen. Empty until it does. */
    val title: StateFlow<String> = _title.asStateFlow()

    /**
     * How far the program is, for a progress bar. Null while it doesn't say, and after the session has ended. A
     * program that crashes may leave the last one behind.
     */
    val progress: StateFlow<TerminalProgress?> = _progress.asStateFlow()
    val state: StateFlow<SessionState> = _state.asStateFlow()
    val bells: SharedFlow<Unit> = _bells.asSharedFlow()

    /**
     * What the program wants to have in the clipboard. It can't ask for what is in there, because it may run on
     * another computer, and the user may have copied a password.
     */
    val copiedTexts: SharedFlow<String> = _copiedTexts.asSharedFlow()

    private val job: Job = scope.launch(dispatcher) { run() }

    init {
        job.invokeOnCompletion { cause ->
            commands.close()
            input.close()
            _progress.value = null
            if (_state.value !is SessionState.Closed) {
                _state.value = SessionState.Closed(cause.takeIf { it !is CancellationException })
            }
        }
    }

    /** Tells that the latest of the [frames] is on the display, which can take another one now. */
    fun frameShown() {
        shownFrames.trySend(Unit)
    }

    fun resize(size: TerminalSize) {
        command { emulator.resize(size) }
        sizes.trySend(size)
        firstSize.complete(size)
    }

    fun setPalette(palette: TerminalPalette) = command { emulator.setPalette(palette) }

    /** How the cursor looks unless the program chooses something else. */
    fun setCursorStyle(style: CursorStyle) = command { emulator.defaultCursor = style }

    /** The font that the terminal shows, with its size in points. Programs such as fastfetch ask for it. */
    fun setFont(family: String, points: Float) = command {
        emulator.fontName = family
        emulator.fontPoints = points
    }

    /** How many rows to remember after they have left the screen. Forgets the oldest if there are more. */
    fun setMaxHistory(rows: Int) {
        require(rows >= 0) { "The history can't have $rows rows" }
        command { emulator.setMaxHistory(rows) }
    }

    /** Sends text that the user has typed. */
    fun type(text: String) = userInput { send(emulator.encodeText(text)) }

    /** Sends a character that the user has typed with Ctrl or Alt. */
    fun type(character: Char, modifiers: KeyModifiers) = userInput {
        if (emulator.isKeyboardEnhanced) {
            val lower = character.lowercaseChar()
            val isUpper = lower != character
            val isShortcut = modifiers.ctrl || modifiers.alt || modifiers.meta
            stroke(
                TerminalKeyEvent(
                    codePoint = lower.code,
                    shiftedCodePoint = if (isUpper) character.code else 0,
                    modifiers = if (isUpper) modifiers.copy(shift = true) else modifiers,
                    text = if (isShortcut) "" else character.toString(),
                ),
            )
        } else {
            send(InputEncoder.character(character, modifiers))
        }
    }

    /** Presses the key and lets go of it. */
    fun press(key: TerminalKey, modifiers: KeyModifiers = KeyModifiers.None) = userInput {
        stroke(TerminalKeyEvent(key, modifiers = modifiers))
    }

    private fun stroke(event: TerminalKeyEvent) {
        send(emulator.encodeKey(event))
        send(emulator.encodeKey(event.copy(action = KeyAction.Release, text = "")))
    }

    /** Reports what happened to a key of a real keyboard, as far as the program wants to know. */
    fun key(event: TerminalKeyEvent) = command {
        val encoded = emulator.encodeKey(event)
        // Holding Ctrl to click a link in the history shouldn't leave it.
        val isInput = event.action != KeyAction.Release && event.key?.isModifier != true
        if (isInput && encoded.isNotEmpty()) emulator.followOutput()
        send(encoded)
    }

    fun paste(text: String) = userInput { send(InputEncoder.paste(text, emulator.bracketedPaste)) }

    /** Reports the event to the program, if it has asked for such events. */
    fun mouse(event: TerminalMouseEvent) = command { emulator.encodeMouse(event)?.let(input::trySend) }

    /**
     * Scrolls by [lines], up if it is negative, with the mouse at that cell. Depending on the program that
     * moves through the history or is sent to the program.
     */
    fun scroll(lines: Int, column: Int, row: Int, modifiers: KeyModifiers = KeyModifiers.None) = command {
        val button = if (lines < 0) MouseButton.WheelUp else MouseButton.WheelDown
        val report = emulator.encodeMouse(TerminalMouseEvent(MouseAction.Press, button, column, row, modifiers))
        val count = if (lines < 0) -lines else lines
        when {
            report != null -> repeat(count) { input.trySend(report) }
            emulator.wheelSendsArrows -> {
                val key = if (lines < 0) TerminalKey.Up else TerminalKey.Down
                repeat(count) { send(emulator.encodeKey(TerminalKeyEvent(key))) }
            }
            else -> emulator.scrollView(lines)
        }
    }

    /** Moves through the history by [lines], back in time if it is negative. */
    fun scrollHistory(lines: Int) = command { emulator.scrollView(lines) }

    fun focusChanged(focused: Boolean) = command {
        if (emulator.focusReporting) send(if (focused) "\u001B[I" else "\u001B[O")
    }

    /** The text of the selection, or an empty one if the session has ended. */
    suspend fun text(selection: TerminalSelection): String {
        val text = CompletableDeferred<String>()
        val handle = job.invokeOnCompletion { text.complete("") }
        command { text.complete(emulator.text(selection)) }
        return try {
            text.await()
        } finally {
            handle.dispose()
        }
    }

    fun close() = job.cancel()

    private fun command(action: () -> Unit) {
        commands.trySend(action)
    }

    private inline fun userInput(crossinline action: () -> Unit) = command {
        emulator.followOutput()
        action()
    }

    private fun send(text: String) {
        if (text.isNotEmpty()) input.trySend(text.encodeToByteArray())
    }

    private class OutputChunk(val bytes: ByteArray, val length: Int)

    private suspend fun run() = coroutineScope {
        // The terminal has to react before, during and after the connection.
        val output = Channel<OutputChunk>(OUTPUT_CHUNKS)
        val freeBuffers = Channel<ByteArray>(OUTPUT_CHUNKS + 2)
        launch {
            val cause = try {
                communicate(connector.connect(firstSize.await()), output, freeBuffers)
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e
            }
            output.close(cause)
        }
        process(output, freeBuffers)
    }

    /** Passes everything in both directions until the other end has nothing more to say. */
    private suspend fun communicate(
        connection: TerminalConnection,
        output: Channel<OutputChunk>,
        freeBuffers: Channel<ByteArray>,
    ) = coroutineScope {
        this@TerminalSession.connection = connection
        _state.value = SessionState.Connected
        // Separate, because reading may block its thread and only stops when the connection is closed.
        val reader = launch {
            while (true) {
                val buffer = freeBuffers.tryReceive().getOrNull() ?: ByteArray(OUTPUT_CHUNK_SIZE)
                val length = connection.read(buffer)
                if (length < 0) break
                output.send(OutputChunk(buffer, length))
            }
        }
        val writer = launch {
            // If the other end doesn't take any more, it has ended, and reading will show that too.
            runCatchingIo { for (bytes in input) connection.write(bytes) }
        }
        val resizer = launch { runCatchingIo { for (size in sizes) connection.resize(size) } }
        try {
            reader.join()
        } finally {
            connection.close()
            reader.cancel()
            writer.cancel()
            resizer.cancel()
        }
    }

    private suspend inline fun runCatchingIo(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /** The only place that touches the emulator. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun process(output: ReceiveChannel<OutputChunk>, freeBuffers: Channel<ByteArray>) {
        val context = currentCoroutineContext()
        var isOpen = true
        while (true) {
            context.ensureActive()
            // The program may have crashed before the end of its update.
            if (emulator.synchronizedUpdate && updateStart.elapsedNow() > MAX_UPDATE_TIME) emulator.endSynchronizedUpdate()
            if (emulator.animate()) isDirty = true
            // Even with nothing else to do, as a fast program pauses far more often than the display draws.
            if (isDirty && !emulator.synchronizedUpdate && isFrameDue()) publish()

            // Drain what is ready without paying for select() and timeout scheduling on every chunk.
            val command = commands.tryReceive().getOrNull()
            if (command != null) {
                command()
                isDirty = true
                continue
            }
            if (shownFrames.tryReceive().isSuccess) {
                isDisplayReady = true
                continue
            }
            if (isOpen) {
                val chunk = output.tryReceive()
                if (chunk.isSuccess) {
                    val data = chunk.getOrThrow()
                    emulator.feed(data.bytes, data.length)
                    freeBuffers.trySend(data.bytes)
                    isDirty = true
                    continue
                } else if (chunk.isClosed) {
                    isOpen = false
                    emulator.endSynchronizedUpdate()
                    publish()
                    _progress.value = null
                    _state.value = SessionState.Closed(chunk.exceptionOrNull())
                    continue
                }
            }

            // The user comes first, so that Ctrl+C works while a program floods the terminal.
            select {
                commands.onReceive { action ->
                    action()
                    isDirty = true
                }
                shownFrames.onReceive { isDisplayReady = true }
                if (isOpen) {
                    output.onReceiveCatching { result ->
                        result.onSuccess { data ->
                            // Feeding may publish a frame, but there can be more output after it.
                            emulator.feed(data.bytes, data.length)
                            freeBuffers.trySend(data.bytes)
                            isDirty = true
                        }.onFailure { cause ->
                            isOpen = false
                            emulator.endSynchronizedUpdate()
                            publish()
                            _progress.value = null
                            _state.value = SessionState.Closed(cause)
                        }
                    }
                }
                if (isDirty) onTimeout(FRAME_TIME) {} else emulator.untilNextImage()?.let { onTimeout(it) {} }
            }
        }
    }

    private fun isFrameDue() = isDisplayReady || lastFrame.elapsedNow() > FRAME_TIME

    private fun publish() {
        _frames.value = emulator.frame()
        lastFrame = TimeSource.Monotonic.markNow()
        isDisplayReady = false
        isDirty = false
    }

    private companion object {
        const val OUTPUT_CHUNK_SIZE = 64 * 1024
        const val OUTPUT_CHUNKS = 8

        /** How long to wait for a display that doesn't say when it is ready. */
        val FRAME_TIME = 16.milliseconds
        val MAX_UPDATE_TIME = 150.milliseconds
    }
}

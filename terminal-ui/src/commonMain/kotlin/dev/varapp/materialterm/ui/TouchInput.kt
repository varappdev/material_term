package dev.varapp.materialterm.ui

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.varapp.materialterm.core.MouseAction
import dev.varapp.materialterm.core.MouseButton
import dev.varapp.materialterm.core.TerminalFrame
import dev.varapp.materialterm.core.TerminalMouseEvent
import dev.varapp.materialterm.core.TerminalSelection
import dev.varapp.materialterm.core.TerminalSession
import dev.varapp.materialterm.core.TextPosition
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Follows fingers as [TouchGestures] describes. */
internal class TouchHandler(
    private val session: TerminalSession,
    private val state: TerminalState,
    private val metrics: CellMetrics,
    private val scope: CoroutineScope,
    private val gestures: () -> TouchGestures,
    private val requestFocus: () -> Unit,
    private val openLink: (String) -> Unit,
) {
    private val frame: TerminalFrame get() = session.frames.value
    private var fling: Job? = null

    /** What has been scrolled, but isn't a whole row yet. */
    private var scrolled = 0f

    suspend fun PointerInputScope.handle() = awaitEachGesture {
        val down = awaitFirstDown()
        if (down.type != PointerType.Touch) return@awaitEachGesture
        val wasFlinging = fling?.isActive == true
        fling?.cancel()
        scrolled = 0f
        val start = try {
            withTimeout(viewConfiguration.longPressTimeoutMillis) { awaitStart(down) }
        } catch (_: PointerEventTimeoutCancellationException) {
            Start.LongPress
        }
        when (start) {
            Start.Tap -> if (!wasFlinging) tap(down.position)
            Start.Scroll -> scroll(down)
            Start.Zoom -> zoom()
            Start.LongPress -> select(down)
            Start.Other -> {}
        }
    }

    private enum class Start { Tap, Scroll, Zoom, LongPress, Other }

    /** Waits until it is clear what the fingers are up to. */
    private suspend fun AwaitPointerEventScope.awaitStart(down: PointerInputChange): Start {
        while (true) {
            val event = awaitPointerEvent()
            if (event.changes.count { it.pressed } > 1) return Start.Zoom
            val change = event.changes.firstOrNull { it.id == down.id } ?: return Start.Other
            if (change.isConsumed) return Start.Other
            if (!change.pressed) {
                change.consume()
                return Start.Tap
            }
            val moved = change.position - down.position
            if (moved.getDistance() > viewConfiguration.touchSlop) {
                if (abs(moved.x) > abs(moved.y)) return Start.Other
                change.consume()
                return Start.Scroll
            }
        }
    }

    private fun tap(position: Offset) {
        requestFocus()
        if (state.selection != null) return state.clearSelection()
        val column = metrics.columnAt(position, frame.size.columns)
        val row = metrics.rowAt(position, frame.size.rows)
        val link = if (gestures().opensLinks) frame.linkAt(column, row) else null
        when {
            link != null -> openLink(link.uri)
            frame.isMouseTracked -> for (action in listOf(MouseAction.Press, MouseAction.Release)) {
                session.mouse(
                    TerminalMouseEvent(action, MouseButton.Left, column, row, x = position.x.toInt(), y = position.y.toInt()),
                )
            }
            else -> gestures().onTap()
        }
    }

    private suspend fun AwaitPointerEventScope.scroll(down: PointerInputChange) {
        val velocity = VelocityTracker()
        velocity.addPosition(down.uptimeMillis, down.position)
        while (true) {
            val event = awaitPointerEvent()
            if (event.changes.count { it.pressed } > 1) return zoom()
            val change = event.changes.firstOrNull { it.id == down.id } ?: return
            velocity.addPosition(change.uptimeMillis, change.position)
            scrollBy(-change.positionChange().y, change.position)
            change.consume()
            if (!change.pressed) break
        }
        // A program would get far more turns of the wheel than the finger has made.
        if (!frame.isMouseTracked && !frame.isAlternateScreen) fling(-velocity.calculateVelocity().y, down.position)
    }

    private fun fling(velocity: Float, position: Offset) {
        if (abs(velocity) < MIN_FLING_ROWS * metrics.height) return
        fling = scope.launch {
            var last = 0f
            AnimationState(0f, velocity).animateDecay(exponentialDecay(FLING_FRICTION)) {
                scrollBy(value - last, position)
                last = value
            }
        }
    }

    private fun scrollBy(pixels: Float, position: Offset) {
        scrolled += pixels
        val rows = (scrolled / metrics.height).toInt()
        if (rows == 0) return
        scrolled -= rows * metrics.height
        session.scroll(rows, metrics.columnAt(position, frame.size.columns), metrics.rowAt(position, frame.size.rows))
    }

    private suspend fun AwaitPointerEventScope.zoom() {
        while (true) {
            val event = awaitPointerEvent()
            val factor = event.calculateZoom()
            if (factor != 1f) gestures().onZoom(factor)
            event.changes.forEach { it.consume() }
            if (event.changes.none { it.pressed }) return
        }
    }

    private suspend fun AwaitPointerEventScope.select(down: PointerInputChange) {
        requestFocus()
        val column = metrics.columnAt(down.position, frame.size.columns)
        val row = metrics.rowAt(down.position, frame.size.rows)
        // Something to start with, even where there is no text, so that pasting is always possible.
        val word = frame.wordAt(column, row) ?: TerminalSelection(
            TextPosition(frame.topLine + row, column),
            TextPosition(frame.topLine + row, column + 1),
        )
        state.selection = word
        state.isSelecting = true
        try {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                change.consume()
                if (!change.pressed) break
                val moved = (change.position - down.position).getDistance() > viewConfiguration.touchSlop
                if (moved) state.selection = extend(word, change.position)
            }
        } finally {
            state.isSelecting = false
        }
    }

    /** Whole words first, and then to the finger, whichever way it goes. */
    private fun extend(word: TerminalSelection, position: Offset): TerminalSelection {
        scrollAtEdge(position)
        val finger = frame.textPosition(position, metrics)
        return TerminalSelection(minOf(word.start, finger), maxOf(word.end, finger))
    }

    /** Moves one end of the selection. Returns whether that is the start of it now, as the ends may swap. */
    fun moveEnd(fixed: TextPosition, position: Offset): Boolean {
        scrollAtEdge(position)
        val finger = frame.textPosition(position, metrics)
        if (finger != fixed) state.selection = TerminalSelection.between(fixed, finger)
        return finger < fixed
    }

    private fun scrollAtEdge(position: Offset) {
        if (position.y < metrics.height / 2) session.scrollHistory(-1)
        if (position.y > (frame.size.rows - 0.5f) * metrics.height) session.scrollHistory(1)
    }

    private companion object {
        const val MIN_FLING_ROWS = 6
        const val FLING_FRICTION = 0.7f
    }
}

/** The handles at both ends of the selection. */
@Composable
internal fun SelectionHandles(state: TerminalState, metrics: CellMetrics, handler: TouchHandler, color: () -> Color) {
    val frame = state.frame ?: return
    val selection = state.selection ?: return
    SelectionHandle(isStart = true, selection.start, frame, state, metrics, handler, color)
    SelectionHandle(isStart = false, selection.end, frame, state, metrics, handler, color)
}

@Composable
private fun SelectionHandle(
    isStart: Boolean,
    position: TextPosition,
    frame: TerminalFrame,
    state: TerminalState,
    metrics: CellMetrics,
    handler: TouchHandler,
    color: () -> Color,
) {
    val row = position.line - frame.topLine
    // Stays while it is dragged, because the gesture would end with it.
    if (row !in 0 until frame.size.rows && !state.isSelecting) return
    val tip by rememberUpdatedState(Offset(position.column * metrics.width, (row + 1) * metrics.height))
    Box(
        Modifier
            .offset { IntOffset((tip.x - TOUCH_SIZE.toPx() / 2).toInt(), tip.y.toInt()) }
            .size(TOUCH_SIZE)
            .pointerInput(state, handler) {
                var fixed: TextPosition? = null
                var finger = Offset.Zero
                detectDragGestures(
                    onDragStart = {
                        fixed = state.selection?.let { if (isStart) it.end else it.start }
                        // The row above the handle is what it points at.
                        finger = tip - Offset(0f, metrics.height / 2)
                        state.isSelecting = true
                    },
                    onDragEnd = { state.isSelecting = false },
                    onDragCancel = { state.isSelecting = false },
                ) { change, amount ->
                    change.consume()
                    finger += amount
                    fixed?.let { handler.moveEnd(it, finger) }
                }
            }
            .drawBehind {
                val radius = HANDLE_SIZE.toPx() / 2
                // A drop with its tip at the end of the text.
                val center = Offset(size.width / 2 + if (isStart) -radius else radius, radius)
                drawCircle(color(), radius, center)
                drawRect(color(), Offset(if (isStart) center.x else center.x - radius, 0f), Size(radius, radius))
            },
    )
}

private val TOUCH_SIZE = 48.dp
private val HANDLE_SIZE = 20.dp

package dev.varapp.materialterm.desktop.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.exp
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Like [verticalScroll], but the wheel goes further and glides to a stop. Compose takes the lines per step of the
 * wheel from the events of AWT, and counts only one in our window, which has none.
 */
internal fun Modifier.verticalWheelScroll(state: ScrollState) = this
    .pointerInput(state) {
        coroutineScope {
            var remaining = 0f
            var glide: Job? = null
            awaitPointerEventScope {
                while (true) {
                    // Before verticalScroll gets it.
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type != PointerEventType.Scroll) continue
                    val delta = event.changes.fold(0f) { sum, change -> sum + change.scrollDelta.y }
                    if (delta == 0f) continue
                    event.changes.forEach { it.consume() }
                    // Turning back takes effect at once.
                    if (remaining * delta < 0) remaining = 0f
                    remaining += delta * WHEEL_STEP.toPx()
                    if (glide?.isActive == true) continue
                    glide = this@coroutineScope.launch {
                        try {
                            state.glide({ remaining }) { remaining = it }
                        } finally {
                            remaining = 0f
                        }
                    }
                }
            }
        }
    }
    .verticalScroll(state)

/** Scrolls by a share of what remains in every frame, so that more steps of the wheel make it faster. */
private suspend fun ScrollState.glide(remaining: () -> Float, onRemaining: (Float) -> Unit) = scroll {
    var last: Long? = null
    while (abs(remaining()) >= 0.5f) {
        withFrameNanos { now ->
            val millis = last?.let { (now - it) / 1_000_000f } ?: FIRST_FRAME_MILLIS
            last = now
            val distance = remaining() * (1 - exp(-millis / GLIDE_MILLIS))
            scrollBy(distance)
            val canGoOn = if (distance > 0) canScrollForward else canScrollBackward
            onRemaining(if (canGoOn) remaining() - distance else 0f)
        }
    }
}

private val WHEEL_STEP = 72.dp

/** After this time, about a third of the way remains. */
private const val GLIDE_MILLIS = 70f
private const val FIRST_FRAME_MILLIS = 16f

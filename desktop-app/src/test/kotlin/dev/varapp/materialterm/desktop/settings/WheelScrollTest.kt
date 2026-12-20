package dev.varapp.materialterm.desktop.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import androidx.compose.ui.window.Popup
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class WheelScrollTest {
    private val state = ScrollState(0)
    private var time = 0L

    @Test
    fun `the wheel glides to a stop`() = inMenu {
        wheel(1f)
        draw(3)
        assertTrue(state.value in 20..60, "${state.value}")
        draw(60)
        assertEquals(72f, state.value.toFloat(), 1f)
    }

    @Test
    fun `steps add up, and parts of them count`() = inMenu {
        wheel(1f)
        draw(2)
        wheel(1.5f)
        draw(60)
        assertEquals(180f, state.value.toFloat(), 1f)
    }

    @Test
    fun `turning back takes effect at once`() = inMenu {
        wheel(10f)
        draw(5)
        val before = state.value
        wheel(-1f)
        draw(60)
        assertEquals(before - 72f, state.value.toFloat(), 1f)
    }

    @Test
    fun `it can turn back from the end`() = inMenu {
        wheel(100f)
        draw(60)
        assertEquals(state.maxValue, state.value)
        wheel(-1f)
        draw(60)
        assertEquals(state.maxValue - 72f, state.value.toFloat(), 1f)
    }

    private fun inMenu(test: ImageComposeScene.() -> Unit) = ImageComposeScene(400, 400) {
        Popup {
            Box(Modifier.size(200.dp, 320.dp).verticalWheelScroll(state)) { Spacer(Modifier.height(2000.dp)) }
        }
    }.use {
        it.draw(2)
        it.sendPointerEvent(PointerEventType.Move, Offset(50f, 50f))
        it.test()
    }

    private fun ImageComposeScene.wheel(steps: Float) {
        sendPointerEvent(PointerEventType.Scroll, Offset(50f, 50f), Offset(0f, steps))
    }

    private fun ImageComposeScene.draw(frames: Int) = repeat(frames) {
        time += 16_000_000
        render(time).close()
    }
}

package dev.varapp.materialterm.desktop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.varapp.materialterm.core.TerminalSession
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map

/** Shows how many columns and rows the terminal has, while that changes and for a moment after. */
@Composable
internal fun SizeOverlay(session: TerminalSession, modifier: Modifier) {
    var text by remember(session) { mutableStateOf("") }
    var isVisible by remember(session) { mutableStateOf(false) }
    LaunchedEffect(session) {
        // A new window gets its size in several steps, which is nothing that the user does.
        delay(STARTING_TIME)
        session.frames.map { it.size.columns to it.size.rows }.distinctUntilChanged().drop(1).collectLatest { [columns, rows] ->
            text = "$columns × $rows"
            isVisible = true
            delay(VISIBLE_TIME)
            isVisible = false
        }
    }

    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(isVisible, modifier, enter = fadeIn(motion.fastEffectsSpec()), exit = fadeOut(motion.defaultEffectsSpec())) {
        SizeLabel(text)
    }
}

@Composable
private fun SizeLabel(text: String) {
    val colors = MaterialTheme.colorScheme
    // Not a Surface, because that would keep the mouse from the terminal.
    Text(
        text,
        Modifier
            .background(colors.surfaceContainerHighest, MaterialTheme.shapes.large)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        color = colors.onSurface,
        // Digits of the same width, so that it doesn't jitter.
        style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
        maxLines = 1,
    )
}

@Preview(name = "Size overlay")
@Composable
private fun SizeLabelPreview() = PreviewTheme { Box(Modifier.padding(16.dp)) { SizeLabel("160 × 50") } }

private val STARTING_TIME = 1000.milliseconds
private val VISIBLE_TIME = 800.milliseconds

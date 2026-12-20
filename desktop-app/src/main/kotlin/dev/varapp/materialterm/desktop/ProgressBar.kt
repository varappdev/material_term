package dev.varapp.materialterm.desktop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.varapp.materialterm.core.TerminalProgress
import dev.varapp.materialterm.core.TerminalProgress.Status
import dev.varapp.materialterm.core.TerminalSession

/** Shows how far the program is, while it reports that. */
@Composable
internal fun ProgressBar(session: TerminalSession, modifier: Modifier) {
    // Stays while the bar disappears.
    var latest by remember(session) { mutableStateOf(TerminalProgress(null)) }
    var isVisible by remember(session) { mutableStateOf(false) }
    LaunchedEffect(session) {
        session.progress.collect { progress ->
            if (progress != null) latest = progress
            isVisible = progress != null
        }
    }

    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(isVisible, modifier, enter = fadeIn(motion.fastEffectsSpec()), exit = fadeOut(motion.defaultEffectsSpec())) {
        WavyBar(latest)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WavyBar(progress: TerminalProgress) {
    val colors = MaterialTheme.colorScheme
    val [targetColor, targetTrack] = when (progress.status) {
        Status.Running -> colors.primary to colors.secondaryContainer
        Status.Paused -> colors.tertiary to colors.tertiaryContainer
        Status.Failed -> colors.error to colors.errorContainer
    }
    val colorSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Color>()
    val color by animateColorAsState(targetColor, colorSpec)
    val trackColor by animateColorAsState(targetTrack, colorSpec)
    val stroke = with(LocalDensity.current) { Stroke(3.dp.toPx(), cap = StrokeCap.Round) }
    val size = Modifier.fillMaxWidth().height(PROGRESS_BAR_HEIGHT)

    val isRunning = progress.status == Status.Running
    if (isRunning && progress.fraction == null) {
        LinearWavyProgressIndicator(size, color, trackColor, stroke, stroke)
    } else {
        // One that has stopped without saying where fills the bar, to be seen.
        val fraction by animateFloatAsState(progress.fraction ?: 1f, WavyProgressIndicatorDefaults.ProgressAnimationSpec)
        LinearWavyProgressIndicator(
            { fraction },
            size,
            color,
            trackColor,
            stroke,
            stroke,
            amplitude = { if (isRunning) WavyProgressIndicatorDefaults.indicatorAmplitude(it) else 0f },
            waveSpeed = if (isRunning) WavyProgressIndicatorDefaults.LinearDeterminateWavelength else 0.dp,
        )
    }
}

/** Fits into the margin of the terminal. */
private val PROGRESS_BAR_HEIGHT = 8.dp

@Preview(name = "Progress bars", widthDp = 400)
@Composable
private fun ProgressBarPreview() = PreviewTheme {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        WavyBar(TerminalProgress(null))
        WavyBar(TerminalProgress(0.6f))
        WavyBar(TerminalProgress(0.6f, Status.Paused))
        WavyBar(TerminalProgress(0.6f, Status.Failed))
    }
}

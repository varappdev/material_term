package dev.varapp.materialterm.desktop

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import kotlin.math.exp

/** [target], but fades to it whenever it changes. */
@Composable
internal fun fadingColorScheme(target: ColorScheme): State<ColorScheme> {
    val fade = remember { ColorFade(target) }
    LaunchedEffect(target) { fade.run(target) }
    return fade.shown
}

/**
 * The animations of Compose start with a frame in which nothing has moved yet, so they would stand still while a slider
 * brings a new target in every frame. This one goes on from the last frame instead.
 */
private class ColorFade(initial: ColorScheme) {
    val shown = mutableStateOf(initial)

    /** When the last frame was, while a fade is running. */
    private var lastFrame: Long? = null

    suspend fun run(target: ColorScheme) {
        val from = shown.value
        if (from === target) {
            lastFrame = null
            return
        }
        val start = lastFrame ?: withFrameNanos { it }
        while (shown.value !== target) {
            withFrameNanos { now ->
                lastFrame = now
                val millis = (now - start) / 1e6f
                shown.value = if (millis >= FADE_MILLIS) target else lerp(from, target, 1 - exp(-millis / FADE_MILLIS * 5))
            }
        }
        lastFrame = null
    }
}

private const val FADE_MILLIS = 300

private fun lerp(from: ColorScheme, to: ColorScheme, fraction: Float): ColorScheme {
    fun mix(color: ColorScheme.() -> Color) = lerp(from.color(), to.color(), fraction)
    return ColorScheme(
        primary = mix { primary },
        onPrimary = mix { onPrimary },
        primaryContainer = mix { primaryContainer },
        onPrimaryContainer = mix { onPrimaryContainer },
        inversePrimary = mix { inversePrimary },
        secondary = mix { secondary },
        onSecondary = mix { onSecondary },
        secondaryContainer = mix { secondaryContainer },
        onSecondaryContainer = mix { onSecondaryContainer },
        tertiary = mix { tertiary },
        onTertiary = mix { onTertiary },
        tertiaryContainer = mix { tertiaryContainer },
        onTertiaryContainer = mix { onTertiaryContainer },
        background = mix { background },
        onBackground = mix { onBackground },
        surface = mix { surface },
        onSurface = mix { onSurface },
        surfaceVariant = mix { surfaceVariant },
        onSurfaceVariant = mix { onSurfaceVariant },
        surfaceTint = mix { surfaceTint },
        inverseSurface = mix { inverseSurface },
        inverseOnSurface = mix { inverseOnSurface },
        error = mix { error },
        onError = mix { onError },
        errorContainer = mix { errorContainer },
        onErrorContainer = mix { onErrorContainer },
        outline = mix { outline },
        outlineVariant = mix { outlineVariant },
        scrim = mix { scrim },
        surfaceBright = mix { surfaceBright },
        surfaceDim = mix { surfaceDim },
        surfaceContainer = mix { surfaceContainer },
        surfaceContainerHigh = mix { surfaceContainerHigh },
        surfaceContainerHighest = mix { surfaceContainerHighest },
        surfaceContainerLow = mix { surfaceContainerLow },
        surfaceContainerLowest = mix { surfaceContainerLowest },
        primaryFixed = mix { primaryFixed },
        primaryFixedDim = mix { primaryFixedDim },
        onPrimaryFixed = mix { onPrimaryFixed },
        onPrimaryFixedVariant = mix { onPrimaryFixedVariant },
        secondaryFixed = mix { secondaryFixed },
        secondaryFixedDim = mix { secondaryFixedDim },
        onSecondaryFixed = mix { onSecondaryFixed },
        onSecondaryFixedVariant = mix { onSecondaryFixedVariant },
        tertiaryFixed = mix { tertiaryFixed },
        tertiaryFixedDim = mix { tertiaryFixedDim },
        onTertiaryFixed = mix { onTertiaryFixed },
        onTertiaryFixedVariant = mix { onTertiaryFixedVariant },
    )
}

package dev.varapp.materialterm.desktop

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.expressiveLightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import com.materialkolor.dynamiccolor.DynamicScheme
import com.materialkolor.dynamiccolor.Variant
import com.materialkolor.hct.Hct
import com.materialkolor.scheme.SchemeCmf
import com.materialkolor.scheme.SchemeContent
import com.materialkolor.scheme.SchemeExpressive
import com.materialkolor.scheme.SchemeFidelity
import com.materialkolor.scheme.SchemeFruitSalad
import com.materialkolor.scheme.SchemeMonochrome
import com.materialkolor.scheme.SchemeNeutral
import com.materialkolor.scheme.SchemeRainbow
import com.materialkolor.scheme.SchemeTonalSpot
import com.materialkolor.scheme.SchemeVibrant
import dev.varapp.materialterm.desktop.settings.CustomColors
import dev.varapp.materialterm.desktop.settings.ThemeColors

internal fun defaultColorScheme(isDark: Boolean) = if (isDark) darkColorScheme() else expressiveLightColorScheme()

internal fun CustomColors.toColorScheme(isDark: Boolean): ColorScheme {
    val seed = hct(seed)
    val contrast = contrast / 100.0
    return when (style) {
        Variant.MONOCHROME -> SchemeMonochrome(seed, isDark, contrast)
        Variant.NEUTRAL -> SchemeNeutral(seed, isDark, contrast, spec)
        Variant.TONAL_SPOT -> SchemeTonalSpot(seed, isDark, contrast, spec)
        Variant.VIBRANT -> SchemeVibrant(seed, isDark, contrast, spec)
        Variant.EXPRESSIVE -> SchemeExpressive(seed, isDark, contrast, spec)
        Variant.FIDELITY -> SchemeFidelity(seed, isDark, contrast)
        Variant.CONTENT -> SchemeContent(seed, isDark, contrast)
        Variant.RAINBOW -> SchemeRainbow(seed, isDark, contrast)
        Variant.FRUIT_SALAD -> SchemeFruitSalad(seed, isDark, contrast)
        Variant.CMF -> SchemeCmf(listOf(seed, hct(secondSeed)), isDark, contrast)
    }.toColorScheme()
}

/** Keeps to the few colours of the theme, and mixes the shades that Material needs from them. */
internal fun ThemeColors.toColorScheme(): ColorScheme {
    val background = Color(0xFF shl 24 or palette.background)
    val foreground = Color(0xFF shl 24 or palette.foreground)
    val isDark = background.luminance() < foreground.luminance()
    fun shade(amount: Float) = lerp(background, foreground, amount)
    /** The accents of light themes are often too pale for text. */
    fun readable(color: Int): Color {
        val original = Color(0xFF shl 24 or color)
        return (0..10).map { lerp(original, foreground, it / 10f) }.find { contrast(it, background) >= 3 } ?: foreground
    }

    val primary = readable(accent)
    val error = readable(palette.indexed[1])
    val container = lerp(background, primary, 0.2f)
    // Has the rest, which we hardly use.
    return CustomColors(accent).toColorScheme(isDark).copy(
        primary = primary,
        onPrimary = background,
        primaryContainer = container,
        onPrimaryContainer = foreground,
        secondary = primary,
        onSecondary = background,
        secondaryContainer = container,
        onSecondaryContainer = foreground,
        tertiary = primary,
        onTertiary = background,
        tertiaryContainer = container,
        onTertiaryContainer = foreground,
        background = background,
        onBackground = foreground,
        surface = background,
        onSurface = foreground,
        surfaceVariant = shade(0.12f),
        onSurfaceVariant = shade(0.85f),
        surfaceTint = primary,
        inverseSurface = foreground,
        inverseOnSurface = background,
        error = error,
        onError = background,
        errorContainer = lerp(background, error, 0.2f),
        onErrorContainer = foreground,
        outline = shade(0.5f),
        outlineVariant = shade(0.25f),
        surfaceDim = background,
        surfaceBright = shade(0.06f),
        surfaceContainerLowest = background,
        surfaceContainerLow = shade(0.03f),
        surfaceContainer = shade(0.05f),
        surfaceContainerHigh = shade(0.09f),
        surfaceContainerHighest = shade(0.13f),
    )
}

/** As the guidelines for accessibility of the web define it. */
internal fun contrast(a: Color, b: Color): Float {
    val [dark, light] = listOf(a.luminance(), b.luminance()).sorted()
    return (light + 0.05f) / (dark + 0.05f)
}

private fun hct(rgb: Int) = Hct.fromInt(0xFF shl 24 or rgb)

private fun DynamicScheme.toColorScheme() = ColorScheme(
    primary = Color(primary),
    onPrimary = Color(onPrimary),
    primaryContainer = Color(primaryContainer),
    onPrimaryContainer = Color(onPrimaryContainer),
    inversePrimary = Color(inversePrimary),
    secondary = Color(secondary),
    onSecondary = Color(onSecondary),
    secondaryContainer = Color(secondaryContainer),
    onSecondaryContainer = Color(onSecondaryContainer),
    tertiary = Color(tertiary),
    onTertiary = Color(onTertiary),
    tertiaryContainer = Color(tertiaryContainer),
    onTertiaryContainer = Color(onTertiaryContainer),
    background = Color(background),
    onBackground = Color(onBackground),
    surface = Color(surface),
    onSurface = Color(onSurface),
    surfaceVariant = Color(surfaceVariant),
    onSurfaceVariant = Color(onSurfaceVariant),
    surfaceTint = Color(surfaceTint),
    inverseSurface = Color(inverseSurface),
    inverseOnSurface = Color(inverseOnSurface),
    error = Color(error),
    onError = Color(onError),
    errorContainer = Color(errorContainer),
    onErrorContainer = Color(onErrorContainer),
    outline = Color(outline),
    outlineVariant = Color(outlineVariant),
    scrim = Color(scrim),
    surfaceBright = Color(surfaceBright),
    surfaceDim = Color(surfaceDim),
    surfaceContainer = Color(surfaceContainer),
    surfaceContainerHigh = Color(surfaceContainerHigh),
    surfaceContainerHighest = Color(surfaceContainerHighest),
    surfaceContainerLow = Color(surfaceContainerLow),
    surfaceContainerLowest = Color(surfaceContainerLowest),
    primaryFixed = Color(primaryFixed),
    primaryFixedDim = Color(primaryFixedDim),
    onPrimaryFixed = Color(onPrimaryFixed),
    onPrimaryFixedVariant = Color(onPrimaryFixedVariant),
    secondaryFixed = Color(secondaryFixed),
    secondaryFixedDim = Color(secondaryFixedDim),
    onSecondaryFixed = Color(onSecondaryFixed),
    onSecondaryFixedVariant = Color(onSecondaryFixedVariant),
    tertiaryFixed = Color(tertiaryFixed),
    tertiaryFixedDim = Color(tertiaryFixedDim),
    onTertiaryFixed = Color(onTertiaryFixed),
    onTertiaryFixedVariant = Color(onTertiaryFixedVariant),
)

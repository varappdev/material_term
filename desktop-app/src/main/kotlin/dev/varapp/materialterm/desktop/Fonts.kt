package dev.varapp.materialterm.desktop

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.FontHinting
import androidx.compose.ui.text.FontRasterizationSettings
import androidx.compose.ui.text.FontSmoothing
import androidx.compose.ui.text.PlatformParagraphStyle
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.SystemFont
import dev.varapp.materialterm.desktop.resources.Res
import dev.varapp.materialterm.desktop.resources.google_sans_flex
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import java.io.IOException
import org.jetbrains.compose.resources.Font as ResourceFont
import org.jetbrains.skia.FontStyle as SkiaFontStyle

/** Google Sans Flex, with display, headline and title styles rounded as in Material 3 Expressive. */
@Composable
internal fun googleSansFlexTypography(): Typography {
    val family = googleSansFlex(rounded = false)
    val rounded = googleSansFlex(rounded = true)
    return remember(family, rounded) {
        val plain = Typography(family)
        fun TextStyle.round() = copy(fontFamily = rounded)
        plain.copy(
            displayLarge = plain.displayLarge.round(),
            displayMedium = plain.displayMedium.round(),
            displaySmall = plain.displaySmall.round(),
            headlineLarge = plain.headlineLarge.round(),
            headlineMedium = plain.headlineMedium.round(),
            headlineSmall = plain.headlineSmall.round(),
            titleLarge = plain.titleLarge.round(),
            titleMedium = plain.titleMedium.round(),
            titleSmall = plain.titleSmall.round(),
            displayLargeEmphasized = plain.displayLargeEmphasized.round(),
            displayMediumEmphasized = plain.displayMediumEmphasized.round(),
            displaySmallEmphasized = plain.displaySmallEmphasized.round(),
            headlineLargeEmphasized = plain.headlineLargeEmphasized.round(),
            headlineMediumEmphasized = plain.headlineMediumEmphasized.round(),
            headlineSmallEmphasized = plain.headlineSmallEmphasized.round(),
            titleLargeEmphasized = plain.titleLargeEmphasized.round(),
            titleMediumEmphasized = plain.titleMediumEmphasized.round(),
            titleSmallEmphasized = plain.titleSmallEmphasized.round(),
        )
    }
}

/** Variable, so every weight and roundness comes from the same file. */
@Composable
private fun googleSansFlex(rounded: Boolean): FontFamily = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map {
        val roundness = FontVariation.Setting("ROND", if (rounded) 100f else 0f)
        val settings = FontVariation.Settings(FontVariation.weight(it.weight), roundness)
        ResourceFont(Res.font.google_sans_flex, it, variationSettings = settings)
    },
)

/** [name] is what fontconfig calls it, so that programs that ask for it can find it. */
internal class TerminalFont(val name: String, val family: FontFamily, val platformStyle: PlatformTextStyle?)

/** The font with that [name], or a good one if it is null or not installed. */
@OptIn(ExperimentalTextApi::class)
internal fun terminalFont(name: String?): TerminalFont {
    val installed = (listOfNotNull(name) + PREFERRED_FONTS).firstOrNull { FontMgr.default.matchFamily(it).count() > 0 }
        ?: return TerminalFont("monospace", FontFamily.Monospace, rasterization(null))
    val family = FontFamily(
        listOf(FontWeight.Normal, FontWeight.Bold).flatMap { weight ->
            listOf(FontStyle.Normal, FontStyle.Italic).map { SystemFont(installed, weight, it) }
        },
    )
    return TerminalFont(installed, family, rasterization(installed))
}

/**
 * How fontconfig says to draw the font, as other programs do, or null without fontconfig. Compose has its own
 * defaults, which can leave the pixel patterns of a font uneven where fontconfig's hinting keeps them on whole pixels.
 */
@OptIn(ExperimentalTextApi::class)
private fun rasterization(family: String?): PlatformTextStyle? {
    val output = try {
        val process = ProcessBuilder("fc-match", "-f", "%{antialias}|%{hinting}|%{hintstyle}|%{autohint}", family ?: "monospace")
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        if (process.waitFor() != 0) return null
        output
    } catch (_: IOException) {
        return null
    }
    val (antialias, hinting, hintStyle, autohint) = output.split('|').takeIf { it.size == 4 } ?: return null
    val hints = when {
        hinting == "False" -> FontHinting.None
        else -> when (hintStyle) {
            "0" -> FontHinting.None
            "1" -> FontHinting.Slight
            "2" -> FontHinting.Normal
            "3" -> FontHinting.Full
            else -> return null
        }
    }
    val settings = FontRasterizationSettings(
        // Not the subpixel kind even if the screen has it, which needs an opaque background.
        smoothing = if (antialias == "False") FontSmoothing.None else FontSmoothing.AntiAlias,
        hinting = hints,
        // Positions between pixels would undo the hinting across. Other programs only use them with little of it.
        subpixelPositioning = hints == FontHinting.None || hints == FontHinting.Slight,
        autoHintingForced = autohint == "True",
    )
    return PlatformTextStyle(null, PlatformParagraphStyle(settings))
}

/** The installed fonts whose letters are all equally wide. Opens all fonts, so the first use takes a moment. */
internal val monospaceFonts: List<String> by lazy {
    val fonts = FontMgr.default
    (0 until fonts.familiesCount).map(fonts::getFamilyName).distinct().filter { name ->
        fonts.matchFamilyStyle(name, SkiaFontStyle.NORMAL)?.use { typeface ->
            // Many fonts also go by other names, such as one for each weight.
            if (typeface.familyName != name) return@use false
            val glyphs = typeface.getStringGlyphs("iMW.0")
            glyphs.none { it.toInt() == 0 } && Font(typeface, 100f).use { it.getWidths(glyphs) }.distinct().size == 1
        } ?: false
    }.sortedWith(String.CASE_INSENSITIVE_ORDER)
}

// Not "JetBrainsMono Nerd Font Mono", which shrinks all icons to one cell.
private val PREFERRED_FONTS = listOf("JetBrainsMono Nerd Font", "JetBrains Mono", "Cascadia Mono", "Menlo")

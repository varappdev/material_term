package dev.varapp.materialterm.desktop

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.SystemFont
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle as SkiaFontStyle

/** The font with that [name], or a good one if it is null or not installed. */
@OptIn(ExperimentalTextApi::class)
internal fun terminalFont(name: String?): FontFamily {
    val installed = (listOfNotNull(name) + PREFERRED_FONTS).firstOrNull { FontMgr.default.matchFamily(it).count() > 0 }
        ?: return FontFamily.Monospace
    return FontFamily(
        listOf(FontWeight.Normal, FontWeight.Bold).flatMap { weight ->
            listOf(FontStyle.Normal, FontStyle.Italic).map { SystemFont(installed, weight, it) }
        },
    )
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

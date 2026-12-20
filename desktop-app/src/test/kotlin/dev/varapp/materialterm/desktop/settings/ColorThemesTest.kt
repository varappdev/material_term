package dev.varapp.materialterm.desktop.settings

import dev.varapp.materialterm.desktop.language.Message
import dev.varapp.materialterm.desktop.resources.Res
import dev.varapp.materialterm.desktop.resources.missing_key
import dev.varapp.materialterm.desktop.resources.not_a_color
import dev.varapp.materialterm.desktop.resources.not_a_table
import dev.varapp.materialterm.desktop.resources.not_sixteen_colors
import dev.varapp.materialterm.desktop.resources.theme_without_colors
import androidx.compose.ui.graphics.Color
import dev.varapp.materialterm.desktop.contrast
import dev.varapp.materialterm.desktop.toColorScheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ColorThemesTest {
    private val ansi = "ansi = [${(0..15).joinToString { "\"#0000%02X\"".format(it) }}]"
    private val minimal = "foreground = \"#FFFFFF\"\nbackground = \"#000000\"\n$ansi"

    @Test
    fun builtInOnesAreReadable() {
        for (theme in builtInThemes.values) for (colors in listOfNotNull(theme.dark, theme.light)) {
            fun check(what: String, a: Color, b: Color) = contrast(a, b).let { assertTrue(it >= 2.9, "${theme.id}: $what has $it") }
            val scheme = colors.toColorScheme()
            check("text", scheme.onSurface, scheme.surface)
            check("a selection", scheme.onSurface, Color(0xFF shl 24 or colors.palette.selection))
            check("an accent", scheme.primary, scheme.surface)
            check("a description", scheme.onSurfaceVariant, scheme.surfaceContainer)
            check("a button", scheme.onSecondaryContainer, scheme.secondaryContainer)
            check("a chosen option", scheme.onTertiaryContainer, scheme.tertiaryContainer)
            check("a problem", scheme.onSurface, scheme.errorContainer)
        }
    }

    @Test
    fun fillsInWhatIsOptional() {
        val theme = ColorTheme.parse("mine", "[dark]\n$minimal")
        assertEquals("mine", theme.name)
        val colors = theme.colors(isDark = false)
        assertEquals(theme.dark, colors)
        assertTrue(theme.has(isDark = true))
        assertFalse(theme.has(isDark = false))
        assertEquals(4, colors.accent)
        assertEquals(0xFFFFFF, colors.palette.cursor)
        assertEquals(0x333333, colors.palette.selection)
        assertEquals((0..15).toList(), colors.palette.indexed.take(16))
    }

    @Test
    fun findsAThemeThatHasTheColors() {
        val themes = builtInThemes.values.toList()
        assertEquals("monokai", themes.closest("monokai", isDark = true)?.id)
        assertEquals("monokai-pro", themes.closest("monokai", isDark = false)?.id)
        assertEquals("catppuccin-latte", themes.closest("catppuccin-macchiato", isDark = false)?.id)
        assertEquals("catppuccin-mocha", themes.closest("catppuccin-latte", isDark = true)?.id)
        assertNull(themes.closest("unknown", isDark = false))

        val onlyDark = ColorTheme.parse("mine", "[dark]\n$minimal")
        assertEquals(onlyDark, listOf(onlyDark).closest("mine", isDark = false))
    }

    @Test
    fun guessesWithoutAFallback() {
        fun standIn(id: String, fallback: String?) =
            builtInThemes.values.map { if (it.id == id) it.copy(fallback = fallback) else it }.closest(id, isDark = false)?.id
        for (fallback in listOf(null, "unknown", "monokai")) {
            assertEquals("monokai-pro", standIn("monokai", fallback))
            // Others are closer while dark, but yellow when light.
            assertEquals("catppuccin-latte", standIn("nord", fallback))
        }
    }

    @Test
    fun builtInFallbacksHaveTheOtherColors() {
        for (theme in builtInThemes.values) {
            if (theme.dark != null && theme.light != null) continue
            val fallback = builtInThemes[theme.fallback]
            assertTrue(fallback?.has(isDark = theme.dark == null) == true, theme.id)
        }
    }

    @Test
    fun explainsMistakes() {
        fun mistake(text: String) = assertFailsWith<ThemeException> { ColorTheme.parse("mine", text) }.reason
        assertEquals(Message(Res.string.theme_without_colors), mistake("name = \"Mine\""))
        assertEquals(Message(Res.string.not_a_table, "dark"), mistake("dark = true"))
        assertEquals(Message(Res.string.missing_key, "foreground", "light"), mistake("[light]\n$ansi"))
        assertEquals(Message(Res.string.not_sixteen_colors, "dark"), mistake("[dark]\nansi = [\"#000000\"]"))
        assertEquals(Message(Res.string.not_a_color, "cursor", "dark"), mistake("[dark]\n$minimal\ncursor = \"red\""))
    }
}

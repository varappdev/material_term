package dev.varapp.materialterm.desktop.settings

import dev.varapp.materialterm.core.TerminalPalette
import dev.varapp.materialterm.desktop.language.Message
import dev.varapp.materialterm.desktop.resources.Res
import dev.varapp.materialterm.desktop.resources.missing_key
import dev.varapp.materialterm.desktop.resources.not_a_color
import dev.varapp.materialterm.desktop.resources.not_a_table
import dev.varapp.materialterm.desktop.resources.not_sixteen_colors
import dev.varapp.materialterm.desktop.resources.theme_without_colors
import io.github.wasabithumb.jtoml.JToml
import io.github.wasabithumb.jtoml.value.table.TomlTable

/** A theme with at least one of [dark] and [light]. */
internal data class ColorTheme(
    /** The name of its file, without the ending. */
    val id: String,
    val name: String,
    val dark: ThemeColors?,
    val light: ThemeColors?,
    /** The [id] of the theme to use when this one has no colours for the mode. */
    val fallback: String? = null,
) {
    fun has(isDark: Boolean) = (if (isDark) dark else light) != null

    /** Those that fit best. Some themes are only dark. */
    fun colors(isDark: Boolean): ThemeColors = checkNotNull(if (isDark) dark ?: light else light ?: dark)

    companion object {
        /** Throws a [ThemeException] if something is missing, or a `TomlException` if it isn't TOML. */
        fun parse(id: String, text: String): ColorTheme {
            val table = toml.readFromString(text)
            fun colors(key: String): ThemeColors? {
                val value = table.get(key) ?: return null
                if (!value.isTable) throw ThemeException(Message(Res.string.not_a_table, key))
                return value.asTable().toThemeColors(key)
            }
            val name = table.text("name")?.ifBlank { null } ?: id
            val theme = ColorTheme(id, name, colors("dark"), colors("light"), table.text("fallback"))
            if (theme.dark == null && theme.light == null) throw ThemeException(Message(Res.string.theme_without_colors))
            return theme
        }

        private val toml: JToml = JToml.jToml()
    }
}

/** Says what is wrong with the file of a theme. */
internal class ThemeException(val reason: Message) : Exception()

/**
 * The theme called [id], or what stands in for it if that has no colours for [isDark]: its fallback, or else the one
 * most like it. Null if there is none called that.
 */
internal fun List<ColorTheme>.closest(id: String, isDark: Boolean): ColorTheme? {
    val theme = find { it.id == id } ?: return null
    /** Without guessing. */
    fun ColorTheme.counterpart() = if (has(isDark)) this else find { it.id == fallback && it.has(isDark) }

    theme.counterpart()?.let { return it }
    val wanted = theme.colors(isDark)
    // Only like can be compared with like, so it looks for a similar theme that has a counterpart.
    return filter { it.has(!isDark) }
        .mapNotNull { similar -> similar.counterpart()?.let { similar to it } }
        .minByOrNull { [similar, counterpart] ->
            similar.colors(!isDark).distanceTo(wanted) + TINT_WEIGHT * counterpart.colors(isDark).tintDistanceTo(wanted)
        }
        ?.second
        ?: theme
}

/** Enough to keep a bluish theme from turning into one that looks like yellow paper. */
private const val TINT_WEIGHT = 10

/** Where [palette] is what the terminal shows, and [accent] is for the rest of the app, as 0xRRGGBB. */
internal data class ThemeColors(val palette: TerminalPalette, val accent: Int) {
    /** How different they look, for comparisons. Black and white of the 16 say little about a theme. */
    fun distanceTo(other: ThemeColors): Int =
        characteristic().zip(other.characteristic()).sumOf { [a, b] -> squaredDistance(channels(a), channels(b)) }

    /** The same for the hue of the background, no matter how light it is. */
    fun tintDistanceTo(other: ThemeColors): Int = squaredDistance(tint(), other.tint())

    private fun tint(): List<Int> {
        val channels = channels(palette.background)
        return channels.map { it - channels.sum() / 3 }
    }

    private fun characteristic() = listOf(palette.background, palette.foreground) + palette.indexed.subList(1, 7)
}

private fun TomlTable.toThemeColors(name: String): ThemeColors {
    fun color(key: String): Int? {
        if (get(key) == null) return null
        return text(key)?.parseHexColor() ?: throw ThemeException(Message(Res.string.not_a_color, key, name))
    }
    fun required(key: String) = color(key) ?: throw ThemeException(Message(Res.string.missing_key, key, name))

    val ansi = get("ansi")?.takeIf { it.isArray }?.asArray().orEmpty()
        .mapNotNull { value -> value.takeIf { it.isPrimitive }?.asPrimitive()?.asString()?.parseHexColor() }
    if (ansi.size != 16) throw ThemeException(Message(Res.string.not_sixteen_colors, name))
    val foreground = required("foreground")
    val background = required("background")
    val palette = TerminalPalette.fromAnsi(
        foreground,
        background,
        cursor = color("cursor") ?: foreground,
        selection = color("selection") ?: mix(background, foreground, 0.2f),
        ansi,
    )
    return ThemeColors(palette, accent = color("accent") ?: ansi[4])
}

private fun channels(color: Int) = listOf(16, 8, 0).map { color shr it and 0xFF }

private fun squaredDistance(a: List<Int>, b: List<Int>) = a.zip(b).sumOf { [x, y] -> (x - y) * (x - y) }

private fun mix(from: Int, to: Int, fraction: Float): Int = listOf(16, 8, 0).sumOf { shift ->
    val start = from shr shift and 0xFF
    val end = to shr shift and 0xFF
    (start + ((end - start) * fraction).toInt()) shl shift
}

/** Those that come with the app, by their [ColorTheme.id]. They are resources, in the format that users write too. */
internal val builtInThemes: Map<String, ColorTheme> by lazy {
    BUILT_IN.associateWith { id ->
        val file = checkNotNull(ColorTheme::class.java.getResource("/themes/$id.toml")) { "No theme $id" }
        ColorTheme.parse(id, file.readText())
    }
}

private val BUILT_IN = listOf(
    "ayu",
    "ayu-mirage",
    "catppuccin-frappe",
    "catppuccin-latte",
    "catppuccin-macchiato",
    "catppuccin-mocha",
    "dracula",
    "everforest",
    "github",
    "gruvbox",
    "kanagawa",
    "kanagawa-dragon",
    "monokai",
    "monokai-pro",
    "nord",
    "one",
    "rose-pine",
    "rose-pine-moon",
    "solarized",
    "tokyo-night",
    "tokyo-night-storm",
)

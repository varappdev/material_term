package dev.varapp.materialterm.desktop.settings

import dev.varapp.materialterm.core.CursorShape
import dev.varapp.materialterm.core.CursorStyle
import dev.varapp.materialterm.desktop.language.Language

internal enum class Theme { System, Light, Dark }

/** What the colours come from: Material's standard ones, a [ColorTheme], or [CustomColors]. */
internal enum class ColorSource { Material, Theme, Custom }

internal data class Settings(
    val theme: Theme = Theme.System,
    val colorSource: ColorSource = ColorSource.Material,
    /** The [ColorTheme.id] for [ColorSource.Theme]. */
    val colorTheme: String = "catppuccin-mocha",
    /** For [ColorSource.Custom]. */
    val colors: CustomColors = CustomColors(),
    /** Null to pick one that is installed. */
    val fontFamily: String? = null,
    /** In points, as in other programs: 1/72 of an inch, with 96 dots per inch times the scale of the display. */
    val fontSize: Float = 11f,
    /** Of the background, in percent. */
    val opacity: Int = 100,
    val cursor: CursorStyle = CursorStyle(),
    /** In rows. */
    val maxHistory: Int = 10_000,
    val bell: Boolean = true,
    /** Null for that of the system. */
    val language: Language? = null,
) {
    /** What the file says, with a dot between the name of a table and that of a value in it. */
    fun toMap(): Map<String, Any> = mapOf(
        "theme" to theme.name.lowercase(),
        "bell" to bell,
        "language" to (language?.tag ?: "system"),
        "colors.source" to colorSource.name.lowercase(),
        "colors.theme" to colorTheme,
        "colors.seed" to colors.seed.toHexColor(),
        "colors.seed2" to colors.secondSeed.toHexColor(),
        "colors.style" to colors.style.name.lowercase(),
        "colors.contrast" to colors.contrast,
        "colors.spec" to colors.spec.name.lowercase(),
        "font.family" to fontFamily.orEmpty(),
        // As people write them, without ".0".
        "font.size" to (fontSize.toInt().takeIf { it.toFloat() == fontSize } ?: fontSize),
        "background.opacity" to opacity,
        "cursor.shape" to cursor.shape.name.lowercase(),
        "cursor.blinking" to cursor.blinking,
        "history.rows" to maxHistory,
    )

    companion object {
        val FONT_SIZES = 6f..24f
        const val FONT_SIZE_STEP = 0.5f
        val OPACITIES = 0..100
        val HISTORY_SIZES = listOf(1_000, 10_000, 100_000)

        /**
         * Reads the keys of [toMap] with [value]. Takes the default for everything that is missing or makes no sense,
         * because people edit the file.
         */
        fun from(value: (String) -> String?): Settings {
            val default = Settings()
            fun text(key: String) = value(key)?.trim()?.ifEmpty { null }
            return Settings(
                theme = text("theme").toEnum(default.theme),
                colorSource = text("colors.source").toEnum(
                    // What earlier versions wrote.
                    if (text("colors.custom") == "true") ColorSource.Custom else default.colorSource,
                ),
                colorTheme = text("colors.theme") ?: default.colorTheme,
                colors = CustomColors(
                    seed = text("colors.seed")?.parseHexColor() ?: default.colors.seed,
                    secondSeed = text("colors.seed2")?.parseHexColor() ?: default.colors.secondSeed,
                    style = text("colors.style").toEnum(default.colors.style),
                    contrast = text("colors.contrast")?.toIntOrNull()?.coerceIn(CustomColors.CONTRASTS) ?: default.colors.contrast,
                    spec = text("colors.spec").toEnum(default.colors.spec),
                ),
                fontFamily = text("font.family"),
                fontSize = text("font.size")?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(FONT_SIZES)
                    ?: default.fontSize,
                opacity = text("background.opacity")?.toIntOrNull()?.coerceIn(OPACITIES) ?: default.opacity,
                cursor = CursorStyle(
                    text("cursor.shape").toEnum(default.cursor.shape),
                    text("cursor.blinking")?.toBooleanStrictOrNull() ?: default.cursor.blinking,
                ),
                maxHistory = text("history.rows")?.toIntOrNull()?.coerceIn(0, 1_000_000) ?: default.maxHistory,
                bell = text("bell")?.toBooleanStrictOrNull() ?: default.bell,
                language = Language.withTag(text("language")),
            )
        }

        private inline fun <reified T : Enum<T>> String?.toEnum(default: T): T =
            enumValues<T>().find { it.name.equals(this, ignoreCase = true) } ?: default
    }
}

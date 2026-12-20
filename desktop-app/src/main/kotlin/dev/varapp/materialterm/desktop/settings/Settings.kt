package dev.varapp.materialterm.desktop.settings

import dev.varapp.materialterm.core.CursorShape
import dev.varapp.materialterm.core.CursorStyle
import java.util.Properties

internal enum class Theme { System, Light, Dark }

internal data class Settings(
    val theme: Theme = Theme.System,
    /** Whether [colors] replace the standard ones of Material. */
    val hasCustomColors: Boolean = false,
    val colors: CustomColors = CustomColors(),
    /** Null to pick one that is installed. */
    val fontFamily: String? = null,
    /** In sp. */
    val fontSize: Int = 14,
    /** Of the background, in percent. */
    val opacity: Int = 100,
    val cursor: CursorStyle = CursorStyle(),
    /** In rows. */
    val maxHistory: Int = 10_000,
    val bell: Boolean = true,
) {
    fun toProperties() = Properties().also {
        it["theme"] = theme.name
        it["colors.custom"] = hasCustomColors.toString()
        it["colors.seed"] = colors.seed.toHexColor()
        it["colors.seed2"] = colors.secondSeed.toHexColor()
        it["colors.style"] = colors.style.name
        it["colors.contrast"] = colors.contrast.toString()
        it["colors.spec"] = colors.spec.name
        it["font.family"] = fontFamily.orEmpty()
        it["font.size"] = fontSize.toString()
        it["background.opacity"] = opacity.toString()
        it["cursor.shape"] = cursor.shape.name
        it["cursor.blinking"] = cursor.blinking.toString()
        it["history.rows"] = maxHistory.toString()
        it["bell"] = bell.toString()
    }

    companion object {
        val FONT_SIZES = 8..32
        val OPACITIES = 0..100
        val HISTORY_SIZES = listOf(1_000, 10_000, 100_000)

        /** Takes the default for everything that is missing or makes no sense, because people edit the file. */
        fun from(properties: Properties): Settings {
            val default = Settings()
            fun text(key: String) = properties.getProperty(key)?.trim()?.ifEmpty { null }
            return Settings(
                theme = text("theme").toEnum(default.theme),
                hasCustomColors = text("colors.custom")?.toBooleanStrictOrNull() ?: default.hasCustomColors,
                colors = CustomColors(
                    seed = text("colors.seed")?.parseHexColor() ?: default.colors.seed,
                    secondSeed = text("colors.seed2")?.parseHexColor() ?: default.colors.secondSeed,
                    style = text("colors.style").toEnum(default.colors.style),
                    contrast = text("colors.contrast")?.toIntOrNull()?.coerceIn(CustomColors.CONTRASTS) ?: default.colors.contrast,
                    spec = text("colors.spec").toEnum(default.colors.spec),
                ),
                fontFamily = text("font.family"),
                fontSize = text("font.size")?.toIntOrNull()?.coerceIn(FONT_SIZES) ?: default.fontSize,
                opacity = text("background.opacity")?.toIntOrNull()?.coerceIn(OPACITIES) ?: default.opacity,
                cursor = CursorStyle(
                    text("cursor.shape").toEnum(default.cursor.shape),
                    text("cursor.blinking")?.toBooleanStrictOrNull() ?: default.cursor.blinking,
                ),
                maxHistory = text("history.rows")?.toIntOrNull()?.coerceIn(0, 1_000_000) ?: default.maxHistory,
                bell = text("bell")?.toBooleanStrictOrNull() ?: default.bell,
            )
        }

        private inline fun <reified T : Enum<T>> String?.toEnum(default: T): T =
            enumValues<T>().find { it.name.equals(this, ignoreCase = true) } ?: default
    }
}

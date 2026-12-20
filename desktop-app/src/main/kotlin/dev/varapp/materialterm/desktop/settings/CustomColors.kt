package dev.varapp.materialterm.desktop.settings

import com.materialkolor.dynamiccolor.ColorSpec.SpecVersion
import com.materialkolor.dynamiccolor.Variant
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What Material makes all of its colours from. */
internal data class CustomColors(
    /** RGB, like [secondSeed]. */
    val seed: Int = 0x6750A4,
    /** Only [Variant.CMF] has two. */
    val secondSeed: Int = seed,
    val style: Variant = Variant.TONAL_SPOT,
    /** In percent. 0 is normal. */
    val contrast: Int = 0,
    /** Only matters to [STYLES_WITH_SPECS]. */
    val spec: SpecVersion = SpecVersion.SPEC_2025,
) {
    /**
     * Takes over what Android keeps in its setting `theme_customization_overlay_packages`, or returns null if [json]
     * is something else. It says nothing about the contrast and the spec, so those stay.
     */
    fun withAndroidTheme(json: String): CustomColors? {
        val theme = try {
            Json.parseToJsonElement(json.trim()) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: return null
        fun color(value: JsonElement?) = (value as? JsonPrimitive)?.content?.parseHexColor()
        fun value(key: String) = theme["android.theme.customization.$key"]

        val seeds = (value("seed_color_list") as? JsonArray)?.mapNotNull(::color).orEmpty()
        val seed = color(value("system_palette")) ?: seeds.firstOrNull() ?: return null
        val style = (value("theme_style") as? JsonPrimitive)?.content
        return copy(
            seed = seed,
            secondSeed = seeds.getOrNull(1) ?: seed,
            style = when (style) {
                "SPRITZ" -> Variant.NEUTRAL
                "MONOCHROMATIC" -> Variant.MONOCHROME
                // Android also falls back to this one.
                else -> Variant.entries.find { it.name == style } ?: Variant.TONAL_SPOT
            },
        )
    }

    companion object {
        val CONTRASTS = -100..100
        val STYLES_WITH_SPECS = setOf(Variant.TONAL_SPOT, Variant.NEUTRAL, Variant.VIBRANT, Variant.EXPRESSIVE)
    }
}

/** Understands `RRGGBB`, with or without a `#` and an opacity in front, which gets lost. */
internal fun String.parseHexColor(): Int? {
    val digits = trim().removePrefix("#")
    if (digits.length != 6 && digits.length != 8) return null
    return digits.takeIf { it.all { digit -> digit.digitToIntOrNull(16) != null } }?.takeLast(6)?.toInt(16)
}

internal fun Int.toHexColor() = "#%06X".format(this)

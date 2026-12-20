package dev.varapp.materialterm.desktop.settings

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.toArgb
import com.materialkolor.dynamiccolor.ColorSpec.SpecVersion
import com.materialkolor.dynamiccolor.Variant
import dev.varapp.materialterm.desktop.toColorScheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class CustomColorsTest {
    private fun theme(content: String) = CustomColors().withAndroidTheme("{$content}")

    @Test
    fun readsTheThemeOfAndroid() {
        val json = """{"android.theme.customization.system_palette":"5A2F7B",""" +
            """"android.theme.customization.color_source":"preset","android.theme.customization.theme_style":"VIBRANT",""" +
            """"_applied_timestamp":1796986802167,"android.theme.customization.seed_color_list":["5A2F7B"],""" +
            """"android.theme.customization.accent_color":"5A2F7B"}"""
        val before = CustomColors(contrast = 50, spec = SpecVersion.SPEC_2021)
        assertEquals(
            CustomColors(0x5A2F7B, 0x5A2F7B, Variant.VIBRANT, contrast = 50, SpecVersion.SPEC_2021),
            before.withAndroidTheme(json + "\n"),
        )
    }

    @Test
    fun knowsTheNamesOfAndroid() {
        fun style(name: String) =
            theme(""""android.theme.customization.system_palette":"#ff5A2F7B","android.theme.customization.theme_style":"$name"""")?.style
        assertEquals(Variant.NEUTRAL, style("SPRITZ"))
        assertEquals(Variant.MONOCHROME, style("MONOCHROMATIC"))
        assertEquals(Variant.FRUIT_SALAD, style("FRUIT_SALAD"))
        assertEquals(Variant.TONAL_SPOT, style("SOMETHING_NEW"))
        assertEquals(
            CustomColors(0x010203, 0x040506, Variant.CMF),
            theme(""""android.theme.customization.seed_color_list":["010203","040506"],"android.theme.customization.theme_style":"CMF""""),
        )
    }

    @Test
    fun refusesWhatIsNoTheme() {
        for (text in listOf("", "null", "[]", "{}", "{", "5A2F7B", """{"android.theme.customization.system_palette":{}}""")) {
            assertNull(CustomColors().withAndroidTheme(text), text)
        }
    }

    /** The expected ones are from a device with Android 17: `cmd overlay lookup android android:color/system_primary_dark`. */
    @Test
    fun makesTheColorsOfAndroid() {
        val colors = CustomColors(0x5A2F7B)
        val dark = colors.toColorScheme(isDark = true)
        val light = colors.toColorScheme(isDark = false)
        fun ColorScheme.hex() =
            listOf(primary, primaryContainer, secondaryContainer, tertiaryContainer, surface, onSurface, surfaceContainer, outline, errorContainer)
                .map { "%08x".format(it.toArgb()) }
        assertEquals(
            listOf("ffd8bde7", "ff5f4a6e", "ff43374a", "ffffc0d9", "ff100d11", "ffede2ee", "ff1c181f", "ff7b737d", "ff871c34"),
            dark.hex(),
        )
        assertEquals(
            listOf("ff705484", "ffe7c5fc", "ffeeddf5", "ffffc0d9", "fffff7fd", "ff363039", "fff5ebf4", "ff807882", "fff97386"),
            light.hex(),
        )
    }

    @Test
    fun everyStyleHasColors() {
        for (style in Variant.entries) for (isDark in listOf(false, true)) for (contrast in listOf(-100, 0, 100)) {
            val colors = CustomColors(0x5A2F7B, 0x2F7B5A, style, contrast).toColorScheme(isDark)
            assertNotEquals(colors.surface, colors.onSurface, "$style")
        }
    }
}

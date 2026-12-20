package dev.varapp.materialterm.desktop.language

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import dev.varapp.materialterm.desktop.resources.Res
import dev.varapp.materialterm.desktop.resources.colors
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.jetbrains.compose.resources.stringResource

class LanguageTest {
    @Test
    fun findsTheClosestLanguage() {
        val expected = mapOf(
            "en" to Language.AmericanEnglish,
            "en-US" to Language.AmericanEnglish,
            "en-GB" to Language.BritishEnglish,
            "en-IE" to Language.BritishEnglish,
            "en-AU" to Language.AustralianEnglish,
            "en-CA" to Language.CanadianEnglish,
            "es-MX" to Language.Spanish,
            "fr-CA" to Language.French,
            "ja-JP" to Language.Japanese,
            "zh" to Language.SimplifiedChinese,
            "zh-SG" to Language.SimplifiedChinese,
            "zh-TW" to Language.TraditionalChinese,
            "zh-HK" to Language.TraditionalChinese,
            "zh-Hant" to Language.TraditionalChinese,
            "zh-Hans-HK" to Language.SimplifiedChinese,
            "de-AT" to Language.German,
            "de-CH" to Language.SwissGerman,
            "gsw-CH" to Language.SwissGerman,
            "pt-AO" to Language.Portuguese,
            "pt-BR" to Language.BrazilianPortuguese,
            "it-IT" to null,
        )
        assertEquals(expected, expected.mapValues { (tag, _) -> Language.closest(Locale.forLanguageTag(tag)) })
        for (language in Language.entries) {
            assertEquals(language, Language.closest(language.locale))
            assertEquals(language, Language.withTag(language.tag.lowercase()))
        }
        assertNull(Language.withTag("system"))
    }

    @Test
    fun returnsToTheLanguageOfTheSystem() {
        fun formats() = Locale.Category.entries.map(Locale::getDefault)
        val before = formats()
        try {
            useLanguage(Language.Japanese)
            assertEquals("ja", Locale.getDefault().language)
        } finally {
            useLanguage(null)
        }
        assertEquals(before, formats())
    }

    /** Resources would quietly show English instead. */
    @Test
    fun translatesEverything() {
        val directory = File("src/main/composeResources")
        val placeholder = Regex("""%\d+\$[ds]""")
        fun strings(name: String): Map<String, Set<String>> {
            val file = directory.resolve(name).resolve("strings.xml")
            val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("string")
            return (0 until nodes.length).map { nodes.item(it) }.associate { node ->
                node.attributes.getNamedItem("name").nodeValue to placeholder.findAll(node.textContent).map { it.value }.toSet()
            }
        }
        val all = strings("values")
        for (name in listOf("values-de", "values-es", "values-fr", "values-ja", "values-pt", "values-zh", "values-zh-rTW")) {
            assertEquals(all, strings(name), name)
        }
        // Have only what differs.
        for (name in listOf("values-de-rCH", "values-en-rAU", "values-en-rCA", "values-en-rGB", "values-pt-rBR")) {
            for ((key, placeholders) in strings(name)) assertEquals(all[key], placeholders, "$key in $name")
        }
    }

    @Test
    fun switchesWhileItIsShowing() {
        var chosen by mutableStateOf<Language?>(Language.AmericanEnglish)
        var shown = ""
        val scene = ImageComposeScene(10, 10) {
            remember(chosen) { useLanguage(chosen) }
            CompositionLocalProvider(LocalLanguage provides chosen) { Colors { shown = it } }
        }
        try {
            val expected = listOf("Colors", "Colours", "Colours", "Colours", "Colores", "Couleurs", "Farben", "Farben", "Cores", "Cores", "颜色", "色彩", "色")
            for ((language, text) in Language.entries.zip(expected)) {
                chosen = language
                scene.render()
                scene.render()
                assertEquals(text, shown)
            }
        } finally {
            scene.close()
            useLanguage(null)
        }
    }

    /** Has nothing that changes, so that it would be skipped. */
    @Composable
    private fun Colors(show: (String) -> Unit) = show(stringResource(Res.string.colors))
}

package dev.varapp.materialterm.desktop.language

import androidx.compose.runtime.staticCompositionLocalOf
import java.util.Locale

/** A language that the app speaks, with a `strings.xml` in `composeResources`. */
internal enum class Language(
    /** What the settings file calls it. */
    val tag: String,
    /** In the language itself, for those who can't read the current one. */
    val label: String,
) {
    AmericanEnglish("en-US", "English (US)"),
    BritishEnglish("en-GB", "English (UK)"),
    AustralianEnglish("en-AU", "English (Australia)"),
    CanadianEnglish("en-CA", "English (Canada)"),
    Spanish("es", "Español"),
    French("fr", "Français"),
    German("de", "Deutsch (Deutschland)"),
    SwissGerman("de-CH", "Deutsch (Schweiz)"),
    Portuguese("pt-PT", "Português (Portugal)"),
    BrazilianPortuguese("pt-BR", "Português (Brasil)"),

    // With regions and not scripts, because that is what fonts are usually tagged with.
    SimplifiedChinese("zh-CN", "简体中文"),
    TraditionalChinese("zh-TW", "繁體中文"),
    Japanese("ja", "日本語"),
    ;

    val locale: Locale get() = Locale.forLanguageTag(tag)

    companion object {
        fun withTag(tag: String?): Language? = entries.find { it.tag.equals(tag, ignoreCase = true) }

        /**
         * The one that suits somebody with that [locale] best, if there is any. Resources alone would give Hong Kong
         * the simplified characters, and Ireland American spelling.
         */
        fun closest(locale: Locale): Language? = when (locale.language) {
            "en" -> when (locale.country) {
                "", "US" -> AmericanEnglish
                "AU" -> AustralianEnglish
                "CA" -> CanadianEnglish
                else -> BritishEnglish
            }
            "es" -> Spanish
            "fr" -> French
            "de" -> if (locale.country in setOf("CH", "LI")) SwissGerman else German
            // The dialect, which is hardly ever written in apps.
            "gsw" -> SwissGerman
            "pt" -> if (locale.country == "BR") BrazilianPortuguese else Portuguese
            "ja" -> Japanese
            "zh" -> when (locale.script) {
                "Hant" -> TraditionalChinese
                "Hans" -> SimplifiedChinese
                else -> if (locale.country in setOf("TW", "HK", "MO")) TraditionalChinese else SimplifiedChinese
            }
            else -> null
        }
    }
}

/** Only here because resources don't notice a new language. When this changes, everything inside is composed again. */
internal val LocalLanguage = staticCompositionLocalOf<Language?> { null }

private val systemLocale = Locale.getDefault()
private val systemFormat = Locale.getDefault(Locale.Category.FORMAT)
private val systemDisplay = Locale.getDefault(Locale.Category.DISPLAY)

/**
 * Switches to the [chosen] language, or to that of the system if it is null. Resources follow the default of Java, and
 * so do fonts: Chinese and Japanese share characters that look different.
 */
internal fun useLanguage(chosen: Language?) {
    if (chosen != null) return Locale.setDefault(chosen.locale)
    Locale.setDefault(Language.closest(systemDisplay)?.locale ?: systemLocale)
    Locale.setDefault(Locale.Category.FORMAT, systemFormat)
    Locale.setDefault(Locale.Category.DISPLAY, systemDisplay)
}

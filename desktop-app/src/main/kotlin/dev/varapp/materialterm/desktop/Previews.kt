package dev.varapp.materialterm.desktop

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocalization
import dev.varapp.materialterm.desktop.language.Language
import dev.varapp.materialterm.desktop.language.LocalLanguage
import dev.varapp.materialterm.desktop.language.localization
import dev.varapp.materialterm.desktop.window.WindowScope
import dev.varapp.materialterm.ui.PrimarySelection

/** What the app puts around its content, for the IDE's previews. */
@Composable
internal fun PreviewTheme(isDark: Boolean = false, language: Language? = null, content: @Composable () -> Unit) {
    MaterialExpressiveTheme(defaultColorScheme(isDark)) {
        CompositionLocalProvider(LocalLanguage provides language, LocalLocalization provides localization()) {
            Surface(color = MaterialTheme.colorScheme.surface, content = content)
        }
    }
}

/** Stands in for the SDL window, which a preview doesn't have. */
internal class PreviewWindowScope(
    override val isDark: Boolean = false,
    override val isMaximised: Boolean = false,
    override val wantsAttention: Boolean = false,
    title: String = "user@host: ~",
) : WindowScope {
    override var title by mutableStateOf(title)
    override val needsTitleBar = true
    override val primarySelection = object : PrimarySelection {
        override var text: String? = null
    }

    override fun minimise() {}
    override fun toggleMaximised() {}
    override fun close() {}
    override fun requestAttention() {}
    override fun Modifier.movesWindow() = this
}

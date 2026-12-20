package dev.varapp.materialterm.desktop.language

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.PlatformLocalization
import dev.varapp.materialterm.desktop.resources.Res
import dev.varapp.materialterm.desktop.resources.copy
import dev.varapp.materialterm.desktop.resources.cut
import dev.varapp.materialterm.desktop.resources.paste
import dev.varapp.materialterm.desktop.resources.select_all
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** A text from code that doesn't know the language. The [arguments] may be messages too. */
internal data class Message(val resource: StringResource, val arguments: List<Any>) {
    constructor(resource: StringResource, vararg arguments: Any) : this(resource, arguments.toList())

    @Composable
    fun text(): String = stringResource(resource, *arguments.map { if (it is Message) it.text() else it }.toTypedArray())
}

/** For the menu that a right click opens in a text field. */
@Composable
internal fun localization(): PlatformLocalization {
    val copy = stringResource(Res.string.copy)
    val cut = stringResource(Res.string.cut)
    val paste = stringResource(Res.string.paste)
    val selectAll = stringResource(Res.string.select_all)
    return object : PlatformLocalization {
        override val copy = copy
        override val cut = cut
        override val paste = paste
        override val selectAll = selectAll
    }
}

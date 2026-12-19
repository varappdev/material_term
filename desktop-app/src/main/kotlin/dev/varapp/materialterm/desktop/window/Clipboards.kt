@file:OptIn(ExperimentalComposeUiApi::class)
@file:Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")

package dev.varapp.materialterm.desktop.window

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.NativeClipboard
import androidx.compose.ui.platform.asAwtTransferable
import androidx.compose.ui.text.AnnotatedString
import dev.varapp.materialterm.ui.PrimarySelection
import org.lwjgl.sdl.SDLClipboard.*
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection

/** What Compose itself uses. The classes of AWT are only containers here. */
internal object SdlClipboard : Clipboard {
    override val nativeClipboard: NativeClipboard get() = this

    override suspend fun getClipEntry(): ClipEntry? =
        SDL_GetClipboardText()?.ifEmpty { null }?.let { ClipEntry(StringSelection(it)) }

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        val content = clipEntry?.asAwtTransferable?.takeIf { it.isDataFlavorSupported(DataFlavor.stringFlavor) }
        SDL_SetClipboardText(content?.getTransferData(DataFlavor.stringFlavor) as? String ?: "")
    }
}

internal object SdlClipboardManager : ClipboardManager {
    override fun getText(): AnnotatedString? = SDL_GetClipboardText()?.ifEmpty { null }?.let(::AnnotatedString)

    override fun setText(annotatedString: AnnotatedString) {
        SDL_SetClipboardText(annotatedString.text)
    }
}

/** Where the system has none, SDL keeps the text for this program. */
internal object SdlPrimarySelection : PrimarySelection {
    override var text: String?
        get() = SDL_GetPrimarySelectionText()?.ifEmpty { null }
        set(value) {
            SDL_SetPrimarySelectionText(value.orEmpty())
        }
}

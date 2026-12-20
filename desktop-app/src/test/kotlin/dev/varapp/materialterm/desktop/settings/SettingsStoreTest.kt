package dev.varapp.materialterm.desktop.settings

import com.materialkolor.dynamiccolor.ColorSpec.SpecVersion
import com.materialkolor.dynamiccolor.Variant
import dev.varapp.materialterm.core.CursorShape
import dev.varapp.materialterm.core.CursorStyle
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.exists
import kotlin.io.path.isSymbolicLink
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsStoreTest {
    private val directory: Path = Files.createTempDirectory("settings")
    private val file = directory.resolve("new/settings.properties")
    private val changed = Settings(
        Theme.Dark,
        hasCustomColors = true,
        CustomColors(0x5A2F7B, 0x00FF09, Variant.CMF, contrast = -50, SpecVersion.SPEC_2021),
        "Fönt = Mono",
        20,
        85,
        CursorStyle(CursorShape.Bar, blinking = true),
        1_000,
        bell = false,
    )

    @AfterTest
    fun cleanUp() {
        directory.toFile().deleteRecursively()
    }

    @Test
    fun keepsWhatHasChanged() {
        val store = SettingsStore(file)
        assertEquals(Settings(), store.settings)
        store.save()
        assertFalse(file.exists(), "Nothing has changed")

        store.settings = changed
        store.save()
        assertEquals(changed, SettingsStore(file).settings)
        assertEquals(listOf(file), file.parent.listDirectoryEntries())

        store.settings = Settings()
        store.save()
        assertEquals(Settings(), SettingsStore(file).settings)
    }

    @Test
    fun ignoresWhatMakesNoSense() {
        file.parent.createDirectory()
        file.writeText("theme=dark\nfont.size=900\nbackground.opacity=-5\ncursor.shape=Star\ncursor.blinking=maybe\nhistory.rows=lots\nother=1\n" +
            "colors.seed=red\ncolors.style=Star\ncolors.contrast=500\ncolors.spec=1")
        assertEquals(Settings(theme = Theme.Dark, colors = CustomColors(contrast = 100), fontSize = 32, opacity = 0), SettingsStore(file).settings)
        file.writeText("theme=\\u12")
        assertEquals(Settings(), SettingsStore(file).settings)
    }

    @Test
    fun writesToWhereALinkLeads() {
        val target = directory.resolve("target")
        target.writeText("")
        val link = directory.resolve("link").createSymbolicLinkPointingTo(target)
        SettingsStore(link).apply { settings = changed }.save()
        assertTrue(link.isSymbolicLink())
        assertEquals(changed, SettingsStore(target).settings)
    }
}

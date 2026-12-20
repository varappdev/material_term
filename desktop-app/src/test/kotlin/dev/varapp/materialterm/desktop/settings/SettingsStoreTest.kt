package dev.varapp.materialterm.desktop.settings

import com.materialkolor.dynamiccolor.ColorSpec.SpecVersion
import com.materialkolor.dynamiccolor.Variant
import dev.varapp.materialterm.core.CursorShape
import dev.varapp.materialterm.core.CursorStyle
import dev.varapp.materialterm.desktop.language.Language
import dev.varapp.materialterm.desktop.language.Message
import dev.varapp.materialterm.desktop.resources.Res
import dev.varapp.materialterm.desktop.resources.in_line
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.createSymbolicLinkPointingTo
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.isSymbolicLink
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.moveTo
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class SettingsStoreTest {
    private val directory: Path = Files.createTempDirectory("settings")
    private val file = directory.resolve("new/settings.toml")
    private val changed = Settings(
        Theme.Dark,
        ColorSource.Custom,
        "my-theme",
        CustomColors(0x5A2F7B, 0x00FF09, Variant.CMF, contrast = -50, SpecVersion.SPEC_2021),
        "Fönt = Mono",
        20.5f,
        85,
        CursorStyle(CursorShape.Bar, blinking = true),
        1_000,
        bell = false,
        language = Language.TraditionalChinese,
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
        file.writeText(
            """
            theme = "DARK"
            bell = "no"
            background = 5
            other = 1
            font.size = 900
            cursor = { shape = "Star", blinking = "maybe" }
            history.rows = [1]
            colors = { seed = "red", style = "Star", contrast = 500, spec = 1 }
            """.trimIndent(),
        )
        val store = SettingsStore(file)
        assertEquals(Settings(theme = Theme.Dark, colors = CustomColors(contrast = 100), fontSize = 24f), store.settings)
        assertNull(store.problem)
    }

    @Test
    fun readsFractionalFontSizes() {
        file.parent.createDirectory()
        file.writeText("font.size = 11.25")
        assertEquals(Settings(fontSize = 11.25f), SettingsStore(file).settings)
    }

    @Test
    fun leavesTheRestOfTheFileAlone() {
        file.parent.createDirectory()
        file.writeText("# Mine\ntheme = \"dark\" # at night\n\n# Large\n[font]\nsize = 20 # points\nother = 1\n# The end\n")
        val store = SettingsStore(file)
        store.settings = store.settings.copy(fontSize = 21f)
        store.save()
        assertEquals(
            "# Mine\ntheme = \"dark\" # at night\n\n# Large\n[font]\nother = 1\n# The end\nsize = 21 # points\n",
            file.readText().trim() + "\n",
        )
    }

    @Test
    fun mergesChangesFromBothSides() {
        val store = SettingsStore(file)
        file.parent.createDirectory()
        file.writeText("theme = \"dark\"\nfont.size = 20")
        store.settings = store.settings.copy(fontSize = 10f)
        store.reload()
        assertEquals(Settings(theme = Theme.Dark, fontSize = 10f), store.settings)
        store.save()
        assertEquals(store.settings, SettingsStore(file).settings)
    }

    @Test
    fun doesNotTouchAFileWithAMistake() {
        file.parent.createDirectory()
        file.writeText("theme = \"dark\"")
        val store = SettingsStore(file)
        file.writeText("# Mine\ntheme = light")
        store.reload()
        val reason = store.problem?.arguments?.last() as Message
        assertEquals(Res.string.in_line, reason.resource)
        assertEquals(2, reason.arguments.last())
        assertEquals(Theme.Dark, store.settings.theme)
        store.settings = store.settings.copy(fontSize = 10f)
        store.save()
        assertEquals("# Mine\ntheme = light", file.readText())

        file.writeText("theme = \"light\"")
        store.reload()
        assertNull(store.problem)
        assertEquals(Settings(theme = Theme.Light, fontSize = 10f), store.settings)
    }

    @Test
    fun takesOverTheFileOfEarlierVersions() {
        file.parent.createDirectory()
        file.resolveSibling("settings.properties").writeText("theme=Dark\ncolors.seed=\\#5A2F7B\ncolors.style=CMF\nfont.size=20")
        val store = SettingsStore(file)
        val expected = Settings(theme = Theme.Dark, colors = CustomColors(0x5A2F7B, CustomColors().secondSeed, Variant.CMF), fontSize = 20f)
        assertEquals(expected, store.settings)
        store.save()
        file.resolveSibling("settings.properties").deleteExisting()
        assertEquals(expected, SettingsStore(file).settings)
    }

    @Test
    fun understandsTheColorsOfEarlierVersions() {
        file.parent.createDirectory()
        file.writeText("colors.custom = true")
        val store = SettingsStore(file)
        assertEquals(ColorSource.Custom, store.settings.colorSource)
        store.settings = store.settings.copy(colorSource = ColorSource.Material)
        store.save()
        assertEquals(ColorSource.Material, SettingsStore(file).settings.colorSource)
    }

    private fun theme(name: String) =
        "name = \"$name\"\n[dark]\nforeground = \"#FFFFFF\"\nbackground = \"#000000\"\nansi = [${"\"#112233\",".repeat(16)}]"

    @Test
    fun readsThemes() {
        val themes = file.resolveSibling("themes").createDirectories()
        themes.resolve("mine.toml").writeText(theme("Mine"))
        themes.resolve("nord.toml").writeText(theme("My Nord"))
        themes.resolve("notes.txt").writeText("Not a theme")
        val store = SettingsStore(file)
        assertNull(store.problem)
        assertEquals(builtInThemes.size + 1, store.themes.size)
        assertEquals("Mine", store.themes.find { it.id == "mine" }?.name)
        assertEquals("My Nord", store.themes.find { it.id == "nord" }?.name)

        // Keeps what it had while somebody is editing it.
        themes.resolve("mine.toml").writeText("name = \"Broken\"")
        store.reload()
        assertEquals(themes.resolve("mine.toml"), store.problem?.arguments?.first())
        assertEquals("Mine", store.themes.find { it.id == "mine" }?.name)

        themes.resolve("mine.toml").deleteExisting()
        store.reload()
        assertNull(store.problem)
        assertNull(store.themes.find { it.id == "mine" })
    }

    @Test
    fun noticesNewThemes() = runBlocking {
        val store = SettingsStore(file)
        suspend fun waitForName(name: String) = withTimeout(20.seconds) { while (store.themes.none { it.name == name }) delay(10.milliseconds) }
        val watching = launch { store.watch() }
        // So that it is watching already.
        delay(200.milliseconds)
        val theme = file.resolveSibling("themes").createDirectories().resolve("mine.toml")
        theme.writeText(theme("First"))
        waitForName("First")
        theme.writeText(theme("Second"))
        waitForName("Second")
        watching.cancelAndJoin()
    }

    @Test
    fun noticesChanges() = runBlocking {
        val target = directory.resolve("target")
        target.writeText("font.size = 20")
        file.parent.createDirectory()
        file.createSymbolicLinkPointingTo(target)
        val store = SettingsStore(file)
        suspend fun waitForSize(size: Float) = withTimeout(20.seconds) { while (store.settings.fontSize != size) delay(10.milliseconds) }
        val watching = launch { store.watch() }
        // So that it is watching already.
        delay(200.milliseconds)
        target.writeText("font.size = 21")
        waitForSize(21f)
        // Like editors that write a new file.
        directory.resolve("other").apply { writeText("font.size = 22") }.moveTo(file, overwrite = true)
        waitForSize(22f)
        file.deleteExisting()
        waitForSize(Settings().fontSize)
        watching.cancelAndJoin()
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

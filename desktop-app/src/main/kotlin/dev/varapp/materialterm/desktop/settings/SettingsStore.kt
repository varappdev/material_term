package dev.varapp.materialterm.desktop.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Properties

/** The [settings], and the [file] that they outlive the program in. */
internal class SettingsStore(private val file: Path = defaultFile()) {
    var settings by mutableStateOf(load())
    private var saved = settings

    private fun load(): Settings {
        val properties = Properties()
        try {
            Files.newBufferedReader(file).use(properties::load)
        } catch (_: NoSuchFileException) {
            // Nobody has changed anything yet.
        } catch (e: IOException) {
            System.err.println("Can't read the settings: $e")
        } catch (e: IllegalArgumentException) {
            System.err.println("Can't read the settings in $file: $e")
        }
        return Settings.from(properties)
    }

    /** Writes the settings if they have changed. */
    @Synchronized
    fun save() {
        val settings = settings
        if (settings == saved) return
        try {
            // It may be a link to where somebody keeps all of their settings.
            val target = if (Files.exists(file)) file.toRealPath() else file.toAbsolutePath()
            Files.createDirectories(target.parent)
            // Never leaves half a file behind.
            val temporary = Files.createTempFile(target.parent, "settings", ".tmp")
            try {
                Files.newBufferedWriter(temporary).use { settings.toProperties().store(it, "Material Term") }
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(temporary)
            }
            saved = settings
        } catch (e: IOException) {
            System.err.println("Can't save the settings: $e")
        }
    }

    private companion object {
        fun defaultFile(): Path {
            val system = System.getProperty("os.name")
            val home = Path.of(System.getProperty("user.home"))
            val directory = when {
                system.startsWith("Mac") -> home.resolve("Library/Application Support")
                system.startsWith("Windows") -> System.getenv("APPDATA")?.let(Path::of) ?: home.resolve("AppData/Roaming")
                // Relative ones don't count, says the specification.
                else -> System.getenv("XDG_CONFIG_HOME")?.let(Path::of)?.takeIf { it.isAbsolute } ?: home.resolve(".config")
            }
            return directory.resolve("material-term").resolve("settings.properties")
        }
    }
}

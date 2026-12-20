package dev.varapp.materialterm.desktop.settings

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.varapp.materialterm.desktop.language.Message
import dev.varapp.materialterm.desktop.resources.Res
import dev.varapp.materialterm.desktop.resources.in_line
import dev.varapp.materialterm.desktop.resources.unreadable_settings
import dev.varapp.materialterm.desktop.resources.unreadable_theme
import io.github.wasabithumb.jtoml.JToml
import io.github.wasabithumb.jtoml.except.TomlException
import io.github.wasabithumb.jtoml.except.parse.TomlLocalParseException
import io.github.wasabithumb.jtoml.value.table.TomlTable
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.StandardWatchEventKinds.ENTRY_DELETE
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import java.util.Properties
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible

/** The [settings], and the [file] that they outlive the program in. People may edit it at the same time. */
internal class SettingsStore(private val file: Path = defaultFile()) {
    var settings by mutableStateOf(Settings())

    /** Why a file can't be read, for the user. */
    var problem by mutableStateOf<Message?>(null)
        private set

    private val themeDirectory = file.resolveSibling("themes")
    private var ownThemes by mutableStateOf(emptyMap<String, ColorTheme>())

    /** By name. The user's own replace built-in ones with the same id. */
    val themes by derivedStateOf { (builtInThemes + ownThemes).values.sortedBy { it.name.lowercase() } }

    /** What the file says, as far as we know. */
    private var saved = settings

    init {
        if (Files.notExists(file)) loadProperties()
        reload()
    }

    /** Takes over the file of earlier versions. The settings count as changed, so they get saved in the new one. */
    private fun loadProperties() {
        val properties = Properties()
        try {
            Files.newBufferedReader(file.resolveSibling("settings.properties")).use(properties::load)
        } catch (_: IOException) {
            return
        } catch (_: IllegalArgumentException) {
            return
        }
        settings = Settings.from(properties::getProperty)
    }

    /** Reads the files again, but keeps what has changed here since. */
    @Synchronized
    fun reload() {
        val themeProblem = reloadThemes()
        problem = reloadSettings() ?: themeProblem
    }

    /** Returns what went wrong, like [reloadThemes]. */
    private fun reloadSettings(): Message? {
        val table = try {
            read()
        } catch (e: IOException) {
            return Message(Res.string.unreadable_settings, file, e)
        } catch (e: TomlException) {
            return Message(Res.string.unreadable_settings, file, e.describe())
        }
        val changes = changes(settings)
        saved = Settings.from(table::text)
        settings = Settings.from { changes[it]?.toString() ?: table.text(it) }
        return null
    }

    private fun reloadThemes(): Message? {
        var problem: Message? = null
        val themes = mutableMapOf<String, ColorTheme>()
        for (path in themeFiles()) {
            val id = path.nameWithoutExtension
            fun fail(reason: Any) {
                problem = Message(Res.string.unreadable_theme, path, reason)
                // It is probably still being edited.
                ownThemes[id]?.let { themes[id] = it }
            }
            try {
                themes[id] = ColorTheme.parse(id, Files.readString(path))
            } catch (_: NoSuchFileException) {
                // Deleted just now, or a link that leads nowhere.
            } catch (e: IOException) {
                fail(e)
            } catch (e: TomlException) {
                fail(e.describe())
            } catch (e: ThemeException) {
                fail(e.reason)
            }
        }
        ownThemes = themes
        return problem
    }

    private fun themeFiles(): List<Path> = try {
        themeDirectory.listDirectoryEntries("*.toml").sorted()
    } catch (_: IOException) {
        // Most people have none.
        emptyList()
    }

    /** Calls [reload] on the caller's thread whenever somebody changes the files. */
    suspend fun watch() {
        try {
            FileSystems.getDefault().newWatchService().use { service ->
                while (true) {
                    for (directory in directories()) {
                        directory.register(service, ENTRY_CREATE, ENTRY_MODIFY, ENTRY_DELETE)
                    }
                    // After that, to miss nothing in between.
                    reload()
                    val first = runInterruptible(Dispatchers.IO) { service.take() }
                    // Some editors empty the file before they write it.
                    delay(50.milliseconds)
                    for (key in generateSequence(first) { service.poll() }) {
                        key.pollEvents()
                        key.reset()
                    }
                }
            }
        } catch (e: IOException) {
            System.err.println("Can't watch the settings: $e")
        }
    }

    /** Where the files are, and where they really are if they are links. */
    private fun directories(): Set<Path> {
        val parent = file.toAbsolutePath().parent
        Files.createDirectories(parent)
        val links = themeFiles().plusElement(file).filter(Files::exists).map { it.toRealPath().parent }
        return setOfNotNull(parent, themeDirectory.takeIf(Files::isDirectory)) + links
    }

    /** Writes the settings if they have changed, and leaves everything else in the file as it is. */
    @Synchronized
    fun save() {
        val settings = settings
        val changes = changes(settings)
        if (changes.isEmpty()) return
        try {
            val exists = Files.exists(file)
            val table = read()
            // A new file shows all there is to set.
            for ((key, value) in if (exists) changes else settings.toMap()) table.replace(key, value)
            // It may be a link to where somebody keeps all of their settings.
            val target = if (exists) file.toRealPath() else file.toAbsolutePath()
            Files.createDirectories(target.parent)
            // Never leaves half a file behind.
            val temporary = Files.createTempFile(target.parent, "settings", ".tmp")
            try {
                Files.writeString(temporary, toml.writeToString(table))
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(temporary)
            }
            saved = settings
        } catch (e: IOException) {
            System.err.println("Can't save the settings: $e")
        } catch (e: TomlException) {
            // Somebody is still editing it, and wouldn't want to lose that.
            System.err.println("Can't save the settings, because those in $file have a mistake: ${e.message}")
        }
    }

    private fun changes(settings: Settings): Map<String, Any> {
        val before = saved.toMap()
        return settings.toMap().filter { (key, value) -> value != before[key] }
    }

    private fun read(): TomlTable = try {
        toml.readFromString(Files.readString(file))
    } catch (_: NoSuchFileException) {
        // Nobody has changed anything yet.
        TomlTable.create()
    }

    private companion object {
        val toml: JToml = JToml.jToml()

        fun defaultFile(): Path {
            val system = System.getProperty("os.name")
            val home = Path.of(System.getProperty("user.home"))
            val directory = when {
                system.startsWith("Mac") -> home.resolve("Library/Application Support")
                system.startsWith("Windows") -> System.getenv("APPDATA")?.let(Path::of) ?: home.resolve("AppData/Roaming")
                // Relative ones don't count, says the specification.
                else -> System.getenv("XDG_CONFIG_HOME")?.let(Path::of)?.takeIf { it.isAbsolute } ?: home.resolve(".config")
            }
            return directory.resolve("material-term").resolve("settings.toml")
        }
    }
}

private fun TomlException.describe(): Any = when {
    this !is TomlLocalParseException -> message ?: toString()
    // It counts from 0, and is already past the line if that ended too early.
    columnNumber == 0 -> rawMessage.orEmpty()
    else -> Message(Res.string.in_line, rawMessage, lineNumber + 1)
}

internal fun TomlTable.text(key: String): String? = get(key)?.takeIf { it.isPrimitive }?.asPrimitive()?.asString()

/** Like `put`, but keeps the comments. */
private fun TomlTable.replace(key: String, value: Any) {
    val comments = get(key)?.comments()?.all().orEmpty()
    when (value) {
        is Boolean -> put(key, value)
        is Int -> put(key, value)
        else -> put(key, value.toString())
    }
    get(key)?.comments()?.let { comments.forEach(it::add) }
}

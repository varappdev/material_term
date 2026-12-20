package dev.varapp.materialterm.desktop

import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64

internal data class ShellStart(val command: List<String>, val environment: Map<String, String>)

/**
 * Lets bash, zsh, fish and PowerShell load our script from [scripts] along with the user's own files, so that their
 * cursor follows the settings. Leaves other programs alone, and shells with options, which may be there to run something.
 */
internal fun integrateShell(
    command: List<String>,
    environment: Map<String, String>,
    isCursorBlinking: Boolean,
    scripts: Path? = shellScripts(),
): ShellStart {
    val unchanged = ShellStart(command, environment)
    val options = command.drop(1)
    val isLogin = options == listOf("-l")
    if (scripts == null || options.isNotEmpty() && !isLogin && options != listOf("-NoLogo")) return unchanged

    /** Puts [value] into a variable, and what was there where the script finds it. */
    fun replace(name: String, value: String) = buildMap {
        putAll(environment)
        remove("MATERIAL_TERM_$name")
        environment[name]?.let { put("MATERIAL_TERM_$name", it) }
        put(name, value)
    }
    return when (command.first().substringAfterLast('/').substringAfterLast('\\').removeSuffix(".exe")) {
        // A login shell ignores this option, and has no other way that keeps the user's files working.
        "bash" -> if (isLogin) unchanged else ShellStart(command + listOf("--rcfile", "$scripts/bash/bashrc"), environment)
        "zsh" -> ShellStart(command, replace("ZDOTDIR", "$scripts/zsh"))
        "fish" -> {
            // What an empty one stands for.
            val others = environment["XDG_DATA_DIRS"].orEmpty().ifEmpty { "/usr/local/share:/usr/share" }
            ShellStart(
                command,
                replace("XDG_DATA_DIRS", "$scripts:$others") + ("MATERIAL_TERM_CURSOR_BLINKING" to "$isCursorBlinking"),
            )
        }
        "pwsh", "powershell" -> {
            // Windows doesn't run scripts from files unless the user allows it. The encoding avoids all quoting.
            val script = Files.readString(scripts.resolve("powershell/material-term.ps1"))
            val encoded = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
            ShellStart(command + listOf("-NoExit", "-EncodedCommand", encoded), environment)
        }
        else -> unchanged
    }
}

/** Null if the app runs without its files, for example from an IDE. */
private fun shellScripts(): Path? =
    System.getProperty("compose.application.resources.dir")?.let { Path.of(it, "shell-integration") }?.takeIf(Files::isDirectory)

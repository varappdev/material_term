package dev.varapp.materialterm.desktop

import dev.varapp.materialterm.core.CursorShape
import dev.varapp.materialterm.core.CursorStyle
import dev.varapp.materialterm.core.TerminalFrame
import dev.varapp.materialterm.core.TerminalSession
import dev.varapp.materialterm.core.TerminalSize
import dev.varapp.materialterm.pty.PtyConnector
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assume.assumeTrue

/** Runs the real shells, as far as they are installed. */
class ShellIntegrationTest {
    private val home: Path = Files.createTempDirectory("home")
    private val scripts = Path.of("resources/common/shell-integration").toAbsolutePath()
    private val setting = CursorStyle(CursorShape.Bar, blinking = true)

    @AfterTest
    fun cleanUp() {
        home.toFile().deleteRecursively()
    }

    private fun environment(vararg extra: Pair<String, String>) =
        mapOf("HOME" to "$home", "PATH" to System.getenv("PATH"), "LANG" to "C.UTF-8") + extra

    private fun run(shell: String, environment: Map<String, String>, test: suspend TerminalSession.() -> Unit) {
        val directories = System.getenv("PATH").split(':')
        assumeTrue("$shell is not installed", directories.any { Files.isExecutable(Path.of(it, shell)) })
        val start = integrateShell(listOf(shell), environment, isCursorBlinking = true, scripts)
        runBlocking {
            val session = TerminalSession(
                CoroutineScope(Dispatchers.Default),
                PtyConnector(start.command, "$home", start.environment),
            )
            session.setCursorStyle(setting)
            session.resize(TerminalSize(100, 24))
            try {
                session.test()
            } finally {
                session.close()
            }
        }
    }

    private val TerminalFrame.text get() = lines.joinToString("\n") { line -> (0 until line.length).joinToString("") { line.textAt(it) } }
    private val TerminalFrame.cursorStyle get() = cursor?.let { CursorStyle(it.shape, it.blinking) }

    private suspend fun TerminalSession.await(what: String, condition: (TerminalFrame) -> Boolean) {
        withTimeoutOrNull(15.seconds) { frames.first(condition) }
            ?: error("No $what, but ${frames.value.cursorStyle} and:\n${frames.value.text.trimEnd()}")
    }

    /** The quotes keep the typed command from looking like its output. */
    private suspend fun TerminalSession.returnsToTheSetting(output: String, variables: String) {
        await("prompt") { "ready>" in it.text }
        type("printf '\\033[4 q\\033]9;4;3\\007'; sleep 0.5; echo \"do\"ne $variables\r")
        assertNotNull(withTimeoutOrNull(15.seconds) { progress.first { it != null } }, "The progress didn't show")
        await("output") { "done $output" in it.text }
        await("cursor of the settings") { it.cursorStyle == setting && it.text.trimEnd().endsWith("ready>") }
        forgetsTheProgress()
    }

    private suspend fun TerminalSession.forgetsTheProgress() {
        withTimeoutOrNull(15.seconds) { progress.first { it == null } } ?: assertNull(progress.value, "The progress stayed")
    }

    @Test
    fun bashReturnsToTheSetting() {
        home.resolve(".bashrc").writeText("PS1='ready> '; PROMPT_COMMAND='OWN=yes;'")
        run("bash", environment()) { returnsToTheSetting("yes", "\$OWN") }
    }

    @Test
    fun zshReturnsToTheSetting() {
        home.resolve(".zshenv").writeText("OWN=env")
        home.resolve(".zshrc").writeText("PS1='ready> '; OWN=\$OWN-rc")
        run("zsh", environment()) { returnsToTheSetting("env-rc unset", "\$OWN \${ZDOTDIR-unset}") }
    }

    @Test
    fun zshKeepsItsDirectory() {
        val own = home.resolve("own")
        own.resolve(".zshrc").createParentDirectories().writeText("PS1='ready> '")
        run("zsh", environment("ZDOTDIR" to "$own")) { returnsToTheSetting("$own", "\$ZDOTDIR") }
    }

    private fun configureFish(text: String) {
        home.resolve(".config/fish/config.fish").createParentDirectories()
            .writeText("set -g fish_greeting\nfunction fish_prompt; echo -n 'ready> '; end\n$text\n")
    }

    @Test
    fun fishReturnsToTheSetting() {
        configureFish("")
        // Other scripts of the system may add to it.
        val directories = "(string match -rq '^(?!.*shell-integration).*/own/share' -- \"\$XDG_DATA_DIRS\"; and echo kept; or echo lost)"
        run("fish", environment("XDG_DATA_DIRS" to "/own/share:/usr/share")) { returnsToTheSetting("kept", directories) }
    }

    @Test
    fun fishBlinksInViMode() {
        configureFish("fish_vi_key_bindings")
        run("fish", environment()) {
            // Tells the bar of fish from that of the settings.
            setCursorStyle(CursorStyle(CursorShape.Block, blinking = true))
            await("blinking bar at the first prompt") { "ready>" in it.text && it.cursorStyle == setting }
            setCursorStyle(setting)
            returnsToTheSetting("insert", "\$fish_bind_mode")
        }
    }

    @Test
    fun fishKeepsTheCursorOfTheUser() {
        configureFish("set -g fish_key_bindings fish_vi_key_bindings; set -g fish_cursor_insert underscore")
        run("fish", environment()) {
            await("own cursor") { "ready>" in it.text && it.cursorStyle == CursorStyle(CursorShape.Underline, blinking = false) }
        }
    }

    @Test
    fun powerShellReturnsToTheSetting() {
        home.resolve(".config/powershell/Microsoft.PowerShell_profile.ps1").createParentDirectories()
            .writeText("\$OWN = 'yes'\nfunction prompt { if (\$?) { 'good ready> ' } else { 'bad ready> ' } }")
        run("pwsh", environment()) {
            await("prompt") { "good ready>" in it.text }
            type("[Console]::Write(\"\$([char]27)[4 q\$([char]27)]9;4;3\$([char]7)\"); Start-Sleep 0.5; 'do' + \"ne \$OWN\"; Get-Item /missing\r")
            assertNotNull(withTimeoutOrNull(15.seconds) { progress.first { it != null } }, "The progress didn't show")
            await("output") { "done yes" in it.text }
            // The prompt of the user still learns how the command went.
            await("cursor of the settings") { it.cursorStyle == setting && it.text.trimEnd().endsWith("bad ready>") }
            forgetsTheProgress()
        }
    }

    @Test
    fun knowsPowerShellOnWindows() {
        for (shell in listOf("powershell.exe", "C:\\Program Files\\PowerShell\\7\\pwsh.exe")) {
            val start = integrateShell(listOf(shell, "-NoLogo"), environment(), isCursorBlinking = true, scripts)
            assertEquals(listOf(shell, "-NoLogo", "-NoExit", "-EncodedCommand"), start.command.dropLast(1))
        }
    }

    @Test
    fun leavesOtherCommandsAlone() {
        for (command in listOf(listOf("htop"), listOf("bash", "-c", "ls"), listOf("bash", "-l"), listOf("pwsh", "-Command", "ls"), listOf("/usr/bin/fish", "-c", "ls"))) {
            val environment = environment()
            assertEquals(ShellStart(command, environment), integrateShell(command, environment, isCursorBlinking = true, scripts))
        }
    }
}

package dev.varapp.materialterm.desktop

import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.net.URISyntaxException

/** Opens the address with the program that the user has chosen for it. Does nothing if there is none. */
internal fun openLink(address: String) {
    try {
        val uri = URI(address)
        val target = if (uri.scheme.equals("file", ignoreCase = true)) localFile(uri)?.path ?: return else address
        // Not through AWT, which would start its own event loop beside the one of the window.
        val system = System.getProperty("os.name")
        val command = when {
            system.startsWith("Mac") -> listOf("open", target)
            system.startsWith("Windows") -> listOf("rundll32", "url.dll,FileProtocolHandler", target)
            else -> listOf("xdg-open", target)
        }
        ProcessBuilder(command)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
    } catch (e: URISyntaxException) {
        System.err.println("Not an address: $address")
    } catch (e: IOException) {
        System.err.println("Can't open $address: ${e.message}")
    }
}

/** Null if the file is on another computer, as `ls --hyperlink` writes it through SSH, or doesn't exist. */
private fun localFile(uri: URI): File? {
    val host = uri.host.orEmpty()
    if (host.isNotEmpty() && host != "localhost" && host != InetAddress.getLocalHost().hostName) return null
    val file = File(uri.path ?: return null)
    // A click shouldn't run a program. Show where it is instead.
    val isProgram = file.isFile && (file.canExecute() || file.extension.lowercase() in PROGRAMS)
    return (if (isProgram) file.parentFile else file).takeIf { it.exists() }
}

private val PROGRAMS = setOf("desktop", "jar", "exe", "msi", "bat", "cmd", "com", "lnk", "ps1", "vbs", "app", "command")

package dev.varapp.materialterm.pty

import dev.varapp.materialterm.core.ImageLocation
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/** Reads the images that programs on this computer leave in files. The names may come from a server on the other end of SSH. */
internal object ImageFiles {
    private const val MARK = "tty-graphics-protocol"
    private val sharedMemory = Path.of("/dev/shm")

    /** Where reading can do something, or where the system tells about itself. */
    private val forbidden = listOf("/proc", "/sys", "/dev", "/run").map(Path::of)
    private val temporary = listOfNotNull("/tmp", "/var/tmp", "/dev/shm", System.getenv("TMPDIR"), System.getProperty("java.io.tmpdir"))

    /** Null if there is nothing to read, or if it shouldn't be read. */
    fun read(location: ImageLocation, name: String, offset: Long, maxLength: Int): ByteArray? = try {
        val path = find(location, name)
        val bytes = path?.let { readFile(it, offset, maxLength) }
        if (path != null && location != ImageLocation.File && mayDelete(location, path)) Files.deleteIfExists(path)
        bytes
    } catch (_: IOException) {
        null
    } catch (_: InvalidPathException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private fun find(location: ImageLocation, name: String): Path? {
        val path = if (location == ImageLocation.SharedMemory) {
            // On Linux these objects are files. Elsewhere Java can't open them.
            val file = name.removePrefix("/")
            if (file.isEmpty() || '/' in file || file == "." || file == ".." || !Files.isDirectory(sharedMemory)) return null
            sharedMemory.resolve(file)
        } else {
            Path.of(name)
        }
        if (!path.isAbsolute) return null
        // Not the name, because that could be a link to anything.
        val real = path.toRealPath()
        val isForbidden = forbidden.any(real::startsWith) && !real.startsWith(sharedMemory)
        return real.takeIf { !isForbidden && Files.isRegularFile(it) }
    }

    /** The emulator can't tell whether the file was made for it, so it has to look like that. */
    private fun mayDelete(location: ImageLocation, path: Path): Boolean = location == ImageLocation.SharedMemory ||
        MARK in path.toString() && temporary.any { isInside(path, it) }

    private fun isInside(path: Path, directory: String) = try {
        path.startsWith(Path.of(directory).toRealPath())
    } catch (_: IOException) {
        false
    }

    private fun readFile(path: Path, offset: Long, maxLength: Int): ByteArray? = FileChannel.open(path).use { channel ->
        val length = (channel.size() - offset).coerceAtMost(maxLength.toLong())
        if (length <= 0) return null
        val buffer = ByteBuffer.allocate(length.toInt())
        while (buffer.hasRemaining()) if (channel.read(buffer, offset + buffer.position()) < 0) return null
        buffer.array()
    }
}

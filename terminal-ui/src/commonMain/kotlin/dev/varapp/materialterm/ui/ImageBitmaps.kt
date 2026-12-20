package dev.varapp.materialterm.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.decodeToImageBitmap
import dev.varapp.materialterm.core.ImagePlacement
import dev.varapp.materialterm.core.TerminalImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Keeps the images in view in a form that can be drawn. */
internal class ImageBitmaps {
    private var bitmaps = emptyMap<TerminalImage, ImageBitmap>()

    val isEmpty: Boolean get() = bitmaps.isEmpty()

    operator fun get(image: TerminalImage): ImageBitmap? = bitmaps[image]

    /** Prepares what [placements] need, away from the thread that draws. Forgets the others. */
    suspend fun load(placements: List<ImagePlacement>) {
        if (placements.isEmpty()) {
            if (bitmaps.isNotEmpty()) bitmaps = emptyMap()
            return
        }
        var hasMissing = false
        for (index in placements.indices) {
            if (placements[index].image !in bitmaps) {
                hasMissing = true
                break
            }
        }
        if (!hasMissing && allUsedBy(placements)) return
        val images = placements.mapTo(LinkedHashSet()) { it.image }
        val missing = if (hasMissing) images.filter { it !in bitmaps } else emptyList()
        val loaded = if (missing.isEmpty()) emptyMap() else withContext(Dispatchers.Default) { missing.associateWith { it.toImageBitmap() } }
        bitmaps = images.associateWith { bitmaps[it] ?: loaded.getValue(it) }
    }

    private fun allUsedBy(placements: List<ImagePlacement>): Boolean {
        for (image in bitmaps.keys) {
            var found = false
            for (index in placements.indices) {
                if (placements[index].image === image) {
                    found = true
                    break
                }
            }
            if (!found) return false
        }
        return true
    }
}

/** Compose has no common way to make an image of pixels, but it can read files. BMP is the one without compression. */
private fun TerminalImage.toImageBitmap(): ImageBitmap {
    val headerSize = 14 + 108
    val file = ByteArray(headerSize + width * height * 4)
    var position = 0
    fun put(vararg values: Int) {
        for (value in values) repeat(4) { file[position++] = (value ushr (8 * it)).toByte() }
    }
    file[position++] = 'B'.code.toByte()
    file[position++] = 'M'.code.toByte()
    put(file.size, 0, headerSize)
    // A negative height puts the first row at the top. The colours have 32 bits, and their places follow.
    put(108, width, -height, 1 or (32 shl 16), 3, 0, 0, 0, 0, 0)
    put(0xFF0000, 0xFF00, 0xFF, 0xFF shl 24, SRGB)
    position = headerSize
    for (y in 0 until height) {
        for (x in 0 until width) {
            val argb = argbAt(x, y)
            file[position] = argb.toByte()
            file[position + 1] = (argb ushr 8).toByte()
            file[position + 2] = (argb ushr 16).toByte()
            file[position + 3] = (argb ushr 24).toByte()
            position += 4
        }
    }
    return file.decodeToImageBitmap()
}

private const val SRGB = 0x73524742

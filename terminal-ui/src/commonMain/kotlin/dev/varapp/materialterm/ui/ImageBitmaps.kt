package dev.varapp.materialterm.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.decodeToImageBitmap
import dev.varapp.materialterm.core.ImagePlacement
import dev.varapp.materialterm.core.TerminalImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Keeps the images in view in a form that can be drawn, with a bounded LRU cache so looping animations stay warm. */
internal class ImageBitmaps(
    private val createBitmap: (TerminalImage) -> ImageBitmap = ::defaultImageBitmap,
) {
    private val cache = LinkedHashMap<TerminalImage, ImageBitmap>()
    private var cachedBytes = 0L

    val isEmpty: Boolean get() = cache.isEmpty()

    operator fun get(image: TerminalImage): ImageBitmap? = cache[image]

    /** Prepares what [placements] need, away from the thread that draws. Evicts older unused bitmaps above budget. */
    suspend fun load(placements: List<ImagePlacement>) {
        if (placements.isEmpty()) {
            if (cache.isNotEmpty()) {
                cache.clear()
                cachedBytes = 0L
            }
            return
        }
        var missing: LinkedHashSet<TerminalImage>? = null
        for (index in placements.indices) {
            val image = placements[index].image
            if (image !in cache) {
                if (missing == null) missing = LinkedHashSet()
                missing += image
            }
        }
        if (missing != null) {
            val toLoad = missing
            val loaded = withContext(Dispatchers.Default) {
                toLoad.associateWith(createBitmap)
            }
            for ((image, bitmap) in loaded) {
                if (cache.put(image, bitmap) == null) cachedBytes += imageBytes(image)
            }
        }
        // Promote currently visible entries so eviction always drops the least recently shown images first.
        if (cachedBytes > MAX_CACHED_BYTES) {
            val active = HashSet<TerminalImage>(placements.size * 2 + 1)
            for (index in placements.indices) {
                val image = placements[index].image
                if (active.add(image)) {
                    cache.remove(image)?.let { cache[image] = it }
                }
            }
            val iterator = cache.entries.iterator()
            while (cachedBytes > MAX_CACHED_BYTES && iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key !in active) {
                    iterator.remove()
                    cachedBytes -= imageBytes(entry.key)
                }
            }
        }
    }

    private fun imageBytes(image: TerminalImage): Long = image.width.toLong() * image.height * 4

    private companion object {
        const val MAX_CACHED_BYTES = 64L * 1024 * 1024
    }
}

/** Compose has no common way to make an image of pixels, but it can read files. BMP is the one without compression. */
internal fun defaultImageBitmap(image: TerminalImage): ImageBitmap {
    val headerSize = 14 + 108
    val file = ByteArray(headerSize + image.width * image.height * 4)
    var position = 0
    fun put(vararg values: Int) {
        for (value in values) repeat(4) { file[position++] = (value ushr (8 * it)).toByte() }
    }
    file[position++] = 'B'.code.toByte()
    file[position++] = 'M'.code.toByte()
    put(file.size, 0, headerSize)
    // A negative height puts the first row at the top. The colours have 32 bits, and their places follow.
    put(108, image.width, -image.height, 1 or (32 shl 16), 3, 0, 0, 0, 0, 0)
    put(0xFF0000, 0xFF00, 0xFF, 0xFF shl 24, SRGB)
    image.copyRgbaTo(file, headerSize)
    // BMP expects BGRA byte order; swap R and B in place.
    var p = headerSize
    val end = file.size
    while (p < end) {
        val r = file[p]
        file[p] = file[p + 2]
        file[p + 2] = r
        p += 4
    }
    return file.decodeToImageBitmap()
}

private const val SRGB = 0x73524742

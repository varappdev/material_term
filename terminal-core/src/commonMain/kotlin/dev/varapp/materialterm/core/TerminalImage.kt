package dev.varapp.materialterm.core

/**
 * A picture that a program shows. It never changes, so whoever draws it can cache by identity: as long as the program
 * doesn't replace the picture, it is the same object in the next [TerminalFrame].
 */
class TerminalImage internal constructor(val width: Int, val height: Int, internal val rgba: ByteArray) {
    internal constructor(pixels: Pixels) : this(pixels.width, pixels.height, pixels.rgba)

    /** The colour as 0xAARRGGBB in sRGB, not multiplied by its alpha. */
    fun argbAt(x: Int, y: Int): Int {
        val offset = (y * width + x) * 4
        return ((rgba[offset + 3].toInt() and 0xFF) shl 24) or
            ((rgba[offset].toInt() and 0xFF) shl 16) or
            ((rgba[offset + 1].toInt() and 0xFF) shl 8) or
            (rgba[offset + 2].toInt() and 0xFF)
    }

    /** Copies all pixels as unpremultiplied RGBA bytes (4 per pixel, row by row) into [destination] starting at [offset]. */
    fun copyRgbaTo(destination: ByteArray, offset: Int = 0) {
        rgba.copyInto(destination, offset, 0, width * height * 4)
    }
}

/** A rectangle in pixels. */
data class PixelRect(val x: Int, val y: Int, val width: Int, val height: Int)

/** A rectangle of cells, without [toRow] and [toColumn] themselves. */
data class CellRect(val fromRow: Int, val toRow: Int, val fromColumn: Int, val toColumn: Int)

/** Where to draw a [TerminalImage]: scale [source] to [target], and only show what is in [cells]. */
class ImagePlacement internal constructor(
    val image: TerminalImage,
    /** The part of the image to show. */
    val source: PixelRect,
    /** Counts from the first cell in view, and may begin or end outside of it. */
    val target: PixelRect,
    val cells: CellRect,
    /** Those with a higher one cover the others. */
    val z: Int,
) {
    val layer: ImageLayer
        get() = if (z < Int.MIN_VALUE / 2) ImageLayer.BelowBackground else if (z < 0) ImageLayer.BelowText else ImageLayer.AboveText
}

enum class ImageLayer {
    /** Only visible where cells have the default background. */
    BelowBackground,
    BelowText,
    AboveText,
}

/** How programs can tell where an image is, if they run on the same computer and don't want to send it. */
enum class ImageLocation {
    File,

    /** Should be deleted after reading it, if that is safe. */
    TemporaryFile,

    /** An object of `shm_open`. Should be deleted after reading it. */
    SharedMemory,
}

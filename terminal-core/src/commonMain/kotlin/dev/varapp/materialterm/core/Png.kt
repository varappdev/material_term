package dev.varapp.materialterm.core

import kotlin.math.abs

/** An image with 0xAARRGGBB for each pixel, row by row. The colours aren't multiplied by the alpha. */
internal class Pixels(val width: Int, val height: Int, val argb: IntArray = IntArray(width * height))

/**
 * Reads a PNG of at most [maxPixels]. The emulator does this itself because it has to tell the program how that went,
 * and needs the size to know where the cursor goes.
 */
internal fun decodePng(data: ByteArray, maxSide: Int, maxPixels: Int): Pixels {
    try {
        return PngReader(data, maxSide, maxPixels).read()
    } catch (_: IndexOutOfBoundsException) {
        throw CorruptDataException("The PNG ends too early")
    }
}

private class PngReader(private val data: ByteArray, private val maxSide: Int, private val maxPixels: Int) {
    private var width = 0
    private var height = 0
    private var depth = 0
    private var type = 0
    private var isInterlaced = false
    private var palette = IntArray(0)

    /** The one colour that is transparent in an image without alpha, or -1. */
    private val transparent = intArrayOf(-1, -1, -1)
    private val channels
        get() = when (type) {
            RGB -> 3
            GREY_ALPHA -> 2
            RGBA -> 4
            else -> 1
        }

    fun read(): Pixels {
        for ((index, byte) in SIGNATURE.withIndex()) if (byteAt(index) != byte) fail("Not a PNG")
        var packed = ByteArray(data.size)
        var packedSize = 0
        var position = SIGNATURE.size
        while (true) {
            val length = intAt(position)
            val start = position + 8
            if (length < 0 || length > data.size - start) fail("The PNG ends too early")
            when (intAt(position + 4)) {
                IHDR -> readHeader(start)
                PLTE -> palette = IntArray(length / 3) { OPAQUE or (intAt(start + it * 3 - 1) and 0xFFFFFF) }
                TRNS -> readTransparency(start, length)
                IDAT -> {
                    data.copyInto(packed, packedSize, start, start + length)
                    packedSize += length
                }
                IEND -> break
            }
            position = start + length + 4
            // Some writers forget the end.
            if (position >= data.size) break
        }
        if (width == 0) fail("The PNG has no header")

        val passes = if (isInterlaced) PASSES else listOf(Pass(0, 0, 1, 1))
        val size = passes.sumOf { (it.rowSize() + 1L) * it.rows() }
        if (size > Int.MAX_VALUE - 16) fail("The PNG is too large")
        val rows = inflate(packed, size.toInt(), size.toInt(), packedSize)
        if (rows.size < size) fail("The PNG ends too early")
        val pixels = Pixels(width, height)
        var offset = 0
        for (pass in passes) offset = readPass(pass, rows, offset, pixels)
        return pixels
    }

    private fun readHeader(start: Int) {
        width = intAt(start)
        height = intAt(start + 4)
        if (width !in 1..maxSide || height !in 1..maxSide || width.toLong() * height > maxPixels) fail("The PNG is too large")
        depth = byteAt(start + 8)
        type = byteAt(start + 9)
        isInterlaced = byteAt(start + 12) == 1
        val isValid = when (type) {
            GREY -> depth in listOf(1, 2, 4, 8, 16)
            INDEXED -> depth in listOf(1, 2, 4, 8)
            RGB, GREY_ALPHA, RGBA -> depth == 8 || depth == 16
            else -> false
        }
        if (!isValid) fail("Unknown kind of PNG")
    }

    private fun readTransparency(start: Int, length: Int) {
        if (type == INDEXED) {
            for (index in 0 until minOf(length, palette.size)) {
                palette[index] = (palette[index] and 0xFFFFFF) or (byteAt(start + index) shl 24)
            }
        } else {
            for (index in 0 until minOf(length / 2, 3)) {
                transparent[index] = (byteAt(start + index * 2) shl 8) or byteAt(start + index * 2 + 1)
            }
        }
    }

    /** Every [stepX]th pixel of every [stepY]th row. */
    private class Pass(val x: Int, val y: Int, val stepX: Int, val stepY: Int)

    private fun Pass.columns() = (width - x + stepX - 1) / stepX
    private fun Pass.rowSize() = (columns().toLong() * channels * depth + 7) / 8
    private fun Pass.rows() = if (columns() <= 0) 0 else (height - y + stepY - 1) / stepY

    private fun readPass(pass: Pass, rows: ByteArray, start: Int, pixels: Pixels): Int {
        val columns = pass.columns()
        val rowSize = pass.rowSize().toInt()
        var row = start
        for (index in 0 until pass.rows()) {
            unfilter(rows, row + 1, rowSize, if (index == 0) -1 else row - rowSize)
            readRow(rows, row + 1, columns, pixels.argb, (pass.y + index * pass.stepY) * width + pass.x, pass.stepX)
            row += rowSize + 1
        }
        return row
    }

    /** Rows hold differences to the pixel on the left, the row [above], or both. */
    private fun unfilter(rows: ByteArray, start: Int, size: Int, above: Int) {
        val distance = (channels * depth + 7) / 8
        when (rows[start - 1].toInt()) {
            0 -> return
            1 -> for (index in distance until size) {
                rows[start + index] = (rows[start + index] + (rows[start + index - distance].toInt() and 0xFF)).toByte()
            }
            2 -> if (above >= 0) {
                for (index in 0 until size) {
                    rows[start + index] = (rows[start + index] + (rows[above + index].toInt() and 0xFF)).toByte()
                }
            }
            3 -> {
                for (index in 0 until minOf(distance, size)) {
                    val up = if (above >= 0) rows[above + index].toInt() and 0xFF else 0
                    rows[start + index] = (rows[start + index] + (up ushr 1)).toByte()
                }
                if (above >= 0) {
                    for (index in distance until size) {
                        val left = rows[start + index - distance].toInt() and 0xFF
                        val up = rows[above + index].toInt() and 0xFF
                        rows[start + index] = (rows[start + index] + ((left + up) ushr 1)).toByte()
                    }
                } else {
                    for (index in distance until size) {
                        val left = rows[start + index - distance].toInt() and 0xFF
                        rows[start + index] = (rows[start + index] + (left ushr 1)).toByte()
                    }
                }
            }
            4 -> {
                for (index in 0 until minOf(distance, size)) {
                    val up = if (above >= 0) rows[above + index].toInt() and 0xFF else 0
                    rows[start + index] = (rows[start + index] + up).toByte()
                }
                if (above >= 0) {
                    for (index in distance until size) {
                        val left = rows[start + index - distance].toInt() and 0xFF
                        val up = rows[above + index].toInt() and 0xFF
                        val corner = rows[above + index - distance].toInt() and 0xFF
                        val toLeft = abs(up - corner)
                        val toUp = abs(left - corner)
                        val toCorner = abs(left + up - 2 * corner)
                        val prediction = if (toLeft <= toUp && toLeft <= toCorner) left else if (toUp <= toCorner) up else corner
                        rows[start + index] = (rows[start + index] + prediction).toByte()
                    }
                } else {
                    for (index in distance until size) {
                        val left = rows[start + index - distance].toInt() and 0xFF
                        rows[start + index] = (rows[start + index] + left).toByte()
                    }
                }
            }
            else -> fail("Unknown filter")
        }
    }

    private fun readRow(rows: ByteArray, start: Int, columns: Int, argb: IntArray, first: Int, step: Int) {
        fun byte(index: Int) = rows[start + index].toInt() and 0xFF
        var target = first
        if (depth == 8 && (type == RGBA || type == RGB && transparent[0] < 0)) {
            val size = channels
            for (column in 0 until columns) {
                val index = column * size
                val alpha = if (size == 4) byte(index + 3) else 0xFF
                argb[target] = (alpha shl 24) or (byte(index) shl 16) or (byte(index + 1) shl 8) or byte(index + 2)
                target += step
            }
            return
        }
        /** At full depth. */
        fun sample(index: Int) = when (depth) {
            16 -> (byte(index * 2) shl 8) or byte(index * 2 + 1)
            8 -> byte(index)
            else -> (byte(index * depth / 8) ushr (8 - depth - index * depth % 8)) and ((1 shl depth) - 1)
        }
        fun scaled(sample: Int) = if (depth == 16) sample ushr 8 else sample * 255 / ((1 shl depth) - 1)
        for (column in 0 until columns) {
            val index = column * channels
            val value = sample(index)
            argb[target] = when (type) {
                INDEXED -> if (value < palette.size) palette[value] else fail("Unknown colour")
                GREY, GREY_ALPHA -> {
                    val alpha = if (type == GREY_ALPHA) scaled(sample(index + 1)) else if (value == transparent[0]) 0 else 0xFF
                    (alpha shl 24) or (scaled(value) * 0x010101)
                }
                else -> {
                    val green = sample(index + 1)
                    val blue = sample(index + 2)
                    val isTransparent = value == transparent[0] && green == transparent[1] && blue == transparent[2]
                    val alpha = if (type == RGBA) scaled(sample(index + 3)) else if (isTransparent) 0 else 0xFF
                    (alpha shl 24) or (scaled(value) shl 16) or (scaled(green) shl 8) or scaled(blue)
                }
            }
            target += step
        }
    }

    private fun byteAt(index: Int) = data[index].toInt() and 0xFF
    private fun intAt(index: Int) =
        (byteAt(index) shl 24) or (byteAt(index + 1) shl 16) or (byteAt(index + 2) shl 8) or byteAt(index + 3)

    private fun fail(message: String): Nothing = throw CorruptDataException(message)

    private companion object {
        val SIGNATURE = intArrayOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        const val IHDR = 0x49484452
        const val PLTE = 0x504C5445
        const val TRNS = 0x74524E53
        const val IDAT = 0x49444154
        const val IEND = 0x49454E44

        const val GREY = 0
        const val RGB = 2
        const val INDEXED = 3
        const val GREY_ALPHA = 4
        const val RGBA = 6
        const val OPAQUE = 0xFF shl 24

        val PASSES = listOf(
            Pass(0, 0, 8, 8), Pass(4, 0, 8, 8), Pass(0, 4, 4, 8), Pass(2, 0, 4, 4),
            Pass(0, 2, 2, 4), Pass(1, 0, 2, 2), Pass(0, 1, 1, 2),
        )
    }
}

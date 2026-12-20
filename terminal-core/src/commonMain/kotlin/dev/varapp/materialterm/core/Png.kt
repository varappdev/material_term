package dev.varapp.materialterm.core

import kotlin.math.abs

/** An image with 4 bytes (R, G, B, A) for each pixel, row by row. The colours aren't multiplied by the alpha. */
internal class Pixels(
    val width: Int,
    val height: Int,
    val rgba: ByteArray = ByteArray(width * height * 4),
    val isOpaque: Boolean = false,
) {
    fun argbAt(x: Int, y: Int): Int {
        val offset = (y * width + x) * 4
        return ((rgba[offset + 3].toInt() and 0xFF) shl 24) or
            ((rgba[offset].toInt() and 0xFF) shl 16) or
            ((rgba[offset + 1].toInt() and 0xFF) shl 8) or
            (rgba[offset + 2].toInt() and 0xFF)
    }
}

/**
 * Reads a PNG of at most [maxPixels]. The emulator does this itself because it has to tell the program how that went,
 * and needs the size to know where the cursor goes.
 */
internal fun decodePng(
    data: ByteArray,
    maxSide: Int,
    maxPixels: Int,
    dataLength: Int = data.size,
    inflater: ZlibInflater = DEFAULT_INFLATER,
): Pixels {
    try {
        return PngReader(data, dataLength, maxSide, maxPixels, inflater).read()
    } catch (_: IndexOutOfBoundsException) {
        throw CorruptDataException("The PNG ends too early")
    }
}

internal typealias ZlibInflater = (data: ByteArray, offset: Int, length: Int, limit: Int, expected: Int) -> ByteArray

internal val DEFAULT_INFLATER: ZlibInflater = { data, offset, length, limit, expected ->
    inflate(data, limit, expected, length, offset)
}

private class PngReader(
    private val data: ByteArray,
    private val dataLength: Int,
    private val maxSide: Int,
    private val maxPixels: Int,
    private val inflater: ZlibInflater,
) {
    private var width = 0
    private var height = 0
    private var depth = 0
    private var type = 0
    private var isInterlaced = false
    private var palette = IntArray(0)

    private var hasTransparency = false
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
        if (dataLength < SIGNATURE.size) fail("Not a PNG")
        for (index in SIGNATURE.indices) if (byteAt(index) != SIGNATURE[index]) fail("Not a PNG")
        var firstIdatStart = -1
        var firstIdatLength = 0
        var packed: ByteArray? = null
        var packedSize = 0
        var position = SIGNATURE.size
        while (true) {
            if (position + 8 > dataLength) fail("The PNG ends too early")
            val length = intAt(position)
            val start = position + 8
            if (length < 0 || length > dataLength - start) fail("The PNG ends too early")
            when (intAt(position + 4)) {
                IHDR -> readHeader(start)
                PLTE -> palette = IntArray(length / 3) { OPAQUE or (intAt(start + it * 3 - 1) and 0xFFFFFF) }
                TRNS -> readTransparency(start, length)
                IDAT -> {
                    if (packed == null) {
                        if (firstIdatStart < 0) {
                            firstIdatStart = start
                            firstIdatLength = length
                        } else {
                            // Multiple IDAT chunks: concatenate into a single contiguous buffer for zlib.
                            val buf = ByteArray(dataLength - firstIdatStart)
                            data.copyInto(buf, 0, firstIdatStart, firstIdatStart + firstIdatLength)
                            data.copyInto(buf, firstIdatLength, start, start + length)
                            packed = buf
                            packedSize = firstIdatLength + length
                        }
                    } else {
                        data.copyInto(packed, packedSize, start, start + length)
                        packedSize += length
                    }
                }
                IEND -> break
            }
            position = start + length + 4
            // Some writers forget the end.
            if (position >= dataLength) break
        }
        if (width == 0) fail("The PNG has no header")

        val passes = if (isInterlaced) PASSES else SINGLE_PASS
        var size = 0L
        for (i in passes.indices) {
            val p = passes[i]
            size += (p.rowSize() + 1L) * p.rows()
        }
        if (size > Int.MAX_VALUE - 16) fail("The PNG is too large")
        val targetSize = size.toInt()
        val rows = if (packed != null) {
            inflater(packed, 0, packedSize, targetSize, targetSize)
        } else if (firstIdatStart >= 0) {
            inflater(data, firstIdatStart, firstIdatLength, targetSize, targetSize)
        } else {
            fail("The PNG ends too early")
        }
        if (rows.size < targetSize) fail("The PNG ends too early")
        val opaque = !hasTransparency && (type == RGB || type == GREY || type == INDEXED)
        val pixels = Pixels(width, height, isOpaque = opaque)
        var offset = 0
        for (i in passes.indices) offset = readPass(passes[i], rows, offset, pixels)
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
            GREY -> depth == 1 || depth == 2 || depth == 4 || depth == 8 || depth == 16
            INDEXED -> depth == 1 || depth == 2 || depth == 4 || depth == 8
            RGB, GREY_ALPHA, RGBA -> depth == 8 || depth == 16
            else -> false
        }
        if (!isValid) fail("Unknown kind of PNG")
    }

    private fun readTransparency(start: Int, length: Int) {
        hasTransparency = true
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
        val distance = (channels * depth + 7) / 8
        val rowCount = pass.rows()
        var row = start
        for (index in 0 until rowCount) {
            unfilter(rows, row + 1, rowSize, if (index == 0) -1 else row - rowSize, distance)
            readRow(rows, row + 1, columns, pixels.rgba, (pass.y + index * pass.stepY) * width + pass.x, pass.stepX)
            row += rowSize + 1
        }
        return row
    }

    /** Rows hold differences to the pixel on the left, the row [above], or both. */
    private fun unfilter(rows: ByteArray, start: Int, size: Int, above: Int, distance: Int) {
        val end = start + size
        when (rows[start - 1].toInt()) {
            0 -> return
            1 -> {
                var i = start + distance
                while (i < end) {
                    rows[i] = (rows[i] + rows[i - distance]).toByte()
                    i++
                }
            }
            2 -> if (above >= 0) {
                var i = start
                var j = above
                while (i < end) {
                    rows[i] = (rows[i] + rows[j]).toByte()
                    i++
                    j++
                }
            }
            3 -> {
                val firstEnd = minOf(start + distance, end)
                if (above >= 0) {
                    var i = start
                    var j = above
                    while (i < firstEnd) {
                        rows[i] = (rows[i] + ((rows[j].toInt() and 0xFF) ushr 1)).toByte()
                        i++
                        j++
                    }
                    while (i < end) {
                        val left = rows[i - distance].toInt() and 0xFF
                        val up = rows[j].toInt() and 0xFF
                        rows[i] = (rows[i] + ((left + up) ushr 1)).toByte()
                        i++
                        j++
                    }
                } else {
                    var i = start + distance
                    while (i < end) {
                        rows[i] = (rows[i] + ((rows[i - distance].toInt() and 0xFF) ushr 1)).toByte()
                        i++
                    }
                }
            }
            4 -> {
                val firstEnd = minOf(start + distance, end)
                if (above >= 0) {
                    var i = start
                    var j = above
                    while (i < firstEnd) {
                        rows[i] = (rows[i] + rows[j]).toByte()
                        i++
                        j++
                    }
                    while (i < end) {
                        val left = rows[i - distance].toInt() and 0xFF
                        val up = rows[j].toInt() and 0xFF
                        val corner = rows[j - distance].toInt() and 0xFF
                        val dLeft = up - corner
                        val dUp = left - corner
                        val pa = abs(dLeft)
                        val pb = abs(dUp)
                        val pc = abs(dLeft + dUp)
                        // Pack priority (0=left, 1=up, 2=corner) above the byte so minOf compiles branchlessly.
                        val ca = (pa shl 10) or left
                        val cb = (pb shl 10) or 0x100 or up
                        val cc = (pc shl 10) or 0x200 or corner
                        rows[i] = (rows[i] + (minOf(minOf(ca, cb), cc) and 0xFF)).toByte()
                        i++
                        j++
                    }
                } else {
                    var i = start + distance
                    while (i < end) {
                        rows[i] = (rows[i] + rows[i - distance]).toByte()
                        i++
                    }
                }
            }
            else -> fail("Unknown filter")
        }
    }

    private fun readRow(rows: ByteArray, start: Int, columns: Int, rgba: ByteArray, first: Int, step: Int) {
        if (depth == 8 && step == 1) {
            val dstStart = first * 4
            when {
                type == RGBA -> {
                    rows.copyInto(rgba, dstStart, start, start + columns * 4)
                    return
                }
                type == RGB && transparent[0] < 0 -> {
                    var src = start
                    var dst = dstStart
                    val dstEnd = dstStart + columns * 4
                    while (dst < dstEnd) {
                        rgba[dst] = rows[src]
                        rgba[dst + 1] = rows[src + 1]
                        rgba[dst + 2] = rows[src + 2]
                        rgba[dst + 3] = -1
                        src += 3
                        dst += 4
                    }
                    return
                }
                type == INDEXED -> {
                    val pal = palette
                    val palSize = pal.size
                    var src = start
                    var dst = dstStart
                    val srcEnd = start + columns
                    while (src < srcEnd) {
                        val idx = rows[src++].toInt() and 0xFF
                        if (idx >= palSize) fail("Unknown colour")
                        val argb = pal[idx]
                        rgba[dst] = (argb ushr 16).toByte()
                        rgba[dst + 1] = (argb ushr 8).toByte()
                        rgba[dst + 2] = argb.toByte()
                        rgba[dst + 3] = (argb ushr 24).toByte()
                        dst += 4
                    }
                    return
                }
            }
        }
        fun byte(index: Int) = rows[start + index].toInt() and 0xFF
        var dst = first * 4
        val dstStep = step * 4
        if (depth == 8 && (type == RGBA || type == RGB && transparent[0] < 0)) {
            val size = channels
            var src = start
            if (size == 4) {
                for (column in 0 until columns) {
                    rgba[dst] = rows[src]
                    rgba[dst + 1] = rows[src + 1]
                    rgba[dst + 2] = rows[src + 2]
                    rgba[dst + 3] = rows[src + 3]
                    src += 4
                    dst += dstStep
                }
            } else {
                for (column in 0 until columns) {
                    rgba[dst] = rows[src]
                    rgba[dst + 1] = rows[src + 1]
                    rgba[dst + 2] = rows[src + 2]
                    rgba[dst + 3] = -1
                    src += 3
                    dst += dstStep
                }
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
        val ch = channels
        for (column in 0 until columns) {
            val index = column * ch
            val value = sample(index)
            when (type) {
                INDEXED -> {
                    if (value >= palette.size) fail("Unknown colour")
                    val argb = palette[value]
                    rgba[dst] = (argb ushr 16).toByte()
                    rgba[dst + 1] = (argb ushr 8).toByte()
                    rgba[dst + 2] = argb.toByte()
                    rgba[dst + 3] = (argb ushr 24).toByte()
                }
                GREY, GREY_ALPHA -> {
                    val alpha = if (type == GREY_ALPHA) scaled(sample(index + 1)) else if (value == transparent[0]) 0 else 0xFF
                    val grey = scaled(value).toByte()
                    rgba[dst] = grey
                    rgba[dst + 1] = grey
                    rgba[dst + 2] = grey
                    rgba[dst + 3] = alpha.toByte()
                }
                else -> {
                    val green = sample(index + 1)
                    val blue = sample(index + 2)
                    val isTransparent = value == transparent[0] && green == transparent[1] && blue == transparent[2]
                    val alpha = if (type == RGBA) scaled(sample(index + 3)) else if (isTransparent) 0 else 0xFF
                    rgba[dst] = scaled(value).toByte()
                    rgba[dst + 1] = scaled(green).toByte()
                    rgba[dst + 2] = scaled(blue).toByte()
                    rgba[dst + 3] = alpha.toByte()
                }
            }
            dst += dstStep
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

        val SINGLE_PASS = listOf(Pass(0, 0, 1, 1))
        val PASSES = listOf(
            Pass(0, 0, 8, 8), Pass(4, 0, 8, 8), Pass(0, 4, 4, 8), Pass(2, 0, 4, 4),
            Pass(0, 2, 2, 4), Pass(1, 0, 2, 2), Pass(0, 1, 1, 2),
        )
    }
}

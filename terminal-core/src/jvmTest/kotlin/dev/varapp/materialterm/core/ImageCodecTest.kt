package dev.varapp.materialterm.core

import java.awt.image.BufferedImage
import java.awt.image.IndexColorModel
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Compares our own decoders with those of Java. */
class ImageCodecTest {
    private val random = Random(5)

    private fun deflate(data: ByteArray, level: Int, strategy: Int): ByteArray {
        val deflater = Deflater(level).apply {
            setStrategy(strategy)
            setInput(data)
            finish()
        }
        val output = ByteArray(data.size * 2 + 100)
        var size = 0
        while (!deflater.finished()) size += deflater.deflate(output, size, output.size - size)
        return output.copyOf(size)
    }

    @Test
    fun inflates() {
        for (size in listOf(0, 1, 300, 70_000, 300_000)) for (variety in listOf(1, 3, 40, 256)) {
            val data = ByteArray(size) { random.nextInt(variety).toByte() }
            for (index in 0 until size / 20) data[random.nextInt(size)] = data[index]
            data.copyInto(data, size / 2, 0, size / 3)
            for (level in listOf(0, 1, 9)) for (strategy in 0..2) {
                val packed = deflate(data, level, strategy)
                assertContentEquals(data, inflate(packed, size + 10), "$size $variety $level $strategy")
                assertContentEquals(data.copyOf(size / 2), inflate(packed, size / 2))
            }
        }
    }

    @Test
    fun readsEveryKindOfPng() {
        val palette = intArrayOf(0xFF000000.toInt(), 0xFFFF8040.toInt(), 0x80123456.toInt(), 0x00FFFFFF)
        val images = listOf(
            BufferedImage.TYPE_INT_ARGB, BufferedImage.TYPE_INT_RGB, BufferedImage.TYPE_BYTE_GRAY,
            BufferedImage.TYPE_BYTE_BINARY, BufferedImage.TYPE_BYTE_INDEXED,
        ).map { type -> { width: Int, height: Int -> BufferedImage(width, height, type) } } + listOf(2, 4, 8).map { bits ->
            { width: Int, height: Int ->
                val model = IndexColorModel(bits, 4, palette, 0, true, -1, 0)
                BufferedImage(width, height, if (bits == 8) BufferedImage.TYPE_BYTE_INDEXED else BufferedImage.TYPE_BYTE_BINARY, model)
            }
        }
        for ((kind, create) in images.withIndex()) for ((width, height) in listOf(1 to 1, 3 to 9, 13 to 5, 64 to 40)) {
            val image = create(width, height)
            for (y in 0 until height) for (x in 0 until width) {
                image.setRGB(x, y, if (random.nextInt(3) == 0) random.nextInt() else palette[(x / 4 + y) % 4])
            }
            for (isInterlaced in listOf(false, true)) {
                val png = png(image, isInterlaced)
                val expected = ImageIO.read(png.inputStream())
                val pixels = decodePng(png, 100, 10_000)
                assertEquals(width to height, pixels.width to pixels.height)
                for (y in 0 until height) for (x in 0 until width) {
                    val name = "kind $kind, $width×$height, $isInterlaced, $x $y"
                    // Java shows grey as if it were linear.
                    if (kind == 2) assertEquals(image.raster.getSample(x, y, 0), pixels.argb[y * width + x] and 0xFF, name)
                    else assertEquals(expected.getRGB(x, y), pixels.argb[y * width + x], name)
                }
            }
        }
    }

    private fun png(image: BufferedImage, isInterlaced: Boolean): ByteArray {
        val output = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("png").next()
        ImageIO.createImageOutputStream(output).use { stream ->
            writer.output = stream
            val parameters = writer.defaultWriteParam
            parameters.progressiveMode = if (isInterlaced) ImageWriteParam.MODE_DEFAULT else ImageWriteParam.MODE_DISABLED
            writer.write(null, IIOImage(image, null, null), parameters)
        }
        return output.toByteArray()
    }

    /** Programs can send anything. That must end in an error, and soon. */
    @Test
    fun rejectsDamagedData() {
        val image = BufferedImage(60, 60, BufferedImage.TYPE_INT_ARGB)
        for (index in 0 until 3600) image.setRGB(index % 60, index / 60, random.nextInt(50))
        val png = png(image, true)
        assertFailsWith<CorruptDataException> { decodePng(png, 50, 10_000) }
        assertFailsWith<CorruptDataException> { decodePng(png, 100, 3000) }
        assertFailsWith<CorruptDataException> { decodePng(png.copyOf(png.size / 2), 100, 10_000) }
        repeat(3000) {
            val damaged = png.copyOf(if (it % 2 == 0) png.size else random.nextInt(png.size))
            repeat(3) { if (damaged.isNotEmpty()) damaged[random.nextInt(damaged.size)] = random.nextInt().toByte() }
            try {
                decodePng(damaged, 100, 10_000)
            } catch (_: CorruptDataException) {
            }
        }
    }
}

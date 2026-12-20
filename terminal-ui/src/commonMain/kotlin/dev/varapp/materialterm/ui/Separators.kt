package dev.varapp.materialterm.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.ceil
import kotlin.math.round

/**
 * Powerline symbols, which have to fill the row exactly, and the row is usually higher than the font. The arrows and
 * half circles are drawn here to fill their cells exactly. The others are the font's own pictures, kept sharp.
 */
internal class Separators(
    private val measurer: TextMeasurer,
    private val metrics: CellMetrics,
    strokeWidth: Float,
) {
    private val width = metrics.width
    private val height = metrics.height
    private val stroke = Stroke(strokeWidth)
    private val shapes = HashMap<Int, Shape>()
    private val pictures = HashMap<Int, Picture?>()

    private class Shape(val path: Path, val style: DrawStyle)

    operator fun contains(codePoint: Int) = codePoint in SHAPES || PowerlineFit[codePoint] != null

    /** Draws it in the cell at [x], or in two if [isNextFree] and it is meant to have two. */
    fun DrawScope.draw(codePoint: Int, x: Float, y: Float, isNextFree: Boolean, color: Color) {
        if (codePoint in SHAPES) {
            val shape = shapes.getOrPut(codePoint) { shape(codePoint) }
            translate(x, y) { drawPath(shape.path, color, style = shape.style) }
            return
        }
        val fit = PowerlineFit[codePoint] ?: return
        val cells = if (fit.cells == 2 && isNextFree) 2 else 1
        val picture = pictures.getOrPut(codePoint * 2 + cells - 1) { paint(codePoint, cells * width) } ?: return
        val image = picture.image
        val left = x + (cells * width - image.width) * fit.align
        val top = (y + metrics.baseline + picture.top).coerceIn(y, y + height - image.height)
        drawImage(image, Offset(round(left), round(top)), colorFilter = ColorFilter.tint(color))
    }

    /** What the font paints, and where it starts above the baseline. */
    private class Picture(val image: ImageBitmap, val top: Float)

    /**
     * The font's symbol in white, at the font's size, which it is designed for and where its edges are on whole pixels.
     * Smaller only if it is wider than [available] or higher than the row.
     */
    private fun paint(codePoint: Int, available: Float): Picture? {
        var fontScale = 1f
        var picture = sharpest(codePoint, fontScale) ?: return null
        repeat(ATTEMPTS) {
            val image = picture.image
            if (image.width <= available && image.height <= height) return picture
            fontScale *= minOf(available / image.width, height / image.height)
            picture = sharpest(codePoint, fontScale) ?: return null
        }
        return picture
    }

    /** Where it starts within a pixel decides how many of its edges fall between two. */
    private fun sharpest(codePoint: Int, fontScale: Float): Picture? {
        var best: Picture? = null
        var bestBlur = Float.POSITIVE_INFINITY
        for (x in 0 until PHASES) for (y in 0 until PHASES) {
            val candidate = paint(codePoint, fontScale, Offset(x.toFloat() / PHASES, y.toFloat() / PHASES)) ?: continue
            val blur = blur(candidate.image)
            if (blur < bestBlur) {
                best = candidate
                bestBlur = blur
            }
        }
        return best
    }

    /** How much of it is neither painted nor not. */
    private fun blur(image: ImageBitmap): Float {
        val pixels = image.toPixelMap()
        var blur = 0f
        for (y in 0 until image.height) for (x in 0 until image.width) {
            val alpha = pixels[x, y].alpha
            blur += alpha * (1 - alpha)
        }
        return blur
    }

    /** Only what the font paints of it, in white, starting [offset] into a pixel. */
    private fun paint(codePoint: Int, fontScale: Float, offset: Offset): Picture? {
        val style = metrics.style.copy(color = Color.White, fontSize = metrics.style.fontSize * fontScale)
        val layout = measurer.measure(codePoint.toChar().toString(), style, softWrap = false)
        // The font may paint far beyond its advance and line.
        val margin = 2 * height
        val canvasWidth = ceil(layout.getLineRight(0) + 2 * margin).toInt()
        val canvasHeight = ceil(layout.size.height + 2 * margin).toInt()
        val canvas = ImageBitmap(canvasWidth, canvasHeight)
        CanvasDrawScope().draw(metrics.density, LayoutDirection.Ltr, Canvas(canvas), Size(canvasWidth.toFloat(), canvasHeight.toFloat())) {
            drawText(layout, topLeft = Offset(margin, margin) + offset)
        }
        val pixels = canvas.toPixelMap()
        var left = canvasWidth
        var top = canvasHeight
        var right = 0
        var bottom = 0
        for (y in 0 until canvasHeight) for (x in 0 until canvasWidth) {
            if (pixels[x, y].alpha == 0f) continue
            left = minOf(left, x)
            top = minOf(top, y)
            right = maxOf(right, x + 1)
            bottom = maxOf(bottom, y + 1)
        }
        if (right <= left) return null
        val size = IntSize(right - left, bottom - top)
        val picture = ImageBitmap(size.width, size.height)
        Canvas(picture).drawImageRect(canvas, IntOffset(left, top), size, IntOffset.Zero, size, Paint())
        return Picture(picture, top - (margin + offset.y + layout.firstBaseline))
    }

    private fun shape(codePoint: Int): Shape {
        val w = width
        val h = height
        val path = Path()
        fun lines(vararg points: Float) {
            path.moveTo(points[0], points[1])
            for (i in 2 until points.size step 2) path.lineTo(points[i], points[i + 1])
        }
        // The arc continues the half circle before it: its centre is the edge the shape is attached to.
        fun halfEllipse(isRight: Boolean) {
            val oval = if (isRight) Rect(-w, 0f, w, h) else Rect(0f, 0f, 2 * w, h)
            path.arcTo(oval, if (isRight) -90f else 90f, 180f, forceMoveTo = true)
        }
        val isFilled = when (codePoint) {
            0xE0B0 -> { lines(0f, 0f, w, h / 2, 0f, h); true }
            0xE0B1 -> { lines(0f, 0f, w, h / 2, 0f, h); false }
            0xE0B2 -> { lines(w, 0f, 0f, h / 2, w, h); true }
            0xE0B3 -> { lines(w, 0f, 0f, h / 2, w, h); false }
            0xE0B4 -> { halfEllipse(isRight = true); true }
            0xE0B5 -> { halfEllipse(isRight = true); false }
            0xE0B6 -> { halfEllipse(isRight = false); true }
            0xE0B7 -> { halfEllipse(isRight = false); false }
            0xE0B8 -> { lines(0f, 0f, w, h, 0f, h); true }
            0xE0B9, 0xE0BF -> { lines(0f, 0f, w, h); false }
            0xE0BA -> { lines(w, 0f, w, h, 0f, h); true }
            0xE0BB, 0xE0BD -> { lines(w, 0f, 0f, h); false }
            0xE0BC -> { lines(0f, 0f, w, 0f, 0f, h); true }
            else -> { lines(0f, 0f, w, 0f, w, h); true }
        }
        if (isFilled) path.close()
        return Shape(path, if (isFilled) Fill else stroke)
    }

    private companion object {
        val SHAPES = 0xE0B0..0xE0BF

        /** Smaller sizes of the font to try, as hinting can make one larger than its scale. */
        const val ATTEMPTS = 4

        /** Offsets within a pixel to try in each direction. */
        const val PHASES = 4
    }
}

/**
 * How a powerline symbol of a font fills its cells, as Nerd Fonts' `font-patcher` puts it into fonts.
 */
internal class PowerlineFit(
    /** How many cells it takes if the next one is free. */
    val cells: Int,
    /** Where it goes if it is narrower than its cells: 0 at the left, 1 at the right. */
    val align: Float,
) {
    companion object {
        private const val LEFT = 0f
        private const val CENTRE = 0.5f
        private const val RIGHT = 1f

        private val FITS = mapOf(
            // Flames
            0xE0C0 to PowerlineFit(2, LEFT),
            0xE0C1 to PowerlineFit(2, LEFT),
            0xE0C2 to PowerlineFit(2, RIGHT),
            0xE0C3 to PowerlineFit(2, RIGHT),
            // Squares
            0xE0C4 to PowerlineFit(2, LEFT),
            0xE0C5 to PowerlineFit(2, RIGHT),
            0xE0C6 to PowerlineFit(2, LEFT),
            0xE0C7 to PowerlineFit(2, RIGHT),
            // Waves
            0xE0C8 to PowerlineFit(2, LEFT),
            0xE0CA to PowerlineFit(2, RIGHT),
            // Hexagons
            0xE0CC to PowerlineFit(2, LEFT),
            0xE0CD to PowerlineFit(2, LEFT),
            // Lego bricks
            0xE0CE to PowerlineFit(2, LEFT),
            0xE0CF to PowerlineFit(2, CENTRE),
            0xE0D0 to PowerlineFit(2, LEFT),
            0xE0D1 to PowerlineFit(2, LEFT),
            // Trapezoids
            0xE0D2 to PowerlineFit(1, LEFT),
            0xE0D4 to PowerlineFit(1, RIGHT),
            // Inverse arrow tips
            0xE0D6 to PowerlineFit(1, LEFT),
            0xE0D7 to PowerlineFit(1, RIGHT),
        )

        /** Null for those that [Separators] draws itself, and for code points that aren't powerline symbols. */
        operator fun get(codePoint: Int): PowerlineFit? = FITS[codePoint]
    }
}

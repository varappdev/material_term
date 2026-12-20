package dev.varapp.materialterm.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.abs
import kotlin.math.ceil

/**
 * How much of their space the pictures of the emoji font fill. Some fonts leave wide margins, and emoji would be tiny
 * if those had to fit the cells too. Compose only knows the space, so this paints an emoji and looks at it.
 */
internal class EmojiMetrics(private val measurer: TextMeasurer, private val metrics: CellMetrics) {
    private val sample by lazy { measurer.measure(SAMPLE, metrics.style, softWrap = false) }

    /** Where the picture is, from the start of the baseline. All emoji of a font share this frame. */
    val picture: Rect? by lazy(::findPicture)

    /** Emoji are all equally wide, and other characters hardly ever as wide as they are. */
    fun isEmoji(codePoint: Int, layout: TextLayoutResult): Boolean =
        codePoint !in EAST_ASIAN && abs(layout.getLineRight(0) - sample.getLineRight(0)) < sample.getLineRight(0) * 0.02f

    private fun findPicture(): Rect? {
        val margin = metrics.height
        val width = ceil(sample.getLineRight(0) + 2 * margin).toInt()
        val height = ceil(sample.size.height + 2 * margin).toInt()
        val bitmap = ImageBitmap(width, height)
        CanvasDrawScope().draw(metrics.density, LayoutDirection.Ltr, Canvas(bitmap), Size(width.toFloat(), height.toFloat())) {
            drawText(sample, topLeft = Offset(margin, margin))
        }
        val pixels = bitmap.toPixelMap()
        var left = width
        var top = height
        var right = 0
        var bottom = 0
        for (y in 0 until height) for (x in 0 until width) {
            if (pixels[x, y].alpha < 0.25f) continue
            left = minOf(left, x)
            top = minOf(top, y)
            right = maxOf(right, x + 1)
            bottom = maxOf(bottom, y + 1)
        }
        if (right <= left) return null
        val baseline = margin + sample.firstBaseline
        return Rect(left - margin, top - baseline, right - margin, bottom - baseline)
    }

    private companion object {
        const val SAMPLE = "😀"
        val EAST_ASIAN = 0x2E80..0xFAFF
    }
}

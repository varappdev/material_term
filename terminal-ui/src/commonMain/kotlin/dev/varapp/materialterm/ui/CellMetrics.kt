package dev.varapp.materialterm.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import dev.varapp.materialterm.core.TerminalSize
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.round

/** The size of a cell in pixels. Whole ones, so that neither gaps nor blurry edges appear between cells. */
internal class CellMetrics(private val measurer: TextMeasurer, private val plainStyle: TextStyle, val density: Density) {
    private val advance: Float
    val width: Float
    val height: Float
    val baseline: Float

    /** Text in this style advances by exactly [width] for each character. */
    val style: TextStyle
    private val styleWithoutLigatures: TextStyle
    private val fits = HashMap<Int, Boolean>()
    private val fittingClusters = HashMap<String, Boolean>()

    init {
        val sample = measurer.measure("M".repeat(SAMPLE_LENGTH), plainStyle, softWrap = false)
        advance = sample.getLineRight(0) / SAMPLE_LENGTH
        width = round(advance).coerceAtLeast(1f)
        height = ceil(sample.size.height.toFloat()).coerceAtLeast(1f)
        baseline = round(sample.firstBaseline)
        style = plainStyle.copy(letterSpacing = with(density) { (width - advance).toSp() })
        styleWithoutLigatures = style.copy(fontFeatureSettings = "liga 0, calt 0")
    }

    /** Lays out characters that all fit a cell. */
    fun layOut(text: AnnotatedString): TextLayoutResult {
        val layout = measurer.measure(text, style, softWrap = false)
        // Ligatures of fonts for code are as wide as their characters. Others would shift the text after them.
        // Blanks at the end don't count for the width of a line.
        val isShifted = abs(layout.getLineRight(0) - text.trimEnd().length * width) > 0.5f
        return if (isShifted) measurer.measure(text, styleWithoutLigatures, softWrap = false) else layout
    }

    /** Whether the character is as wide as the others. It isn't if it comes from a fallback font. */
    fun fitsCell(codePoint: Int, text: String): Boolean {
        if (codePoint in 0x20..0x7E) return true
        if (text.length == (if (codePoint < 0x10000) 1 else 2)) return fits.getOrPut(codePoint) { isOneCellWide(text) }
        // There is no end to what can be combined.
        if (fittingClusters.size >= MAX_CLUSTERS) fittingClusters.clear()
        return fittingClusters.getOrPut(text) { isOneCellWide(text) }
    }

    private fun isOneCellWide(text: String): Boolean {
        val layout = measurer.measure(text, plainStyle, softWrap = false)
        return abs(layout.getLineRight(0) - advance) < advance * 0.02f
    }

    fun terminalSize(size: IntSize): TerminalSize? {
        if (size.width <= 0 || size.height <= 0) return null
        return TerminalSize(
            (size.width / width).toInt().coerceAtLeast(1),
            (size.height / height).toInt().coerceAtLeast(1),
            width.toInt(),
            height.toInt(),
        )
    }

    fun rowAt(position: Offset, rows: Int): Int = (position.y / height).toInt().coerceIn(0, rows - 1)
    fun columnAt(position: Offset, columns: Int): Int = (position.x / width).toInt().coerceIn(0, columns - 1)

    /** The gap between two characters that is closest, for selecting text. */
    fun boundaryAt(position: Offset, columns: Int): Int = round(position.x / width).toInt().coerceIn(0, columns)

    private companion object {
        const val SAMPLE_LENGTH = 64
        const val MAX_CLUSTERS = 4096
    }
}

internal class TextSegment(
    val x: Float,
    val layout: TextLayoutResult,
    val scale: Float,
    /** Don't draw above or below the row. */
    val isClipped: Boolean = false,
    /** How far below that of the row its baseline is. */
    val shift: Float = 0f,
)

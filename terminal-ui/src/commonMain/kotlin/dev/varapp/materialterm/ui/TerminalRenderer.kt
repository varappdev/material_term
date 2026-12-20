package dev.varapp.materialterm.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import dev.varapp.materialterm.core.CellStyle
import dev.varapp.materialterm.core.CursorShape
import dev.varapp.materialterm.core.IMAGE_PLACEHOLDER
import dev.varapp.materialterm.core.ImageLayer
import dev.varapp.materialterm.core.TerminalColor
import dev.varapp.materialterm.core.TerminalFrame
import dev.varapp.materialterm.core.TerminalLine
import dev.varapp.materialterm.core.TerminalPalette
import dev.varapp.materialterm.core.TerminalSelection
import dev.varapp.materialterm.core.UnderlineStyle

/** Draws frames. Keeps what it has prepared for the rows in view, since most of them are in the next frame too. */
internal class TerminalRenderer(
    private val measurer: TextMeasurer,
    private val metrics: CellMetrics,
    private val images: ImageBitmaps,
) {
    private class Row(val backgrounds: Vertices?, val text: List<TextSegment>, val blocks: Vertices?)

    private var rows = HashMap<TerminalLine, Row>()

    /** The row with the cursor, if that splits a ligature. */
    private var split: SplitRow? = null
    private class SplitRow(val line: TerminalLine, val column: Int, val text: List<TextSegment>)

    private val mesh = RectangleMesh()
    private val meshPaint = Paint()
    private var palette: TerminalPalette? = null
    private var isReversed = false

    fun DrawScope.draw(frame: TerminalFrame, selection: TerminalSelection?, link: VisibleLink?, isFocused: Boolean, showCursor: Boolean) {
        if (frame.palette != palette || frame.isReversed != isReversed) {
            rows = HashMap()
            split = null
            palette = frame.palette
            isReversed = frame.isReversed
        }
        val colors = CellColors(frame.palette, frame.isReversed)
        drawRect(colors.defaultBackground)
        drawImages(frame, ImageLayer.BelowBackground)

        val visible = HashMap<TerminalLine, Row>()
        for ((row, line) in frame.lines.withIndex()) {
            val y = row * metrics.height
            val prepared = rows[line] ?: prepare(line, colors)
            visible[line] = prepared
            drawMesh(prepared.backgrounds, y)
            selection?.columnsIn(frame.topLine + row, frame.size.columns)?.takeIf { !it.isEmpty() }?.let { selected ->
                drawCells(selected.first, selected.last + 1, y, colors.selection)
            }
        }
        drawImages(frame, ImageLayer.BelowText)
        for ((row, line) in frame.lines.withIndex()) {
            val y = row * metrics.height
            val prepared = visible.getValue(line)
            val text = frame.cursor?.takeIf { it.row == row }?.let { splitAt(it.column, line, colors) } ?: prepared.text
            for (segment in text) drawSegment(segment, y)
            drawMesh(prepared.blocks, y)
            drawLines(line, y, colors)
        }
        rows = visible

        link?.cells?.forEach { (row, from, to) ->
            val color = colors.foreground(frame.lines[row].styleAt(from))
            drawUnderline(UnderlineStyle.Single, from * metrics.width, to * metrics.width, row * metrics.height, color)
        }
        drawImages(frame, ImageLayer.AboveText)
        if (showCursor) drawCursor(frame, isFocused, colors)
        drawScrollbar(frame, colors)
    }

    private fun DrawScope.drawImages(frame: TerminalFrame, layer: ImageLayer) {
        for (placement in frame.images) {
            if (placement.layer != layer) continue
            val bitmap = images[placement.image] ?: continue
            val source = placement.source
            val target = placement.target
            val cells = placement.cells
            val quality = when {
                target.width < source.width || target.height < source.height -> FilterQuality.Medium
                target.width == source.width && target.height == source.height -> FilterQuality.None
                else -> FilterQuality.Low
            }
            clipRect(
                cells.fromColumn * metrics.width,
                cells.fromRow * metrics.height,
                cells.toColumn * metrics.width,
                cells.toRow * metrics.height,
            ) {
                drawImage(
                    bitmap,
                    srcOffset = IntOffset(source.x, source.y),
                    srcSize = IntSize(source.width, source.height),
                    dstOffset = IntOffset(target.x, target.y),
                    dstSize = IntSize(target.width, target.height),
                    filterQuality = quality,
                )
            }
        }
    }

    private fun DrawScope.drawCells(from: Int, to: Int, y: Float, color: Color) =
        drawRect(color, Offset(from * metrics.width, y), Size((to - from) * metrics.width, metrics.height))

    private fun DrawScope.drawMesh(mesh: Vertices?, y: Float) {
        if (mesh == null) return
        translate(top = y) {
            // Takes the colours of the vertices, and not that of the paint.
            drawIntoCanvas { it.drawVertices(mesh, BlendMode.Dst, meshPaint) }
        }
    }

    private fun prepare(line: TerminalLine, colors: CellColors): Row {
        for (column in 0 until line.length) {
            val color = colors.background(line.styleAt(column))
            if (color != colors.defaultBackground) {
                mesh.add(column * metrics.width, 0f, (column + 1) * metrics.width, metrics.height, color)
            }
        }
        val backgrounds = mesh.build()
        for (column in 0 until line.length) {
            val codePoint = line.codePointAt(column)
            val style = line.styleAt(column)
            if (codePoint in BLOCK_ELEMENTS && !style.hidden) addBlockElement(codePoint, column, colors.foreground(style))
        }
        return Row(backgrounds, layOut(line, colors), mesh.build())
    }

    /** The text of the line with the character under the cursor on its own, or null if it is anyway. */
    private fun splitAt(column: Int, line: TerminalLine, colors: CellColors): List<TextSegment>? {
        fun isJoinable(column: Int) = column in 0 until line.length && line.codePointAt(column) in 0x21..0x7E
        if (!isJoinable(column) || !isJoinable(column - 1) && !isJoinable(column + 1)) return null
        split?.let { if (it.line === line && it.column == column) return it.text }
        return layOut(line, colors, column).also { split = SplitRow(line, column, it) }
    }

    /** Text goes into as few layouts as possible, except for characters that would shift the ones after them. */
    private fun layOut(line: TerminalLine, colors: CellColors, cursor: Int = -1): List<TextSegment> {
        val segments = ArrayList<TextSegment>()
        val text = StringBuilder()
        val spans = ArrayList<AnnotatedString.Range<SpanStyle>>()
        var start = 0
        var isOdd = false

        fun finish(end: Int) {
            if (text.isNotBlank()) {
                val layout = metrics.layOut(AnnotatedString(text.toString(), spans.toList()))
                segments += TextSegment(start * metrics.width, layout, 1f)
            }
            text.clear()
            spans.clear()
            start = end
        }

        for (column in 0 until line.length) {
            val codePoint = line.codePointAt(column)
            val character = line.textAt(column)
            val style = line.styleAt(column)
            // Programs count icons as one cell, but they are drawn for two. Use the next one if it is free.
            val isIcon = codePoint in PRIVATE_USE || codePoint >= FIRST_PRIVATE_PLANE
            val width = line.widthAt(column)
            when {
                line.isWideTail(column) -> finish(column + 1)
                character.isEmpty() || style.hidden || codePoint in BLOCK_ELEMENTS || codePoint == IMAGE_PLACEHOLDER -> text.append(' ')
                width == 1 && codePoint !in SEPARATORS && metrics.fitsCell(codePoint, character) -> {
                    val last = spans.lastOrNull()
                    var span = spanStyle(style, colors.foreground(style), isOdd)
                    // Characters of different colours must not become one ligature, which has only one.
                    val isOtherColor = last != null && last.item != span && last.end == text.length &&
                        isSymbol(codePoint) && isSymbol(line.codePointAt(column - 1))
                    if (isOtherColor || column == cursor || column == cursor + 1 && cursor >= 0) {
                        isOdd = !isOdd
                        span = spanStyle(style, colors.foreground(style), isOdd)
                    }
                    if (last != null && last.item == span && last.end == text.length) {
                        spans[spans.lastIndex] = last.copy(end = text.length + character.length)
                    } else {
                        spans += AnnotatedString.Range(span, text.length, text.length + character.length)
                    }
                    text.append(character)
                }
                else -> {
                    finish(column)
                    val cells = if (isIcon && line.textAt(column + 1).isBlank()) 2 else width
                    segments += layOutCharacter(character, column, cells, style, colors.foreground(style), centered = !isIcon)
                    finish(column + 1)
                }
            }
        }
        finish(line.length)
        return segments
    }

    /** A single character in its cells, smaller if it is too wide for them. */
    private fun layOutCharacter(
        character: String,
        column: Int,
        width: Int,
        style: CellStyle,
        color: Color,
        centered: Boolean = true,
    ): TextSegment {
        val layout = measurer.measure(AnnotatedString(character, spanStyle(style, color)), metrics.style, softWrap = false)
        val available = width * metrics.width
        val needed = layout.getLineRight(0).coerceAtLeast(1f)
        val scale = (available / needed).coerceAtMost(1f)
        val margin = if (centered) (available - needed * scale) / 2 else 0f
        return TextSegment(column * metrics.width + margin, layout, scale, isClipped = character[0].code in SEPARATORS)
    }

    /** There are no ligatures between an odd span and one that isn't, because their baselines are different. */
    private fun spanStyle(style: CellStyle, color: Color, isOdd: Boolean = false) = SpanStyle(
        color = color,
        fontWeight = if (style.bold) FontWeight.Bold else null,
        fontStyle = if (style.italic) FontStyle.Italic else null,
        baselineShift = if (isOdd) ODD_SHIFT else null,
    )

    private fun isSymbol(codePoint: Int) = codePoint in 0x21..0x7E && !codePoint.toChar().isLetterOrDigit()

    private fun DrawScope.drawSegment(segment: TextSegment, y: Float) {
        if (segment.isClipped) {
            clipRect(top = y, bottom = y + metrics.height) { drawText(segment, y) }
        } else {
            drawText(segment, y)
        }
    }

    private fun DrawScope.drawText(segment: TextSegment, y: Float) {
        // Fallback fonts have other heights, but everything shares one baseline.
        val topLeft = Offset(segment.x, y + metrics.baseline - segment.layout.firstBaseline)
        if (segment.scale == 1f) {
            drawText(segment.layout, topLeft = topLeft)
        } else {
            scale(segment.scale, pivot = Offset(segment.x, y + metrics.baseline)) { drawText(segment.layout, topLeft = topLeft) }
        }
    }

    private fun DrawScope.drawLines(line: TerminalLine, y: Float, colors: CellColors) {
        forEachRun(line, { it.underline != UnderlineStyle.None }) { from, to, style, underlineColor ->
            drawUnderline(style.underline, from, to, y, colors.underline(style, underlineColor))
        }
        forEachRun(line, { it.strikethrough }) { from, to, style, _ ->
            val middle = y + metrics.baseline * 0.68f
            drawLine(colors.foreground(style), Offset(from, middle), Offset(to, middle), strokeWidth)
        }
    }

    private inline fun forEachRun(
        line: TerminalLine,
        has: (CellStyle) -> Boolean,
        draw: (from: Float, to: Float, style: CellStyle, underlineColor: TerminalColor) -> Unit,
    ) {
        var start = 0
        while (start < line.length) {
            val style = line.styleAt(start)
            val underlineColor = line.underlineColorAt(start)
            var end = start + 1
            while (end < line.length && line.styleAt(end) == style && line.underlineColorAt(end) == underlineColor) end++
            if (has(style) && !style.hidden) draw(start * metrics.width, end * metrics.width, style, underlineColor)
            start = end
        }
    }

    private val strokeWidth = (metrics.height / 16f).coerceAtLeast(1f)

    private fun DrawScope.drawUnderline(underline: UnderlineStyle, from: Float, to: Float, y: Float, color: Color) {
        val line = (y + metrics.baseline + 2 * strokeWidth).coerceAtMost(y + metrics.height - strokeWidth / 2)
        val effect = when (underline) {
            UnderlineStyle.Dotted -> PathEffect.dashPathEffect(floatArrayOf(strokeWidth, strokeWidth))
            UnderlineStyle.Dashed -> PathEffect.dashPathEffect(floatArrayOf(metrics.width / 2, metrics.width / 2))
            else -> null
        }
        when (underline) {
            UnderlineStyle.None -> {}
            UnderlineStyle.Curly -> {
                val path = Path().apply {
                    moveTo(from, line)
                    var x = from
                    var direction = -1
                    while (x < to) {
                        relativeQuadraticTo(metrics.width / 4, direction * strokeWidth * 2, metrics.width / 2, 0f)
                        x += metrics.width / 2
                        direction = -direction
                    }
                }
                drawPath(path, color, style = Stroke(strokeWidth))
            }
            else -> {
                drawLine(color, Offset(from, line), Offset(to, line), strokeWidth, pathEffect = effect)
                if (underline == UnderlineStyle.Double) {
                    val second = line - 2 * strokeWidth
                    drawLine(color, Offset(from, second), Offset(to, second), strokeWidth)
                }
            }
        }
    }

    private fun addBlockElement(codePoint: Int, column: Int, color: Color) {
        /** Fills a part of the cell, given in eighths of it. */
        fun fill(left: Int, top: Int, right: Int, bottom: Int, alpha: Float = 1f) {
            val x = column * metrics.width
            // Round to whole pixels, or neighbours would show a seam.
            mesh.add(
                x + (metrics.width * left / 8).toInt(),
                (metrics.height * top / 8).toInt().toFloat(),
                x + (metrics.width * right / 8).toInt(),
                (metrics.height * bottom / 8).toInt().toFloat(),
                color.copy(alpha = color.alpha * alpha),
            )
        }
        when (codePoint) {
            0x2580 -> fill(0, 0, 8, 4)
            in 0x2581..0x2588 -> fill(0, 0x2588 - codePoint, 8, 8)
            in 0x2589..0x258F -> fill(0, 0, 0x2590 - codePoint, 8)
            0x2590 -> fill(4, 0, 8, 8)
            in 0x2591..0x2593 -> fill(0, 0, 8, 8, alpha = (codePoint - 0x2590) / 4f)
            0x2594 -> fill(0, 0, 8, 1)
            0x2595 -> fill(7, 0, 8, 8)
            else -> {
                val quadrants = QUADRANTS[codePoint - 0x2596]
                if (quadrants and UPPER_LEFT != 0) fill(0, 0, 4, 4)
                if (quadrants and UPPER_RIGHT != 0) fill(4, 0, 8, 4)
                if (quadrants and LOWER_LEFT != 0) fill(0, 4, 4, 8)
                if (quadrants and LOWER_RIGHT != 0) fill(4, 4, 8, 8)
            }
        }
    }

    private fun DrawScope.drawCursor(frame: TerminalFrame, isFocused: Boolean, colors: CellColors) {
        val cursor = frame.cursor ?: return
        val line = frame.lines[cursor.row]
        val column = if (line.isWideTail(cursor.column)) cursor.column - 1 else cursor.column
        val topLeft = Offset(column * metrics.width, cursor.row * metrics.height)
        val size = Size(line.widthAt(column) * metrics.width, metrics.height)
        when {
            !isFocused -> drawRect(
                colors.cursor,
                topLeft + Offset(strokeWidth / 2, strokeWidth / 2),
                Size(size.width - strokeWidth, size.height - strokeWidth),
                style = Stroke(strokeWidth),
            )
            cursor.shape == CursorShape.Underline ->
                drawRect(colors.cursor, topLeft + Offset(0f, size.height - 2 * strokeWidth), Size(size.width, 2 * strokeWidth))
            cursor.shape == CursorShape.Bar -> drawRect(colors.cursor, topLeft, Size(2 * strokeWidth, size.height))
            else -> {
                drawRect(colors.cursor, topLeft, size)
                val character = line.textAt(column)
                val style = line.styleAt(column)
                if (character.isNotBlank() && !style.hidden && line.codePointAt(column) != IMAGE_PLACEHOLDER) {
                    val segment = layOutCharacter(character, column, line.widthAt(column), style, colors.defaultBackground)
                    drawSegment(segment, topLeft.y)
                }
            }
        }
    }

    /** Only visible while scrolled back. */
    private fun DrawScope.drawScrollbar(frame: TerminalFrame, colors: CellColors) {
        val history = frame.screenLine - frame.firstLine
        if (frame.topLine >= frame.screenLine || history <= 0) return
        val thumb = (size.height * frame.size.rows / (history + frame.size.rows)).coerceAtLeast(metrics.height)
        val position = (frame.topLine - frame.firstLine).toFloat() / history
        val width = metrics.width / 2
        drawRect(
            colors.defaultForeground.copy(alpha = 0.4f),
            Offset(size.width - width, (size.height - thumb) * position),
            Size(width, thumb),
        )
    }

    private companion object {
        val BLOCK_ELEMENTS = 0x2580..0x259F
        val PRIVATE_USE = 0xE000..0xF8FF

        /** The shapes between the parts of a prompt. Fonts make them taller than a row, so that no gaps appear. */
        val SEPARATORS = 0xE0B0..0xE0D7

        /** Too little to see. Skia ignores most other differences, such as the spacing, when it looks for ligatures. */
        val ODD_SHIFT = BaselineShift(0.0005f)
        const val FIRST_PRIVATE_PLANE = 0xF0000
        const val UPPER_LEFT = 1
        const val UPPER_RIGHT = 2
        const val LOWER_LEFT = 4
        const val LOWER_RIGHT = 8

        /** The filled quadrants of U+2596 to U+259F. */
        val QUADRANTS = intArrayOf(4, 8, 1, 13, 9, 7, 11, 2, 6, 14)
    }
}

/** Turns the colours that a program asked for into those to draw with. */
private class CellColors(private val palette: TerminalPalette, isReversed: Boolean) {
    val defaultForeground = color(if (isReversed) palette.background else palette.foreground)
    val defaultBackground = color(if (isReversed) palette.foreground else palette.background)
    val cursor = color(palette.cursor)
    val selection = color(palette.selection)

    fun foreground(style: CellStyle): Color {
        val color = if (style.inverse) resolve(style.background, defaultBackground) else resolve(style.foreground, defaultForeground)
        return if (style.dim) color.copy(alpha = 0.6f) else color
    }

    fun underline(style: CellStyle, color: TerminalColor): Color = resolve(color, foreground(style))

    fun background(style: CellStyle): Color =
        if (style.inverse) resolve(style.foreground, defaultForeground) else resolve(style.background, defaultBackground)

    private fun resolve(color: TerminalColor, default: Color): Color = when {
        color.isDefault -> default
        color.isIndexed -> color(palette.indexed[color.value])
        else -> color(color.value)
    }

    private fun color(rgb: Int) = Color(0xFF000000.toInt() or rgb)
}

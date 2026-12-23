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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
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
import kotlin.math.round

/** Draws frames. Keeps what it has prepared for the rows in view, since most of them are in the next frame too. */
internal class TerminalRenderer(
    private val measurer: TextMeasurer,
    private val metrics: CellMetrics,
    private val images: ImageBitmaps,
) {
    private class Row(
        val backgrounds: Vertices?,
        val text: List<TextSegment>,
        val glyphs: List<GlyphAtlas.Layer>,
        val blocks: Vertices?,
        /** The columns of separators, each followed by its colour. */
        val separators: IntArray?,
        val hasLines: Boolean,
    )

    private var rows = HashMap<TerminalLine, Row>(128)
    private var nextRows = HashMap<TerminalLine, Row>(128)
    private var preparedRows = arrayOfNulls<Row>(64)

    /** The row with the cursor, if that splits a ligature. */
    private var split: SplitRow? = null
    private class SplitRow(val line: TerminalLine, val column: Int, val text: List<TextSegment>, val glyphs: List<GlyphAtlas.Layer>)

    private val mesh = RectangleMesh()
    /** White, because Android multiplies the colours of the vertices with it whatever the blend mode. */
    private val meshPaint = Paint().apply { color = Color.White }
    private val emoji = EmojiMetrics(measurer, metrics)
    private val glyphAtlas = GlyphAtlas(measurer, metrics)
    private val textBuffer = StringBuilder(256)
    private val spanBuffer = ArrayList<AnnotatedString.Range<SpanStyle>>()
    private var palette: TerminalPalette? = null
    private var isReversed = false
    private var cachedColors: CellColors? = null
    private var columns = 0

    fun DrawScope.draw(
        frame: TerminalFrame,
        selection: TerminalSelection?,
        link: VisibleLink?,
        isFocused: Boolean,
        showCursor: Boolean,
        backgroundOpacity: Float,
        backgroundColor: (Color) -> Color,
    ) {
        if (frame.palette != palette || frame.isReversed != isReversed) {
            rows.clear()
            split = null
            palette = frame.palette
            isReversed = frame.isReversed
            cachedColors = CellColors(frame.palette, frame.isReversed)
        }
        if (frame.size.columns != columns) {
            // Characters that also use the next cell may have one now, or not any more.
            rows.clear()
            split = null
            columns = frame.size.columns
        }
        val colors = cachedColors!!
        val hasImages = frame.images.isNotEmpty()
        drawRect(backgroundColor(colors.defaultBackground), alpha = backgroundOpacity)
        if (hasImages) drawImages(frame, ImageLayer.BelowBackground)

        val lines = frame.lines
        val rowCount = lines.size
        if (preparedRows.size < rowCount) preparedRows = arrayOfNulls(rowCount)
        val visible = nextRows
        visible.clear()
        for (row in 0 until rowCount) {
            val line = lines[row]
            val y = row * metrics.height
            val prepared = rows[line] ?: prepare(line, colors)
            visible[line] = prepared
            preparedRows[row] = prepared
            drawMesh(prepared.backgrounds, y)
            selection?.columnsIn(frame.topLine + row, frame.size.columns)?.takeIf { !it.isEmpty() }?.let { selected ->
                drawCells(selected.first, selected.last + 1, y, colors.selection)
            }
        }
        if (hasImages) drawImages(frame, ImageLayer.BelowText)
        val cursor = frame.cursor
        for (row in 0 until rowCount) {
            val line = lines[row]
            val y = row * metrics.height
            val prepared = preparedRows[row]!!
            val rowSplit = if (cursor != null && cursor.row == row) splitAt(cursor.column, line, colors) else null
            val text = rowSplit?.text ?: prepared.text
            val glyphs = rowSplit?.glyphs ?: prepared.glyphs
            for (index in text.indices) drawSegment(text[index], y)
            with(glyphAtlas) { draw(glyphs, y) }
            drawMesh(prepared.blocks, y)
            prepared.separators?.let { drawSeparators(line, it, y) }
            if (prepared.hasLines) drawLines(line, y, colors)
        }
        val previous = rows
        rows = visible
        nextRows = previous

        link?.cells?.forEach { (row, from, to) ->
            val color = colors.foreground(lines[row].styleAt(from))
            drawUnderline(UnderlineStyle.Single, from * metrics.width, to * metrics.width, row * metrics.height, color)
        }
        if (hasImages) drawImages(frame, ImageLayer.AboveText)
        if (showCursor) drawCursor(frame, isFocused, colors)
        drawScrollbar(frame, colors)
    }

    private fun DrawScope.drawImages(frame: TerminalFrame, layer: ImageLayer) {
        val placements = frame.images
        for (index in placements.indices) {
            val placement = placements[index]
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

    private fun DrawScope.drawSeparators(line: TerminalLine, cells: IntArray, y: Float) {
        for (index in cells.indices step 2) {
            val column = cells[index]
            drawSeparator(line, column, y, Color(cells[index + 1]))
        }
    }

    private fun DrawScope.drawSeparator(line: TerminalLine, column: Int, y: Float, color: Color) {
        val isNextFree = column + 1 < columns && line.textAt(column + 1).isBlank()
        with(separators) { draw(line.codePointAt(column), column * metrics.width, y, isNextFree, color) }
    }

    private fun DrawScope.drawCells(from: Int, to: Int, y: Float, color: Color) =
        drawRect(color, Offset(from * metrics.width, y), Size((to - from) * metrics.width, metrics.height))

    private fun DrawScope.drawMesh(mesh: Vertices?, y: Float) {
        if (mesh == null) return
        if (!drawsVertices) {
            val positions = mesh.positions
            for (index in positions.indices step 8) {
                val topLeft = Offset(positions[index], y + positions[index + 1])
                val size = Size(positions[index + 6] - positions[index], positions[index + 7] - positions[index + 1])
                drawRect(Color(mesh.colors[index / 2]), topLeft, size)
            }
            return
        }
        translate(top = y) {
            // Takes the colours of the vertices, and not that of the paint.
            drawIntoCanvas { it.drawVertices(mesh, BlendMode.Dst, meshPaint) }
        }
    }

    private fun prepare(line: TerminalLine, colors: CellColors): Row {
        val length = line.length
        val defaultBg = colors.defaultBackgroundArgb
        val cellWidth = metrics.width
        val cellHeight = metrics.height
        var hasBlocks = false
        var separatorCount = 0
        var hasText = false
        var hasLines = false
        var styleChanges = 0
        var lastStyle = CellStyle.Default
        for (column in 0 until length) {
            val style = line.styleAt(column)
            if (column > 0 && style != lastStyle) styleChanges++
            lastStyle = style
            val bg = colors.backgroundArgb(style)
            if (bg != defaultBg) {
                mesh.add(column * cellWidth, 0f, (column + 1) * cellWidth, cellHeight, bg)
            }
            if (!style.hidden) {
                val codePoint = line.codePointAt(column)
                if (codePoint in BLOCK_ELEMENTS) {
                    hasBlocks = true
                } else if (codePoint in separators) {
                    separatorCount++
                } else if (codePoint > 0 && codePoint != ' '.code && codePoint != IMAGE_PLACEHOLDER) {
                    hasText = true
                }
                if (style.underline != UnderlineStyle.None || style.strikethrough) hasLines = true
            }
        }
        val backgrounds = mesh.build()
        val blocks = if (hasBlocks) {
            for (column in 0 until length) {
                val codePoint = line.codePointAt(column)
                if (codePoint in BLOCK_ELEMENTS) {
                    val style = line.styleAt(column)
                    if (!style.hidden) addBlockElement(codePoint, column, colors.foregroundArgb(style))
                }
            }
            mesh.build()
        } else {
            null
        }
        val separatorCells = if (separatorCount > 0) {
            val cells = IntArray(separatorCount * 2)
            var index = 0
            for (column in 0 until length) {
                val style = line.styleAt(column)
                if (line.codePointAt(column) in separators && !style.hidden) {
                    cells[index++] = column
                    cells[index++] = colors.foregroundArgb(style)
                }
            }
            cells
        } else {
            null
        }
        if (!hasText) return Row(backgrounds, emptyList(), emptyList(), blocks, separatorCells, hasLines)
        val segments = layOut(line, colors, useAtlas = drawsVertices && styleChanges >= ATLAS_STYLE_CHANGES)
        return Row(backgrounds, segments, glyphAtlas.build(), blocks, separatorCells, hasLines)
    }

    /** The text of the line with the character under the cursor on its own, or null if it is anyway. */
    private fun splitAt(column: Int, line: TerminalLine, colors: CellColors): SplitRow? {
        fun isJoinable(column: Int) = column in 0 until line.length && line.codePointAt(column) in 0x21..0x7E
        if (!isJoinable(column) || !isJoinable(column - 1) && !isJoinable(column + 1)) return null
        split?.let { if (it.line === line && it.column == column) return it }
        val segments = layOut(line, colors, column)
        return SplitRow(line, column, segments, glyphAtlas.build()).also { split = it }
    }

    /** Text goes into as few layouts as possible, except for characters that would shift the ones after them. */
    private fun layOut(line: TerminalLine, colors: CellColors, cursor: Int = -1, useAtlas: Boolean = false): List<TextSegment> {
        var segments: ArrayList<TextSegment>? = null
        val text = textBuffer
        val spans = spanBuffer
        text.clear()
        spans.clear()
        var start = 0
        var isOdd = false

        var activeSpan: SpanStyle? = null
        var activeSpanStart = 0
        var activeSpanEnd = 0
        var activeFgArgb = 0
        var activeFlags = -1
        var lastNonBlank = 0

        fun flushSpan() {
            val span = activeSpan
            if (span != null && activeSpanEnd > activeSpanStart) {
                spans += AnnotatedString.Range(span, activeSpanStart, activeSpanEnd)
            }
            activeSpan = null
            activeFlags = -1
        }

        fun finish(end: Int) {
            flushSpan()
            if (lastNonBlank > 0) {
                val layout = metrics.layOut(AnnotatedString(text.substring(0, lastNonBlank), spans.toList()))
                (segments ?: ArrayList<TextSegment>().also { segments = it }) += TextSegment(start * metrics.width, layout, 1f)
            }
            text.clear()
            spans.clear()
            activeSpanEnd = 0
            lastNonBlank = 0
            start = end
        }

        val length = line.length
        for (column in 0 until length) {
            val codePoint = line.codePointAt(column)
            if (line.isWideTail(column)) {
                finish(column + 1)
                continue
            }
            val style = line.styleAt(column)
            if (codePoint <= 0 || codePoint == ' '.code || style.hidden || codePoint in BLOCK_ELEMENTS ||
                codePoint in separators || codePoint == IMAGE_PLACEHOLDER
            ) {
                if (text.isNotEmpty()) {
                    // Keep the active span open across spaces so words of the same style stay in one shaped run.
                    text.append(' ')
                } else {
                    start = column + 1
                }
                continue
            }
            val character = line.textAt(column)
            val width = line.widthAt(column)
            if (useAtlas && codePoint in 0x21..0x7E && width == 1 && character.length == 1 &&
                isIsolatedAscii(line, column, style, colors, cursor)
            ) {
                glyphAtlas.add(column, codePoint, style, colors.foregroundArgb(style))
                if (text.isNotEmpty()) {
                    text.append(' ')
                } else {
                    start = column + 1
                }
                continue
            }
            if (width == 1 && codePoint !in SEPARATORS && metrics.fitsCell(codePoint, character)) {
                val fgArgb = colors.foregroundArgb(style)
                val flags = (if (style.bold) 1 else 0) or (if (style.italic) 2 else 0)
                val isCursorBoundary = column == cursor || column == cursor + 1 && cursor >= 0
                val sameStyle = activeSpan != null && fgArgb == activeFgArgb && flags == activeFlags
                if (!sameStyle || isCursorBoundary) {
                    val isOtherColor = activeSpan != null && activeSpanEnd == text.length && !sameStyle &&
                        isSymbol(codePoint) && isSymbol(line.codePointAt(column - 1))
                    if (isOtherColor || isCursorBoundary) isOdd = !isOdd
                    flushSpan()
                    activeSpan = spanStyle(style, Color(fgArgb), isOdd)
                    activeSpanStart = text.length
                    activeFgArgb = fgArgb
                    activeFlags = flags
                }
                text.append(character)
                activeSpanEnd = text.length
                lastNonBlank = text.length
            } else {
                finish(column)
                (segments ?: ArrayList<TextSegment>().also { segments = it }) +=
                    layOutCharacter(line, column, style, colors.foreground(style))
                finish(column + 1)
            }
        }
        finish(length)
        return segments ?: emptyList()
    }

    /** True if the ASCII cell at [column] has a different visual style from both printable neighbours (or is split by the cursor). */
    private fun isIsolatedAscii(line: TerminalLine, column: Int, style: CellStyle, colors: CellColors, cursor: Int): Boolean {
        val fgArgb = colors.foregroundArgb(style)
        val bold = style.bold
        val italic = style.italic
        if (column > 0 && column != cursor && column != cursor + 1) {
            val prevCp = line.codePointAt(column - 1)
            if (prevCp in 0x21..0x7E) {
                val prevStyle = line.styleAt(column - 1)
                if (!prevStyle.hidden && prevStyle.bold == bold && prevStyle.italic == italic && colors.foregroundArgb(prevStyle) == fgArgb) {
                    return false
                }
            }
        }
        if (column + 1 < line.length && column != cursor && column + 1 != cursor) {
            val nextCp = line.codePointAt(column + 1)
            if (nextCp in 0x21..0x7E) {
                val nextStyle = line.styleAt(column + 1)
                if (!nextStyle.hidden && nextStyle.bold == bold && nextStyle.italic == italic && colors.foregroundArgb(nextStyle) == fgArgb) {
                    return false
                }
            }
        }
        return true
    }

    /** A single character in its cells, smaller if it is too wide for them. */
    private fun layOutCharacter(line: TerminalLine, column: Int, style: CellStyle, color: Color): TextSegment {
        val text = AnnotatedString(line.textAt(column), spanStyle(style, color))
        val layout = measurer.measure(text, metrics.style, softWrap = false)
        val codePoint = line.codePointAt(column)
        val isIcon = codePoint in PRIVATE_USE || codePoint >= FIRST_PRIVATE_PLANE
        val picture = if (!isIcon && emoji.isEmoji(codePoint, layout)) emoji.picture else null
        // Programs count icons and some emoji as one cell, but they are drawn for two. Use the next one if it is free.
        val isNextFree = column + 1 < columns && line.textAt(column + 1).isBlank()
        val cells = if ((isIcon || picture != null) && isNextFree) 2 else line.widthAt(column)
        val x = column * metrics.width
        val available = cells * metrics.width
        if (picture != null) {
            val scale = minOf(available / picture.width, metrics.height / picture.height, 1f)
            return TextSegment(
                x = round(x + available / 2 - picture.center.x * scale),
                layout = layout,
                scale = scale,
                shift = round(metrics.height / 2 - picture.center.y * scale - metrics.baseline),
            )
        }
        val needed = layout.getLineRight(0).coerceAtLeast(1f)
        val scale = (available / needed).coerceAtMost(1f)
        val margin = if (isIcon) 0f else (available - needed * scale) / 2
        return TextSegment(x + margin, layout, scale, isClipped = codePoint in SEPARATORS)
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
        val baseline = y + metrics.baseline + segment.shift
        val topLeft = Offset(segment.x, baseline - segment.layout.firstBaseline)
        if (segment.scale == 1f) {
            drawText(segment.layout, topLeft = topLeft)
        } else {
            scale(segment.scale, pivot = Offset(segment.x, baseline)) { drawText(segment.layout, topLeft = topLeft) }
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
    private val separators = Separators(measurer, metrics, strokeWidth)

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

    private fun addBlockElement(codePoint: Int, column: Int, argb: Int) {
        val x = column * metrics.width
        val w = metrics.width
        val h = metrics.height
        /** Fills a part of the cell, given in eighths of it. */
        fun fill(left: Int, top: Int, right: Int, bottom: Int, shade: Int = 4) {
            val color = if (shade == 4) argb else {
                val alpha = (((argb ushr 24) * shade + 2) / 4)
                (alpha shl 24) or (argb and 0xFFFFFF)
            }
            // Round to whole pixels, or neighbours would show a seam.
            mesh.add(
                x + (w * left / 8).toInt(),
                (h * top / 8).toInt().toFloat(),
                x + (w * right / 8).toInt(),
                (h * bottom / 8).toInt().toFloat(),
                color,
            )
        }
        when (codePoint) {
            0x2580 -> fill(0, 0, 8, 4)
            in 0x2581..0x2588 -> fill(0, 0x2588 - codePoint, 8, 8)
            in 0x2589..0x258F -> fill(0, 0, 0x2590 - codePoint, 8)
            0x2590 -> fill(4, 0, 8, 8)
            in 0x2591..0x2593 -> fill(0, 0, 8, 8, shade = codePoint - 0x2590)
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
                val codePoint = line.codePointAt(column)
                if (character.isNotBlank() && !style.hidden && codePoint != IMAGE_PLACEHOLDER) {
                    if (codePoint in separators) {
                        drawSeparator(line, column, topLeft.y, colors.defaultBackground)
                    } else {
                        drawSegment(layOutCharacter(line, column, style, colors.defaultBackground), topLeft.y)
                    }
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
        /** Rows with at least this many style changes offload isolated ASCII cells to the glyph atlas. */
        const val ATLAS_STYLE_CHANGES = 12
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
    private val indexed = IntArray(256) { palette.indexed[it] }
    private val defaultForegroundRgb = if (isReversed) palette.background else palette.foreground
    private val defaultBackgroundRgb = if (isReversed) palette.foreground else palette.background
    val defaultBackgroundArgb = OPAQUE or defaultBackgroundRgb
    val defaultForeground = Color(OPAQUE or defaultForegroundRgb)
    val defaultBackground = Color(defaultBackgroundArgb)
    val cursor = Color(OPAQUE or palette.cursor)
    val selection = Color(OPAQUE or palette.selection)

    fun foregroundArgb(style: CellStyle): Int {
        val rgb = if (style.inverse) resolveRgb(style.background, defaultBackgroundRgb) else resolveRgb(style.foreground, defaultForegroundRgb)
        return if (style.dim) DIM_ALPHA or rgb else OPAQUE or rgb
    }

    fun backgroundArgb(style: CellStyle): Int {
        val rgb = if (style.inverse) resolveRgb(style.foreground, defaultForegroundRgb) else resolveRgb(style.background, defaultBackgroundRgb)
        return OPAQUE or rgb
    }

    fun foreground(style: CellStyle): Color = Color(foregroundArgb(style))

    fun underline(style: CellStyle, color: TerminalColor): Color =
        Color(OPAQUE or resolveRgb(color, foregroundArgb(style) and 0xFFFFFF)).let {
            if (color.isDefault && style.dim) it.copy(alpha = 0.6f) else it
        }

    private fun resolveRgb(color: TerminalColor, default: Int): Int = when {
        color.isDefault -> default
        color.isIndexed -> indexed[color.value]
        else -> color.value
    }

    private companion object {
        const val OPAQUE = 0xFF shl 24
        const val DIM_ALPHA = 0x99 shl 24
    }
}

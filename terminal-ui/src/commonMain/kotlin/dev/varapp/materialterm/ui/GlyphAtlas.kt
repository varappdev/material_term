package dev.varapp.materialterm.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.VertexMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import dev.varapp.materialterm.core.CellStyle

/**
 * Pre-rendered printable ASCII glyphs for bold/italic and light/dark luminance combinations.
 * Lets rows with many single-colour characters (such as every cell in a different colour) draw as
 * textured meshes instead of hundreds of shaped text runs.
 */
internal class GlyphAtlas(private val measurer: TextMeasurer, private val metrics: CellMetrics) {
    class Layer(val paint: Paint, val vertices: Vertices)

    private class Variant(val paint: Paint)

    private class Builder {
        var columns = IntArray(16)
        var glyphs = IntArray(16)
        var colors = IntArray(16)
        var count = 0

        fun add(column: Int, glyph: Int, argb: Int) {
            if (count == RectangleMesh.MAX_QUADS) return
            if (count == columns.size) {
                val capacity = minOf(count * 2, RectangleMesh.MAX_QUADS)
                columns = columns.copyOf(capacity)
                glyphs = glyphs.copyOf(capacity)
                colors = colors.copyOf(capacity)
            }
            columns[count] = column
            glyphs[count] = glyph
            colors[count] = argb
            count++
        }
    }

    private val cellWidth = metrics.width
    private val cellHeight = metrics.height
    private val pad = (2 * metrics.density.density).toInt().coerceAtLeast(2)
    private val slotWidth = cellWidth.toInt() + pad * 2
    private val slotHeight = cellHeight.toInt() + pad * 2
    private val variants = arrayOfNulls<Variant>(VARIANT_COUNT)
    private val builders = Array(VARIANT_COUNT) { Builder() }

    fun add(column: Int, codePoint: Int, style: CellStyle, argb: Int) {
        builders[variantIndex(style, argb)].add(column, codePoint - FIRST, argb)
    }

    /** Builds one textured mesh per used style variant, and clears the builders. */
    fun build(): List<Layer> {
        var used = 0
        for (index in builders.indices) if (builders[index].count > 0) used++
        if (used == 0) return emptyList()
        val layers = ArrayList<Layer>(used)
        val padF = pad.toFloat()
        val y0 = -padF
        val y1 = (slotHeight - pad).toFloat()
        val slotW = slotWidth.toFloat()
        val slotH = slotHeight.toFloat()
        for (variant in builders.indices) {
            val builder = builders[variant]
            val n = builder.count
            if (n == 0) continue
            builder.count = 0
            val positions = FloatArray(n * 8)
            val texCoords = FloatArray(n * 8)
            val vertexColors = IntArray(n * 4)
            for (i in 0 until n) {
                val x0 = builder.columns[i] * cellWidth - padF
                val x1 = x0 + slotW
                val glyph = builder.glyphs[i]
                val u0 = (glyph % COLUMNS) * slotW
                val v0 = (glyph / COLUMNS) * slotH
                val u1 = u0 + slotW
                val v1 = v0 + slotH
                val p = i * 8
                positions[p] = x0
                positions[p + 1] = y0
                positions[p + 2] = x1
                positions[p + 3] = y0
                positions[p + 4] = x0
                positions[p + 5] = y1
                positions[p + 6] = x1
                positions[p + 7] = y1

                texCoords[p] = u0
                texCoords[p + 1] = v0
                texCoords[p + 2] = u1
                texCoords[p + 3] = v0
                texCoords[p + 4] = u0
                texCoords[p + 5] = v1
                texCoords[p + 6] = u1
                texCoords[p + 7] = v1

                val argb = builder.colors[i]
                val vc = i * 4
                vertexColors[vc] = argb
                vertexColors[vc + 1] = argb
                vertexColors[vc + 2] = argb
                vertexColors[vc + 3] = argb
            }
            val vertices = Vertices(
                VertexMode.Triangles,
                positions = positions,
                textureCoordinates = texCoords,
                colors = vertexColors,
                indices = RectangleMesh.quadIndices(n),
            )
            layers += Layer(variant(variant).paint, vertices)
        }
        return layers
    }

    fun DrawScope.draw(layers: List<Layer>, y: Float) {
        if (layers.isEmpty()) return
        translate(top = y) {
            drawIntoCanvas { canvas ->
                for (index in layers.indices) {
                    val layer = layers[index]
                    canvas.drawVertices(layer.vertices, BlendMode.Modulate, layer.paint)
                }
            }
        }
    }

    private fun variant(index: Int): Variant = variants[index] ?: createVariant(index).also { variants[index] = it }

    private fun createVariant(index: Int): Variant {
        val width = COLUMNS * slotWidth
        val height = ROWS * slotHeight
        val bitmap = ImageBitmap(width, height)
        val isDark = index and DARK != 0
        // Skia adjusts glyph stroke weight by foreground luminance, so dark text is rasterised in black and then
        // recoloured to white while keeping its alpha mask.
        val style = metrics.style.copy(
            color = if (isDark) Color.Black else Color.White,
            fontWeight = if (index and BOLD != 0) FontWeight.Bold else null,
            fontStyle = if (index and ITALIC != 0) FontStyle.Italic else null,
        )
        CanvasDrawScope().draw(metrics.density, LayoutDirection.Ltr, Canvas(bitmap), Size(width.toFloat(), height.toFloat())) {
            for (codePoint in FIRST..LAST) {
                val glyph = codePoint - FIRST
                val slotX = (glyph % COLUMNS) * slotWidth.toFloat()
                val slotY = (glyph / COLUMNS) * slotHeight.toFloat()
                val layout = measurer.measure(codePoint.toChar().toString(), style, softWrap = false)
                clipRect(slotX, slotY, slotX + slotWidth, slotY + slotHeight) {
                    drawText(layout, topLeft = Offset(slotX + pad, slotY + pad + metrics.baseline - layout.firstBaseline))
                }
            }
            if (isDark) drawRect(Color.White, blendMode = BlendMode.SrcIn)
        }
        val paint = Paint().apply {
            shader = ImageShader(bitmap, TileMode.Clamp, TileMode.Clamp)
            isAntiAlias = false
            filterQuality = FilterQuality.None
        }
        return Variant(paint)
    }

    private fun variantIndex(style: CellStyle, argb: Int): Int {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        val isDark = (r * 77 + g * 150 + b * 29) < (128 * 256)
        return (if (style.bold) BOLD else 0) or (if (style.italic) ITALIC else 0) or (if (isDark) DARK else 0)
    }

    private companion object {
        const val FIRST = 0x21
        const val LAST = 0x7E
        const val COLUMNS = 16
        const val ROWS = 6
        const val BOLD = 1
        const val ITALIC = 2
        const val DARK = 4
        const val VARIANT_COUNT = 8
    }
}

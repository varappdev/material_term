package dev.varapp.materialterm.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.VertexMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.toArgb

/**
 * Collects rectangles of any colours, to draw them all at once. A screen can have tens of thousands of them, and
 * drawing each on its own takes most of the time of a frame.
 */
internal class RectangleMesh {
    private var edges = FloatArray(64)
    private var colors = IntArray(16)
    private var count = 0

    fun add(left: Float, top: Float, right: Float, bottom: Float, color: Color) =
        add(left, top, right, bottom, color.toArgb())

    fun add(left: Float, top: Float, right: Float, bottom: Float, argb: Int) {
        val last = (count - 1) * 4
        if (count > 0 && colors[count - 1] == argb &&
            edges[last + 2] == left && edges[last + 1] == top && edges[last + 3] == bottom
        ) {
            edges[last + 2] = right
            return
        }
        if (count == MAX_QUADS) return
        if (count == colors.size) {
            val capacity = minOf(count * 2, MAX_QUADS)
            colors = colors.copyOf(capacity)
            edges = edges.copyOf(capacity * 4)
        }
        val first = count * 4
        edges[first] = left
        edges[first + 1] = top
        edges[first + 2] = right
        edges[first + 3] = bottom
        colors[count++] = argb
    }

    /** Null if there are no rectangles. The mesh starts again without any. */
    fun build(): Vertices? {
        val n = count
        if (n == 0) return null
        count = 0
        val positions = FloatArray(n * 8)
        val vertexColors = IntArray(n * 4)
        for (i in 0 until n) {
            val e = i * 4
            val left = edges[e]
            val top = edges[e + 1]
            val right = edges[e + 2]
            val bottom = edges[e + 3]
            val p = i * 8
            positions[p] = left
            positions[p + 1] = top
            positions[p + 2] = right
            positions[p + 3] = top
            positions[p + 4] = left
            positions[p + 5] = bottom
            positions[p + 6] = right
            positions[p + 7] = bottom
            val c = colors[i]
            val vc = i * 4
            vertexColors[vc] = c
            vertexColors[vc + 1] = c
            vertexColors[vc + 2] = c
            vertexColors[vc + 3] = c
        }
        return Vertices(
            VertexMode.Triangles,
            positions = positions,
            textureCoordinates = positions,
            colors = vertexColors,
            indices = quadIndices(n),
        )
    }

    internal companion object {
        /** Signed Short indices hold up to 32767 vertices (8191 quads). */
        const val MAX_QUADS = Short.MAX_VALUE / 4

        private val cachedIndices = arrayOfNulls<ShortArray>(512)

        /** Shared triangle index buffer for [quads] quads: (0, 1, 2, 2, 1, 3) repeated. */
        fun quadIndices(quads: Int): ShortArray {
            if (quads < cachedIndices.size) {
                cachedIndices[quads]?.let { return it }
            }
            val indices = ShortArray(quads * 6)
            for (i in 0 until quads) {
                val v = i * 4
                val idx = i * 6
                indices[idx] = v.toShort()
                indices[idx + 1] = (v + 1).toShort()
                indices[idx + 2] = (v + 2).toShort()
                indices[idx + 3] = (v + 2).toShort()
                indices[idx + 4] = (v + 1).toShort()
                indices[idx + 5] = (v + 3).toShort()
            }
            if (quads < cachedIndices.size) cachedIndices[quads] = indices
            return indices
        }
    }
}

package dev.varapp.materialterm.ui

import androidx.compose.ui.geometry.Offset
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

    fun add(left: Float, top: Float, right: Float, bottom: Float, color: Color) {
        val argb = color.toArgb()
        val last = (count - 1) * 4
        if (count > 0 && colors[count - 1] == argb &&
            edges[last + 2] == left && edges[last + 1] == top && edges[last + 3] == bottom
        ) {
            edges[last + 2] = right
            return
        }
        if (count == colors.size) {
            colors = colors.copyOf(count * 2)
            edges = edges.copyOf(count * 8)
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
        if (count == 0) return null
        val edges = edges
        val colors = colors
        // Corners 0 to 3 are top left, top right, bottom left and bottom right.
        val positions = list(count * 4) { index ->
            val first = index / 4 * 4
            Offset(edges[first + (index and 1) * 2], edges[first + 1 + (index and 2)])
        }
        val vertices = Vertices(
            VertexMode.Triangles,
            positions = positions,
            textureCoordinates = positions,
            colors = list(count * 4) { Color(colors[it / 4]) },
            indices = list(count * 6) { it / 6 * 4 + TRIANGLES[it % 6] },
        )
        // The vertices have copied everything, so the arrays can be used again.
        count = 0
        return vertices
    }

    private inline fun <T> list(size: Int, crossinline element: (Int) -> T): List<T> = object : AbstractList<T>() {
        override val size = size
        override fun get(index: Int): T = element(index)
    }

    private companion object {
        val TRIANGLES = intArrayOf(0, 1, 2, 2, 1, 3)
    }
}

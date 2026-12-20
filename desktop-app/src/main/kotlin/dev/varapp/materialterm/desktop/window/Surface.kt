package dev.varapp.materialterm.desktop.window

import androidx.compose.ui.unit.IntSize
import org.jetbrains.skia.BackendRenderTarget
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.FramebufferFormat
import org.jetbrains.skia.GLAssembledInterface
import org.jetbrains.skia.SurfaceColorFormat
import org.jetbrains.skia.SurfaceOrigin
import org.jetbrains.skia.gpu.ganesh.flushAndSubmit
import org.jetbrains.skia.gpu.ganesh.makeFromBackendRenderTarget
import org.jetbrains.skia.makeGLWithInterface
import org.lwjgl.sdl.SDLVideo.*
import org.lwjgl.sdl.SDL_realloc_func
import org.lwjgl.system.MemoryStack.stackPush
import kotlin.math.roundToInt
import org.jetbrains.skia.Surface as SkiaSurface

/**
 * A native window that Skia draws to with OpenGL. The size is in dp. The system draws its edges if [hasBorder].
 * What is behind it shows wherever nothing opaque is drawn.
 */
internal class Surface(title: String, width: Int, height: Int, hasBorder: Boolean) : AutoCloseable {
    val window: Long
    private val gl: Long

    // Skia asks with a pointer of its own and a name, and gets an address. LWJGL has no such callback, but this
    // one has the same arguments for the processor: a pointer, another number of that size, and a pointer back.
    private val glFunctions = SDL_realloc_func.create { _, name -> nSDL_GL_GetProcAddress(name) }
    private val skia: DirectContext
    private var target: Target? = null

    init {
        SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 3)
        SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 2)
        SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_CORE)
        SDL_GL_SetAttribute(SDL_GL_DEPTH_SIZE, 0)
        SDL_GL_SetAttribute(SDL_GL_STENCIL_SIZE, 8)
        // SDL can't make a window transparent later, when the user changes the setting.
        val flags = SDL_WINDOW_TRANSPARENT or SDL_WINDOW_OPENGL or SDL_WINDOW_RESIZABLE or SDL_WINDOW_HIGH_PIXEL_DENSITY or
            if (hasBorder) 0 else SDL_WINDOW_BORDERLESS
        window = SDL_CreateWindow(title, width, height, flags)
        checkSdl(window != 0L)
        // On some systems the units of a window are pixels, and on others they are scaled already.
        val scale = density / pixelsPerUnit
        if (scale != 1f) SDL_SetWindowSize(window, (width * scale).roundToInt(), (height * scale).roundToInt())

        gl = SDL_GL_CreateContext(window)
        checkSdl(gl != 0L)
        SDL_GL_SetSwapInterval(1)
        skia = GLAssembledInterface.createFromNativePointers(0, glFunctions.address())
            .use { DirectContext.makeGLWithInterface(it) }
    }

    /** In pixels. */
    val size: IntSize
        get() = stackPush().use { stack ->
            val width = stack.mallocInt(1)
            val height = stack.mallocInt(1)
            checkSdl(SDL_GetWindowSizeInPixels(window, width, height))
            IntSize(width[0], height[0])
        }

    /** Pixels per dp. */
    val density: Float get() = SDL_GetWindowDisplayScale(window).takeIf { it > 0 } ?: 1f

    /** Pixels per unit that SDL gives positions in. */
    val pixelsPerUnit: Float get() = SDL_GetWindowPixelDensity(window).takeIf { it > 0 } ?: 1f

    /** Waits for the display if this is called more often than it shows frames. */
    fun draw(show: Boolean, content: (Canvas) -> Unit) {
        val target = target(size) ?: return
        target.surface.canvas.clear(0)
        content(target.surface.canvas)
        target.surface.flushAndSubmit()
        if (show) checkSdl(SDL_GL_SwapWindow(window))
    }

    private fun target(size: IntSize): Target? {
        target?.let { if (it.size == size) return it }
        target?.close()
        target = if (size.width > 0 && size.height > 0) Target(size) else null
        return target
    }

    override fun close() {
        target?.close()
        skia.close()
        SDL_GL_DestroyContext(gl)
        SDL_DestroyWindow(window)
        glFunctions.free()
    }

    private inner class Target(val size: IntSize) : AutoCloseable {
        private val framebuffer = BackendRenderTarget.makeGL(
            size.width,
            size.height,
            attribute(SDL_GL_MULTISAMPLESAMPLES),
            attribute(SDL_GL_STENCIL_SIZE),
            0,
            FramebufferFormat.GR_GL_RGBA8,
        )
        val surface = checkNotNull(
            SkiaSurface.makeFromBackendRenderTarget(
                skia,
                framebuffer,
                SurfaceOrigin.BOTTOM_LEFT,
                SurfaceColorFormat.RGBA_8888,
                ColorSpace.sRGB,
            ),
        ) { "Skia can't draw to the window" }

        private fun attribute(name: Int): Int = stackPush().use { stack ->
            val value = stack.mallocInt(1)
            checkSdl(SDL_GL_GetAttribute(name, value))
            value[0]
        }

        override fun close() {
            surface.close()
            framebuffer.close()
        }
    }
}

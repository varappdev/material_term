package dev.varapp.materialterm.desktop.window

import kotlinx.coroutines.CoroutineDispatcher
import org.lwjgl.sdl.SDLEvents.SDL_EVENT_USER
import org.lwjgl.sdl.SDLEvents.SDL_PushEvent
import org.lwjgl.sdl.SDL_Event
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.CoroutineContext

/** Runs coroutines on the thread of the window, between its events. */
internal class EventLoopDispatcher : CoroutineDispatcher(), AutoCloseable {
    private val thread = Thread.currentThread()
    private val tasks = ConcurrentLinkedQueue<Runnable>()

    // Both guarded by this.
    private var isWoken = false
    private var isClosed = false

    val hasTasks: Boolean get() = tasks.isNotEmpty()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        tasks += block
        wake()
    }

    /** Ends the wait for an event. */
    fun wake() {
        // Looks for tasks before it waits.
        if (Thread.currentThread() === thread) return
        synchronized(this) {
            if (isWoken || isClosed) return
            isWoken = true
            SDL_Event.calloc().use { event ->
                event.type(SDL_EVENT_USER)
                SDL_PushEvent(event)
            }
        }
    }

    /** Runs what is there now. What those tasks add waits for the next time, so that the window stays responsive. */
    fun runTasks() {
        synchronized(this) { isWoken = false }
        repeat(tasks.size) { tasks.poll()?.run() }
    }

    /** Runs what the end of the coroutines still needs. */
    override fun close() {
        while (hasTasks) runTasks()
        synchronized(this) { isClosed = true }
    }
}

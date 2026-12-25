package com.tracerplay

import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.MessageQueue
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer

/**
 * Heals a leaked sync barrier on the main thread, the stall the old app hit on rides (2026-12-02):
 * a redraw puts a barrier at the head of the queue and takes it away when it runs; a view touched
 * from another thread (DiPlay's) can lose that barrier's number, so it stays. Every ordinary job then
 * waits behind it for good while redraws, which pass barriers, carry on: CarPlay on the phone stops
 * answering touch while the picture still moves.
 *
 * The dash video and joystick no longer go through the main thread, so they survive it; CarPlay's own
 * screen does not. One background thread pings the main thread every [PING_MILLIS]. When it has not
 * answered for [STUCK_MILLIS] and a barrier heads the queue, the barrier is leaked if it is still there
 * after a redraw that started after it was seen (that redraw would have taken a live one away): then it
 * is removed. The main thread's stack is logged once per stall either way.
 */
object MainThreadWatch {
    private const val TAG = "TracerPlay"
    private const val PING_MILLIS = 500L
    private const val STUCK_MILLIS = 2_000L

    private val tags = LinkedHashSet<String>()
    private var thread: Thread? = null

    internal var watcherFactory: () -> Thread = ::startDefaultWatcher

    @Synchronized fun acquire(tag: String) {
        tags += tag
        if (thread == null) {
            thread = watcherFactory()
        }
    }

    @Synchronized fun release(tag: String) {
        if (!tags.remove(tag) || tags.isNotEmpty()) return
        thread?.interrupt()
        thread = null
    }

    @Synchronized internal fun isActive(): Boolean = thread != null

    @Synchronized internal fun activeTags(): Set<String> = tags.toSet()

    @Synchronized internal fun resetForTest() {
        thread?.interrupt()
        thread = null
        tags.clear()
        watcherFactory = ::startDefaultWatcher
    }

    @Synchronized private fun isSameThread(t: Thread): Boolean = thread === t

    private fun startDefaultWatcher(): Thread = Watcher().let { w ->
        Thread({ w.runLoop() }, "main-watch").apply { isDaemon = true; start() }
    }

    /** Per-watcher state so a retiring thread can never race with a newly started watcher. */
    private class Watcher {
        @Volatile private var lastAnswer = SystemClock.uptimeMillis()
        @Volatile private var frameRanSince: Int? = null
        private var suspect: Int? = null

        fun runLoop() {
            val main = Handler(Looper.getMainLooper())
            val ping = Runnable { lastAnswer = SystemClock.uptimeMillis() }
            var reported = false
            val self = Thread.currentThread()
            while (!self.isInterrupted && isSameThread(self)) {
                main.post(ping)
                try {
                    Thread.sleep(PING_MILLIS)
                } catch (_: InterruptedException) {
                    break
                }
                if (self.isInterrupted || !isSameThread(self)) break
                val stuck = SystemClock.uptimeMillis() - lastAnswer
                if (stuck < STUCK_MILLIS) {
                    if (reported) Log.i(TAG, "main thread answers again")
                    reported = false
                    continue
                }
                if (!reported) {
                    reported = true
                    Log.w(TAG, "main thread stuck for $stuck ms; head of queue: ${headBarrier()?.let { "sync barrier $it" } ?: "no barrier"}\n    at " +
                        Looper.getMainLooper().thread.stackTrace.take(25).joinToString("\n    at "))
                }
                clearLeakedBarrier(main)
            }
        }

        private fun clearLeakedBarrier(main: Handler) {
            val token = headBarrier() ?: run { suspect = null; return }
            if (token != suspect) {
                suspect = token
                frameRanSince = null
                // Asynchronous, so it passes the barrier; the frame callback runs in the next redraw.
                main.sendMessage(Message.obtain(main) {
                    Choreographer.getInstance().postFrameCallback { frameRanSince = token }
                }.apply { isAsynchronous = true })
                return
            }
            if (frameRanSince != token) return // no redraw yet (the screen may be off): wait
            runCatching { removeSyncBarrier.invoke(Looper.getMainLooper().queue, token) }
                .onSuccess { Log.w(TAG, "main thread: removed leaked sync barrier $token (a redraw ran past it); ordinary jobs run again") }
                .onFailure { Log.e(TAG, "main thread: could not remove sync barrier $token", it) }
            suspect = null
        }
    }

    /** The token of the sync barrier at the head of the main queue, or null. */
    private fun headBarrier(): Int? {
        var head: String? = null
        runCatching { Looper.getMainLooper().dump({ line -> if (head == null && "Message 0:" in line) head = line }, "") }
        return head?.let { BARRIER.find(it)?.groupValues?.get(1)?.toIntOrNull() }
    }

    private val BARRIER = Regex("barrier=(\\d+)")

    private val removeSyncBarrier by lazy {
        MessageQueue::class.java.getDeclaredMethod("removeSyncBarrier", Int::class.javaPrimitiveType).apply { isAccessible = true }
    }
}

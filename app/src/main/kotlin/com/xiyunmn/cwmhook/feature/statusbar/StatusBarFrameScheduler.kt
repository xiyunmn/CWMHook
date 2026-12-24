package com.xiyunmn.cwmhook.feature.statusbar

import android.view.View
import android.view.ViewTreeObserver
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger

/** A bounded calibration over real draw traversals. It never owns a perpetual frame loop. */
internal class StatusBarFrameScheduler(private val root: View) : AutoCloseable {
    private var revision = 0L
    private var listener: ViewTreeObserver.OnPreDrawListener? = null
    private var observer: ViewTreeObserver? = null
    private var requestFrame: Runnable? = null

    fun schedule(valid: () -> Boolean, action: () -> Unit) {
        close()
        val ticket = revision
        val watched = root.viewTreeObserver
        val callback = ViewTreeObserver.OnPreDrawListener {
            if (ticket == revision) {
                if (!runCatching(valid).getOrDefault(false)) close()
                else {
                    close()
                    runCatching(action).onFailure {
                        ModuleFileLogger.w("CWMHook.StatusBar", "Frame calibration failed", it)
                    }
                }
            }
            true
        }
        observer = watched
        listener = callback
        watched.addOnPreDrawListener(callback)
        requestNextFrame(ticket)
    }

    private fun requestNextFrame(ticket: Long) {
        requestFrame?.let(root::removeCallbacks)
        val task = Runnable {
            if (ticket == revision) {
                requestFrame = null
                root.invalidate()
            }
        }
        requestFrame = task
        root.postOnAnimation(task)
    }

    override fun close() {
        revision++
        listener?.let { callback ->
            // Listeners registered before attachment migrate to the window's observer.
            (observer?.takeIf { it.isAlive } ?: root.viewTreeObserver).removeOnPreDrawListener(callback)
        }
        listener = null
        observer = null
        requestFrame?.let(root::removeCallbacks)
        requestFrame = null
    }
}

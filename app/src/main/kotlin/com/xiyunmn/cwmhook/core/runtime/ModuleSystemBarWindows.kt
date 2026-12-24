package com.xiyunmn.cwmhook.core.runtime

import android.view.Window
import java.util.WeakHashMap

/** Module pages render their own system bars. Shared metadata, without hooks or UI ownership. */
object ModuleSystemBarWindows {
    private val windows = WeakHashMap<Window, Boolean>()

    fun mark(window: Window?) {
        if (window != null) synchronized(windows) { windows[window] = true }
    }

    fun contains(window: Window): Boolean = synchronized(windows) { windows[window] == true }
}

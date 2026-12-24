package com.xiyunmn.cwmhook.feature.statusbar

/** Host View.draw can synchronously invoke scroll hooks. Sampling must never become a new event. */
internal object StatusBarSamplingGuard {
    private val drawing = ThreadLocal.withInitial { false }
    val active: Boolean get() = drawing.get()

    fun <T> sample(block: () -> T): T? {
        if (active) return null
        drawing.set(true)
        return try { block() } finally { drawing.set(false) }
    }
}

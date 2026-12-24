package com.xiyunmn.cwmhook.core.runtime

import com.xiyunmn.cwmhook.core.XposedCompat

/** 本代不可丢弃的任务。接收任务与切入退役状态必须在同一把锁内完成。 */
object ModuleLifetime {
    private var activeTasks = 0

    @Synchronized
    fun beginTask(): Boolean {
        if (XposedCompat.isRetiring()) return false
        activeTasks++
        return true
    }

    @Synchronized
    fun finishTask() {
        check(activeTasks > 0) { "Unpaired module task completion" }
        activeTasks--
    }

    @Synchronized
    internal fun canHotReload(): Boolean = activeTasks == 0 && !XposedCompat.isRetiring()

    @Synchronized
    internal fun beginHotReloadIfIdle(): Boolean {
        if (!canHotReload()) return false
        XposedCompat.beginHotReload()
        return true
    }
}

package com.xiyunmn.cwmhook.config.chapterbackup

import android.content.Context

data class ChapterBackupConfig(
    val enabled: Boolean,
    val version: Int,
    val exportTreeUri: String?,
    val includeIllustrations: Boolean = true,
    val unlocked: Boolean = false,
)

object ChapterBackupConfigStore {
    private const val PREF = "cwmhook_chapter_export"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_VERSION = "version"
    private const val KEY_EXPORT_TREE_URI = "export_tree_uri"
    private const val KEY_INCLUDE_ILLUSTRATIONS = "include_illustrations"
    private const val KEY_UNLOCKED = "unlocked"

    fun defaultConfig(): ChapterBackupConfig {
        return ChapterBackupConfig(enabled = false, version = 0, exportTreeUri = null)
    }

    fun readLocal(context: Context): ChapterBackupConfig {
        val prefs = appContext(context).getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val unlocked = isUnlocked(context)
        return ChapterBackupConfig(
            enabled = unlocked && prefs.getBoolean(KEY_ENABLED, false),
            unlocked = unlocked,
            version = prefs.getInt(KEY_VERSION, 0),
            exportTreeUri = prefs.getString(KEY_EXPORT_TREE_URI, null)?.takeIf { it.isNotBlank() },
            includeIllustrations = prefs.getBoolean(KEY_INCLUDE_ILLUSTRATIONS, true),
        )
    }

    // 阅读时长和章节导出共用本机解锁状态，兼容早期独立存储的标记。
    internal fun isUnlocked(context: Context): Boolean {
        val app = appContext(context)
        return app.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KEY_UNLOCKED, false) ||
            app.getSharedPreferences("cwmhook_hidden_features", Context.MODE_PRIVATE).getBoolean(KEY_UNLOCKED, false)
    }

    // 解锁只显示开关。临时开放入口期间留下的启用值不能在解锁时自动生效。
    internal fun unlock(context: Context): Boolean {
        if (isUnlocked(context)) return true
        val prefs = appContext(context).getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val previous = prefs.getBoolean(KEY_ENABLED, false)
        if (prefs.edit().putBoolean(KEY_UNLOCKED, true).putBoolean(KEY_ENABLED, false).commit()) return true
        // commit 失败时 SharedPreferences 可能已经更新内存。
        prefs.edit().remove(KEY_UNLOCKED).putBoolean(KEY_ENABLED, previous).commit()
        return false
    }

    fun writeLocal(context: Context, config: ChapterBackupConfig): Boolean {
        if (config.enabled && !isUnlocked(context)) return false
        return appContext(context).getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, config.enabled)
            .putInt(KEY_VERSION, config.version.coerceAtLeast(0))
            .putString(KEY_EXPORT_TREE_URI, config.exportTreeUri?.takeIf { it.isNotBlank() })
            .putBoolean(KEY_INCLUDE_ILLUSTRATIONS, config.includeIllustrations)
            .commit()
    }

    fun nextVersion(config: ChapterBackupConfig): Int {
        return if (config.version == Int.MAX_VALUE) 1 else config.version + 1
    }

    fun rememberExportTreeUri(context: Context, treeUri: String): Boolean {
        val current = readLocal(context)
        return writeLocal(
            context,
            current.copy(
                exportTreeUri = treeUri,
                version = nextVersion(current),
            ),
        )
    }

    fun clearExportTreeUri(context: Context): Boolean {
        val current = readLocal(context)
        return writeLocal(
            context,
            current.copy(
                exportTreeUri = null,
                version = nextVersion(current),
            ),
        )
    }

    private fun appContext(context: Context): Context {
        return context.applicationContext ?: context
    }
}

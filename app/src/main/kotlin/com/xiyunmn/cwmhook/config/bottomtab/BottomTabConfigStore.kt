package com.xiyunmn.cwmhook.config.bottomtab

import android.content.Context
import android.content.SharedPreferences
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import java.util.concurrent.atomic.AtomicBoolean

data class BottomTabSpec(
    val key: String,
    val index: Int,
    val buttonName: String,
    val label: String,
)

data class BottomTabConfig(
    val enabled: Boolean,
    val order: List<String>,
    val hidden: Set<String>,
    val version: Int,
    val scrollToTop: Boolean = false,
) {
    val activeHidden get() = if (enabled) BottomTabConfigStore.safeHidden(hidden) else emptySet()
}

object BottomTabConfigStore {
    const val PREF_NAME = "bottom_tab"
    private const val LEGACY_LOCAL_PREF = "bottom_tab_local"
    const val KEY_ENABLED = "enabled"
    const val KEY_ORDER = "order"
    const val KEY_HIDDEN = "hidden"
    private const val KEY_SCROLL_TO_TOP = "scroll_to_top"
    const val KEY_VERSION = "version"

    val TABS = listOf(
        BottomTabSpec("store", 0, "tabbtn0", "书城"),
        BottomTabSpec("rank", 1, "tabbtn1", "排行"),
        BottomTabSpec("shelf", 2, "tabbtn2", "读书"),
        BottomTabSpec("find", 3, "tabbtn3", "发现"),
        BottomTabSpec("mine", 4, "tabbtn4", "我的"),
    )

    val DEFAULT_ORDER = TABS.map { it.key }

    private val settingsTabs = setOf("shelf", "mine")

    fun hasSettingsEntry(visible: Collection<String>) = settingsTabs.any(visible::contains)

    // 旧配置可能把两个入口一起隐藏。优先恢复原有的书架入口，保留其余显隐和排序。
    fun safeHidden(hidden: Set<String>): Set<String> = when {
        hidden.containsAll(DEFAULT_ORDER) -> emptySet()
        hidden.containsAll(settingsTabs) -> hidden - "shelf"
        else -> hidden
    }

    private val tabKeys = DEFAULT_ORDER.toSet()
    private val migrating = AtomicBoolean()
    private data class LocalValue(val config: BottomTabConfig, val legacy: Boolean)

    // commit 失败后新 pref 的内存值仍可能存在，不能据此认定迁移成功。
    @Volatile private var previous: LocalValue? = null

    fun read(prefs: SharedPreferences?): BottomTabConfig {
        if (prefs == null) {
            return defaultConfig()
        }
        return sanitize(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            rawOrder = prefs.getString(KEY_ORDER, null),
            rawHidden = prefs.getString(KEY_HIDDEN, null),
            version = prefs.getInt(KEY_VERSION, 0),
            scrollToTop = prefs.getBoolean(KEY_SCROLL_TO_TOP, false),
        )
    }

    fun write(editor: SharedPreferences.Editor, config: BottomTabConfig): Boolean {
        val sanitized = sanitize(config.enabled, config.order.joinToString(","), config.hidden.joinToString(","),
            config.version, config.scrollToTop)
        return editor
            .putBoolean(KEY_ENABLED, sanitized.enabled)
            .putString(KEY_ORDER, sanitized.order.joinToString(","))
            .putString(KEY_HIDDEN, sanitized.hidden.joinToString(","))
            .putBoolean(KEY_SCROLL_TO_TOP, sanitized.scrollToTop)
            .putInt(KEY_VERSION, sanitized.version)
            .commit()
    }

    fun defaultConfig(): BottomTabConfig {
        return BottomTabConfig(
            enabled = false,
            order = DEFAULT_ORDER,
            hidden = emptySet(),
            version = 0,
        )
    }

    fun nextVersion(config: BottomTabConfig): Int {
        return if (config.version == Int.MAX_VALUE) 1 else config.version + 1
    }

    fun tabByKey(key: String): BottomTabSpec? {
        return TABS.firstOrNull { it.key == key }
    }

    fun isConfigKey(key: String?): Boolean {
        return key == null || key == KEY_ENABLED || key == KEY_ORDER || key == KEY_HIDDEN ||
            key == KEY_VERSION || key == KEY_SCROLL_TO_TOP
    }

    fun hasStoredConfig(prefs: SharedPreferences?): Boolean {
        return prefs?.contains(KEY_ENABLED) == true ||
            prefs?.contains(KEY_ORDER) == true ||
            prefs?.contains(KEY_HIDDEN) == true ||
            prefs?.contains(KEY_SCROLL_TO_TOP) == true ||
            prefs?.contains(KEY_VERSION) == true
    }

    fun readLocal(context: Context): BottomTabConfig {
        val app = context.applicationContext ?: context
        val value = localValue(app)
        if (value.legacy) migrate(app)
        return value.config
    }

    private fun localValue(app: Context): LocalValue {
        previous?.let { return it }
        val prefs = app.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (hasStoredConfig(prefs)) {
            return LocalValue(read(prefs), false)
        }
        val legacyPrefs = app.getSharedPreferences(LEGACY_LOCAL_PREF, Context.MODE_PRIVATE)
        return LocalValue(read(legacyPrefs), hasStoredConfig(legacyPrefs))
    }

    private fun migrate(app: Context) {
        if (!migrating.compareAndSet(false, true)) return
        if (!ModuleLifetime.beginTask()) {
            migrating.set(false)
            return
        }
        fun finish() {
            migrating.set(false)
            ModuleLifetime.finishTask()
        }
        try {
            Thread({
                try {
                    // 与用户保存串行，排队期间已有新配置时绝不覆盖。
                    synchronized(this) {
                        val current = localValue(app)
                        if (current.legacy && !writeLocal(app, current.config)) {
                            ModuleFileLogger.w("CWMHook.BottomTab", "Migration failed, keeping legacy preferences")
                        }
                    }
                } catch (failure: Throwable) {
                    ModuleFileLogger.w("CWMHook.BottomTab", "Migration failed", failure)
                } finally {
                    finish()
                }
            }, "CWMHook-BottomTabMigration").start()
        } catch (failure: Throwable) {
            finish()
            ModuleFileLogger.w("CWMHook.BottomTab", "Cannot start migration", failure)
        }
    }

    @Synchronized
    fun writeLocal(context: Context, config: BottomTabConfig): Boolean {
        val app = context.applicationContext ?: context
        previous = localValue(app)
        val persisted = write(
            app.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit(),
            config,
        )
        if (persisted) {
            previous = null
            runCatching {
                val legacy = app.getSharedPreferences(LEGACY_LOCAL_PREF, Context.MODE_PRIVATE)
                if (hasStoredConfig(legacy)) legacy.edit().clear().apply()
            }.onFailure { ModuleFileLogger.w("CWMHook.BottomTab", "Cannot clear legacy preferences", it) }
        }
        return persisted
    }

    private fun sanitize(
        enabled: Boolean,
        rawOrder: String?,
        rawHidden: String?,
        version: Int,
        scrollToTop: Boolean,
    ): BottomTabConfig {
        val parsedOrder = rawOrder
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { tabKeys.contains(it) }
            .orEmpty()

        val order = (parsedOrder + DEFAULT_ORDER)
            .distinct()
            .filter { tabKeys.contains(it) }

        val hidden = rawHidden
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { tabKeys.contains(it) }
            ?.toSet()
            .orEmpty()
            .let(::safeHidden)

        return BottomTabConfig(
            enabled = enabled,
            order = order,
            hidden = hidden,
            version = version.coerceAtLeast(0),
            scrollToTop = scrollToTop,
        )
    }
}

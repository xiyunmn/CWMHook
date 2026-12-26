package com.xiyunmn.cwmhook.core.hostui

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import java.util.concurrent.atomic.AtomicInteger

internal object HostSkinResolver {
    // 手动选择只在当前系统日夜周期内有效。实际选择仍由宿主写入 isNight。
    private val systemModeAtSelection = AtomicInteger(Configuration.UI_MODE_NIGHT_UNDEFINED)

    private fun systemMode(context: Context) =
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK

    private fun selectedNight(context: Context) =
        context.getSharedPreferences(CiweiMaoPackages.DEFAULT_PREF, Context.MODE_PRIVATE)
            .getBoolean("isNight", false)

    fun followsSystem(context: Context): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("IsfollowNight", false)

    fun beginManualTheme(context: Context): Boolean {
        if (!followsSystem(context)) return false
        systemModeAtSelection.set(systemMode(context))
        return true
    }

    fun clearManualTheme() = systemModeAtSelection.set(Configuration.UI_MODE_NIGHT_UNDEFINED)

    fun manualNight(context: Context): Boolean? {
        val initial = systemModeAtSelection.get()
        if (initial == Configuration.UI_MODE_NIGHT_UNDEFINED) return null
        if (systemMode(context.applicationContext ?: context) != initial) {
            systemModeAtSelection.compareAndSet(initial, Configuration.UI_MODE_NIGHT_UNDEFINED)
            return null
        }
        return selectedNight(context)
    }

    fun finishManualTheme(context: Context): Boolean {
        val selected = selectedNight(context)
        if (selected == (systemMode(context) == Configuration.UI_MODE_NIGHT_YES)) clearManualTheme()
        return selected
    }

    fun currentSkinKey(context: Context): String {
        val isNight = if (followsSystem(context)) {
            manualNight(context) ?: (systemMode(context) == Configuration.UI_MODE_NIGHT_YES)
        } else {
            selectedNight(context)
        }
        return if (isNight) {
            "night"
        } else {
            context.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("skinType", "yellow") ?: "yellow"
        }
    }

    fun color(context: Context, name: String, fallback: Int): Int {
        return providerColor(context, name) ?: plainColor(context, name) ?: fallback
    }

    fun skinnedColor(context: Context, name: String, skinKey: String, fallback: Int): Int {
        providerColor(context, name)?.let { return it }
        skinnedNames(name, skinKey).forEach { candidate ->
            plainColor(context, candidate)?.let { return it }
        }
        return fallback
    }

    fun drawableId(context: Context, name: String): Int {
        return resourceId(context, name, "drawable").takeIf { it != 0 }
            ?: resourceId(context, name, "mipmap")
    }

    fun skinnedDrawableId(context: Context, name: String, skinKey: String): Int {
        skinnedNames(name, skinKey).forEach { candidate ->
            drawableId(context, candidate).takeIf { it != 0 }?.let { return it }
        }
        return 0
    }

    fun skinnedNames(name: String, skinKey: String): List<String> {
        return when (skinKey) {
            "night" -> listOf("${name}_night", name)
            "green", "pink" -> listOf("${name}_$skinKey", name)
            else -> listOf(name)
        }
    }

    private fun providerColor(context: Context, name: String): Int? {
        val id = resourceId(context, name, "color")
        if (id == 0) {
            return null
        }
        val provider = currentResourceProvider(context) ?: return null
        return runCatching {
            provider.javaClass
                .getMethod("f", Int::class.javaPrimitiveType, String::class.java)
                .invoke(provider, id, name) as Int
        }.getOrNull()
    }

    private fun plainColor(context: Context, name: String): Int? {
        val id = resourceId(context, name, "color")
        if (id == 0) {
            return null
        }
        return runCatching { context.resources.getColor(id, context.theme) }.getOrNull()
    }

    private fun resourceId(context: Context, name: String, type: String): Int {
        return context.resources.getIdentifier(name, type, context.packageName)
    }

    private fun currentResourceProvider(context: Context): Any? {
        return runCatching {
            val managerClass = Class.forName("org.qcode.qskinloader.o.d", false, context.classLoader)
            val manager = managerClass.getMethod("h").invoke(null)
            manager.javaClass.getMethod("i").invoke(manager)
        }.getOrNull()
    }
}

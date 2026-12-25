package com.xiyunmn.cwmhook.core.compose

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.view.LayoutInflater
import com.xiyunmn.cwmhook.BuildConfig
import com.xiyunmn.cwmhook.R

/** The module class loader and APK supply Compose resources. Window, input and identity stay with the host. */
internal class ModuleComposeContext private constructor(
    host: Context,
    private val moduleResources: Resources,
) : ContextWrapper(host) {
    private val moduleTheme = moduleResources.newTheme().apply {
        applyStyle(android.R.style.Theme_Material_Light_NoActionBar, true)
    }

    override fun getClassLoader(): ClassLoader = ModuleComposeContext::class.java.classLoader!!
    override fun getResources(): Resources = moduleResources
    override fun getAssets(): AssetManager = moduleResources.assets
    override fun getTheme(): Resources.Theme = moduleTheme
    override fun setTheme(resid: Int) = moduleTheme.applyStyle(resid, true)
    override fun getSystemService(name: String): Any? = if (name == LAYOUT_INFLATER_SERVICE) {
        LayoutInflater.from(baseContext).cloneInContext(this)
    } else super.getSystemService(name)

    @Suppress("DEPRECATION")
    override fun createConfigurationContext(overrideConfiguration: Configuration): Context {
        val configuration = Configuration(resources.configuration).apply { updateFrom(overrideConfiguration) }
        return ModuleComposeContext(baseContext, Resources(assets, resources.displayMetrics, configuration))
    }

    companion object {
        @Suppress("DEPRECATION")
        fun create(activity: Activity): ModuleComposeContext {
            // Using the framework-provided identity avoids a package lookup under host visibility rules.
            val source = ModuleComposeEnvironment.resources(activity.applicationContext)
            val host = activity.resources
            val resources = Resources(source.assets, host.displayMetrics, Configuration(host.configuration))
            // R8 可以把固定字符串内联，运行时还需验证宿主窗口实际使用的资源包。
            check(resources.getResourcePackageName(R.string.module_compose_identity) == BuildConfig.APPLICATION_ID)
            check(resources.getText(R.string.module_compose_identity) == "CWMHook.Compose.Resources")
            return ModuleComposeContext(activity, resources)
        }
    }
}

internal object ModuleComposeEnvironment {
    private lateinit var moduleInfo: ApplicationInfo

    private val windows = mutableSetOf<ModuleCompositionOwner>()
    @Volatile private var moduleResources: Resources? = null

    fun configure(info: ApplicationInfo) {
        moduleInfo = ApplicationInfo(info)
        moduleResources = null
    }

    // 只缓存本代 APK 的资源。各窗口仍按当前宿主的配置单独创建 Resources 与主题。
    fun resources(context: Context): Resources = moduleResources
        ?: context.packageManager.getResourcesForApplication(moduleInfo).also { moduleResources = it }

    fun attached(owner: ModuleCompositionOwner) { windows.add(owner) }
    fun detached(owner: ModuleCompositionOwner) { windows.remove(owner) }

    fun refreshSkins() {
        windows.toList().forEach { it.refreshSkin() }
    }

    /** Called synchronously on the main thread, after individual feature teardown. */
    fun releaseAll() {
        moduleResources = null
        var failure: Throwable? = null
        for (owner in windows.toList().asReversed()) {
            runCatching { owner.dismiss() }.onFailure { if (failure == null) failure = it }
        }
        failure?.let { throw it }
    }
}

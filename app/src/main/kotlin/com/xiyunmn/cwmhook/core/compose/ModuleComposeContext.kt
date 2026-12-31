package com.xiyunmn.cwmhook.core.compose

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.view.LayoutInflater
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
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

// COUI 2.3.0 的滚轮会长期持有 applicationContext，并在工作线程里用它加载模块的 raw 音效。
// 只让滚轮的应用上下文使用模块资源，避免音效单例持有窗口或 Activity。
private class PickerApplicationContext(application: Context) : ContextWrapper(application) {
    private val moduleResources = ModuleComposeEnvironment.resources(application)

    override fun getApplicationContext(): Context = this
    override fun getResources(): Resources = moduleResources
    override fun getAssets(): AssetManager = moduleResources.assets
}

@Composable
internal fun ModulePickerScope(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val picker = remember(context) {
        val application = PickerApplicationContext(context.applicationContext)
        object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = application
        }
    }
    CompositionLocalProvider(LocalContext provides picker, content = content)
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

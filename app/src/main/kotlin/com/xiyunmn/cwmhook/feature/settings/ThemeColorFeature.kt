package com.xiyunmn.cwmhook.feature.settings

import android.app.Application
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfigStore
import com.xiyunmn.cwmhook.core.FeatureHooks
import com.xiyunmn.cwmhook.core.hostui.HostSkinResolver
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HostProcessInspector
import com.xiyunmn.cwmhook.host.ThemeColorHost
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

internal object ThemeColorFeature {
    private const val TAG = "CWMHook.ThemeColor"
    private val choosingColor = ThreadLocal<Boolean>()
    @Volatile var enabled = false
        set(value) {
            field = value
            if (!value) HostSkinResolver.clearManualTheme()
        }

    fun install(module: XposedModule, loader: ClassLoader) {
        val app = checkNotNull(HostProcessInspector.currentApplication())
        enabled = LibraryToolsConfigStore.readLocal(app).keepNightFollow
        val host = ThemeColorHost(loader)
        val hooks = FeatureHooks(module, TAG)
        // refreshSkin 和页面恢复都会重新查询日夜状态。跟随开关本身始终由宿主管理。
        val resolveMode = hooks.intercept(host.isNight, "mode") { chain ->
            HostSkinResolver.manualNight(app) ?: chain.proceed()
        }
        val guardWrite = hooks.intercept(host.setFollowNight, "follow") { chain ->
            if (chain.getArg(0) == false && choosingColor.get() == true) return@intercept null
            HostSkinResolver.clearManualTheme()
            chain.proceed()
        }
        val guardNotice = hooks.intercept(host.exitNotice, "notice") { chain ->
            if (choosingColor.get() == true) null else chain.proceed()
        }
        if (!resolveMode || !guardWrite || !guardNotice) return

        fun bind(label: String, id: String, resolve: () -> Method) {
            hooks.target(label) {
                val method = resolve()
                hooks.intercept(method, id) { chain -> chooseColor(app, id, chain) }
                // 371 的选色监听直接调用两个短方法，避免已编译代码内联提示或跟随写入。
                module.deoptimize(method)
            }
        }
        bind("装扮主题色", "theme", host::themeClick)
        bind("书架日夜切换", "shelf.mode", host::shelfModeClick)
        bind("阅读日夜切换", "reader.mode", host::readerModeClick)
        for ((name, listener) in host.readerColors) {
            bind("阅读底色 · $name", "reader.$listener") { host.readerClick(listener) }
        }
    }

    private fun chooseColor(app: Application, source: String, chain: XposedInterface.Chain): Any? {
        if (!enabled || choosingColor.get() == true || !HostSkinResolver.beginManualTheme(app)) return chain.proceed()
        choosingColor.set(true)
        return try {
            chain.proceed()
        } finally {
            choosingColor.remove()
            val night = HostSkinResolver.finishManualTheme(app)
            val follow = HostSkinResolver.followsSystem(app)
            ModuleFileLogger.i(TAG, "source=$source follow=$follow night=$night")
        }
    }
}

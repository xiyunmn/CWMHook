package com.xiyunmn.cwmhook.feature.settings

import android.app.Application
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfigStore
import com.xiyunmn.cwmhook.core.FeatureHooks
import com.xiyunmn.cwmhook.core.hostui.HostSkinResolver
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HostProcessInspector
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.host.ThemeColorHost
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

internal object ThemeColorFeature {
    private const val TAG = "CWMHook.ThemeColor"
    private val attachers = mutableMapOf<Class<*>, (Any) -> Unit>()

    fun attach(page: Any) {
        attachers.entries.singleOrNull { it.key.isInstance(page) }?.value?.invoke(page)
    }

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

        fun bind(id: String, method: Method, accepts: (XposedInterface.Chain) -> Boolean) {
            check(hooks.intercept(method, id) { chain ->
                if (enabled && accepts(chain)) chooseColor(app, id, chain) else chain.proceed()
            })
            module.deoptimize(method)
        }
        val scope = HookDiagnostics.scope()
        fun observe(label: String, id: String, source: ThemeColorHost.Listener) {
            if (source.page in attachers) return
            HookDiagnostics.source(label, "等待页面")
            val resolved = mutableSetOf<Method>()
            val attach: (Any) -> Unit = { page ->
                scope?.run {
                    hooks.target(label) {
                        val binding = source.resolve(page)
                        if (binding.method !in resolved) {
                            bind(id, binding.method) { source.matches(binding, it.thisObject) }
                            resolved.add(binding.method)
                        }
                        HookDiagnostics.source(label, "运行时绑定 · ${binding.type.name.substringAfterLast('.')}")
                    }
                }
            }
            check(hooks.after(source.resume, "$id.bind") { it.thisObject?.let(attach) })
            attachers[source.page] = attach
        }
        hooks.target("装扮主题色") { observe("装扮主题色", "theme", host.themeClick()) }
        hooks.target("书架日夜切换") { observe("书架日夜切换", "shelf.mode", host.shelfMode()) }
        hooks.target("阅读日夜切换") { observe("阅读日夜切换", "reader.mode", host.readerMode()) }
        hooks.target("阅读底色") {
            val colors = host.colors()
            for (method in colors) bind("reader.color", method) { host.isColorButton(it.getArg(0)) }
            HookDiagnostics.source("阅读底色", "DexKit · ${colors.size} 个监听器")
            if (colors.size != ThemeColorHost.colorViews.size) {
                throw HookDiagnostics.ResolutionFailure("仅定位 ${colors.size}/${ThemeColorHost.colorViews.size} 个底色入口")
            }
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

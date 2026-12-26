package com.xiyunmn.cwmhook.feature.startupopt

import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import android.app.Activity
import android.os.Handler
import android.os.Message
import com.xiyunmn.cwmhook.config.startupopt.StartupOptimizeConfig
import com.xiyunmn.cwmhook.config.startupopt.StartupOptimizeConfigStore
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.feature.startupprobe.StartupNetworkTaskProbe
import com.xiyunmn.cwmhook.feature.startupprobe.StartupTimelineProbe
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.performance.PerformanceHost
import com.xiyunmn.cwmhook.host.performance.StartupHost
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap

object StartupOptimizeHookInstaller {
    private const val TAG = "CWMHook.StartupOptimize"
    private const val WELCOME_CHECK = 11
    private const val THIRD_PARTY_SPLASH_MESSAGE = 12
    private val checkingWelcome = ThreadLocal<Activity>()

    private val continuedWelcomeActivities = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())
    private val skippedAdvertisementActivities = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())

    private var splashHooked = false
    private var welcomeDelayedMessageHooked = false
    private var welcomeSplashHooked = false
    private var welcomePrefetchHooked = false
    private var mainPrefetchHooked = false
    private var advertisementHooked = false
    @Volatile
    private var cachedConfig: StartupOptimizeConfig? = null

    fun install(module: XposedModule, classLoader: ClassLoader) {
        installSplashHook(module, classLoader)
        installWelcomeDelayedMessageHook(module, classLoader)
        installWelcomeSplashHook(module, classLoader)
        installStartPagePrefetchHooks(module, classLoader)
        installAdvertisementFallbackHook(module, classLoader)
        StartupNetworkTaskProbe.install(module, classLoader)
    }

    fun retryDeferredHooks(module: XposedModule, classLoader: ClassLoader, reason: String) {
        if (allHooksInstalled()) {
            StartupNetworkTaskProbe.install(module, classLoader)
            return
        }
        ModuleFileLogger.i(TAG, "Retry startup optimize hooks: $reason")
        install(module, classLoader)
    }

    private fun installSplashHook(module: XposedModule, classLoader: ClassLoader) {
        if (splashHooked) {
            return
        }
        val splashClass = findHostClass(CiweiMaoClasses.SPLASH_ACTIVITY, classLoader) ?: return
        val method = declaredMethod(splashClass, "goAdvSelf") ?: return
        val hooked = XposedCompat.interceptProtective(module, method, "$TAG.SplashActivity.goAdvSelf") { chain ->
            val activity = chain.thisObject as? Activity
            val config = activity?.startupOptimizeConfig()
            if (config?.shouldSkipSelfSplash() == true) {
                StartupTimelineProbe.mark("StartupOptimize.selfSplashSkipped")
                ModuleFileLogger.i(TAG, "Self splash skipped before AdvertisementActivity")
                false
            } else {
                chain.proceed()
            }
        }
        if (hooked) {
            splashHooked = true
            ModuleFileLogger.i(TAG, "SplashActivity.goAdvSelf hook installed")
        }
    }

    private fun installWelcomeDelayedMessageHook(module: XposedModule, classLoader: ClassLoader) {
        if (welcomeDelayedMessageHooked) return
        val welcome = runCatching { StartupHost.Welcome(PerformanceHost(classLoader)) }.getOrElse {
            ModuleFileLogger.w(TAG, "Welcome splash dispatch unavailable", it)
            return
        }
        // 仅接管欢迎页已经选中的开屏分支，任务页和网页初始化仍由宿主处理。
        val initHooked = XposedCompat.interceptProtective(module, welcome.initAd, "$TAG.WelcomeActivity.initAd") { chain ->
            val activity = checkingWelcome.get() ?: return@interceptProtective chain.proceed()
            checkingWelcome.remove()
            if (continueWelcomeToMain(activity, "skip welcome ad initialization")) null else chain.proceed()
        }
        if (!initHooked) return
        val scope = HookDiagnostics.scope()
        welcomeDelayedMessageHooked = XposedCompat.hookAfter(module, welcome.create, "$TAG.WelcomeActivity.bind") { chain ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            scope?.run {
                val label = "欢迎页消息"
                runCatching {
                    val binding = welcome.dispatch(activity)
                    check(XposedCompat.interceptProtective(module, binding.method, "$TAG.WelcomeActivity.handleMessage") { call ->
                        val message = call.getArg(0) as? Message
                        val handler = call.thisObject as? Handler
                        if (handler == null || message?.what != WELCOME_CHECK) return@interceptProtective call.proceed()
                        val page = binding.receiver(handler) as? Activity ?: return@interceptProtective call.proceed()
                        if (!welcome.matches(page, handler) || !page.startupOptimizeConfig().shouldSkipThirdPartySplash()) {
                            return@interceptProtective call.proceed()
                        }
                        checkingWelcome.set(page)
                        try {
                            call.proceed()
                        } finally {
                            checkingWelcome.remove()
                            if (page in continuedWelcomeActivities) handler.removeMessages(THIRD_PARTY_SPLASH_MESSAGE)
                        }
                    })
                    HookDiagnostics.resolved(label)
                    HookDiagnostics.source(label, "运行时绑定 · ${binding.type.name.substringAfterLast('.')}")
                }.onFailure { HookDiagnostics.unavailable(label, HookDiagnostics.failure(it)) }
            }
        }
    }

    private fun installWelcomeSplashHook(module: XposedModule, classLoader: ClassLoader) {
        if (welcomeSplashHooked) {
            return
        }
        val welcomeClass = findHostClass(CiweiMaoClasses.WELCOME_ACTIVITY, classLoader) ?: return
        val method = declaredMethod(welcomeClass, "showAdvTob") ?: return
        val hooked = XposedCompat.interceptProtective(module, method, "$TAG.WelcomeActivity.showAdvTob") { chain ->
            val activity = chain.thisObject as? Activity
            val config = activity?.startupOptimizeConfig()
            if (activity != null && config?.shouldSkipThirdPartySplash() == true &&
                continueWelcomeToMain(activity, "skip showAdvTob")
            ) {
                StartupTimelineProbe.mark("StartupOptimize.showAdvTobSkipped")
                null
            } else {
                chain.proceed()
            }
        }
        if (hooked) {
            welcomeSplashHooked = true
            ModuleFileLogger.i(TAG, "WelcomeActivity.showAdvTob hook installed")
        }
    }

    private fun installStartPagePrefetchHooks(module: XposedModule, classLoader: ClassLoader) {
        if (!welcomePrefetchHooked) {
            findHostClass(CiweiMaoClasses.WELCOME_ACTIVITY, classLoader)
                ?.let { declaredMethod(it, "getStartImg") }
                ?.let { method ->
                    val hooked = XposedCompat.interceptProtective(
                        module,
                        method,
                        "$TAG.WelcomeActivity.getStartImg",
                    ) { chain ->
                        val activity = chain.thisObject as? Activity
                        val config = activity?.startupOptimizeConfig()
                        if (config?.shouldDisableStartPagePrefetch() == true) {
                            StartupTimelineProbe.mark("StartupOptimize.welcomePrefetchSkipped")
                            ModuleFileLogger.i(TAG, "WelcomeActivity start page prefetch skipped")
                            null
                        } else {
                            chain.proceed()
                        }
                    }
                    if (hooked) {
                        welcomePrefetchHooked = true
                        ModuleFileLogger.i(TAG, "WelcomeActivity.getStartImg hook installed")
                    }
                }
        }

        if (!mainPrefetchHooked) {
            findHostClass(CiweiMaoClasses.MAIN_FRAME_ACTIVITY, classLoader)
                ?.let { declaredMethod(it, "getStartImg") }
                ?.let { method ->
                    val hooked = XposedCompat.interceptProtective(
                        module,
                        method,
                        "$TAG.MainFrameActivity.getStartImg",
                    ) { chain ->
                        val activity = chain.thisObject as? Activity
                        val config = activity?.startupOptimizeConfig()
                        if (config?.shouldDisableStartPagePrefetch() == true) {
                            StartupTimelineProbe.mark("StartupOptimize.mainPrefetchSkipped")
                            ModuleFileLogger.i(TAG, "MainFrameActivity start page prefetch skipped")
                            null
                        } else {
                            chain.proceed()
                        }
                    }
                    if (hooked) {
                        mainPrefetchHooked = true
                        ModuleFileLogger.i(TAG, "MainFrameActivity.getStartImg hook installed")
                    }
                }
        }
    }

    private fun installAdvertisementFallbackHook(module: XposedModule, classLoader: ClassLoader) {
        if (advertisementHooked) {
            return
        }
        val advertisementClass = findHostClass(CiweiMaoClasses.ADVERTISEMENT_ACTIVITY, classLoader) ?: return
        val method = declaredMethod(advertisementClass, "onResume") ?: return
        val hooked = XposedCompat.hookAfter(module, method, "$TAG.AdvertisementActivity.onResume") { chain ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            val config = activity.startupOptimizeConfig()
            if (!config.shouldSkipAdvertisementActivity() || activity.isFinishing) {
                return@hookAfter
            }
            if (activity in skippedAdvertisementActivities) {
                return@hookAfter
            }
            try {
                val handler = declaredField(activity.javaClass, "handler")?.get(activity) as? Handler
                // The host countdown also posts an immediate message 0. Keep it if already queued.
                if (handler?.hasMessages(0) == true) return@hookAfter
                if (handler?.sendEmptyMessage(0) != true) {
                    ModuleFileLogger.w(TAG, "AdvertisementActivity fallback message not queued")
                    return@hookAfter
                }
            } catch (failure: Throwable) {
                ModuleFileLogger.e(TAG, "AdvertisementActivity fallback dispatch failed", failure)
                return@hookAfter
            }
            skippedAdvertisementActivities.add(activity)
            StartupTimelineProbe.mark("StartupOptimize.advertisementFallbackSkipped")
            ModuleFileLogger.i(TAG, "AdvertisementActivity fallback message queued")
        }
        if (hooked) {
            advertisementHooked = true
            ModuleFileLogger.i(TAG, "AdvertisementActivity fallback hook installed")
        }
    }

    private fun continueWelcomeToMain(activity: Activity, reason: String): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return true
        val method = findNoArgMethod(activity.javaClass, "goMain")
        if (method == null) {
            ModuleFileLogger.w(TAG, "WelcomeActivity.goMain unavailable: reason=$reason")
            return false
        }
        // Reserve before invoking goMain so a synchronous re-entry cannot navigate twice.
        if (!continuedWelcomeActivities.add(activity)) return true
        try {
            method.invoke(activity)
        } catch (failure: Throwable) {
            // In 371 goMain calls startActivity, overridePendingTransition, then finish.
            // The transition can fail after launch while isFinishing is still false.
            val cause = (failure as? InvocationTargetException)?.targetException ?: failure
            val frames = cause.stackTrace
            val caller = frames.indexOfFirst {
                it.className == method.declaringClass.name && it.methodName == method.name
            }
            val step = frames.getOrNull(caller - 1)?.methodName
            val closed = activity.isFinishing || activity.isDestroyed
            val handled = closed || step == "overridePendingTransition" || step == "finish"
            if (!handled) {
                continuedWelcomeActivities.remove(activity)
            } else if (!closed && step == "overridePendingTransition") {
                runCatching { activity.finish() }.onFailure {
                    ModuleFileLogger.e(TAG, "Could not finish WelcomeActivity after transition error", it)
                }
            }
            ModuleFileLogger.e(TAG, "WelcomeActivity.goMain failed: reason=$reason, handled=$handled", cause)
            return handled
        }
        StartupTimelineProbe.mark("StartupOptimize.welcomeContinued", reason)
        ModuleFileLogger.i(TAG, "WelcomeActivity continued to main: reason=$reason")
        return true
    }

    private fun Activity.startupOptimizeConfig(): StartupOptimizeConfig {
        cachedConfig?.let { return it }
        return StartupOptimizeConfigStore.readLocal(this).also { cachedConfig = it }
    }

    private fun StartupOptimizeConfig.shouldSkipSelfSplash(): Boolean {
        return enabled && skipSelfSplash
    }

    private fun StartupOptimizeConfig.shouldSkipThirdPartySplash(): Boolean {
        return enabled && skipThirdPartySplash
    }

    private fun StartupOptimizeConfig.shouldDisableStartPagePrefetch(): Boolean {
        return enabled && disableStartPagePrefetch
    }

    private fun StartupOptimizeConfig.shouldSkipAdvertisementActivity(): Boolean {
        return enabled && skipAdvertisementActivity
    }

    private fun findHostClass(name: String, classLoader: ClassLoader): Class<*>? {
        return XposedCompat.findClassOrNull(name, classLoader).also { clazz ->
            if (clazz == null) {
                ModuleFileLogger.i(TAG, "Host class not visible yet: $name")
            }
        }
    }

    private fun declaredMethod(clazz: Class<*>, name: String): Method? {
        return runCatching {
            clazz.getDeclaredMethod(name).also { it.isAccessible = true }
        }.getOrElse { throwable ->
            ModuleFileLogger.e(TAG, "Method not found: ${clazz.name}.$name", throwable)
            null
        }
    }

    private fun findNoArgMethod(clazz: Class<*>, name: String): Method? {
        var current: Class<*>? = clazz
        while (current != null) {
            runCatching {
                return current.getDeclaredMethod(name).also { it.isAccessible = true }
            }
            current = current.superclass
        }
        return null
    }

    private fun declaredField(clazz: Class<*>, name: String): Field? {
        return runCatching {
            clazz.getDeclaredField(name).also { it.isAccessible = true }
        }.getOrNull()
    }

    private fun allHooksInstalled(): Boolean {
        return splashHooked &&
            welcomeDelayedMessageHooked &&
            welcomeSplashHooked &&
            welcomePrefetchHooked &&
            mainPrefetchHooked &&
            advertisementHooked
    }
}

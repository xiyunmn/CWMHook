package com.xiyunmn.cwmhook.entry

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.util.Log
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.compose.ModuleComposeEnvironment
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.HostProcessInspector
import com.xiyunmn.cwmhook.feature.startupprobe.StartupNetworkTaskProbe
import com.xiyunmn.cwmhook.feature.startupprobe.StartupTimelineProbe
import com.xiyunmn.cwmhook.feature.startupprobe.StartupTaskPolicy
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.HostDexIndex
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import com.xiyunmn.cwmhook.plan.CiweiMaoHookPlanner
import com.xiyunmn.cwmhook.plan.HookInstaller
import com.xiyunmn.cwmhook.runtime.HotReloadCoordinator
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam

class CiweiMaoHookModule : XposedModule() {
    private var processName: String = ""
    private val installer = HookInstaller(this)
    private var firstHostActivity = true

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        processName = param.processName
        if (!CiweiMaoHookPlanner.supports(processName)) return
        XposedCompat.attach(this)
        ModuleComposeEnvironment.configure(moduleApplicationInfo)
        StartupTimelineProbe.mark("moduleLoaded", processName)
        log(Log.INFO, TAG, "Module loaded in process $processName")
        log(Log.INFO, TAG, "Framework $frameworkName $frameworkVersionCode, API $apiVersion")
        ModuleFileLogger.i(TAG, "Module loaded in process $processName")
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (!CiweiMaoHookPlanner.supports(processName) || param.packageName != CiweiMaoPackages.NOVEL || !param.isFirstPackage) {
            return
        }

        log(
            Log.INFO,
            TAG,
            "Target package ready: package=${param.packageName}, " +
                "process=$processName, classLoader=${param.classLoader}"
        )
        ModuleFileLogger.i(
            TAG,
            "Target package ready: package=${param.packageName}, " +
                "process=$processName, classLoader=${param.classLoader}"
        )
        StartupTaskPolicy.onColdStart()
        StartupTimelineProbe.mark("packageReady", processName)
        installStartupProbe()
        installer.install(CiweiMaoHookPlanner.packageReady, param.classLoader, "packageReady")
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        if (!CiweiMaoHookPlanner.supports(processName)) return true
        val state = HotReloadCoordinator.prepare(processName) ?: return false
        state.putBundle("requestExtras", param.extras)
        param.setSavedInstanceState(state)
        return true
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        processName = param.processName
        if (!CiweiMaoHookPlanner.supports(processName)) {
            param.oldHookHandles.forEach { runCatching { it.unhook() } }
            return
        }
        XposedCompat.attach(this)
        ModuleComposeEnvironment.configure(moduleApplicationInfo)
        val application = HostProcessInspector.currentApplication()
        if (application != null) {
            ModuleFileLogger.init(application, processName)
            StartupTimelineProbe.configure(application, "hotReloaded")
            StartupNetworkTaskProbe.configure(application)
            HookDiagnostics.observeHost(application, processName)
        }
        val loader = HotReloadCoordinator.resolveHostClassLoader()
        XposedCompat.beginHookReplacement(param.oldHookHandles)
        try {
            installStartupProbe()
            if (loader != null) {
                installer.install(CiweiMaoHookPlanner.applicationReady, loader, "hotReloaded")
            } else {
                ModuleFileLogger.w(TAG, "Host loader unavailable at reload, waiting for host lifecycle")
            }
        } finally {
            val counts = XposedCompat.finishHookReplacement()
            HookDiagnostics.recordReload(counts)
            val message = "Hot reload: process=$processName oldHooks=${param.oldHookHandles.size} $counts"
            log(Log.INFO, TAG, message)
            ModuleFileLogger.i(TAG, message)
        }
        if (application != null && loader != null) resolveHost(application, loader, activityReady = true)
        HotReloadCoordinator.restoreAfterReload()
    }

    private fun resolveHost(app: Application, loader: ClassLoader, activityReady: Boolean = false) {
        HostDexIndex.start(app, loader, moduleApplicationInfo, activityReady) {
            installer.retryMissing(CiweiMaoHookPlanner.applicationReady, loader, "dexReady")
        }
    }

    private fun Application.hostLoader(): ClassLoader =
        if (javaClass.name == CiweiMaoClasses.APP) javaClass.classLoader ?: classLoader else classLoader

    private fun installStartupProbe() {
        installApplicationAttachProbe()
        installApplicationOnCreateProbe()
        installActivityStartupProbe()
    }

    private fun installApplicationAttachProbe() {
        val attach = runCatching {
            Application::class.java.getDeclaredMethod("attach", Context::class.java).also { it.isAccessible = true }
        }.getOrElse { throwable ->
            log(Log.ERROR, TAG, "Failed to install Application.attach probe", throwable)
            ModuleFileLogger.e(TAG, "Failed to install Application.attach probe", throwable)
            return
        }
        val hooked = XposedCompat.interceptProtective(this, attach, "$TAG.Application.attach") { chain ->
            val applicationName = chain.thisObject.javaClass.name
            val baseContext = chain.getArg(0) as? Context
            if (baseContext != null) {
                ModuleFileLogger.init(baseContext, processName)
                StartupTimelineProbe.configure(baseContext, "Application.attach:$applicationName")
                StartupNetworkTaskProbe.configure(baseContext)
            }
            StartupTimelineProbe.mark("Application.attach.begin", startupClassLabel(applicationName))
            val result = chain.proceed()
            StartupTimelineProbe.mark("Application.attach.end", startupClassLabel(applicationName))
            result
        }
        if (!hooked) {
            log(Log.ERROR, TAG, "Failed to install Application.attach probe")
            ModuleFileLogger.e(TAG, "Failed to install Application.attach probe")
        }
    }

    private fun installApplicationOnCreateProbe() {
        val onCreate = runCatching { Application::class.java.getDeclaredMethod("onCreate") }.getOrElse { throwable ->
            log(Log.ERROR, TAG, "Failed to install startup probe", throwable)
            ModuleFileLogger.e(TAG, "Failed to install startup probe", throwable)
            return
        }
        val hooked = XposedCompat.interceptProtective(this, onCreate, "$TAG.Application.onCreate") { chain ->
            val application = chain.thisObject as? Application
            val applicationName = chain.thisObject.javaClass.name
            if (application != null) {
                ModuleFileLogger.init(application, processName)
                StartupTimelineProbe.configure(application, "Application.onCreate:$applicationName")
                StartupNetworkTaskProbe.configure(application)
            }
            StartupTimelineProbe.mark("Application.onCreate.begin", startupClassLabel(applicationName))
            log(
                Log.INFO,
                TAG,
                "Application.onCreate: $applicationName"
            )
            ModuleFileLogger.i(TAG, "Application.onCreate begin: $applicationName")
            try {
                val result = chain.proceed()
                if (application?.packageName == CiweiMaoPackages.NOVEL) {
                    // SecShell calls the framework method before the reader Application does.
                    // Only the latter owns the business loader used by long-lived host bridges.
                    HookDiagnostics.observeHost(application, processName)
                    val entries = if (applicationName == CiweiMaoClasses.APP) {
                        resolveHost(application, application.hostLoader())
                        CiweiMaoHookPlanner.applicationReady
                    } else {
                        CiweiMaoHookPlanner.packageReady
                    }
                    installer.install(entries, application.hostLoader(), "Application.onCreate:$applicationName")
                }
                ModuleFileLogger.i(TAG, "Application.onCreate end: $applicationName")
                StartupTimelineProbe.mark("Application.onCreate.end", startupClassLabel(applicationName))
                if (applicationName == CiweiMaoClasses.APP) {
                    StartupTimelineProbe.dumpOnce("realApplication.onCreate")
                }
                result
            } catch (throwable: Throwable) {
                ModuleFileLogger.e(TAG, "Application.onCreate failed: $applicationName", throwable)
                throw throwable
            }
        }
        if (!hooked) {
            log(Log.ERROR, TAG, "Failed to install startup probe")
            ModuleFileLogger.e(TAG, "Failed to install startup probe")
        }
    }

    private fun installActivityStartupProbe() {
        XposedCompat.hookAfter(
            this,
            Activity::class.java.getDeclaredMethod("onCreate", Bundle::class.java),
            "$TAG.Activity.onCreate.startupProbe",
        ) { chain ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            if (firstHostActivity && activity.packageName == CiweiMaoPackages.NOVEL) {
                firstHostActivity = false
                activity.application?.let {
                    HookDiagnostics.observeHost(it, processName)
                    resolveHost(it, it.hostLoader(), activityReady = true)
                }
                installer.retryMissing(CiweiMaoHookPlanner.applicationReady, activity.classLoader)
            }
            val label = startupActivityLabel(activity.javaClass.name) ?: return@hookAfter
            StartupTimelineProbe.configure(activity, "Activity.onCreate:$label")
            StartupTimelineProbe.mark("Activity.onCreate", label)
            if (activity.javaClass.name == CiweiMaoClasses.MAIN_FRAME_ACTIVITY) {
                StartupTaskPolicy.onMainCreated(activity)
                StartupTimelineProbe.dumpOnce("MainFrameActivity.onCreate")
            }
        }
        XposedCompat.hookAfter(
            this,
            Activity::class.java.getDeclaredMethod("onResume"),
            "$TAG.Activity.onResume.startupProbe",
        ) { chain ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            val label = startupActivityLabel(activity.javaClass.name) ?: return@hookAfter
            StartupTimelineProbe.mark("Activity.onResume", label)
        }
        XposedCompat.hookAfter(
            this,
            Activity::class.java.getDeclaredMethod("onPostResume"),
            "$TAG.Activity.onPostResume.startupProbe",
        ) { chain ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            val label = startupActivityLabel(activity.javaClass.name) ?: return@hookAfter
            StartupTimelineProbe.mark("Activity.onPostResume", label)
            if (activity.javaClass.name == CiweiMaoClasses.MAIN_FRAME_ACTIVITY) {
                StartupTimelineProbe.dumpOnce("MainFrameActivity.onPostResume")
            }
        }
    }

    private fun startupClassLabel(className: String): String {
        return when (className) {
            CiweiMaoClasses.SHELL_APP -> "SecShell"
            CiweiMaoClasses.APP -> "App"
            else -> className.substringAfterLast('.')
        }
    }

    private fun startupActivityLabel(className: String): String? {
        return when (className) {
            CiweiMaoClasses.SPLASH_ACTIVITY -> "SplashActivity"
            CiweiMaoClasses.WELCOME_ACTIVITY -> "WelcomeActivity"
            CiweiMaoClasses.ADVERTISEMENT_ACTIVITY -> "AdvertisementActivity"
            CiweiMaoClasses.MAIN_FRAME_ACTIVITY -> "MainFrameActivity"
            else -> null
        }
    }

    private companion object {
        const val TAG = "CWMHook"
    }
}

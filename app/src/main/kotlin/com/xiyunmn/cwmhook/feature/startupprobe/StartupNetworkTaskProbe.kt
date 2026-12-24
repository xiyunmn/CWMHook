package com.xiyunmn.cwmhook.feature.startupprobe

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.xiyunmn.cwmhook.config.debug.DebugConfigStore
import com.xiyunmn.cwmhook.config.startupopt.StartupOptimizeConfigStore
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HostLoadActivityTracker
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicInteger

object StartupNetworkTaskProbe {
    private const val TAG = "CWMHook.StartupNetwork"
    private const val STARTUP_WINDOW_MS = 30_000L
    private const val MAX_TASK_LINES = 120
    private const val MAX_NET_LINES = 120
    private const val SLOW_NET_MS = 900L

    private val taskLines = AtomicInteger()
    private val netLines = AtomicInteger()

    @Volatile
    private var baseElapsedMs = 0L

    @Volatile
    private var hookedBaseTask: Class<*>? = null

    @Volatile
    private var hookedNetUtils: Class<*>? = null

    @Volatile
    private var startupConfig = StartupOptimizeConfigStore.defaultConfig()

    @Volatile
    private var probeEnabled = false

    @Volatile
    private var lastConfigReadMs = 0L

    fun configure(context: Context) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastConfigReadMs < 1_500L) {
            return
        }
        lastConfigReadMs = now
        startupConfig = runCatching {
            StartupOptimizeConfigStore.readLocal(context)
        }.getOrDefault(StartupOptimizeConfigStore.defaultConfig())
        probeEnabled = runCatching {
            DebugConfigStore.readLocal(context).detailedFileLogEnabled
        }.getOrDefault(false)
    }

    fun install(module: XposedModule, classLoader: ClassLoader) {
        if (baseElapsedMs == 0L) {
            baseElapsedMs = SystemClock.elapsedRealtime()
        }
        installBaseTaskProbe(module, classLoader)
        installNetUtilsProbe(module, classLoader)
    }

    fun prepareForHotReload() {
        hookedBaseTask = null
        hookedNetUtils = null
    }

    private fun installBaseTaskProbe(module: XposedModule, classLoader: ClassLoader) {
        val baseTaskClass = XposedCompat.findClassOrNull(CiweiMaoClasses.BASE_TASK_NEW, classLoader) ?: return
        if (hookedBaseTask === baseTaskClass) return
        val executeMethod = runCatching {
            baseTaskClass.getDeclaredMethod("execute", Array<Any>::class.java).also { it.isAccessible = true }
        }.getOrNull() ?: return
        val taskContextField = runCatching {
            baseTaskClass.getDeclaredField("context").also { it.isAccessible = true }
        }.getOrNull()

        val hooked = XposedCompat.interceptProtective(module, executeMethod, "$TAG.BaseTaskNew.execute") { chain ->
            HostLoadActivityTracker.onTaskScheduled()
            val task = chain.thisObject ?: return@interceptProtective chain.proceed()
            runCatching { taskContextField?.get(task) as? Context }.getOrNull()?.let(::configure)
            val config = startupConfig
            if (!config.enabled && !probeEnabled) {
                return@interceptProtective chain.proceed()
            }

            val startMs = SystemClock.elapsedRealtime()
            val scheduledMs = StartupTaskPolicy.consumeDelivery(task)
            val args = chain.getArg(0) as? Array<*>
            val deferred = scheduledMs == null && StartupTaskPolicy.deferIfNeeded(
                config, startMs - baseElapsedMs, startMs, task, executeMethod, args,
            )
            val result = if (deferred) null else chain.proceed()
            if (probeEnabled && shouldLogTask(startMs)) {
                // 观测失败不能让保护模式重新执行已经接管的调用。
                runCatching {
                    val taskName = task.javaClass.name
                    val category = taskCategory(taskName)
                    logTask(
                        startMs = startMs,
                        taskName = taskName,
                        category = if (deferred) "$category-delayed" else category,
                        args = args,
                        scheduleCostMs = SystemClock.elapsedRealtime() - startMs,
                        caller = if (scheduledMs != null) "delayed:${startMs - scheduledMs}ms" else callerFromStack(),
                    )
                }
            }
            result
        }
        if (hooked) {
            hookedBaseTask = baseTaskClass
            ModuleFileLogger.i(TAG, "BaseTaskNew execute probe installed")
        }
    }

    private fun installNetUtilsProbe(module: XposedModule, classLoader: ClassLoader) {
        val netUtilsClass = XposedCompat.findClassOrNull(CiweiMaoClasses.NET_UTILS, classLoader) ?: return
        if (hookedNetUtils === netUtilsClass) return
        val hookedAll = hookNativeLogSwitch(module, netUtilsClass) and
            hookNetMethod(
                module = module,
                netUtilsClass = netUtilsClass,
                name = "track",
                parameterTypes = arrayOf(
                    Context::class.java,
                    Int::class.javaPrimitiveType!!,
                    String::class.java,
                    Int::class.javaPrimitiveType!!,
                ),
            ) and
            hookNetMethod(
                module = module,
                netUtilsClass = netUtilsClass,
                name = "trackF",
                parameterTypes = arrayOf(
                    Context::class.java,
                    Int::class.javaPrimitiveType!!,
                    String::class.java,
                    Int::class.javaPrimitiveType!!,
                    String::class.java,
                ),
            ) and
            hookNetMethod(
                module = module,
                netUtilsClass = netUtilsClass,
                name = "trackAuthor",
                parameterTypes = arrayOf(
                    Context::class.java,
                    Int::class.javaPrimitiveType!!,
                    String::class.java,
                    Int::class.javaPrimitiveType!!,
                ),
            ) and
            hookNetMethod(
                module = module,
                netUtilsClass = netUtilsClass,
                name = "trackAuthorF",
                parameterTypes = arrayOf(
                    Context::class.java,
                    Int::class.javaPrimitiveType!!,
                    String::class.java,
                    Int::class.javaPrimitiveType!!,
                    String::class.java,
                ),
            ) and
            hookNetMethod(
                module = module,
                netUtilsClass = netUtilsClass,
                name = "trackS",
                parameterTypes = arrayOf(Context::class.java, String::class.java, String::class.java),
            )
        if (hookedAll) {
            hookedNetUtils = netUtilsClass
            ModuleFileLogger.i(TAG, "NetUtils startup probe installed")
        }
    }

    private fun hookNativeLogSwitch(module: XposedModule, netUtilsClass: Class<*>): Boolean {
        val method = runCatching {
            netUtilsClass.getDeclaredMethod("isDisplayLog", Boolean::class.javaPrimitiveType).also {
                it.isAccessible = true
            }
        }.getOrNull() ?: return false

        return XposedCompat.interceptProtective(module, method, "$TAG.NetUtils.isDisplayLog") { chain ->
            val requested = chain.getArg(0) as? Boolean
            val config = startupConfig
            if (requested == true && StartupTaskPolicy.suppressNativeLog(config)) {
                ModuleFileLogger.throttled(
                    key = "$TAG.disableNativeLog",
                    intervalMs = 60_000L,
                    priority = Log.INFO,
                    tag = TAG,
                    message = "Native network verbose log disabled",
                )
                chain.proceed(arrayOf(false))
            } else {
                chain.proceed()
            }
        }
    }

    private fun hookNetMethod(
        module: XposedModule,
        netUtilsClass: Class<*>,
        name: String,
        parameterTypes: Array<Class<*>>,
    ): Boolean {
        val method = runCatching {
            netUtilsClass.getDeclaredMethod(name, *parameterTypes).also { it.isAccessible = true }
        }.getOrNull() ?: return false

        return XposedCompat.interceptProtective(module, method, "$TAG.NetUtils.$name") { chain ->
            HostLoadActivityTracker.onNetworkCallStarted()
            try {
                val context = chain.getArg(0) as? Context
                if (context != null) {
                    configure(context)
                }
                if (!probeEnabled) {
                    return@interceptProtective chain.proceed()
                }

                val startMs = SystemClock.elapsedRealtime()
                val call = describeNetCall(method, chain.getArgs())
                val caller = if (shouldPrepareCaller(startMs)) callerFromStack() else ""
                val outcome = runCatching { chain.proceed() }
                runCatching {
                    logNetCallIfNeeded(startMs, call, caller, outcome.getOrNull() as? String, outcome.exceptionOrNull())
                }
                outcome.getOrThrow()
            } finally {
                HostLoadActivityTracker.onNetworkCallFinished()
            }
        }
    }

    private fun shouldLogTask(nowMs: Long): Boolean {
        val age = nowMs - baseElapsedMs
        if (age > STARTUP_WINDOW_MS) {
            return false
        }
        return taskLines.incrementAndGet() <= MAX_TASK_LINES
    }

    private fun shouldPrepareCaller(nowMs: Long): Boolean {
        return nowMs - baseElapsedMs <= STARTUP_WINDOW_MS && netLines.get() < MAX_NET_LINES
    }

    private fun logNetCallIfNeeded(
        startMs: Long,
        call: String,
        caller: String,
        response: String?,
        throwable: Throwable?,
    ) {
        val costMs = SystemClock.elapsedRealtime() - startMs
        val ageMs = startMs - baseElapsedMs
        val withinStartupWindow = ageMs <= STARTUP_WINDOW_MS && netLines.incrementAndGet() <= MAX_NET_LINES
        val ok = throwable == null && !response.isNullOrBlank() && !response.startsWith("herror")
        val message = "native request +${ageMs}ms $call cost=${costMs}ms ok=$ok " +
            "bytes=${response?.length ?: 0} caller=${caller.ifBlank { "-" }}"
        if (withinStartupWindow) {
            ModuleFileLogger.i(TAG, message)
        } else if (costMs >= SLOW_NET_MS) {
            ModuleFileLogger.throttled(
                key = "$TAG.slow.$call",
                intervalMs = 30_000L,
                priority = Log.INFO,
                tag = TAG,
                message = message,
                throwable = throwable,
            )
        }
    }

    private fun logTask(
        startMs: Long,
        taskName: String,
        category: String,
        args: Array<*>?,
        scheduleCostMs: Long,
        caller: String,
    ) {
        ModuleFileLogger.i(
            TAG,
            "task scheduled +${startMs - baseElapsedMs}ms " +
                "task=${taskName.substringAfterLast('.')} " +
                "category=$category " +
                "args=${args?.size ?: 0} " +
                "scheduleCost=${scheduleCostMs}ms " +
                "caller=$caller",
        )
    }

    private fun describeNetCall(method: Method, args: List<Any>): String {
        val name = method.name
        return when (name) {
            "track", "trackF", "trackAuthor", "trackAuthorF" -> {
                val subUrl = args.getOrNull(1) as? Int
                val userType = args.getOrNull(3) as? Int
                "$name subUrl=${subUrl ?: -1} userType=${userType ?: -1}"
            }
            "trackS" -> {
                val endpoint = (args.getOrNull(1) as? String).orEmpty()
                "$name endpoint=${redactEndpoint(endpoint)}"
            }
            else -> name
        }
    }

    private fun redactEndpoint(endpoint: String): String {
        val noQuery = endpoint.substringBefore('?')
        return noQuery.takeLast(96).ifBlank { "-" }
    }

    private fun taskCategory(className: String): String {
        val simple = className.substringAfterLast('.')
        return when {
            simple == "GetStartPageTask" -> "startup-page-prefetch"
            simple == "GetAdCheckTask" -> "startup-ad-check"
            simple == "GetThirdTask" -> "third-switch"
            simple == "GetCheckTask" || simple == "CheckTask1" -> "startup-check"
            simple == "UpdateTask" -> "update-check"
            simple == "SendImeiTask" -> "device-report"
            simple == "CheckComputerTask" -> "environment-report"
            simple == "PsonHomePropTask" || simple == "GeneralTask" -> "profile"
            simple == "YinsiTask" -> "privacy"
            else -> "business"
        }
    }

    private fun callerFromStack(): String {
        return Thread.currentThread().stackTrace
            .asSequence()
            .firstOrNull { frame ->
                frame.className.startsWith(CiweiMaoPackages.NOVEL) &&
                    !frame.className.contains(".task.newtask.") &&
                    frame.className != CiweiMaoClasses.NET_UTILS
            }
            ?.let { frame ->
                "${frame.className.substringAfterLast('.')}.${frame.methodName}:${frame.lineNumber}"
            }
            ?: "-"
    }
}

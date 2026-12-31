package com.xiyunmn.cwmhook.core.runtime

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.widget.Toast
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

internal object ModuleFilePicker {
    private const val TAG = "CWMHook.FilePicker"

    enum class Request(val code: Int, val failure: String) {
        IMPORT_SETTINGS(0x4349, "导入配置失败"),
        EXPORT_SETTINGS(0x4345, "导出配置失败"),
        EXPORT_DIAGNOSTICS(0x4445, "导出诊断报告失败"),
        EXPORT_LOGS(0x4C45, "导出日志失败"),
        FONT(0x464E, "导入字体失败"),
        EXPORT_DIRECTORY(0x424B, "导出路径保存失败"),
        BACKGROUND(0x4247, "导入背景图片失败"),
        VOICE_IMPORT(0x5649, "导入朗读源失败"),
        VOICE_REFERENCE(0x5652, "读取参考音频失败"),
        VOICE_EXPORT(0x5645, "导出朗读源失败"),
    }

    class Result(val message: String? = null, val onDelivered: ((Activity) -> Unit)? = null)
    class Target(val intent: Intent, val preferred: List<ComponentName> = emptyList())

    private val settingsRequests = setOf(
        Request.IMPORT_SETTINGS, Request.EXPORT_SETTINGS, Request.EXPORT_DIAGNOSTICS, Request.EXPORT_LOGS,
    )

    private class Pending(
        activity: Activity,
        val request: Request,
        val process: (Context, Intent?) -> Result,
    ) {
        val owner = WeakReference(activity)
        var processing = false
    }

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val pending = AtomicReference<Pending?>()

    @Volatile
    private var resultInstalled = false

    @Volatile
    private var destroyInstalled = false

    @Synchronized
    fun install(module: XposedModule): Boolean {
        if (!resultInstalled) {
            val method = Activity::class.java.getDeclaredMethod(
                "onActivityResult", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Intent::class.java,
            )
            resultInstalled = XposedCompat.hookAfter(module, method, "$TAG.Activity.onActivityResult") { chain ->
                val current = pending.get() ?: return@hookAfter
                val activity = chain.thisObject as? Activity ?: return@hookAfter
                if (current.processing || current.owner.get() !== activity ||
                    chain.getArg(0) != current.request.code
                ) return@hookAfter
                if (chain.getArg(1) != Activity.RESULT_OK || activity.isFinishing || activity.isDestroyed) {
                    finish(current)
                    return@hookAfter
                }
                current.processing = true
                try {
                    val context = checkNotNull(activity.applicationContext)
                    val data = chain.getArg(2) as? Intent
                    Thread({ process(current, context, data) }, "CWMHook-${current.request}").start()
                } catch (error: Throwable) {
                    finish(current)
                    ModuleFileLogger.e(TAG, "Cannot start ${current.request}", error)
                    Toast.makeText(activity, current.request.failure, Toast.LENGTH_SHORT).show()
                }
            }
        }
        if (!destroyInstalled) {
            val method = Activity::class.java.getDeclaredMethod("onDestroy")
            destroyInstalled = XposedCompat.hookAfter(module, method, "$TAG.Activity.onDestroy") { chain ->
                val current = pending.get() ?: return@hookAfter
                if (current.owner.get() !== chain.thisObject) return@hookAfter
                current.owner.clear()
                // 已收到的文件仍由后台处理完毕，销毁窗口只撤销 UI 交付。
                if (!current.processing) finish(current)
            }
        }
        return resultInstalled && destroyInstalled
    }

    fun launch(
        activity: Activity,
        request: Request,
        intent: Intent,
        process: (Context, Intent?) -> Result,
    ) = launch(activity, request, { context ->
        val documents = request in settingsRequests || request == Request.EXPORT_DIRECTORY
        val preferred = if (documents) documentHandlers(context, intent) else emptyList()
        Target(intent, preferred)
    }, process)

    fun launch(
        activity: Activity,
        request: Request,
        resolve: (Context) -> Target,
        process: (Context, Intent?) -> Result,
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (!resultInstalled || !destroyInstalled) {
            Toast.makeText(activity, "文件选择功能尚未就绪", Toast.LENGTH_SHORT).show()
            return
        }
        val current = Pending(activity, request, process)
        if (!ModuleLifetime.beginTask()) return
        if (!pending.compareAndSet(null, current)) {
            ModuleLifetime.finishTask()
            Toast.makeText(activity, "上次文件选择尚未完成", Toast.LENGTH_SHORT).show()
            return
        }
        // 先让本次松手完成绘制，再查询候选并跳转，避免系统把按压态截进窗口过渡。
        Choreographer.getInstance().postFrameCallback {
            main.post {
                if (pending.get() !== current) return@post
                val owner = current.owner.get()
                if (owner == null || owner.isFinishing || owner.isDestroyed || XposedCompat.isRetiring()) {
                    finish(current)
                    return@post
                }
                start(owner, current, resolve)
            }
        }
    }

    private fun start(activity: Activity, current: Pending, resolve: (Context) -> Target) {
        val request = current.request
        try {
            val target = resolve(activity)
            // 每个请求只登记一次，只有启动失败才尝试下一个候选。用户取消由正常结果回调结束。
            for (component in target.preferred) {
                try {
                    activity.startActivityForResult(Intent(target.intent).setComponent(component), request.code)
                    return
                } catch (error: RuntimeException) {
                    ModuleFileLogger.w(TAG, "Cannot start ${request.name} via ${component.packageName}", error)
                }
            }
            activity.startActivityForResult(target.intent, request.code)
        } catch (error: Throwable) {
            finish(current)
            ModuleFileLogger.e(TAG, "Cannot launch ${request.name}", error)
            Toast.makeText(activity, "无法打开系统文件选择器", Toast.LENGTH_SHORT).show()
        }
    }

    // 部分 OEM 文件管理器以普通应用安装，匹配厂商品牌和文件管理器特征后也可优先尝试。
    private val componentHints = listOf(
        "filemanager", "fileexplorer", "filebrowser", "filepicker", "folderpicker", "myfiles", "hidisk", ".files",
    )
    private val labelHints = listOf("file manager", "files", "文件", "檔案", "ファイル")

    @Suppress("DEPRECATION")
    private fun documentHandlers(context: Context, intent: Intent): List<ComponentName> {
        val pm = context.packageManager
        val handlers = runCatching { pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY) }
            .getOrDefault(emptyList())
        val systemFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
        val vendorTokens = deviceVendorTokens()
        return handlers.filter { result ->
            val info = result.activityInfo ?: return@filter false
            val app = info.applicationInfo ?: return@filter false
            if (!info.enabled || !info.exported || !app.enabled || info.packageName == context.packageName ||
                info.packageName == "android" || info.name.endsWith("ResolverActivity") || info.name.endsWith("ChooserActivity")
            ) return@filter false
            val vendor = isVendorPackage(info.packageName, vendorTokens)
            val system = app.flags and systemFlags != 0
            if (info.packageName.contains("documentsui", ignoreCase = true)) return@filter vendor && system
            if (vendor && system) return@filter true
            if (!vendor && !system && intent.action != Intent.ACTION_OPEN_DOCUMENT_TREE) return@filter false
            val identity = "${info.packageName} ${info.name}".lowercase(Locale.ROOT)
            if (componentHints.any(identity::contains)) return@filter true
            val label = runCatching { result.loadLabel(pm).toString().lowercase(Locale.ROOT) }.getOrDefault("")
            labelHints.any(label::contains)
        }.sortedWith(
            compareByDescending<ResolveInfo> { isVendorPackage(it.activityInfo.packageName, vendorTokens) }
                .thenBy { it.activityInfo.packageName.contains("documentsui", ignoreCase = true) }
                .thenByDescending { it.activityInfo.applicationInfo.flags and systemFlags != 0 },
        ).map { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
            .distinct()
    }

    fun isVendorPackage(pkg: String, vendorTokens: Set<String>): Boolean =
        pkg.lowercase(Locale.ROOT).split('.').any { it in vendorTokens }

    fun deviceVendorTokens(): Set<String> {
        val raw = setOf(Build.MANUFACTURER, Build.BRAND)
            .map { it.lowercase(Locale.ROOT).trim() }
            .filter { it.isNotBlank() }
        return buildSet {
            addAll(raw)
            raw.forEach { v ->
                when {
                    v.contains("oppo") || v.contains("oplus") || v.contains("realme") || v.contains("oneplus") ->
                        addAll(setOf("oppo", "oplus", "coloros", "realme", "oneplus", "heytap"))
                    v.contains("xiaomi") || v.contains("redmi") || v.contains("poco") ->
                        addAll(setOf("xiaomi", "mi", "miui", "redmi", "poco"))
                    v.contains("huawei") || v.contains("honor") ->
                        addAll(setOf("huawei", "honor", "hihonor", "hwfilemanager"))
                    v.contains("vivo") || v.contains("iqoo") ->
                        addAll(setOf("vivo", "iqoo", "bbk"))
                    v.contains("samsung") -> addAll(setOf("samsung", "sec"))
                    v.contains("motorola") || v.contains("lenovo") -> addAll(setOf("motorola", "moto", "lenovo"))
                    v.contains("zte") || v.contains("nubia") -> addAll(setOf("zte", "nubia"))
                    v.contains("meizu") -> addAll(setOf("meizu", "flyme"))
                    v.contains("asus") -> addAll(setOf("asus", "zenui"))
                    v.contains("sony") -> addAll(setOf("sony", "xperia"))
                    v.contains("lg") -> addAll(setOf("lge", "lg"))
                    v.contains("tcl") -> addAll(setOf("tcl", "alcatel"))
                    v.contains("nothing") -> addAll(setOf("nothing", "nothingos"))
                    v.contains("google") -> addAll(setOf("google", "pixel"))
                }
            }
        }
    }

    private fun process(current: Pending, context: Context, data: Intent?) {
        var posted = false
        try {
            val result = runCatching { current.process(context, data) }.getOrElse { error ->
                ModuleFileLogger.e(TAG, "Failed to process ${current.request}", error)
                Result(current.request.failure)
            }
            posted = main.post {
                try {
                    val activity = current.owner.get() ?: return@post
                    // 选择器返回后，轻量文件可能在宿主窗口恢复可见之前就处理完毕。
                    if (activity.isDestroyed || activity.isFinishing) {
                        return@post
                    }
                    if (!activity.window.decorView.isShown && current.request !in settingsRequests) return@post
                    result.onDelivered?.invoke(activity)
                    result.message?.let { Toast.makeText(activity, it, Toast.LENGTH_SHORT).show() }
                } catch (error: Throwable) {
                    ModuleFileLogger.e(TAG, "Cannot deliver ${current.request}", error)
                } finally {
                    finish(current)
                }
            }
        } catch (error: Throwable) {
            ModuleFileLogger.e(TAG, "Cannot post ${current.request} result", error)
        } finally {
            if (!posted) finish(current)
        }
    }

    private fun finish(current: Pending) {
        if (pending.compareAndSet(current, null)) ModuleLifetime.finishTask()
    }

}

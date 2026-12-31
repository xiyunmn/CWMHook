package com.xiyunmn.cwmhook.core.runtime

import android.content.Context
import android.content.pm.PackageManager
import com.xiyunmn.cwmhook.core.XposedCompat
import io.github.libxposed.api.XposedInterface
import java.util.Base64
import java.util.zip.ZipFile
import org.json.JSONObject

/** 只描述加载当前模块的框架。设备的 Root 状态和已安装的管理器不能说明本次加载方式。 */
internal data class FrameworkInfo(val identity: String, val mode: Mode, val api: Int?) {
    enum class Mode { ROOT, ROOTLESS, UNKNOWN }

    companion object {
        private val rootless = Regex(
            """(?i)(?<![a-z])(?:ls-?patch|npatch|xspatch|xpatch|funpatch|fpa|atom|yuanzi|virtualxposed|virtualxp|sandvxposed|原子空间)(?![a-z])""",
        )
        private val systemFramework = Regex(
            """(?i)^(?:(?:re)?lsposed|vector|edxposed|xposed|dreamland)\b""",
        )

        fun read(context: Context): FrameworkInfo {
            val module = XposedCompat.module
            val name = runCatching { module?.frameworkName }.getOrNull().clean()
            val version = runCatching { module?.frameworkVersion }.getOrNull().clean()
            val code = runCatching { module?.frameworkVersionCode }.getOrNull()
            val api = runCatching { module?.apiVersion }.getOrNull()?.takeIf { it > 0 }
            val properties = runCatching { module?.frameworkProperties }.getOrNull()
            val system = properties?.let { it and XposedInterface.PROP_CAP_SYSTEM != 0L }

            // 补丁框架可能沿用 Vector 或 LSPosed 的名称和版本。只在需要区分时读宿主标记。
            val namedRootless = rootless.containsMatchIn(name)
            val patch = if (system == true || (namedRootless && version.isNotEmpty())) {
                null
            } else {
                runCatching { readPatch(context) }.getOrNull()
            }
            val mode = when {
                namedRootless || patch != null -> Mode.ROOTLESS
                system == true -> Mode.ROOT
                system == null && systemFramework.containsMatchIn(name) -> Mode.ROOT
                else -> Mode.UNKNOWN
            }
            val runtime = versionedName(name, version, code)
            val identity = when {
                patch == null -> runtime
                patch.version.isNotEmpty() || patch.code != null -> versionedName(patch.name, patch.version, patch.code)
                name.equals(patch.name, true) -> runtime
                runtime.isEmpty() -> patch.name
                else -> "${patch.name} / $runtime"
            }
            return FrameworkInfo(identity, mode, api)
        }

        private fun String?.clean(): String = this?.trim()?.takeIf {
            !it.equals("unknown", true) && !it.equals("null", true) && it != "0"
        }?.replace(Regex("""\s+"""), " ")?.take(80).orEmpty()

        private fun versionedName(name: String, version: String, code: Long?): String {
            if (name.isEmpty()) return ""
            val label = when {
                version.isEmpty() || name.contains(version, ignoreCase = true) -> name
                version.startsWith(name, ignoreCase = true) -> version
                else -> "$name $version"
            }
            return if (code != null && code > 0 && "($code)" !in label && version != code.toString()) {
                "$label ($code)"
            } else label
        }

        private data class Patch(val name: String, val version: String = "", val code: Long? = null)

        private fun readPatch(context: Context): Patch? {
            @Suppress("DEPRECATION")
            val info = runCatching {
                context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
            }.getOrNull() ?: context.applicationInfo
            val loaders = listOf("NPatch", "LSPatch")
            for (loader in loaders) {
                val key = loader.lowercase()
                val metadata = info.metaData?.getString(key)
                if (!metadata.isNullOrBlank()) {
                    val config = runCatching { Base64.getMimeDecoder().decode(metadata) }.getOrNull()
                    return patchInfo(loader, config)
                }
            }

            // 部分加载器会重定向应用资源。只查固定条目，不枚举 APK 内容。
            val sources = listOfNotNull(info.sourceDir, info.publicSourceDir, context.packageResourcePath).distinct()
            for (source in sources) {
                val patch = runCatching {
                    ZipFile(source).use { apk -> loaders.firstNotNullOfOrNull { readLoader(apk, it) } }
                }.getOrNull()
                if (patch != null) return patch
            }
            // 加载器可能已把资源和 sourceDir 指回原包，保留对启动类的只读核对。
            val factory = info.appComponentFactory.orEmpty()
            val paths = sources.map { it.lowercase() }
            fun hasLoader(name: String) = runCatching {
                Class.forName(name, false, context.classLoader)
            }.isSuccess
            return when {
                ".npatch." in factory || hasLoader("top.nkbe.npatch.loader.LSPApplication") ||
                    hasLoader("org.lsposed.npatch.loader.LSPApplication") -> Patch("NPatch")
                ".lspatch." in factory || hasLoader("org.lsposed.lspatch.loader.LSPApplication") -> Patch("LSPatch")
                paths.any { "/funpatch/" in it || "/fpa/" in it } -> Patch("FPA")
                paths.any { "/atom/" in it || "/yuanzi/" in it } -> Patch("Atom")
                else -> null
            }
        }

        private fun readLoader(apk: ZipFile, loader: String): Patch? {
            val path = "assets/${loader.lowercase()}/"
            val config = apk.getEntry(path + "config.json")
            if (config != null) {
                val bytes = if (config.size in 1..65536L) {
                    apk.getInputStream(config).use { it.readBytes() }
                } else null
                return patchInfo(loader, bytes)
            }
            return if (apk.getEntry(path + "metaloader.dex") != null) Patch(loader) else null
        }

        private fun patchInfo(name: String, bytes: ByteArray?): Patch {
            val config = bytes?.let { runCatching { JSONObject(it.decodeToString()).optJSONObject("lspConfig") }.getOrNull() }
            return Patch(name, config?.optString("VERSION_NAME").clean(), config?.optLong("VERSION_CODE")?.takeIf { it > 0 })
        }
    }
}

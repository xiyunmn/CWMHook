package com.xiyunmn.cwmhook.feature.readerbg

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfig
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfigStore
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgPreset
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgType
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleFilePicker
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID

/**
 * 参考 PureDuPan 的 OEM 照片选择器解析策略：
 * 优先拉起 OEM 系统相册 / Android 13+ 系统照片选择器（而非通用 DocumentsUI 文件列表），
 * 选中后将图片安全拷贝至宿主私有目录 files/cwmhook/backgrounds/ 并登记方案。
 */
internal object ReaderBackgroundImporter {
    private const val TAG = "CWMHook.ReaderBg"
    private const val DIR_NAME = "cwmhook/backgrounds"

    fun launch(
        activity: Activity,
        targetNightSlot: Boolean = false,
        draftOnly: Boolean = false,
        onImported: ((Activity, ReaderBgPreset) -> Unit)? = null,
    ) {
        val intent = buildPreferredPhotoPickerIntent(activity)
        ModuleFilePicker.launch(activity, ModuleFilePicker.Request.BACKGROUND, intent) { context, data ->
            val uri = data?.data ?: return@launch ModuleFilePicker.Result("未选择图片")
            val preset = importImage(context, uri, targetNightSlot, draftOnly)
                ?: return@launch ModuleFilePicker.Result("导入失败：图片无法解析")
            ModuleFilePicker.Result("已导入背景「${preset.name}」") { owner ->
                onImported?.invoke(owner, preset)
            }
        }
    }

    // 编辑器只持有缓存副本。与配置一起提交时才把原图复制到私有背景库。
    fun saveDraft(context: Context, old: ReaderBackgroundConfig, draft: ReaderBackgroundConfig): ReaderBackgroundConfig? {
        val temporary = File(context.cacheDir, DIR_NAME).canonicalFile
        val managed = File(context.filesDir, DIR_NAME)
        val copies = mutableMapOf<String, File>()
        var committed = false
        try {
            val items = draft.customItems.map { item ->
                val path = item.imagePath ?: return@map item
                val source = File(path).canonicalFile
                if (source.parentFile != temporary) return@map item
                val target = copies.getOrPut(path) {
                    managed.mkdirs()
                    val file = File.createTempFile("bg_", "." + source.extension, managed)
                    try {
                        source.copyTo(file, overwrite = true)
                    } catch (error: Throwable) {
                        file.delete()
                        throw error
                    }
                }
                item.copy(imagePath = target.absolutePath)
            }
            val saved = draft.copy(customItems = items, version = if (old.version == Int.MAX_VALUE) 1 else old.version + 1)
            synchronized(ReaderBackgroundConfigStore) {
                if (ReaderBackgroundConfigStore.readLocal(context) != old) return null
                if (!ReaderBackgroundConfigStore.writeLocal(context, saved)) return null
                committed = true
            }
            copies.forEach { (path, file) ->
                runCatching { ReaderBackgroundRenderer.reusePreview(path, file.absolutePath) }
                    .onFailure { ModuleFileLogger.w(TAG, "Cannot transfer background preview", it) }
            }
            val retained = items.mapNotNull { it.imagePath }.toSet()
            old.customItems.mapNotNull { it.imagePath }.distinct().filterNot(retained::contains).forEach {
                deleteImageFileIfManaged(context, it)
            }
            copies.keys.forEach { path -> runCatching { File(path).delete() } }
            return saved
        } finally {
            if (!committed) copies.values.forEach { it.delete() }
        }
    }

    fun discardDraftImage(context: Context, path: String?) {
        if (path == null) return
        val file = File(path)
        if (file.parentFile == File(context.cacheDir, DIR_NAME)) file.delete()
    }

    private fun deleteImageFileIfManaged(context: Context, path: String?) {
        if (path.isNullOrBlank()) return
        runCatching {
            val dir = File(context.filesDir, DIR_NAME).canonicalFile
            val target = File(path).canonicalFile
            if (target.path.startsWith(dir.path + File.separator) && target.isFile) {
                target.delete()
            }
        }.onFailure { ModuleFileLogger.w(TAG, "Cannot remove background image copy", it) }
    }

    /**
     * 优先级：
     * 1. OEM 原生相册选择器（ACTION_PICK EXTERNAL_CONTENT_URI 匹配厂商包名，如 OPPO/OnePlus/小米/华为/vivo/三星相册）；
     * 2. Android 13+ 原生 Photo Picker（MediaStore.ACTION_PICK_IMAGES）；
     * 3. 兜底 ACTION_OPEN_DOCUMENT（按 PureDuPan 厂商评分优先系统选择器）。
     */
    @Suppress("DEPRECATION")
    private fun buildPreferredPhotoPickerIntent(context: Context): Intent {
        val vendorTokens = deviceVendorTokens()

        // 1. 优先匹配 OEM 厂商相册（ACTION_PICK）
        val pickIntent = Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI).apply {
            type = "image/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val vendorGallery = resolveVendorHandler(context, pickIntent, vendorTokens, requireVendor = true)
        if (vendorGallery != null) {
            return Intent(pickIntent).apply { component = vendorGallery }
        }

        // 2. Android 13+ 系统照片选择器（ColorOS/HyperOS/OneUI/AOSP 原生视觉图库）
        if (Build.VERSION.SDK_INT >= 33) {
            val photoPicker = Intent(MediaStore.ACTION_PICK_IMAGES).apply {
                type = "image/*"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val resolved = runCatching {
                context.packageManager.resolveActivity(photoPicker, PackageManager.MATCH_DEFAULT_ONLY)
            }.getOrNull()
            if (resolved?.activityInfo != null) {
                return photoPicker
            }
        }

        // 3. 任意系统图库 ACTION_PICK
        val anyGallery = resolveVendorHandler(context, pickIntent, vendorTokens, requireVendor = false)
        if (anyGallery != null) {
            return Intent(pickIntent).apply { component = anyGallery }
        }

        // 4. 最终回退到 PureDuPan 同款 ACTION_OPEN_DOCUMENT（优先厂商文件选择器）
        val docIntent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val preferredDoc = resolveVendorHandler(context, docIntent, vendorTokens, requireVendor = false)
        return if (preferredDoc != null) Intent(docIntent).apply { component = preferredDoc } else docIntent
    }

    @Suppress("DEPRECATION")
    private fun resolveVendorHandler(
        context: Context,
        intent: Intent,
        vendorTokens: Set<String>,
        requireVendor: Boolean,
    ): ComponentName? {
        val pm = context.packageManager
        val handlers = runCatching {
            pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        }.getOrDefault(emptyList()).filter { info ->
            val act = info.activityInfo ?: return@filter false
            val app = act.applicationInfo ?: return@filter false
            val sysFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
            val isVendor = isVendorPackage(act.packageName, vendorTokens)
            act.enabled && act.exported && app.enabled &&
                act.packageName != context.packageName &&
                !isFrameworkResolver(act.packageName, act.name) &&
                if (requireVendor) isVendor else ((app.flags and sysFlags) != 0 || isVendor)
        }
        if (handlers.isEmpty()) return null
        val best = handlers.maxWithOrNull(
            compareBy<ResolveInfo> { pickerScore(it, vendorTokens) }
                .thenBy { it.priority }
                .thenBy { it.preferredOrder },
        ) ?: return null
        val act = best.activityInfo ?: return null
        return ComponentName(act.packageName, act.name)
    }

    private fun pickerScore(info: ResolveInfo, vendorTokens: Set<String>): Int {
        val pkg = info.activityInfo?.packageName?.lowercase(Locale.ROOT) ?: return Int.MIN_VALUE
        val isGallery = pkg.contains("gallery") || pkg.contains("photos") || pkg.contains("album") || pkg.contains("media")
        val isDocumentsUi = pkg.contains("documentsui")
        return (if (isVendorPackage(pkg, vendorTokens)) 1_000 else 0) +
            (if (isGallery) 300 else 0) +
            (if (!isDocumentsUi) 100 else 0) +
            (if (info.isDefault) 20 else 0)
    }

    private fun isVendorPackage(pkg: String, vendorTokens: Set<String>): Boolean =
        pkg.lowercase(Locale.ROOT).split('.').any { it in vendorTokens }

    private fun isFrameworkResolver(pkg: String, name: String): Boolean =
        pkg == "android" || name.contains("ResolverActivity", true) || name.contains("ChooserActivity", true)

    private fun deviceVendorTokens(): Set<String> {
        val raw = setOf(Build.MANUFACTURER, Build.BRAND)
            .map { it.lowercase(Locale.ROOT).trim() }
            .filter { it.isNotBlank() }
        return buildSet {
            addAll(raw)
            raw.forEach { v ->
                when {
                    v.contains("oppo") || v.contains("realme") || v.contains("oneplus") ->
                        addAll(setOf("oppo", "oplus", "coloros", "realme", "oneplus", "heytap"))
                    v.contains("xiaomi") || v.contains("redmi") || v.contains("poco") ->
                        addAll(setOf("xiaomi", "mi", "miui", "redmi", "poco"))
                    v.contains("huawei") || v.contains("honor") ->
                        addAll(setOf("huawei", "honor", "hihonor"))
                    v.contains("vivo") || v.contains("iqoo") ->
                        addAll(setOf("vivo", "iqoo", "bbk"))
                    v.contains("samsung") -> addAll(setOf("samsung", "sec"))
                    v.contains("meizu") -> addAll(setOf("meizu", "flyme"))
                    v.contains("google") -> addAll(setOf("google", "pixel"))
                }
            }
        }
    }

    private fun initialAlpha(night: Boolean) = if (night) 145 else 110

    fun otherImportStyle(original: ReaderBgPreset) =
        original.style().copy(overlayAlpha = initialAlpha(!original.nightPreset))

    private fun importImage(context: Context, uri: Uri, targetNightSlot: Boolean, draftOnly: Boolean): ReaderBgPreset? {
        val dir = File(if (draftOnly) context.cacheDir else context.filesDir, DIR_NAME).apply { mkdirs() }
        val displayName = resolveName(context, uri)
        val ext = displayName.substringAfterLast('.', "jpg")
            .lowercase(Locale.US)
            .takeIf { it in setOf("jpg", "jpeg", "png", "webp") }
            ?: "jpg"
        val baseTitle = displayName.substringBeforeLast('.', displayName)
            .trim()
            .take(16)
            .ifBlank { "自定义图片" }
        val target = File(dir, "bg_${UUID.randomUUID()}.$ext")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(target).use { output -> input.copyTo(output) }
            } ?: return null

            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(target.absolutePath, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) {
                target.delete()
                return null
            }

            runCatching { ReaderBackgroundRenderer.warmPreview(target.absolutePath) }
                .onFailure { ModuleFileLogger.w(TAG, "Cannot warm background preview", it) }
            val sampleAvg = sampleAverageColor(target.absolutePath, opts.outWidth, opts.outHeight)
            val id = "custom_img_${UUID.randomUUID()}"
            val preset = ReaderBgPreset(
                id = id,
                name = baseTitle,
                type = ReaderBgType.IMAGE,
                backgroundColor = sampleAvg,
                textColor = 0xFFF2F5F8.toInt(),
                secondaryTextColor = 0xFFB8C2CE.toInt(),
                imagePath = target.absolutePath,
                overlayColor = 0xFF0E151C.toInt(),
                overlayAlpha = initialAlpha(targetNightSlot),
                blurRadius = 0,
                builtIn = false,
                nightPreset = targetNightSlot,
            )

            if (draftOnly) return preset
            val saved = synchronized(ReaderBackgroundConfigStore) {
                val current = ReaderBackgroundConfigStore.readLocal(context)
                val next = current.withPreset(preset, targetNightSlot, otherImportStyle(preset)).copy(
                    version = if (current.version == Int.MAX_VALUE) 1 else current.version + 1,
                )
                ReaderBackgroundConfigStore.writeLocal(context, next)
            }
            if (!saved) {
                target.delete()
                return null
            }
            return preset
        } catch (t: Throwable) {
            target.delete()
            ModuleFileLogger.w(TAG, "Import reader background failed", t)
            return null
        }
    }

    private fun resolveName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) c.getString(idx)?.takeIf { it.isNotBlank() }?.let { return it }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "自定义背景"
    }

    private fun sampleAverageColor(path: String, w: Int, h: Int): Int {
        val sample = maxOf(1, maxOf(w, h) / 64)
        val bmp = runCatching {
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull() ?: return 0xFF1F2630.toInt()
        return try {
            val pixels = IntArray(bmp.width * bmp.height)
            bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            var r = 0L; var g = 0L; var b = 0L
            for (c in pixels) {
                r += Color.red(c); g += Color.green(c); b += Color.blue(c)
            }
            val n = pixels.size.coerceAtLeast(1)
            Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
        } finally {
            bmp.recycle()
        }
    }
}

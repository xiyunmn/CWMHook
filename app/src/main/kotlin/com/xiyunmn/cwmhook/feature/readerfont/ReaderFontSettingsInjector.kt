package com.xiyunmn.cwmhook.feature.readerfont

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.xiyunmn.cwmhook.config.readerfont.ReaderFontConfigStore
import com.xiyunmn.cwmhook.core.compose.setModuleOverlayContent
import com.xiyunmn.cwmhook.core.hostui.HostSkinResolver
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleFilePicker
import com.xiyunmn.cwmhook.core.runtime.ModuleViewTaskRegistry
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import java.io.File

internal class ReaderFontSettingsInjector(
    private val typefaceProvider: ReaderFontTypefaceProvider,
    private val logTag: String,
) {
    private val importer = ReaderFontImporter(typefaceProvider, logTag)

    private val panelTag = "cwmhook_reader_font_import_panel"
    private val scrollTag = "cwmhook_reader_font_scroll"
    private val scrollContentTag = "cwmhook_reader_font_scroll_content"
    private val customRowTagPrefix = "cwmhook_reader_font_row:"
    private val customCheckTagPrefix = "cwmhook_reader_font_check:"
    private var fontManager: Dialog? = null

    private data class HostPalette(
        val skinKey: String,
        val rowBackground: Int,
        val titleText: Int,
        val subText: Int,
        val accent: Int,
    )

    fun inject(activity: Activity, activityClass: Class<*>) {
        runCatching {
            if (!typefaceProvider.isEnabled(activity)) {
                removeInjectedViews(activity)
                return@runCatching
            }
            val contentRoot = ensureSettingsScrollable(activity) ?: contentLinearRoot(activity) ?: return@runCatching
            extendFontSettingsScrollRange(activity, contentRoot)
            insertImportPanel(activity, activityClass, contentRoot)
            rebuildCustomRows(activity, activityClass)
            updateCustomChecks(activity)
        }.onFailure { throwable ->
            ModuleFileLogger.e(logTag, "Failed to inject reader font settings", throwable)
        }
    }

    fun updateCustomChecks(activity: Activity) {
        if (!typefaceProvider.isEnabled(activity)) {
            removeInjectedViews(activity)
            return
        }
        val currentPath = typefaceProvider.currentTextTypePath(activity)
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        traverse(root) { view ->
            val tag = view.tag as? String ?: return@traverse
            if (tag.startsWith(customCheckTagPrefix)) {
                view.visibility = if (sameFontPath(tag.removePrefix(customCheckTagPrefix), currentPath)) {
                    View.VISIBLE
                } else {
                    View.GONE
                }
            }
        }
    }

    fun updateReaderSettingLabel(layout: Any?) {
        val view = layout as? View ?: return
        val context = view.context ?: return
        if (!typefaceProvider.isEnabled(context)) {
            return
        }
        val path = typefaceProvider.currentTextTypePath(context)
        if (!typefaceProvider.isCustomFontPath(path)) {
            return
        }
        val id = context.resources.getIdentifier("texttype_tv", "id", context.packageName)
        val textView = view.findViewById<TextView>(id) ?: return
        val displayName = readerMenuDisplayName(typefaceProvider.displayName(path))
        textView.text = displayName
        if (isLongAsciiName(displayName)) {
            textView.textSize = 14f
        }
        textView.maxLines = 1
        textView.ellipsize = TextUtils.TruncateAt.END
        textView.includeFontPadding = false
        typefaceProvider.load(path)?.let { textView.typeface = it }
        constrainReaderMenuFontLabel(view, textView)
    }

    private fun insertImportPanel(activity: Activity, activityClass: Class<*>, root: LinearLayout) {
        if (root.findViewWithTag<View>(panelTag) != null) {
            return
        }
        val palette = hostPalette(activity)
        val buttonBackground = skinnedButtonDrawableId(activity, palette.skinKey)

        val panel = LinearLayout(activity).apply {
            tag = panelTag
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 10))
            setBackgroundColor(palette.rowBackground)
        }
        panel.addView(TextView(activity).apply {
            text = "自定义字体"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.titleText)
            includeFontPadding = false
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.addView(TextView(activity).apply {
            text = "通过系统文件选择器导入 .ttf / .otf / .ttc，文件会复制到刺猬猫私有目录"
            textSize = 12f
            setTextColor(palette.subText)
            setPadding(0, dp(activity, 5), 0, dp(activity, 9))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.addView(
            LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(
                    createPanelButton(activity, "导入字体文件", palette, buttonBackground) {
                        startFontPicker(activity)
                    },
                    LinearLayout.LayoutParams(0, dp(activity, 42), 1f),
                )
                addView(
                    createPanelButton(activity, "管理本地字体", palette, buttonBackground) {
                        showFontManager(activity, activityClass)
                    },
                    LinearLayout.LayoutParams(0, dp(activity, 42), 1f).apply {
                        leftMargin = dp(activity, 10)
                    },
                )
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        val insertIndex = if (root.tag == scrollContentTag) 0 else 2.coerceAtMost(root.childCount)
        root.addView(panel, insertIndex, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun createPanelButton(
        activity: Activity,
        label: String,
        palette: HostPalette,
        backgroundId: Int,
        action: () -> Unit,
    ): TextView {
        return TextView(activity).apply {
            text = label
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            if (backgroundId != 0) {
                setBackgroundResource(backgroundId)
            } else {
                background = rounded(palette.accent, dp(activity, 8).toFloat())
            }
            isClickable = true
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                action()
            }
        }
    }

    fun startFontPicker(activity: Activity, onImported: (() -> Unit)? = null) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf(
                    "font/ttf",
                    "font/otf",
                    "font/collection",
                    "application/x-font-ttf",
                    "application/x-font-otf",
                    "application/vnd.ms-opentype",
                    "application/octet-stream",
                ),
            )
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ModuleFilePicker.launch(activity, ModuleFilePicker.Request.FONT, intent) { context, data ->
            importer.importFonts(context, data) { owner, first ->
                onFontImported(owner, first)
                onImported?.invoke()
            }
        }
    }

    private fun onFontImported(activity: Activity, first: String) {
        if (activity.javaClass.name != CiweiMaoClasses.READER_TEXT_TYPE_ACTIVITY ||
            !typefaceProvider.isEnabled(activity)
        ) return
        applyCustomFontSelection(activity, activity.javaClass, first)
        rebuildCustomRows(activity, activity.javaClass)
        updateCustomChecks(activity)
    }

    private fun rebuildCustomRows(activity: Activity, activityClass: Class<*>) {
        val jianLay = findHostViewByName<LinearLayout>(activity, "lay_jian")
        val fanLay = findHostViewByName<LinearLayout>(activity, "lay_fan")
        listOfNotNull(jianLay, fanLay).forEach { removeExistingCustomRows(it) }

        ReaderFontConfigStore.readFonts(activity)
            .filter { typefaceProvider.isCustomFontPath(it) && File(it).isFile }
            .forEach { path ->
                jianLay?.addView(createCustomFontRow(activity, activityClass, path), customRowParams(activity))
                fanLay?.addView(createCustomFontRow(activity, activityClass, path), customRowParams(activity))
            }
    }

    private fun createCustomFontRow(activity: Activity, activityClass: Class<*>, path: String): View {
        val palette = hostPalette(activity)
        val row = RelativeLayout(activity).apply {
            tag = customRowTagPrefix + path
            setBackgroundColor(palette.rowBackground)
            isClickable = true
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                selectCustomFont(activity, activityClass, path)
            }
        }
        val textColumn = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(activity, 16), 0, dp(activity, 52), 0)
        }
        textColumn.addView(TextView(activity).apply {
            text = typefaceProvider.displayName(path)
            textSize = 18f
            includeFontPadding = false
            setTextColor(palette.titleText)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typefaceProvider.load(path)?.let { typeface = it }
        })
        textColumn.addView(TextView(activity).apply {
            text = path
            textSize = 12f
            includeFontPadding = false
            setTextColor(palette.subText)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(0, dp(activity, 5), 0, 0)
        })
        row.addView(
            textColumn,
            RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                addRule(RelativeLayout.CENTER_VERTICAL)
            },
        )
        val selectedDrawable = skinnedDrawableId(activity, "selected", palette.skinKey)
        row.addView(
            ImageView(activity).apply {
                tag = customCheckTagPrefix + path
                visibility = View.GONE
                if (selectedDrawable != 0) {
                    setImageResource(selectedDrawable)
                }
            },
            RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                addRule(RelativeLayout.ALIGN_PARENT_RIGHT)
                addRule(RelativeLayout.CENTER_VERTICAL)
                rightMargin = dp(activity, 16)
            },
        )
        return row
    }

    private fun showFontManager(activity: Activity, activityClass: Class<*>) {
        if (activity.isFinishing || activity.isDestroyed || fontManager != null) return
        var paths by mutableStateOf(managedFontPaths(activity))
        if (paths.isEmpty()) {
            Toast.makeText(activity, "暂无已添加字体", Toast.LENGTH_SHORT).show()
            return
        }
        fun selectedPath(): String? {
            val current = typefaceProvider.currentTextTypePath(activity)
            return paths.firstOrNull { sameFontPath(it, current) }
        }
        var selected by mutableStateOf(selectedPath())
        val dialog = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
        var open by mutableStateOf(true)
        dialog.setOwnerActivity(activity)
        dialog.setOnDismissListener {
            if (fontManager === dialog) fontManager = null
        }
        fontManager = dialog
        runCatching {
            dialog.setModuleOverlayContent(activity, onBack = { open = false }) {
                ReaderFontManager(
                    show = open,
                    paths = paths,
                    selected = selected,
                    typefaceProvider = typefaceProvider,
                    onSelect = { path ->
                        if (open && path != selected && File(path).isFile) {
                            selectCustomFont(activity, activityClass, path)
                            selected = selectedPath()
                        }
                    },
                    onDelete = { path ->
                        if (open && path in paths && fontManager === dialog && dialog.isShowing) {
                            deleteManagedFont(activity, activityClass, path)
                            val remaining = managedFontPaths(activity)
                            if (remaining.isEmpty()) {
                                // 退场期间保留原布局，避免最后一行消失时面板突然缩短。
                                open = false
                            } else {
                                paths = remaining
                                selected = selectedPath()
                            }
                        }
                    },
                    onOrderChanged = { ordered ->
                        if (open && ordered != paths) {
                            saveManagerOrder(activity, activityClass, ordered)
                            paths = managedFontPaths(activity)
                        }
                    },
                    onDone = { open = false },
                    onDismissFinished = { if (fontManager === dialog) dialog.dismiss() },
                )
            }
            dialog.window?.apply {
                addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
                setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
                        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING,
                )
            }
            dialog.show()
        }.onFailure {
            if (fontManager === dialog) fontManager = null
            dialog.dismiss()
            ModuleFileLogger.e(logTag, "Failed to show reader font manager", it)
        }
    }

    private fun saveManagerOrder(activity: Activity, activityClass: Class<*>, ordered: List<String>) {
        if (ordered.isEmpty()) return
        ReaderFontConfigStore.writeFonts(activity, ordered)
        rebuildCustomRows(activity, activityClass)
        updateCustomChecks(activity)
    }

    private fun deleteManagedFont(activity: Activity, activityClass: Class<*>, path: String) {
        val remaining = ReaderFontConfigStore.readFonts(activity).filterNot { sameFontPath(it, path) }
        ReaderFontConfigStore.writeFonts(activity, remaining)
        deletePrivateFontCopy(activity, path)
        if (sameFontPath(typefaceProvider.currentTextTypePath(activity), path)) {
            resetCurrentFont(activity, activityClass)
        }
        rebuildCustomRows(activity, activityClass)
        updateCustomChecks(activity)
        Toast.makeText(activity, "已删除 ${typefaceProvider.displayName(path)}", Toast.LENGTH_SHORT).show()
    }

    private fun managedFontPaths(activity: Activity): List<String> {
        return ReaderFontConfigStore.readFonts(activity)
            .filter { typefaceProvider.isCustomFontPath(it) }
    }

    private fun deletePrivateFontCopy(context: Context, path: String) {
        runCatching {
            val fontsDir = File(context.filesDir, "cwmhook/fonts").canonicalFile
            val file = File(path).canonicalFile
            if (file.path.startsWith(fontsDir.path + File.separator) && file.isFile) {
                if (file.delete()) typefaceProvider.forget(path)
            }
        }.onFailure { throwable ->
            ModuleFileLogger.e(logTag, "Failed to delete private font copy: $path", throwable)
        }
    }

    private fun resetCurrentFont(activity: Activity, activityClass: Class<*>) {
        val textType = typefaceProvider.currentTextType(activity)
        activity.getSharedPreferences("front", Activity.MODE_PRIVATE)
            .edit()
            .putString("textTypePath1", "syht.otf")
            .putString("textType1", textType)
            .commit()
        setPrivateString(activity, activityClass, "newPathType", "syht.otf")
        setPrivateString(activity, activityClass, "newTxtType", textType)
        setResultChanged(activity, activityClass)
        invokePrivateNoArg(activity, activityClass, "setChoseImage")
    }

    private fun selectCustomFont(activity: Activity, activityClass: Class<*>, path: String) {
        applyCustomFontSelection(activity, activityClass, path)
        updateCustomChecks(activity)
    }

    private fun applyCustomFontSelection(activity: Activity, activityClass: Class<*>, path: String) {
        val textType = typefaceProvider.currentTextType(activity)
        activity.getSharedPreferences("front", Activity.MODE_PRIVATE)
            .edit()
            .putString("textTypePath1", path)
            .putString("textType1", textType)
            .apply()
        setPrivateString(activity, activityClass, "newPathType", path)
        setPrivateString(activity, activityClass, "newTxtType", textType)
        setResultChanged(activity, activityClass)
        invokePrivateNoArg(activity, activityClass, "setChoseImage")
    }

    private fun ensureSettingsScrollable(activity: Activity): LinearLayout? {
        val root = contentLinearRoot(activity) ?: return null
        (root.findViewWithTag<View>(scrollContentTag) as? LinearLayout)?.let { return it }
        if (root.findViewWithTag<View>(scrollTag) != null) {
            return null
        }

        val firstScrollableIndex = firstFontContentIndex(activity, root)
        if (firstScrollableIndex !in 0 until root.childCount) {
            return root
        }

        val content = LinearLayout(activity).apply {
            tag = scrollContentTag
            orientation = LinearLayout.VERTICAL
        }
        while (root.childCount > firstScrollableIndex) {
            val child = root.getChildAt(firstScrollableIndex)
            val params = child.layoutParams
            root.removeViewAt(firstScrollableIndex)
            content.addView(child, params)
        }

        val scroll = ScrollView(activity).apply {
            tag = scrollTag
            isFillViewport = false
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(
                content,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
        }
        root.addView(
            scroll,
            firstScrollableIndex,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )
        return content
    }

    private fun extendFontSettingsScrollRange(activity: Activity, content: LinearLayout) {
        if (content.tag != scrollContentTag) {
            return
        }
        val bottomPadding = dp(activity, 48)
        if (content.paddingBottom < bottomPadding) {
            content.setPadding(content.paddingLeft, content.paddingTop, content.paddingRight, bottomPadding)
        }
    }

    private fun firstFontContentIndex(activity: Activity, root: LinearLayout): Int {
        val indices = listOf("lay_jian", "lay_fan").mapNotNull { name ->
            val id = activity.resources.getIdentifier(name, "id", activity.packageName)
            if (id == 0) {
                null
            } else {
                val child = root.findViewById<View>(id)
                root.indexOfChild(child).takeIf { it >= 0 }
            }
        }
        return indices.minOrNull() ?: 0
    }

    private fun contentLinearRoot(activity: Activity): LinearLayout? {
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return null
        return content.getChildAt(0) as? LinearLayout
    }

    private fun removeInjectedViews(activity: Activity) {
        fontManager?.takeIf { it.ownerActivity === activity }?.dismiss()
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        removeTaggedChildren(root)
    }

    private fun removeTaggedChildren(parent: ViewGroup) {
        for (index in parent.childCount - 1 downTo 0) {
            val child = parent.getChildAt(index)
            val tag = child.tag as? String
            if (tag == panelTag || tag?.startsWith(customRowTagPrefix) == true) {
                parent.removeViewAt(index)
            } else if (child is ViewGroup) {
                removeTaggedChildren(child)
            }
        }
    }

    private fun removeExistingCustomRows(container: ViewGroup) {
        for (index in container.childCount - 1 downTo 0) {
            val tag = container.getChildAt(index).tag as? String
            if (tag?.startsWith(customRowTagPrefix) == true) {
                container.removeViewAt(index)
            }
        }
    }

    private fun customRowParams(activity: Activity): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 60)).apply {
            topMargin = dp(activity, 1)
        }
    }

    private fun <T : View> findHostViewByName(activity: Activity, name: String): T? {
        val id = activity.resources.getIdentifier(name, "id", activity.packageName)
        if (id == 0) {
            return null
        }
        @Suppress("UNCHECKED_CAST")
        return activity.findViewById<View>(id) as? T
    }

    private fun hostPalette(context: Context): HostPalette {
        val skinKey = HostSkinResolver.currentSkinKey(context)
        val night = skinKey == "night"
        return HostPalette(
            skinKey = skinKey,
            rowBackground = HostSkinResolver.skinnedColor(context, "color_bg_1", skinKey, if (night) Color.rgb(53, 53, 53) else Color.WHITE),
            titleText = HostSkinResolver.skinnedColor(context, "textTitle", skinKey, if (night) Color.rgb(204, 204, 204) else Color.BLACK),
            subText = if (night) Color.rgb(138, 138, 138) else 0xFF828282.toInt(),
            accent = if (night) {
                HostSkinResolver.color(context, "color_base_night", Color.rgb(88, 88, 88))
            } else {
                HostSkinResolver.skinnedColor(context, "color_base", skinKey, 0xFFF9BE00.toInt())
            },
        )
    }

    private fun skinnedDrawableId(context: Context, name: String, skinKey: String): Int {
        return HostSkinResolver.skinnedDrawableId(context, name, skinKey)
    }

    private fun skinnedButtonDrawableId(context: Context, skinKey: String): Int {
        return if (skinKey == "night") {
            HostSkinResolver.drawableId(context, "btn_base_round5_night")
        } else {
            HostSkinResolver.skinnedDrawableId(context, "btn_base_round5", skinKey)
        }
    }

    private fun constrainReaderMenuFontLabel(root: View, textView: TextView) {
        val context = textView.context
        textView.maxWidth = dp(context, 116)
        ModuleViewTaskRegistry.post(root) constrain@{
            val selector = textView.parent as? ViewGroup ?: return@constrain
            val parentRow = selector.parent as? ViewGroup ?: return@constrain
            val sizeControls = parentRow.findViewById<View>(
                root.resources.getIdentifier("lay1", "id", root.context.packageName),
            )
            val rowWidth = parentRow.width - parentRow.paddingLeft - parentRow.paddingRight
            if (rowWidth <= 0) {
                return@constrain
            }
            compactReaderMenuSizeControls(sizeControls, rowWidth)
            val usedBySizeControls = sizeControls?.let { measuredWidthWithMargins(it) } ?: 0
            val selectorMaxWidth = (rowWidth - usedBySizeControls - dp(context, 2))
                .coerceIn(dp(context, 72), dp(context, 176))
            val textMaxWidth = (selectorMaxWidth - trailingChildrenWidth(selector, textView))
                .coerceAtLeast(dp(context, 40))
            textView.maxWidth = textMaxWidth
            textView.requestLayout()
        }
    }

    private fun readerMenuDisplayName(name: String): String {
        return name.trim()
            .replace(Regex("""(?i)[\s_-]+(regular|normal|book)$"""), "")
            .ifBlank { name }
    }

    private fun isLongAsciiName(name: CharSequence): Boolean {
        if (name.length < 12) {
            return false
        }
        val asciiCount = name.count { it.code in 33..126 }
        return asciiCount * 3 >= name.length * 2
    }

    private fun measuredWidthWithMargins(view: View): Int {
        val margins = view.layoutParams as? ViewGroup.MarginLayoutParams
        val width = when {
            margins != null && margins.width > 0 -> margins.width
            view.width > 0 -> view.width
            else -> view.measuredWidth
        }
        return width + (margins?.leftMargin ?: 0) + (margins?.rightMargin ?: 0)
    }

    private fun compactReaderMenuSizeControls(sizeControls: View?, rowWidth: Int) {
        if (sizeControls == null) {
            return
        }
        val params = sizeControls.layoutParams ?: return
        val targetWidth = (rowWidth * 54 / 100).coerceIn(
            dp(sizeControls.context, 188),
            dp(sizeControls.context, 204),
        )
        if (params.width > targetWidth) {
            params.width = targetWidth
            sizeControls.layoutParams = params
        }
    }

    private fun trailingChildrenWidth(parent: ViewGroup, main: View): Int {
        var width = 0
        for (index in 0 until parent.childCount) {
            val child = parent.getChildAt(index)
            if (child != main && child.visibility != View.GONE) {
                width += measuredWidthWithMargins(child)
            }
        }
        return width.coerceAtLeast(dp(parent.context, 24))
    }

    private fun rounded(color: Int, radius: Float): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius
        }
    }

    private fun sameFontPath(first: String, second: String): Boolean {
        if (first.isBlank() || second.isBlank()) {
            return first == second
        }
        fun normalized(path: String): String {
            return runCatching { File(path).canonicalPath }
                .getOrElse { File(path).absolutePath }
        }
        return normalized(first) == normalized(second)
    }

    private fun setPrivateString(target: Any, owner: Class<*>, fieldName: String, value: String) {
        runCatching {
            owner.getDeclaredField(fieldName).also { it.isAccessible = true }.set(target, value)
        }
    }

    private fun invokePrivateNoArg(target: Any, owner: Class<*>, methodName: String) {
        runCatching {
            owner.getDeclaredMethod(methodName).also { it.isAccessible = true }.invoke(target)
        }
    }

    private fun setResultChanged(activity: Activity, activityClass: Class<*>) {
        val resultCode = runCatching {
            activityClass.getDeclaredField("CHANGE_TEXTTYPE").also { it.isAccessible = true }.getInt(null)
        }.getOrDefault(12345)
        activity.setResult(resultCode)
    }

    private fun traverse(view: View, action: (View) -> Unit) {
        action(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                traverse(view.getChildAt(index), action)
            }
        }
    }

    private fun dp(context: Context, value: Int): Int {
        return (value * context.resources.displayMetrics.density + 0.5f).toInt()
    }
}

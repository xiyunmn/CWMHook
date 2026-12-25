package com.xiyunmn.cwmhook.feature.chapterbackup

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast
import com.xiyunmn.cwmhook.config.chapterbackup.ChapterBackupConfigStore
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.core.hostui.HostSkinResolver
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarFrame
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarWindows
import com.xiyunmn.cwmhook.core.runtime.ModuleViewTaskRegistry
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import java.util.Locale

internal class ChapterExportSelectionWindow(
    private val activity: Activity,
    private val exporter: ChapterBackupExporter,
    private val bookInfo: Any?,
    private val downloadType: String? = null,
    private val restoreState: RestoreState? = null,
) {
    private var dialog: Dialog? = null
    private var rootView: View? = null
    private var formatOverlay: View? = null
    private var formatSystemBarAnimator: ValueAnimator? = null
    private var closing = false
    private lateinit var theme: HostPageTheme
    private var book: ChapterBackupBook? = null
    private var customBaseName: String? = null
    private var candidates = emptyList<ChapterBackupCandidate>()
    private var candidateById = emptyMap<String, ChapterBackupCandidate>()
    private var rows = emptyList<Row>()
    private val selectedIds = LinkedHashSet<String>()
    private val expandedDivisions = LinkedHashSet<String>()
    private val expandedGroups = LinkedHashSet<String>()

    private lateinit var listView: ListView
    private lateinit var selectAllText: TextView
    private lateinit var directoryText: TextView
    private lateinit var epubTabText: TextView
    private lateinit var txtTabText: TextView
    private lateinit var fileNameInput: EditText
    private lateinit var fileExtText: TextView
    private lateinit var statusBanner: TextView
    private lateinit var exportButton: TextView
    private var exporting = false
    private var syncingFileName = false
    private var onlyExportable = false
    private var exportFormat = restoreState?.exportFormat ?: ChapterBackupFormat.EPUB
    private var pendingThemeRefreshReason = ""
    private val activeDownloadType: String?
        get() = downloadType ?: restoreState?.downloadType
    private val expandCollapseInterpolator = DecelerateInterpolator()
    private var themeRefreshGeneration = 0

    fun show() {
        runCatching {
            theme = HostPageTheme.from(activity)
            book = restoreState?.book ?: bookInfo?.toChapterBackupBook()
            if (customBaseName.isNullOrBlank()) {
                customBaseName = restoreState?.customBaseName
                    ?: book?.defaultExportBaseName()
            }
            val root = createRoot()
            rootView = root
            dialog = createDialog(root)
            registerWindow(this)
            ModuleFileLogger.i(TAG, "Chapter export selector shown: activity=${activity.javaClass.name}")
            refreshDirectoryLabel()
            if (restoreState?.hasCandidates == true) {
                applyRestoreState(restoreState)
            } else {
                loadCandidates()
            }
        }.onFailure { throwable ->
            ModuleFileLogger.e(TAG, "Failed to show chapter export selector", throwable)
            Toast.makeText(activity, "导出页面打开失败，请查看日志", Toast.LENGTH_LONG).show()
            dismiss()
        }
    }

    private fun createRoot(): ModuleSystemBarFrame {
        val root = ModuleSystemBarFrame(activity).apply {
            isClickable = true
            isFocusableInTouchMode = true
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            // Keep the filename and export action above the IME even on short landscape windows.
            gravity = Gravity.BOTTOM
            setBackgroundColor(theme.mainBackground)
            isClickable = true
            isFocusable = true
        }
        root.addView(
            content,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        content.addView(createHeader(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)))

        listView = ListView(activity).apply {
            divider = null
            dividerHeight = 0
            cacheColorHint = Color.TRANSPARENT
            selector = ColorDrawable(Color.TRANSPARENT)
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(10))
            setBackgroundColor(theme.mainBackground)
            adapter = LoadingAdapter()
        }
        content.addView(listView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        content.addView(createFooter(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return root
    }

    private fun createDialog(root: ModuleSystemBarFrame): Dialog {
        return Dialog(activity, android.R.style.Theme_Material_Light_NoActionBar).apply {
            ModuleSystemBarWindows.mark(window)
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(root)
            setCancelable(true)
            setCanceledOnTouchOutside(false)
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_BACK) {
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) handleBack()
                    true
                } else {
                    false
                }
            }
            setOnDismissListener { handleDialogDismissed() }
            window?.let { configureWindow(it, root) }
            show()
        }
    }

    private fun handleBack() {
        if (fileNameInput.hasFocus()) {
            hideKeyboard()
        } else if (!closeFormatOverlay()) {
            dismiss()
        }
    }

    private fun configureWindow(window: Window, root: ModuleSystemBarFrame) {
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.attributes = window.attributes.apply {
            packageName = MODULE_PACKAGE
            windowAnimations = com.xiyunmn.cwmhook.R.style.CwmChapterPageWindowAnimation
        }
        window.decorView.setBackgroundColor(Color.TRANSPARENT)
        window.decorView.isClickable = true
        root.configure(window, titleColor = theme.mainBackground, footerColor = theme.rowBackground)
    }

    private fun handleDialogDismissed() {
        if (!closing) {
            capturePendingRestore("dialog dismissed")
        }
        unregisterWindow(this)
        themeRefreshGeneration++
        formatSystemBarAnimator?.cancel()
        formatSystemBarAnimator = null
        dialog = null
        rootView = null
        formatOverlay = null
        closing = false
    }

    private fun loadCandidates() {
        val currentBook = book
        if (currentBook == null && bookInfo == null) {
            Toast.makeText(activity, "未识别当前作品", Toast.LENGTH_LONG).show()
            dismiss()
            return
        }
        val callback = object : ChapterBackupExporter.CandidateCallback {
            override fun onStarted() {
                if (!isShowing()) {
                    return
                }
                ModuleFileLogger.i(TAG, "Chapter export candidates loading")
                showStatusBanner("正在读取章节目录…", isError = false)
                exportButton.isEnabled = false
                exportButton.alpha = 0.5f
            }

            override fun onSuccess(book: ChapterBackupBook, candidates: List<ChapterBackupCandidate>) {
                if (!isShowing()) {
                    return
                }
                ModuleFileLogger.i(
                    TAG,
                    "Chapter export candidates loaded: book=${book.bookId}, total=${candidates.size}, available=${candidates.count { it.isExportable() }}",
                )
                this@ChapterExportSelectionWindow.book = book
                if (customBaseName.isNullOrBlank()) {
                    customBaseName = book.defaultExportBaseName()
                }
                syncFileNameInput()
                hideStatusBanner()
                this@ChapterExportSelectionWindow.candidates = candidates
                candidateById = candidates.associateBy { it.chapterId }
                initializeExpandedState(candidates)
                rows = buildRows(candidates)
                selectedIds.clear()
                candidates.filter { it.isExportable() }.forEach { selectedIds.add(it.chapterId) }
                listView.adapter = RowAdapter()
                listView.visibility = View.VISIBLE
                ModuleViewTaskRegistry.post(listView) {
                    listView.invalidateViews()
                    ModuleFileLogger.i(
                        TAG,
                        "Chapter export rows rendered: rows=${rows.size}, selected=${selectedIds.size}, first=${rows.firstOrNull()?.javaClass?.simpleName ?: "none"}",
                    )
                }
                updateFooter()
            }

            override fun onFailure(message: String) {
                if (!isShowing()) {
                    return
                }
                ModuleFileLogger.w(TAG, "Chapter export candidates load failed: $message")
                Toast.makeText(activity, message.ifBlank { "读取目录失败" }, Toast.LENGTH_LONG).show()
                dismiss()
            }
        }
        if (currentBook != null) {
            exporter.loadBookCandidates(activity, currentBook, callback)
            return
        }
        exporter.loadBookCandidates(
            activity,
            bookInfo,
            callback,
        )
    }

    private fun applyRestoreState(state: RestoreState) {
        book = state.book
        customBaseName = state.customBaseName
        exportFormat = state.exportFormat
        candidates = state.candidates
        candidateById = state.candidates.associateBy { it.chapterId }
        expandedDivisions.clear()
        expandedDivisions.addAll(state.expandedDivisions)
        expandedGroups.clear()
        expandedGroups.addAll(state.expandedGroups)
        selectedIds.clear()
        selectedIds.addAll(state.selectedIds)
        rows = buildRows(candidates)
        listView.adapter = RowAdapter()
        listView.visibility = View.VISIBLE
        syncFileNameInput()
        updateFooter()
        ModuleViewTaskRegistry.post(listView) {
            if (rows.isNotEmpty()) {
                listView.setSelection(state.firstVisiblePosition.coerceIn(0, rows.lastIndex))
            }
            ModuleFileLogger.i(TAG, "Chapter export selector restored: rows=${rows.size}, selected=${selectedIds.size}")
        }
    }

    private fun createHeader(): RelativeLayout {
        return RelativeLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(theme.mainBackground)

            val leftId = View.generateViewId()
            val back = ImageView(activity).apply {
                id = leftId
                scaleType = ImageView.ScaleType.CENTER
                val icon = hostDrawableId("icon_title_return")
                if (icon != 0) {
                    setImageResource(icon)
                }
                contentDescription = "返回"
                isClickable = true
                setOnClickListener { handleBack() }
            }
            addView(
                back,
                RelativeLayout.LayoutParams(dp(44), dp(44)).apply {
                    marginStart = dp(4)
                    addRule(RelativeLayout.ALIGN_PARENT_START)
                    addRule(RelativeLayout.CENTER_VERTICAL)
                },
            )

            val rightId = View.generateViewId()
            selectAllText = TextView(activity).apply {
                id = rightId
                text = "全选"
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(theme.accentText)
                includeFontPadding = false
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = strokeRoundRect(
                    fill = colorWithAlpha(theme.accentText, 0.11f),
                    stroke = colorWithAlpha(theme.accentText, 0.30f),
                    radius = dp(16).toFloat(),
                    strokeDp = 1,
                )
                isClickable = true
                setOnClickListener { selectAllAvailable() }
            }
            addView(
                selectAllText,
                RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(12)
                    addRule(RelativeLayout.ALIGN_PARENT_END)
                    addRule(RelativeLayout.CENTER_VERTICAL)
                },
            )

            addView(
                TextView(activity).apply {
                    text = "章节导出"
                    textSize = 17f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setTextColor(theme.titleText)
                    includeFontPadding = false
                    maxLines = 1
                },
                RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    marginStart = dp(84)
                    marginEnd = dp(84)
                    addRule(RelativeLayout.CENTER_IN_PARENT)
                },
            )
        }
    }

    private fun createFooter(): LinearLayout {
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.rowBackground)
            elevation = dp(6).toFloat()
            addView(separator(theme.divider), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))

            val inner = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.BOTTOM
                setPadding(dp(12), dp(8), dp(12), dp(10))
            }
            val options = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            inner.addView(
                options,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                },
            )

            statusBanner = TextView(activity).apply {
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                visibility = View.GONE
                setPadding(dp(10), dp(6), dp(10), dp(6))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
            }
            options.addView(
                statusBanner,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(7)
                },
            )

            // Row 1: 分段格式切换 (EPUB | TXT) + 紧凑目录胶囊
            val row1 = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val formatSegment = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(3), dp(3), dp(3), dp(3))
                background = strokeRoundRect(theme.mainBackground, theme.divider, dp(11).toFloat(), 1)
            }
            epubTabText = formatSegmentItem(ChapterBackupFormat.EPUB)
            txtTabText = formatSegmentItem(ChapterBackupFormat.TXT)
            formatSegment.addView(epubTabText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)))
            formatSegment.addView(txtTabText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)).apply {
                marginStart = dp(2)
            })
            row1.addView(formatSegment, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            val dirPill = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(11), 0, dp(10), 0)
                background = strokeRoundRect(theme.mainBackground, theme.divider, dp(11).toFloat(), 1)
                isClickable = true
                setOnClickListener {
                    ChapterBackupFeature.launchDirectoryPicker(activity)
                    scheduleDirectoryRefresh()
                }
            }
            directoryText = TextView(activity).apply {
                textSize = 12.5f
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
                includeFontPadding = false
                setTextColor(theme.secondaryText)
            }
            val changeDir = TextView(activity).apply {
                text = "修改"
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(theme.accentText)
                includeFontPadding = false
                setPadding(dp(8), dp(6), dp(2), dp(6))
            }
            dirPill.addView(directoryText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            dirPill.addView(changeDir, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            row1.addView(
                dirPill,
                LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginStart = dp(8) },
            )
            options.addView(row1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            // Row 2: 内联文件名输入框 + 唯一高亮主按钮「导出 (N)」
            val row2 = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val nameBackground = strokeRoundRect(theme.mainBackground, theme.divider, dp(12).toFloat(), 1)
            val nameBox = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), 0, dp(10), 0)
                background = nameBackground
            }
            fileNameInput = EditText(activity).apply {
                setSingleLine(true)
                inputType = InputType.TYPE_CLASS_TEXT
                imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                filters = arrayOf(InputFilter.LengthFilter(96))
                hint = "输入导出文件名"
                textSize = 14f
                setTextColor(theme.primaryText)
                setHintTextColor(theme.tertiaryText)
                background = null
                includeFontPadding = false
                isCursorVisible = false
                highlightColor = colorWithAlpha(theme.accentText, 0.25f)
                if (Build.VERSION.SDK_INT >= 29) textCursorDrawable = cursorDrawable()
                setOnFocusChangeListener { _, focused ->
                    isCursorVisible = focused
                    val stroke = if (focused) theme.accentText else theme.divider
                    nameBackground.setStroke(dp(1), stroke)
                }
                setOnEditorActionListener { _, action, event ->
                    val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER || event?.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                    if (action != EditorInfo.IME_ACTION_DONE && !enter) return@setOnEditorActionListener false
                    if (event == null || (event.action == KeyEvent.ACTION_UP && !event.isCanceled)) hideKeyboard()
                    true
                }
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(s: android.text.Editable?) {
                        if (!syncingFileName) {
                            customBaseName = s?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                        }
                    }
                })
            }
            fileExtText = TextView(activity).apply {
                text = ".${exportFormat.displayName.lowercase(Locale.US)}"
                textSize = 12.5f
                setTextColor(theme.tertiaryText)
                includeFontPadding = false
            }
            nameBox.addView(fileNameInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            nameBox.addView(fileExtText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(4)
            })
            row2.addView(nameBox, LinearLayout.LayoutParams(0, dp(42), 1f))

            exportButton = TextView(activity).apply {
                text = "导出"
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(theme.buttonText)
                includeFontPadding = false
                setPadding(dp(18), 0, dp(18), 0)
                minWidth = dp(96)
                isEnabled = false
                alpha = 0.5f
                background = exportButtonBackground(enabled = false)
                setOnClickListener {
                    hideKeyboard()
                    exportSelected()
                }
            }
            row2.addView(
                exportButton,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)).apply { marginStart = dp(8) },
            )
            inner.addView(row2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            // 只在键盘从可见变为隐藏时结束编辑，避免首次分发 Insets 抢走刚点入的焦点。
            setOnApplyWindowInsetsListener { _, insets ->
                val imeVisible = if (Build.VERSION.SDK_INT >= 30) {
                    insets.isVisible(WindowInsets.Type.ime())
                } else {
                    @Suppress("DEPRECATION")
                    insets.systemWindowInsetBottom > insets.stableInsetBottom
                }
                if (!imeVisible && options.visibility == View.GONE && fileNameInput.hasFocus()) {
                    rootView?.requestFocus()
                }
                options.visibility = if (imeVisible) View.GONE else View.VISIBLE
                insets
            }

            addView(inner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            updateFormatText()
            syncFileNameInput()
        }
    }

    private fun formatSegmentItem(format: ChapterBackupFormat): TextView {
        return TextView(activity).apply {
            text = format.displayName
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(dp(10), 0, dp(10), 0)
            isClickable = true
            setOnClickListener {
                if (exportFormat != format) {
                    exportFormat = format
                    updateFormatText()
                }
            }
        }
    }

    private fun syncFileNameInput() {
        if (!::fileNameInput.isInitialized) return
        val target = customBaseName?.takeIf { it.isNotBlank() } ?: book?.defaultExportBaseName().orEmpty()
        if (fileNameInput.text?.toString() == target) return
        syncingFileName = true
        try {
            fileNameInput.setText(target)
            fileNameInput.setSelection(fileNameInput.length())
        } finally {
            syncingFileName = false
        }
    }

    private fun hideKeyboard() {
        if (!fileNameInput.hasFocus()) return
        activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(fileNameInput.windowToken, 0)
        rootView?.requestFocus()
    }

    private fun showStatusBanner(message: String, isError: Boolean) {
        if (!::statusBanner.isInitialized) return
        val tint = if (isError) 0xFFD94B43.toInt() else theme.accentText
        statusBanner.text = message
        statusBanner.setTextColor(tint)
        statusBanner.background = roundRect(colorWithAlpha(tint, 0.12f), dp(9).toFloat())
        statusBanner.visibility = View.VISIBLE
    }

    private fun hideStatusBanner() {
        if (::statusBanner.isInitialized) {
            statusBanner.visibility = View.GONE
        }
    }

    private fun closeFormatOverlay(): Boolean {
        val overlay = formatOverlay ?: return false
        formatOverlay = null
        (overlay.parent as? ViewGroup)?.removeView(overlay)
        return true
    }

    private fun updateFormatText() {
        if (!::epubTabText.isInitialized || !::txtTabText.isInitialized) return
        fun style(view: TextView, selected: Boolean) {
            view.setTextColor(if (selected) theme.accentText else theme.secondaryText)
            view.background = if (selected) {
                roundRect(colorWithAlpha(theme.accentText, 0.14f), dp(8).toFloat())
            } else {
                null
            }
        }
        style(epubTabText, exportFormat == ChapterBackupFormat.EPUB)
        style(txtTabText, exportFormat == ChapterBackupFormat.TXT)
        if (::fileExtText.isInitialized) {
            fileExtText.text = ".${exportFormat.displayName.lowercase(Locale.US)}"
        }
    }

    private fun exportSelected() {
        if (exporting || !isShowing()) return
        val currentBook = book ?: return
        val selected = candidates
            .filter { it.chapterId in selectedIds }
            .sortedWith(compareBy<ChapterBackupCandidate> { it.index < 0 }.thenBy { it.index })
        exporter.exportSelectedChaptersWithHostDownload(
            activity,
            currentBook,
            selected,
            activeDownloadType,
            currentNaming(currentBook),
            exportFormat,
            object : ChapterBackupExporter.DownloadCallback {
                override fun onStarted() {
                    if (!isShowing()) return
                    exporting = true
                    ModuleFileLogger.i(TAG, "Selected chapter export started: format=${exportFormat.displayName}, selected=${selected.size}")
                    updateFooter()
                    showStatusBanner("正在准备导出 ${selected.size} 章…", isError = false)
                }

                override fun onDownloadStarted(chapterCount: Int) {
                    if (!isShowing()) return
                    showStatusBanner("正在下载 $chapterCount 章，完成后自动导出…", isError = false)
                }

                override fun onDownloadProgress(progress: Int) {
                    if (isShowing() && progress >= 0) {
                        showStatusBanner("正在下载章节：$progress%", isError = false)
                    }
                }

                override fun onSuccess(result: ChapterBackupResult) {
                    exporting = false
                    if (!isShowing()) return
                    ModuleFileLogger.i(TAG, "Selected chapter export success: chapters=${result.chapterCount}, output=${result.outputLabel}")
                    Toast.makeText(activity, "已导出 ${result.chapterCount} 章", Toast.LENGTH_LONG).show()
                    updateFooter()
                    showStatusBanner("已导出 ${result.chapterCount} 章 · ${result.outputLabel}", isError = false)
                }

                override fun onFailure(message: String) {
                    exporting = false
                    if (!isShowing()) return
                    ModuleFileLogger.w(TAG, "Selected chapter export failed: $message")
                    val text = message.ifBlank { "导出失败" }
                    Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
                    updateFooter()
                    showStatusBanner(text, isError = true)
                }
            },
        )
    }

    private fun currentNaming(book: ChapterBackupBook): ChapterBackupNaming {
        val directoryName = book.defaultExportBaseName()
        val fileName = customBaseName?.trim()?.ifBlank { directoryName } ?: directoryName
        return ChapterBackupNaming(directoryName = directoryName, fileName = fileName)
    }

    private fun selectAllAvailable() {
        val available = availableChapters()
        val allSelected = available.isNotEmpty() && available.all { it.chapterId in selectedIds }
        selectedIds.clear()
        if (!allSelected) {
            available.forEach { selectedIds.add(it.chapterId) }
        }
        notifyRowsChanged()
        updateFooter()
    }

    private fun toggleGroup(row: Row.Group) {
        val availableIds = row.chapterIds
            .mapNotNull(candidateById::get)
            .filter { it.isExportable() }
            .map { it.chapterId }
        if (availableIds.isEmpty()) {
            Toast.makeText(activity, "这一组没有可导出的章节", Toast.LENGTH_SHORT).show()
            return
        }
        activity.window.decorView.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        val allSelected = availableIds.all { it in selectedIds }
        if (allSelected) {
            selectedIds.removeAll(availableIds.toSet())
        } else {
            selectedIds.addAll(availableIds)
        }
        notifyRowsChanged()
        updateFooter()
    }

    private fun toggleGroupExpanded(row: Row.Group) {
        if (!expandedGroups.add(row.id)) {
            expandedGroups.remove(row.id)
        }
        rebuildVisibleRows()
    }

    private fun toggleDivision(row: Row.Division) {
        val availableIds = candidates
            .filter { it.displayDivisionTitle() == row.title && it.isExportable() }
            .map { it.chapterId }
        if (availableIds.isEmpty()) {
            Toast.makeText(activity, "这一卷没有可导出的章节", Toast.LENGTH_SHORT).show()
            return
        }
        activity.window.decorView.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        val allSelected = availableIds.all { it in selectedIds }
        if (allSelected) {
            selectedIds.removeAll(availableIds.toSet())
        } else {
            selectedIds.addAll(availableIds)
        }
        notifyRowsChanged()
        updateFooter()
    }

    private fun toggleDivisionExpanded(row: Row.Division) {
        if (!expandedDivisions.add(row.title)) {
            expandedDivisions.remove(row.title)
        }
        rebuildVisibleRows()
    }

    private fun toggle(candidate: ChapterBackupCandidate) {
        if (!candidate.isExportable()) {
            Toast.makeText(activity, "该章节未授权且无本地缓存", Toast.LENGTH_SHORT).show()
            return
        }
        activity.window.decorView.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        if (!selectedIds.add(candidate.chapterId)) {
            selectedIds.remove(candidate.chapterId)
        }
        notifyRowsChanged()
        updateFooter()
    }

    private fun updateFooter() {
        val available = availableChapters()
        val selectedCount = selectedIds.size
        val allSelected = available.isNotEmpty() && available.all { it.chapterId in selectedIds }
        selectAllText.text = if (allSelected) "取消全选" else "全选"
        selectAllText.isEnabled = available.isNotEmpty()
        selectAllText.alpha = if (available.isNotEmpty()) 1f else 0.45f
        exportButton.text = if (selectedCount > 0) "导出 ($selectedCount)" else "导出"
        val canExport = selectedCount > 0 && !exporting
        exportButton.isEnabled = canExport
        exportButton.alpha = if (canExport) 1f else 0.5f
        exportButton.background = exportButtonBackground(canExport)
    }

    private fun refreshDirectoryLabel() {
        val config = ChapterBackupConfigStore.readLocal(activity)
        val selected = !config.exportTreeUri.isNullOrBlank()
        directoryText.text = ChapterBackupDestination(activity, config.exportTreeUri, TAG).exportDirectoryLabel()
        directoryText.setTextColor(if (selected) theme.titleRightText else theme.secondaryText)
    }

    private fun scheduleDirectoryRefresh() {
        listOf(800L, 1800L, 3500L, 6500L).forEach { delay ->
            ModuleViewTaskRegistry.post(directoryText, delay) { refreshDirectoryLabel() }
        }
    }

    private fun scheduleThemeRefresh(reason: String) {
        val root = rootView ?: return
        pendingThemeRefreshReason = reason
        val generation = ++themeRefreshGeneration
        ModuleViewTaskRegistry.post(root, 220L) {
            if (themeRefreshGeneration == generation) {
                refreshTheme(pendingThemeRefreshReason.ifBlank { "SkinChangeHelper" })
            }
        }
    }

    private fun capturePendingRestore(reason: String) {
        val state = RestoreState.capture(this) ?: return
        synchronized(activeWindows) {
            pendingRestore = state
        }
        ModuleFileLogger.i(
            TAG,
            "Chapter export selector pending restore captured: reason=$reason activity=${state.activityClassName} book=${state.book.bookId}, loaded=${state.hasCandidates}",
        )
    }

    private fun detachFromDestroyedHost() {
        val currentDialog = dialog
        currentDialog?.setOnDismissListener(null)
        themeRefreshGeneration++
        formatSystemBarAnimator?.cancel()
        formatSystemBarAnimator = null
        dialog = null
        rootView = null
        closing = false
        runCatching {
            if (currentDialog?.isShowing == true) {
                currentDialog.dismiss()
            }
        }.onFailure { throwable ->
            ModuleFileLogger.w(TAG, "Failed to dismiss destroyed chapter export selector", throwable)
        }
    }

    private fun isShowing(): Boolean {
        return !closing && !activity.isFinishing && !activity.isDestroyed && dialog?.isShowing == true && rootView != null
    }

    private fun firstVisiblePositionOrZero(): Int {
        return if (::listView.isInitialized) listView.firstVisiblePosition else 0
    }

    private fun notifyRowsChanged() {
        (listView.adapter as? BaseAdapter)?.notifyDataSetChanged()
    }

    private fun rebuildVisibleRows() {
        val first = if (::listView.isInitialized) listView.firstVisiblePosition else 0
        rows = buildRows(candidates)
        notifyRowsChanged()
        if (::listView.isInitialized && rows.isNotEmpty()) {
            listView.setSelection(first.coerceIn(0, rows.lastIndex))
            animateVisibleRowsAfterExpandCollapse()
        }
    }

    private fun animateVisibleRowsAfterExpandCollapse() {
        ModuleViewTaskRegistry.post(listView) {
            repeat(listView.childCount) { index ->
                val child = listView.getChildAt(index) ?: return@repeat
                child.animate().cancel()
                child.alpha = 0.86f
                child.animate()
                    .alpha(1f)
                    .setDuration(EXPAND_COLLAPSE_ANIM_MS)
                    .setInterpolator(expandCollapseInterpolator)
                    .start()
            }
        }
    }

    private fun availableChapters(): List<ChapterBackupCandidate> {
        return candidates.filter { it.isExportable() }
    }

    private fun ChapterBackupCandidate.displayDivisionTitle(): String {
        return divisionTitle.ifBlank { "作品相关" }
    }

    private fun ChapterBackupCandidate.isExportable(): Boolean {
        return cached || authorized
    }

    private fun ChapterBackupCandidate.needsDownload(): Boolean {
        return !cached && authorized
    }

    private fun dismiss() {
        val currentDialog = dialog ?: return
        if (closing) {
            return
        }
        val root = rootView
        if (root == null) {
            closing = true
            currentDialog.dismiss()
            return
        }
        stopMovingContentForDismiss()
        closing = true
        root.animate().cancel()
        root.clearAnimation()
        currentDialog.dismiss()
    }

    private fun stopMovingContentForDismiss() {
        if (!::listView.isInitialized) {
            return
        }
        runCatching {
            val now = SystemClock.uptimeMillis()
            val cancelEvent = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            try {
                listView.dispatchTouchEvent(cancelEvent)
            } finally {
                cancelEvent.recycle()
            }
        }
        val firstVisiblePosition = listView.firstVisiblePosition
        val firstVisibleTop = listView.getChildAt(0)?.top ?: 0
        listView.setSelectionFromTop(firstVisiblePosition, firstVisibleTop)
        listView.isEnabled = false
        listView.isVerticalScrollBarEnabled = false
        listView.setOnTouchListener { _, _ -> true }
        listView.animate().cancel()
        listView.clearAnimation()
        repeat(listView.childCount) { index ->
            listView.getChildAt(index)?.let { child ->
                child.animate().cancel()
                child.clearAnimation()
            }
        }
    }

    private fun refreshTheme(reason: String) {
        val currentDialog = dialog ?: return
        if (closing) {
            return
        }
        formatOverlay = null
        formatSystemBarAnimator?.cancel()
        formatSystemBarAnimator = null
        val first = if (::listView.isInitialized) listView.firstVisiblePosition else 0
        theme = HostPageTheme.from(activity)
        val root = createRoot()
        rootView = root
        currentDialog.setContentView(root)
        currentDialog.window?.let { configureWindow(it, root) }
        if (book != null || candidates.isNotEmpty()) {
            rows = buildRows(candidates)
            listView.adapter = RowAdapter()
            updateFooter()
            refreshDirectoryLabel()
            if (rows.isNotEmpty()) {
                listView.setSelection(first.coerceIn(0, rows.lastIndex))
            }
        } else {
            listView.adapter = LoadingAdapter()
        }
        ModuleFileLogger.i(TAG, "Chapter export selector theme refreshed: reason=$reason skin=${theme.skinKey}")
    }

    private fun buildRows(candidates: List<ChapterBackupCandidate>): List<Row> {
        if (candidates.isEmpty()) {
            return listOf(Row.Empty)
        }
        val built = ArrayList<Row>()
        built += Row.Summary
        // 参考 QDHelper 采用「分卷卡片 → 章节」两层直达，取消 10 章一分导致的难点击与深层折叠
        candidates.groupBy { it.displayDivisionTitle() }.forEach { (divisionTitle, allChapters) ->
            val visibleChapters = if (onlyExportable) allChapters.filter { it.isExportable() } else allChapters
            if (onlyExportable && visibleChapters.isEmpty()) return@forEach
            built += Row.Division(divisionTitle, allChapters.size)
            if (divisionTitle !in expandedDivisions) {
                return@forEach
            }
            visibleChapters.forEach { built += Row.Chapter(it) }
        }
        return built
    }

    private fun initializeExpandedState(candidates: List<ChapterBackupCandidate>) {
        expandedDivisions.clear()
        expandedGroups.clear()
        val divisions = candidates.groupBy { it.displayDivisionTitle() }
        if (divisions.size == 1) {
            expandedDivisions += divisions.keys.first()
        }
    }

    private fun groupId(divisionTitle: String, index: Int): String {
        return "$divisionTitle#$index"
    }

    private fun chunkTitle(chunk: List<ChapterBackupCandidate>): String {
        return chunk.firstOrNull()?.title?.takeIf { it.isNotBlank() } ?: "目录段"
    }

    private inner class LoadingAdapter : BaseAdapter() {
        override fun getCount(): Int = 1
        override fun getItem(position: Int): Any = Unit
        override fun getItemId(position: Int): Long = 0
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            return TextView(activity).apply {
                text = "正在读取目录..."
                gravity = Gravity.CENTER
                textSize = 15f
                setTextColor(theme.secondaryText)
                setBackgroundColor(theme.rowBackground)
                layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(96))
            }
        }
    }

    private inner class RowAdapter : BaseAdapter() {
        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun isEnabled(position: Int): Boolean =
            rows[position] !is Row.Division && rows[position] !is Row.Empty && rows[position] !is Row.Summary

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val next = rows.getOrNull(position + 1)
            val endsCard = next == null || next is Row.Division || next is Row.Summary
            return when (val row = rows[position]) {
                Row.Summary -> summaryCardView()
                is Row.Division -> divisionView(row, hasChildrenBelow = !endsCard)
                is Row.Group -> groupView(row, isCardBottom = endsCard)
                is Row.Chapter -> chapterView(row.candidate, isCardBottom = endsCard)
                Row.Empty -> emptyView()
            }
        }
    }

    private fun summaryCardView(): View {
        val available = availableChapters()
        val cachedCount = candidates.count { it.cached }
        val downloadCount = candidates.count { it.needsDownload() }
        val lockedCount = candidates.size - available.size
        val selectedCount = selectedIds.size
        val selectedBytes = candidates.asSequence()
            .filter { it.chapterId in selectedIds }
            .sumOf { it.estimatedBytes.coerceAtLeast(0L) }

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = strokeRoundRect(theme.rowBackground, theme.divider, dp(16).toFloat(), 1)
            addView(
                LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(
                        TextView(activity).apply {
                            text = "可导出 ${available.size} 章"
                            textSize = 14f
                            typeface = Typeface.DEFAULT_BOLD
                            setTextColor(theme.accentText)
                            includeFontPadding = false
                        },
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                    )
                    addView(
                        TextView(activity).apply {
                            text = "已选 $selectedCount 章 · ${formatBytes(selectedBytes, selectedCount)}"
                            textSize = 12f
                            setTextColor(theme.secondaryText)
                            includeFontPadding = false
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    )
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            val chips = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(summaryChip("已缓存 $cachedCount"))
                addView(summaryChip("待下载 $downloadCount"))
                if (lockedCount > 0) {
                    addView(summaryChip("未解锁 $lockedCount"))
                    addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
                    addView(
                        TextView(activity).apply {
                            text = if (onlyExportable) "仅看可导出 ✓" else "仅看可导出"
                            textSize = 11.5f
                            typeface = Typeface.DEFAULT_BOLD
                            setTextColor(if (onlyExportable) theme.accentText else theme.secondaryText)
                            includeFontPadding = false
                            setPadding(dp(10), dp(4), dp(10), dp(4))
                            background = strokeRoundRect(
                                fill = if (onlyExportable) colorWithAlpha(theme.accentText, 0.14f) else theme.mainBackground,
                                stroke = if (onlyExportable) colorWithAlpha(theme.accentText, 0.38f) else theme.divider,
                                radius = dp(12).toFloat(),
                                strokeDp = 1,
                            )
                            isClickable = true
                            setOnClickListener {
                                onlyExportable = !onlyExportable
                                rebuildVisibleRows()
                            }
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    )
                }
            }
            addView(
                chips,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(7)
                },
            )
        }
        return FrameLayout(activity).apply {
            setPadding(dp(12), dp(2), dp(12), dp(6))
            addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun summaryChip(label: String): TextView = TextView(activity).apply {
        text = label
        textSize = 11f
        setTextColor(theme.secondaryText)
        includeFontPadding = false
        setPadding(dp(9), dp(3), dp(9), dp(3))
        background = roundRect(theme.mainBackground, dp(10).toFloat())
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(6)
        }
    }

    private fun cardBandBackground(topRound: Boolean, bottomRound: Boolean): GradientDrawable {
        val r = dp(16).toFloat()
        val tl = if (topRound) r else 0f
        val tr = if (topRound) r else 0f
        val br = if (bottomRound) r else 0f
        val bl = if (bottomRound) r else 0f
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(theme.rowBackground)
            cornerRadii = floatArrayOf(tl, tl, tr, tr, br, br, bl, bl)
            if (topRound && bottomRound) {
                setStroke(dp(1).coerceAtLeast(1), theme.divider)
            }
        }
    }

    private fun divisionView(row: Row.Division, hasChildrenBelow: Boolean): View {
        val selectable = candidates.filter { it.displayDivisionTitle() == row.title && it.isExportable() }
        val selectedCount = selectable.count { it.chapterId in selectedIds }
        val allSelected = selectable.isNotEmpty() && selectedCount == selectable.size
        val expanded = row.title in expandedDivisions

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBandBackground(topRound = true, bottomRound = !hasChildrenBelow)
            addView(
                LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(14), dp(14), dp(14))
                    isClickable = true
                    setOnClickListener { toggleDivisionExpanded(row) }
                    addView(
                        TextView(activity).apply {
                            text = if (expanded) "▾" else "▸"
                            textSize = 16f
                            gravity = Gravity.CENTER
                            setTextColor(theme.secondaryText)
                            includeFontPadding = false
                        },
                        LinearLayout.LayoutParams(dp(22), ViewGroup.LayoutParams.WRAP_CONTENT),
                    )
                    addView(
                        LinearLayout(activity).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(8), 0, dp(10), 0)
                            addView(
                                TextView(activity).apply {
                                    text = row.title
                                    textSize = 15.5f
                                    typeface = Typeface.DEFAULT_BOLD
                                    setTextColor(theme.primaryText)
                                    maxLines = 2
                                    ellipsize = TextUtils.TruncateAt.END
                                    includeFontPadding = false
                                },
                                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                            )
                            addView(
                                TextView(activity).apply {
                                    text = "${row.count} 章 · 可导出 ${selectable.size} · 已选 $selectedCount"
                                    textSize = 12.5f
                                    setTextColor(theme.secondaryText)
                                    includeFontPadding = false
                                    setPadding(0, dp(4), 0, 0)
                                },
                                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                            )
                        },
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                    )
                    val pillColor = if (selectable.isEmpty()) theme.tertiaryText else theme.accentText
                    addView(
                        TextView(activity).apply {
                            text = when {
                                selectable.isEmpty() -> "不可选"
                                allSelected -> "已全选 ✓"
                                selectedCount > 0 -> "$selectedCount/${selectable.size}"
                                else -> "选择本卷"
                            }
                            textSize = 12.5f
                            typeface = Typeface.DEFAULT_BOLD
                            setTextColor(pillColor)
                            includeFontPadding = false
                            setPadding(dp(12), dp(7), dp(12), dp(7))
                            background = strokeRoundRect(
                                fill = if (selectable.isEmpty()) theme.mainBackground else colorWithAlpha(pillColor, 0.11f),
                                stroke = if (selectable.isEmpty()) theme.divider else colorWithAlpha(pillColor, 0.30f),
                                radius = dp(16).toFloat(),
                                strokeDp = 1,
                            )
                            isClickable = true
                            setOnClickListener { toggleDivision(row) }
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    )
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            if (hasChildrenBelow) {
                addView(separator(theme.divider), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                    marginStart = dp(12)
                    marginEnd = dp(12)
                })
            }
        }
        return FrameLayout(activity).apply {
            setPadding(dp(12), dp(4), dp(12), if (hasChildrenBelow) 0 else dp(4))
            addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun groupView(row: Row.Group, isCardBottom: Boolean): View {
        val selectable = row.chapterIds.mapNotNull(candidateById::get).filter { it.isExportable() }
        val selectedCount = selectable.count { it.chapterId in selectedIds }
        val expanded = row.id in expandedGroups
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBandBackground(topRound = false, bottomRound = isCardBottom)
            addView(
                LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(18), dp(8), dp(14), dp(8))
                    setBackgroundColor(colorWithAlpha(theme.mainBackground, 0.55f))
                    addView(
                        LinearLayout(activity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            isClickable = true
                            setOnClickListener { toggleGroupExpanded(row) }
                            addView(
                                TextView(activity).apply {
                                    text = if (expanded) "▾" else "▸"
                                    textSize = 12.5f
                                    setTextColor(theme.secondaryText)
                                    includeFontPadding = false
                                },
                                LinearLayout.LayoutParams(dp(16), ViewGroup.LayoutParams.WRAP_CONTENT),
                            )
                            addView(
                                TextView(activity).apply {
                                    text = groupTitleText(row)
                                    textSize = 12.5f
                                    setTextColor(theme.secondaryText)
                                    maxLines = 1
                                    ellipsize = TextUtils.TruncateAt.MIDDLE
                                    includeFontPadding = false
                                },
                                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                    marginEnd = dp(8)
                                },
                            )
                        },
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                    )
                    addView(
                        TextView(activity).apply {
                            text = if (selectable.isEmpty()) "不可选" else "$selectedCount/${selectable.size}"
                            textSize = 11.5f
                            typeface = Typeface.DEFAULT_BOLD
                            setTextColor(if (selectedCount > 0) theme.accentText else theme.secondaryText)
                            includeFontPadding = false
                            setPadding(dp(8), dp(3), dp(4), dp(3))
                            isClickable = true
                            setOnClickListener { toggleGroup(row) }
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    )
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            if (!isCardBottom) {
                addView(separator(theme.divider), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                    marginStart = dp(14)
                    marginEnd = dp(14)
                })
            }
        }
        return FrameLayout(activity).apply {
            setPadding(dp(12), 0, dp(12), if (isCardBottom) dp(4) else 0)
            addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun groupTitleText(row: Row.Group): CharSequence {
        val suffix = "（共 ${row.count} 章）"
        val text = row.title + suffix
        return SpannableString(text).apply {
            setSpan(
                ForegroundColorSpan(theme.tertiaryText),
                row.title.length,
                text.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
    }

    private fun chapterView(candidate: ChapterBackupCandidate, isCardBottom: Boolean): View {
        val enabled = candidate.isExportable()
        val selected = candidate.chapterId in selectedIds
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBandBackground(topRound = false, bottomRound = isCardBottom)
            addView(
                LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    minimumHeight = dp(50)
                    isClickable = true
                    alpha = if (enabled) 1f else 0.52f
                    setOnClickListener { toggle(candidate) }

                    // 左侧圆形勾选框（对齐 QDHelper）
                    addView(
                        TextView(activity).apply {
                            text = if (selected && enabled) "✓" else ""
                            textSize = 12.5f
                            typeface = Typeface.DEFAULT_BOLD
                            gravity = Gravity.CENTER
                            setTextColor(theme.buttonText)
                            includeFontPadding = false
                            background = when {
                                !enabled -> strokeRoundRect(Color.TRANSPARENT, theme.divider, dp(11).toFloat(), 1)
                                selected -> roundRect(theme.accentText, dp(11).toFloat())
                                else -> strokeRoundRect(Color.TRANSPARENT, theme.tertiaryText, dp(11).toFloat(), 1)
                            }
                        },
                        LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(12) },
                    )
                    addView(
                        TextView(activity).apply {
                            text = candidate.title
                            textSize = 14.5f
                            setTextColor(if (enabled) theme.primaryText else theme.tertiaryText)
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                            includeFontPadding = false
                        },
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(10) },
                    )
                    val (badgeText, badgeFill, badgeFg) = when {
                        candidate.cached -> Triple("已缓存", colorWithAlpha(theme.accentText, 0.12f), theme.accentText)
                        candidate.needsDownload() -> Triple("待下载", theme.mainBackground, theme.secondaryText)
                        else -> Triple("不可导出", theme.mainBackground, theme.tertiaryText)
                    }
                    addView(
                        TextView(activity).apply {
                            text = badgeText
                            textSize = 11.5f
                            typeface = Typeface.DEFAULT_BOLD
                            setTextColor(badgeFg)
                            includeFontPadding = false
                            setPadding(dp(8), dp(4), dp(8), dp(4))
                            background = roundRect(badgeFill, dp(7).toFloat())
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    )
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            if (!isCardBottom) {
                addView(separator(theme.divider), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                    marginStart = dp(43)
                    marginEnd = dp(14)
                })
            }
        }
        return FrameLayout(activity).apply {
            setPadding(dp(12), 0, dp(12), if (isCardBottom) dp(4) else 0)
            addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun emptyView(): View {
        return TextView(activity).apply {
            text = "没有读取到章节目录"
            gravity = Gravity.CENTER
            textSize = 15f
            setTextColor(theme.secondaryText)
            setBackgroundColor(theme.rowBackground)
            layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(160))
        }
    }

    private fun arrowView(expanded: Boolean): ImageView {
        return ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER
            val drawable = hostDrawableId(if (expanded) "backmore" else "showmore")
                .takeIf { it != 0 }
                ?: hostDrawableId("showmore")
            if (drawable != 0) {
                setImageResource(drawable)
                ChapterBackupSkinBridge.applyAttr(this, "src", drawable)
            }
            alpha = if (drawable != 0) 1f else 0f
        }
    }

    private fun checkView(selected: Boolean, enabled: Boolean, partial: Boolean = false): View {
        val drawable = when {
            selected || partial -> theme.selectedDrawable
            else -> theme.unselectedDrawable
        }
        if (drawable != 0) {
            return ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER
                setImageResource(drawable)
                ChapterBackupSkinBridge.applyAttr(this, "src", drawable)
                alpha = if (enabled) 1f else 0.35f
            }
        }
        return TextView(activity).apply {
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            applyCheckStyle(this, selected, enabled, partial)
        }
    }

    private fun applyCheckStyle(view: TextView, selected: Boolean, enabled: Boolean, partial: Boolean = false) {
        view.text = when {
            !enabled -> ""
            partial -> "–"
            selected -> "✓"
            else -> ""
        }
        view.setTextColor(if (selected || partial) theme.buttonText else theme.titleRightText)
        view.background = when {
            !enabled -> strokeRoundRect(Color.TRANSPARENT, theme.divider, dp(11).toFloat(), 1)
            selected || partial -> roundRect(theme.titleRightText, dp(11).toFloat())
            else -> strokeRoundRect(Color.TRANSPARENT, theme.titleRightText, dp(11).toFloat(), 1)
        }
    }

    private fun separator(color: Int): View {
        return View(activity).apply {
            setBackgroundColor(color)
        }
    }

    private fun roundRect(color: Int, radius: Float): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius
        }
    }

    private fun colorWithAlpha(color: Int, fraction: Float): Int {
        return Color.argb(
            (255f * fraction.coerceIn(0f, 1f)).toInt(),
            Color.red(color),
            Color.green(color),
            Color.blue(color),
        )
    }

    private fun darkenColor(color: Int, fraction: Float): Int {
        val remaining = 1f - fraction.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(color) * remaining).toInt(),
            (Color.green(color) * remaining).toInt(),
            (Color.blue(color) * remaining).toInt(),
        )
    }

    private fun strokeRoundRect(fill: Int, stroke: Int, radius: Float, strokeDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radius
            setStroke(dp(strokeDp), stroke)
        }
    }

    private fun exportButtonBackground(enabled: Boolean): android.graphics.drawable.Drawable {
        val drawableId = if (enabled) theme.buttonDrawable else 0
        if (drawableId != 0) {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                activity.resources.getDrawable(drawableId, activity.theme)
            } else {
                @Suppress("DEPRECATION")
                activity.resources.getDrawable(drawableId)
            }
        }
        return roundRect(if (enabled) theme.buttonFallback else theme.buttonDisabled, dp(15).toFloat())
    }

    private fun cursorDrawable(): GradientDrawable {
        return roundRect(theme.accentText, dp(1).toFloat()).apply {
            setSize(dp(2), dp(28))
        }
    }

    private fun hostDrawableId(name: String): Int {
        return HostSkinResolver.skinnedDrawableId(activity, name, theme.skinKey)
    }

    private fun formatBytes(bytes: Long, selectedCount: Int): String {
        if (selectedCount == 0) {
            return "0 KB"
        }
        if (bytes <= 0L) {
            return "未知"
        }
        val kb = bytes / 1024.0
        return if (kb < 1024.0) {
            String.format(Locale.US, "%.1f KB", kb.coerceAtLeast(0.1))
        } else {
            String.format(Locale.US, "%.2f MB", kb / 1024.0)
        }
    }

    private fun dp(value: Int): Int {
        return (value * activity.resources.displayMetrics.density + 0.5f).toInt()
    }

    private sealed class Row {
        data object Summary : Row()
        data class Division(val title: String, val count: Int) : Row()
        data class Group(val id: String, val title: String, val count: Int, val chapterIds: List<String>) : Row()
        data class Chapter(val candidate: ChapterBackupCandidate) : Row()
        data object Empty : Row()
    }

    data class RestoreState(
        val activityClassName: String,
        val book: ChapterBackupBook,
        val customBaseName: String?,
        val downloadType: String?,
        val exportFormat: ChapterBackupFormat,
        val candidates: List<ChapterBackupCandidate>,
        val selectedIds: List<String>,
        val expandedDivisions: List<String>,
        val expandedGroups: List<String>,
        val firstVisiblePosition: Int,
        val createdAtMillis: Long,
    ) {
        val hasCandidates: Boolean
            get() = candidates.isNotEmpty()

        fun isFresh(): Boolean {
            return System.currentTimeMillis() - createdAtMillis <= RESTORE_TTL_MS
        }

        companion object {
            fun capture(window: ChapterExportSelectionWindow): RestoreState? {
                val currentBook = window.book ?: return null
                return RestoreState(
                    activityClassName = window.activity.javaClass.name,
                    book = currentBook,
                    customBaseName = window.customBaseName,
                    downloadType = window.activeDownloadType,
                    exportFormat = window.exportFormat,
                    candidates = window.candidates,
                    selectedIds = window.selectedIds.toList(),
                    expandedDivisions = window.expandedDivisions.toList(),
                    expandedGroups = window.expandedGroups.toList(),
                    firstVisiblePosition = window.firstVisiblePositionOrZero(),
                    createdAtMillis = System.currentTimeMillis(),
                )
            }
        }
    }

    private data class HostPageTheme(
        val skinKey: String,
        val mainBackground: Int,
        val rowBackground: Int,
        val catalogBackground: Int,
        val titleText: Int,
        val titleRightText: Int,
        val primaryText: Int,
        val secondaryText: Int,
        val tertiaryText: Int,
        val sectionText: Int,
        val accentText: Int,
        val divider: Int,
        val buttonText: Int,
        val buttonFallback: Int,
        val buttonDisabled: Int,
        val selectedDrawable: Int,
        val unselectedDrawable: Int,
        val buttonDrawable: Int,
    ) {
        companion object {
            fun from(context: Context): HostPageTheme {
                val host = HostSkinPalette.from(context)
                return HostPageTheme(
                    skinKey = host.skinKey,
                    mainBackground = host.mainBackground,
                    rowBackground = host.rowBackground,
                    catalogBackground = host.catalogBackground,
                    titleText = host.titleText,
                    titleRightText = host.titleRightText,
                    primaryText = host.primaryText,
                    secondaryText = host.secondaryText,
                    tertiaryText = host.tertiaryText,
                    sectionText = host.sectionText,
                    accentText = host.accentText,
                    divider = host.divider,
                    buttonText = host.buttonText,
                    buttonFallback = host.accent,
                    buttonDisabled = if (host.night) 0xFF4C4C4C.toInt() else 0xFFDDDDDD.toInt(),
                    selectedDrawable = hostDrawableId(context, "selected", host.skinKey),
                    unselectedDrawable = hostDrawableId(context, "select", host.skinKey).takeIf { it != 0 }
                        ?: hostDrawableId(context, "select_grey", host.skinKey),
                    buttonDrawable = 0,
                )
            }

            private fun hostDrawableId(context: Context, name: String, skinKey: String): Int {
                return HostSkinResolver.skinnedDrawableId(context, name, skinKey)
            }
        }
    }

    companion object {
        private const val CHUNK_SIZE = 10
        private const val TAG = "CWMHook.ChapterExport"
        private const val MODULE_PACKAGE = "com.xiyunmn.cwmhook"
        private const val FORMAT_OVERLAY_ANIM_MS = 140L
        private const val FORMAT_OVERLAY_DIM_FRACTION = 0.45f
        private const val EXPAND_COLLAPSE_ANIM_MS = 120L
        private const val RESTORE_TTL_MS = 60_000L
        private val activeWindows = LinkedHashSet<ChapterExportSelectionWindow>()
        private var pendingRestore: RestoreState? = null

        private fun registerWindow(window: ChapterExportSelectionWindow) {
            synchronized(activeWindows) {
                activeWindows += window
            }
        }

        private fun unregisterWindow(window: ChapterExportSelectionWindow) {
            synchronized(activeWindows) {
                activeWindows -= window
            }
        }

        fun captureActiveForHostChange(reason: String) {
            val windows = synchronized(activeWindows) { activeWindows.toList() }
            windows.forEach { window ->
                if (!window.closing) {
                    window.capturePendingRestore(reason)
                }
            }
        }

        fun scheduleHostSkinRefresh(reason: String) {
            val windows = synchronized(activeWindows) { activeWindows.toList() }
            if (windows.isEmpty()) {
                return
            }
            windows.forEach { it.scheduleThemeRefresh(reason) }
        }

        fun handleHostActivityDestroy(activity: Activity, reason: String) {
            val windows = synchronized(activeWindows) {
                activeWindows.filter { it.activity === activity }
            }
            windows.forEach { window ->
                if (!window.closing) {
                    window.capturePendingRestore(reason)
                }
                unregisterWindow(window)
                window.detachFromDestroyedHost()
            }
        }

        fun detachAllForHotReload() {
            val windows = synchronized(activeWindows) {
                val snapshot = activeWindows.toList()
                activeWindows.clear()
                pendingRestore = null
                snapshot
            }
            windows.forEach { it.detachFromDestroyedHost() }
        }

        fun restoreIfNeeded(
            activity: Activity,
            exporter: ChapterBackupExporter,
            bookInfo: Any?,
            downloadType: String?,
            reason: String = "catalog entry",
        ): Boolean {
            val currentBook = bookInfo?.toChapterBackupBook()
            val state = synchronized(activeWindows) {
                pruneInactiveWindowsLocked()
                if (activeWindows.isNotEmpty()) {
                    return false
                }
                val pending = pendingRestore ?: return false
                if (!pending.isFresh()) {
                    pendingRestore = null
                    return false
                }
                if (currentBook != null && currentBook.bookId != pending.book.bookId) {
                    return false
                }
                if (!isCompatibleActivity(activity, pending)) {
                    return false
                }
                pendingRestore = null
                pending
            }
            ModuleViewTaskRegistry.post(activity.window.decorView, 80L) {
                    if (!activity.isFinishing && !activity.isDestroyedCompat()) {
                        ChapterExportSelectionWindow(activity, exporter, bookInfo, downloadType ?: state.downloadType, state).show()
                        ModuleFileLogger.i(
                            TAG,
                            "Chapter export selector restored after host recreate: reason=$reason activity=${activity.javaClass.name} book=${state.book.bookId}, loaded=${state.hasCandidates}",
                        )
                    }
                }
            return true
        }

        private fun pruneInactiveWindowsLocked() {
            val iterator = activeWindows.iterator()
            while (iterator.hasNext()) {
                val window = iterator.next()
                if (!window.isShowing() || window.activity.isFinishing || window.activity.isDestroyedCompat()) {
                    window.themeRefreshGeneration++
                    iterator.remove()
                }
            }
        }

        private fun isCompatibleActivity(activity: Activity, state: RestoreState): Boolean {
            val current = activity.javaClass.name
            return current == state.activityClassName ||
                current.isCatalogActivityName() && state.activityClassName.isCatalogActivityName()
        }

        private fun Activity.isDestroyedCompat(): Boolean {
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && isDestroyed
        }

        private fun String.isCatalogActivityName(): Boolean {
            return this == CiweiMaoClasses.CATALOG_ACTIVITY || this == CiweiMaoClasses.CATALOG_ACTIVITY_LANDSCAPE
        }
    }
}

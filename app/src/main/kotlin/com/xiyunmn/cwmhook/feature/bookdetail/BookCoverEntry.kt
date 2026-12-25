package com.xiyunmn.cwmhook.feature.bookdetail

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.Window
import android.widget.Toast
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.compose.bindModuleWindow
import com.xiyunmn.cwmhook.core.compose.moduleComposeView
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarFrame
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarWindows
import com.xiyunmn.cwmhook.host.bookdetail.BookCoverHost

internal class BookCoverEntry(
    private val activity: Activity,
    private val host: BookCoverHost,
) {
    private var target: View? = null
    private var dialog: Dialog? = null
    private var wasClickable = false
    private var wasFocusable = View.NOT_FOCUSABLE
    private var wasImportant = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    private var boundClick = false
    private var boundLongClick = false

    fun bind() {
        val view = host.target(activity)
        if (target === view) return
        close()
        if (view == null) return
        target = view
        wasClickable = view.isClickable
        wasFocusable = view.focusable
        wasImportant = view.importantForAccessibility
        boundClick = !view.hasOnClickListeners()
        boundLongClick = !view.isLongClickable
        if (boundClick) view.setOnClickListener { show(it) }
        if (boundLongClick) view.setOnLongClickListener { show(it) }
    }

    private fun show(view: View): Boolean {
        if (target !== view || activity.isFinishing || activity.isDestroyed || XposedCompat.isRetiring()) return false
        if (dialog?.isShowing == true) return true
        val source = runCatching { host.original(activity, view) }.getOrNull()
        if (source == null) {
            Toast.makeText(activity, "暂未获取到书籍封面", Toast.LENGTH_SHORT).show()
            return true
        }
        val viewer = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
        runCatching {
            viewer.requestWindowFeature(Window.FEATURE_NO_TITLE)
            val window = checkNotNull(viewer.window)
            ModuleSystemBarWindows.mark(window)
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window.setWindowAnimations(0)
            val frame = ModuleSystemBarFrame(activity)
            frame.addView(moduleComposeView(activity) {
                BookCoverPage(activity, source, viewer::dismiss)
            }, MATCH_PARENT, MATCH_PARENT)
            viewer.setContentView(frame)
            viewer.bindModuleWindow(activity, onBack = viewer::dismiss)
            frame.configure(window, Color.BLACK, Color.BLACK)
            viewer.setOnDismissListener { if (dialog === viewer) dialog = null }
            viewer.show()
            dialog = viewer
        }.onFailure {
            if (viewer.isShowing) viewer.dismiss()
            ModuleFileLogger.w("CWMHook.BookDetail", "Cover preview unavailable: " + it.javaClass.simpleName)
            Toast.makeText(activity, "无法打开封面", Toast.LENGTH_SHORT).show()
        }
        return true
    }

    fun close() {
        dialog?.dismiss()
        dialog = null
        val view = target ?: return
        target = null
        if (boundClick) {
            view.setOnClickListener(null)
            view.isClickable = wasClickable
        }
        if (boundLongClick) {
            view.setOnLongClickListener(null)
            view.isLongClickable = false
        }
        view.focusable = wasFocusable
        view.importantForAccessibility = wasImportant
    }
}

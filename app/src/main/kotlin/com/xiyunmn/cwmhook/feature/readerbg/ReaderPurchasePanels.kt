package com.xiyunmn.cwmhook.feature.readerbg

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewTreeObserver
import android.widget.TextView
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgPreset
import com.xiyunmn.cwmhook.feature.statusbar.StatusBarReaderBackdrop
import com.xiyunmn.cwmhook.host.ReaderPurchaseHost
import java.util.WeakHashMap

internal class ReaderPurchasePanels(private val activity: Activity) {
    private val ids by lazy { ReaderPurchaseHost.Ids(activity) }
    private val backgrounds = WeakHashMap<View, Drawable?>()
    private val textColors = WeakHashMap<TextView, ColorStateList>()
    private var waitingPanel: View? = null
    private var waitingTree: ViewTreeObserver? = null
    private var observer: ViewTreeObserver.OnPreDrawListener? = null

    // 371 先 showBuyLay，再异步排版试读内容。只在加载间隙保留布局，避免单独露出购买按钮。
    fun waitForPage(host: ReaderPurchaseHost.Fixed) {
        val panel = host.panel(activity) ?: return
        if (panel.visibility != View.VISIBLE || !host.loading(activity)) return
        if (waitingPanel !== panel) pageReady()
        panel.visibility = View.INVISIBLE
        if (waitingPanel === panel) return
        waitingPanel = panel
        val tree = panel.viewTreeObserver
        waitingTree = tree
        observer = ViewTreeObserver.OnPreDrawListener {
            if (panel.visibility != View.INVISIBLE || !host.loading(activity)) pageReady()
            true
        }.also { tree.addOnPreDrawListener(it) }
    }

    fun pageReady() {
        val panel = waitingPanel ?: return
        val tree = waitingTree?.takeIf { it.isAlive } ?: panel.viewTreeObserver
        observer?.let { tree.removeOnPreDrawListener(it) }
        waitingTree = null
        observer = null
        waitingPanel = null
        if (panel.visibility == View.INVISIBLE) panel.visibility = View.VISIBLE
    }

    fun update(host: ReaderPurchaseHost.Fixed?, preset: ReaderBgPreset?, backdrop: StatusBarReaderBackdrop?) {
        if (preset == null || backdrop == null) {
            restore()
            return
        }
        val panel = host?.panel(activity) ?: return
        // onPostResume 和原生背景切换会同时重设底色及三处文字色。
        val reset = panel.background !is StatusBarReaderBackdrop.PanelBackground
        if (reset) backgrounds[panel] = panel.background
        styleText(panel, preset, rememberHost = reset)
        panel.background = backdrop.PanelBackground()
    }

    fun bindItem(root: View, preset: ReaderBgPreset) {
        val panel = root.findViewById<View>(ids.panel) ?: return
        // 列表项随手势移动，始终透出 PageScrollView 的同一张底图。
        backgrounds[panel] = panel.background
        panel.background = null
        styleText(panel, preset, rememberHost = false)
    }

    private fun styleText(panel: View, preset: ReaderBgPreset, rememberHost: Boolean) {
        fun apply(id: Int, color: Int) {
            val view = panel.findViewById<TextView>(id) ?: return
            if (rememberHost || view !in textColors) textColors[view] = view.textColors
            view.setTextColor(color)
        }
        apply(ids.title, preset.textColor)
        apply(ids.price, preset.secondaryTextColor)
        apply(ids.autoBuy, preset.secondaryTextColor)
    }

    fun restore() {
        pageReady()
        for ((view, background) in backgrounds) {
            if (view.background is StatusBarReaderBackdrop.PanelBackground || view.background == null) {
                view.background = background
            }
        }
        for ((view, colors) in textColors) view.setTextColor(colors)
        backgrounds.clear()
        textColors.clear()
    }
}

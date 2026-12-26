package com.xiyunmn.cwmhook.feature.popup

import android.app.Activity
import android.app.Dialog
import android.os.Message
import com.xiyunmn.cwmhook.config.popup.PopupRule
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.host.popup.ReadingPopupHost
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap

internal object ReadingPopups {
    private const val TAG = "CWMHook.Popups.Reading"

    // 创建和展示是两个独立的 Hook，补装时仍要按同一个窗口实例配对。
    private val novelExitDialogs = Collections.synchronizedMap(WeakHashMap<Dialog, WeakReference<Activity>>())

    fun install(hooks: PopupHooks) {
        val host = ReadingPopupHost(hooks.host)
        hooks.target("小说定时加书") {
            hooks.hide(host.timedAdd(), "reading.timedAdd", PopupRule.READING_ADD)
        }
        hooks.target("小说延时充值") {
            val messages = ReadingPopupHost.ReaderMessages(hooks.host)
            hooks.intercept(messages.dispatch, "reading.autoRecharge") { chain ->
                val message = chain.getArg(0) as? Message
                if (message?.what == ReadingPopupHost.AUTO_RECHARGE_MESSAGE && messages.matches(chain.thisObject) &&
                    hooks.enabled(PopupRule.AUTO_RECHARGE)
                ) {
                    null
                } else {
                    chain.proceed()
                }
            }
        }
        hooks.target("小说退读反馈") {
            // 在展示次数、日期写入前分流，继续由 exit() 判断是否询问收藏。
            hooks.intercept(host.feedbackCheck(), "reading.exitFeedback") { chain ->
                if (hooks.enabled(PopupRule.EXIT_FEEDBACK)) false else chain.proceed()
            }
        }
        hooks.target("小说退出收藏确认") {
            installNovelExitAdd(hooks, ReadingPopupHost.NovelExitAdd(hooks.host))
        }
        hooks.target("漫画退出收藏确认") {
            val history = host.comicHistory()
            hooks.intercept(host.comicAdd(), "reading.comicExitAdd") { chain ->
                val reader = chain.thisObject as? Activity
                // 标题栏主动收藏传 false。
                if (reader == null || chain.getArg(0) != true || !hooks.enabled(PopupRule.EXIT_ADD)) {
                    return@intercept chain.proceed()
                }
                if (exitReader(reader, history, finishFirst = true)) null else chain.proceed()
            }
        }
        hooks.target("小说截屏举报询问") {
            hooks.hide(host.novelReport(), "reading.novelReport", PopupRule.SCREENSHOT_REPORT)
        }
        hooks.target("漫画截屏举报询问") {
            hooks.hide(host.comicReport(), "reading.comicReport", PopupRule.SCREENSHOT_REPORT)
        }
        hooks.target("阅读页目录更新提示") {
            hooks.hideCatalogSuccess(host.readerNotice(), ReadingPopupHost.READER_SUCCESS)
        }
        hooks.target("目录页更新提示") {
            hooks.hideCatalogSuccess(host.catalogNotice(), ReadingPopupHost.CATALOG_SUCCESS)
        }
        hooks.target("小说操作示意") {
            hooks.hide(host.novelGuide(), "reading.novelGuide", PopupRule.NOVEL_GUIDE)
        }
        hooks.target("漫画操作示意") {
            hooks.hide(host.comicGuide(), "reading.comicGuide", PopupRule.COMIC_GUIDE)
        }
    }

    private fun PopupHooks.hide(method: Method, id: String, rule: PopupRule) {
        intercept(method, id) { chain -> if (enabled(rule)) null else chain.proceed() }
    }

    private fun PopupHooks.hideCatalogSuccess(method: Method, text: String) {
        intercept(method, "reading.catalogUpdated") { chain ->
            if (enabled(PopupRule.CATALOG_UPDATED) && chain.getArg(1) == text) null else chain.proceed()
        }
    }

    private fun installNovelExitAdd(hooks: PopupHooks, target: ReadingPopupHost.NovelExitAdd) {
        val installed = hooks.intercept(target.show, "reading.novelExitAdd") { chain ->
            val dialog = chain.thisObject as? Dialog ?: return@intercept chain.proceed()
            val reader = novelExitDialogs.remove(dialog)?.get()
            if (reader == null || !hooks.enabled(PopupRule.EXIT_ADD)) return@intercept chain.proceed()
            if (exitReader(reader, target.history, finishFirst = false)) null else chain.proceed()
        }
        if (!installed) return

        hooks.intercept(target.create, "reading.identifyNovelExitAdd") { chain ->
            val dialog = chain.proceed()
            if (dialog !is Dialog || !hooks.enabled(PopupRule.EXIT_ADD)) return@intercept dialog
            val reader = runCatching { target.readerFor(chain.thisObject) }
                .onFailure { ModuleFileLogger.w(TAG, "Failed to identify reader exit dialog", it) }
                .getOrNull()
            if (reader != null) novelExitDialogs[dialog] = WeakReference(reader)
            dialog
        }
    }

    // 沿用两种阅读页各自的历史和退出顺序，跳过按钮点击及其统计。
    private fun exitReader(reader: Activity, history: ReadingPopupHost.History, finishFirst: Boolean): Boolean {
        if (reader.isFinishing || reader.isDestroyed) return true
        if (!finishFirst) recordHistory(reader, history)
        try {
            reader.finish()
        } catch (failure: Throwable) {
            ModuleFileLogger.w(TAG, "Failed to finish reader", failure)
            if (!reader.isFinishing && !reader.isDestroyed) return false
        }
        if (finishFirst) recordHistory(reader, history)
        return true
    }

    private fun recordHistory(reader: Activity, history: ReadingPopupHost.History) {
        runCatching { history.record(reader) }
            .onFailure { ModuleFileLogger.w(TAG, "Failed to record reader history", it) }
    }
}

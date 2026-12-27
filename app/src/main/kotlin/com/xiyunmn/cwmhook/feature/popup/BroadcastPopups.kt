package com.xiyunmn.cwmhook.feature.popup

import android.content.Context
import com.xiyunmn.cwmhook.config.popup.PopupRule
import com.xiyunmn.cwmhook.host.popup.BroadcastPopupHost

internal object BroadcastPopups {
    fun install(hooks: PopupHooks) {
        val host = hooks.host
        hooks.target("宝箱广播·前台页面及宿主开关") {
            val queue = BroadcastPopupHost.Queue(host)
            hooks.target("宝箱广播·网络列表") {
                hooks.intercept(BroadcastPopupHost.listEntry(host), "broadcastList") { chain ->
                    // 在宿主等待已退出的栈顶页面并递归重试之前判断。
                    if (suppress(hooks, queue, null)) null else chain.proceed()
                }
            }
            hooks.target("宝箱广播·页面入队") {
                hooks.intercept(BroadcastPopupHost.pageEntry(host), "broadcastPage") { chain ->
                    // 多个页面可能同时收到 box 广播，接收者和当前阅读页都要检查。
                    val page = chain.getArg(0) as? Context
                    if (suppress(hooks, queue, page)) null else chain.proceed()
                }
            }
        }
        hooks.target("宝箱广播手势教学") {
            // getView 和 showBox 共用这一判断，宿主会同时隐藏图片、使用 100 dp 高度并跳过首次标记写入。
            hooks.intercept(BroadcastPopupHost.broadcastGuide(host), "broadcastGestureGuide") { chain ->
                if (hooks.enabled(PopupRule.BROADCAST_GUIDE)) false else chain.proceed()
            }
        }
        // 两个判断只控制 BoxHeadLay 中默认隐藏的提示图，加书和开箱按钮由 setData 独立绑定。
        hooks.target("宝箱详情加书教学") {
            hooks.intercept(BroadcastPopupHost.addBookGuide(host), "chestAddBookGuide") { chain ->
                if (hooks.enabled(PopupRule.CHEST_GUIDE)) false else chain.proceed()
            }
        }
        hooks.target("宝箱详情开箱教学") {
            hooks.intercept(BroadcastPopupHost.openChestGuide(host), "chestOpenGuide") { chain ->
                if (hooks.enabled(PopupRule.CHEST_GUIDE)) false else chain.proceed()
            }
        }
    }

    private fun suppress(hooks: PopupHooks, queue: BroadcastPopupHost.Queue, page: Context?): Boolean =
        PopupFeature.config.enabled &&
            (queue.enabled(page) == false || (hooks.enabled(PopupRule.READING_BROADCAST) && queue.reading(page)))
}

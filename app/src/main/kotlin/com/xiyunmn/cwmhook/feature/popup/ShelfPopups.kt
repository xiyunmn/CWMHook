package com.xiyunmn.cwmhook.feature.popup

import android.view.LayoutInflater
import android.view.View
import com.xiyunmn.cwmhook.config.popup.PopupRule
import com.xiyunmn.cwmhook.host.popup.ShelfPopupHost

internal object ShelfPopups {
    fun install(hooks: PopupHooks) {
        hooks.target("书架活动大图") {
            val poster = ShelfPopupHost.Poster(hooks.host)
            hooks.intercept(poster.show, "shelf.poster") { chain ->
                if (!hooks.enabled(PopupRule.SHELF_POSTER)) return@intercept chain.proceed()
                // showAct 内会提交当天已展示，外层回调还要继续处理活动入口。
                runCatching { poster.layer(chain.thisObject)?.visibility = View.GONE }
                null
            }
        }
        hooks.target("书架活动悬浮入口") {
            hooks.entry(ShelfPopupHost.activityIcon(hooks.host), "shelf.activity") {
                hooks.enabled(PopupRule.SHELF_ACTIVITY)
            }
        }
        hooks.target("书架活动红点") {
            hooks.entry(ShelfPopupHost.activityDot(hooks.host), "shelf.dot") {
                hooks.enabled(PopupRule.SHELF_ACTIVITY) || hooks.enabled(PopupRule.SHELF_DOT)
            }
        }
        hooks.target("书架萌新福利角标") {
            hooks.entry(ShelfPopupHost.newbie(hooks.host), "shelf.newbie") {
                hooks.enabled(PopupRule.SHELF_NEWBIE)
            }
        }
        hooks.target("书架四步教学") {
            hooks.guide(ShelfPopupHost.Guide(hooks.host))
        }
        hooks.target("新人兴趣与推荐选书") {
            // 第二页的“跳过”会提交加书。只拦书架启动第一页的入口。
            hooks.intercept(ShelfPopupHost.newUserSelection(hooks.host), "shelf.newUserSelection") { chain ->
                if (hooks.enabled(PopupRule.NEW_USER_SELECTION)) null else chain.proceed()
            }
        }
        hooks.target("书城滚动小喇叭") {
            val notice = ShelfPopupHost.StoreNotice(hooks.host)
            hooks.intercept(notice.load, "store.notice") { chain ->
                if (!hooks.enabled(PopupRule.STORE_NOTICE)) return@intercept chain.proceed()
                val hidden = runCatching {
                    val widget = chain.thisObject as? View ?: return@runCatching false
                    val row = notice.row(widget) ?: return@runCatching false
                    row.visibility = View.GONE
                    true
                }.getOrDefault(false)
                if (hidden) null else chain.proceed()
            }
        }
        hooks.target("书城活动入口") {
            val titles = ShelfPopupHost.StoreTitles(hooks.host)
            hooks.intercept(titles.bind, "store.activity") { chain ->
                if (!hooks.enabled(PopupRule.STORE_ACTIVITY)) return@intercept chain.proceed()
                val original = chain.getArg(0) as? List<*> ?: return@intercept chain.proceed()
                // 标题、点击位置和 ViewPager 由同一份列表生成。只传副本，保留宿主缓存。
                val filtered = runCatching {
                    original.filterNot(titles::isActivity).takeIf {
                        it.size < original.size && it.any(titles::isEnabledPage)
                    }
                }.getOrNull()
                if (filtered == null) chain.proceed() else chain.proceed(arrayOf(filtered))
            }
        }
    }

    private fun PopupHooks.entry(entry: ShelfPopupHost.Entry, id: String, hidden: () -> Boolean) {
        // 触摸监听就在图标或福利根布局上。红点是图标的同级视图，需独立收起。
        after(entry.success, id) { chain ->
            if (hidden()) runCatching { entry.view(chain.thisObject)?.visibility = View.GONE }
        }
    }

    private fun PopupHooks.guide(guide: ShelfPopupHost.Guide) {
        intercept(guide.create, "shelf.guide") { chain ->
            if (!enabled(PopupRule.SHELF_GUIDE)) return@intercept chain.proceed()
            val inflater = chain.getArg(0) as? LayoutInflater ?: return@intercept chain.proceed()
            val fragment = chain.thisObject
            val restore = runCatching { guide.pendingRestore(fragment, inflater) }
                .getOrElse { return@intercept chain.proceed() }
            try {
                chain.proceed()
            } finally {
                runCatching {
                    val layer = guide.layer(fragment) ?: return@runCatching
                    if (layer.visibility == View.VISIBLE) {
                        layer.visibility = View.GONE
                        restore?.apply()
                    }
                }
            }
        }
    }
}

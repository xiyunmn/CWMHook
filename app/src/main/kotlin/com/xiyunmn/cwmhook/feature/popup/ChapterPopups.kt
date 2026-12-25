package com.xiyunmn.cwmhook.feature.popup

import android.util.Log
import android.view.View
import com.xiyunmn.cwmhook.config.popup.PopupRule
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.host.popup.ChapterPopupHost
import java.lang.reflect.Method

internal object ChapterPopups {
    // 入口与偏好读取点可能分两次补装，线程标记需跨 install 共用。
    private val suppressedPrompt = ThreadLocal<PopupRule>()

    fun installLayout(hooks: PopupHooks) {
        val host = hooks.host
        hooks.target("章末加书排版") {
            val parse = ChapterPopupHost.parseChapter(host)
            val policy = ChapterPopupHost.addShelfPolicy(host)
            // 只在解析当前章节时走宿主的无提示分支。原文直接入排版任务，宿主同步清除 isShowAdd。
            hooks.intercept(policy, "chapter.addPolicy") { chain ->
                if (suppressedPrompt.get() == PopupRule.CHAPTER_ADD) ChapterPopupHost.NO_CHAPTER_ADD else chain.proceed()
            }
            hooks.suppressDuring(parse, "chapter.parse", PopupRule.CHAPTER_ADD)
        }
    }

    fun installLastChapter(hooks: PopupHooks) {
        val host = hooks.host
        hooks.target("小说末章翻页") {
            val paging = ChapterPopupHost.NovelPaging(host)
            hooks.intercept(paging.nextPage, "chapter.novelPage") { chain ->
                val reader = chain.thisObject ?: return@intercept chain.proceed()
                if (!hooks.enabled(PopupRule.KEEP_LAST_CHAPTER)) return@intercept chain.proceed()
                val handled = runCatching { paging.stayAtEnd(reader) }.getOrDefault(false)
                if (handled) false else chain.proceed()
            }
        }
        hooks.target("小说末章滚动") {
            val scroll = ChapterPopupHost.NovelScroll(host)
            // 371 只有末章最后一项的跳转分支读取 isGO，此时 onScroll 已置 isLoading。
            // 让该次检查直接结束，释放加载标志，避免等待一次不会发生的 Activity 恢复。
            hooks.intercept(scroll.alreadyLeaving, "chapter.novelScroll") { chain ->
                val leaving = chain.proceed()
                if (leaving == false && hooks.enabled(PopupRule.KEEP_LAST_CHAPTER)) {
                    runCatching { scroll.loading.setBoolean(chain.getArg(0), false) }.isSuccess
                } else {
                    leaving
                }
            }
            hooks.module.deoptimize(scroll.onScroll)
        }
        hooks.target("漫画末章横翻") {
            hooks.comicIdle(ChapterPopupHost.horizontalComic(host), "chapter.comicPage", stateIndex = 0, flag = true)
        }
        hooks.target("漫画末章竖滚") {
            hooks.comicIdle(ChapterPopupHost.verticalComic(host), "chapter.comicScroll", stateIndex = 1, flag = false)
        }
    }

    fun installPlayer(hooks: PopupHooks) {
        val host = hooks.host
        hooks.target("听书悬浮窗邀请") {
            // 宿主在缺少悬浮窗权限时才询问。走原有的继续分支，保留权限检查、跟读、退出和授权结果。
            hooks.intercept(ChapterPopupHost.askedAboutOverlay(host), "chapter.overlayPrompt") { chain ->
                if (suppressedPrompt.get() == PopupRule.LISTENING_GUIDE) true else chain.proceed()
            }
        }
        hooks.target("普通听书退出") {
            hooks.suppressDuring(ChapterPopupHost.exitPlayer(host), "chapter.playerExit", PopupRule.LISTENING_GUIDE)
        }
        hooks.target("真人听书退出") {
            hooks.suppressDuring(ChapterPopupHost.exitPersonPlayer(host), "chapter.personExit", PopupRule.LISTENING_GUIDE)
        }
        hooks.target("普通听书回正文") {
            hooks.suppressDuring(ChapterPopupHost.returnToBook(host), "chapter.toBook", PopupRule.LISTENING_GUIDE)
        }
    }

    private fun PopupHooks.suppressDuring(method: Method, id: String, rule: PopupRule) {
        intercept(method, id) { chain ->
            if (!enabled(rule)) return@intercept chain.proceed()
            val previous = suppressedPrompt.get()
            suppressedPrompt.set(rule)
            try {
                chain.proceed()
            } finally {
                if (previous == null) suppressedPrompt.remove() else suppressedPrompt.set(previous)
            }
        }
        // 两个展示判断都是短 getter，避免调用方使用已内联的偏好读取。
        module.deoptimize(method)
    }

    // nextPage 在方法内直接启动催更页。仅接管当前目录末章的最后一页，其他情况由宿主继续翻页或加载。
    private fun ChapterPopupHost.NovelPaging.stayAtEnd(reader: Any): Boolean {
        val catalog = chapters.get(reader) as? List<*> ?: return false
        val chapter = chapterIndex.getInt(reader)
        if (catalog.isEmpty() || chapter != catalog.lastIndex) return false
        val layout = pages.get(reader) as? List<*> ?: return false
        val page = pageIndex.getInt(reader)
        // getCurPage 在页列表非空时校正越界页码，空列表则保留原值。
        val current = if (layout.isEmpty()) page else page.coerceIn(0, layout.lastIndex)
        if (current < layout.lastIndex) return false
        val header = title.get(reader) as? View ?: return false
        val bottom = footer.get(reader) as? View ?: return false
        if (pageView.get(reader) == null) return false

        cachedChapter.setInt(reader, chapter)
        cachedPage.setInt(reader, page)
        // 开始收起菜单或结束朗读后，即使宿主刷新失败也不能再执行一次 nextPage。
        runCatching {
            if (header.visibility == View.VISIBLE) {
                header.visibility = View.GONE
                cancelTop.invoke(reader)
            }
            if (bottom.visibility == View.VISIBLE) bottom.visibility = View.GONE
            currentPage.invoke(reader)
            val playback = listenStat.invoke(null)
            if (isPlaying.invoke(playback) == true) {
                stopListening.invoke(playback)
                listenNext.setBoolean(reader, false)
                resetView.invoke(reader)
            }
            isEnd.setBoolean(pageView.get(reader), true)
        }.onFailure { failure ->
            ModuleFileLogger.throttled(
                "chapter.novelPage", 60_000L, Log.WARN, "CWMHook.Popups", "末章翻页复位失败", failure,
            )
        }
        return true
    }

    private fun PopupHooks.comicIdle(
        comic: ChapterPopupHost.ComicIdle,
        id: String,
        stateIndex: Int,
        flag: Boolean,
    ) {
        intercept(comic.callback, id) { chain ->
            // 空闲回调结束时横翻会置已翻动，竖滚会按滚动能力重算触底。只消除本次跳转条件。
            if (chain.getArg(stateIndex) == 0 && enabled(PopupRule.KEEP_LAST_CHAPTER)) {
                runCatching { comic.setFlag(chain.thisObject, flag) }
            }
            chain.proceed()
        }
    }
}

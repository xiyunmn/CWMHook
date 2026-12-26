package com.xiyunmn.cwmhook.host.popup

import android.content.Context
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import com.xiyunmn.cwmhook.host.CiweiMaoViewClasses
import com.xiyunmn.cwmhook.host.HostCallbacks
import com.xiyunmn.cwmhook.host.HostDexIndex
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal object ChapterPopupHost {
    private const val READER = CiweiMaoClasses.READER_ACTIVITY
    private const val READER_PACKAGE = "${CiweiMaoPackages.NOVEL}.activity.bookshelf.reader"
    private const val SCROLL = "$READER_PACKAGE.page2.views.PageScrollView"
    private const val COMIC = "$READER_PACKAGE.comic.ComicReadActivity"
    private const val LISTEN_STAT = "$READER_PACKAGE.listen.set.ListenStat"
    private const val PLAYER = "$READER_PACKAGE.listen.ListenActivity1"
    private const val PERSON_PLAYER = "$READER_PACKAGE.listen.ListenPersonActivity"
    const val NO_CHAPTER_ADD = "0"

    fun parseChapter(host: PopupHost): Method = host.method(
        READER, "parserSpecificChapter", String::class.java, String::class.java, Integer.TYPE, java.lang.Boolean.TYPE,
    ).apply { check(returnType == Void.TYPE) }

    fun addShelfPolicy(host: PopupHost): Method =
        host.method("${CiweiMaoPackages.NOVEL}.common.ThirdConfig", "getAdd_shelf_swich")
            .apply { check(returnType == String::class.java) }

    class NovelPaging(host: PopupHost) {
        val nextPage = host.method(READER, "nextPage").apply { check(returnType == java.lang.Boolean.TYPE) }
        val chapters = host.field(READER, "chapterList")
        val chapterIndex = host.field(READER, "curIndex")
        val pages = host.field(READER, "pageList")
        val pageIndex = host.field(READER, "pageIndex")
        val cachedChapter = host.field(READER, "cacheCurIndex")
        val cachedPage = host.field(READER, "cachePageIndex")
        val title = host.field(READER, "titleBar")
        val footer = host.field(READER, "footerBar")
        val cancelTop = host.method(READER, "cancelTop")
        val currentPage = host.method(READER, "getCurPage")
        val pageView = host.field(READER, "pageView")
        val isEnd = host.field(pageView.type.name, "isEnd").apply { check(type == java.lang.Boolean.TYPE) }
        val listenStat = host.method(LISTEN_STAT, "getInstance")
        val isPlaying = host.method(LISTEN_STAT, "isPlay").apply { check(returnType == java.lang.Boolean.TYPE) }
        val stopListening = host.method(LISTEN_STAT, "exit")
        val listenNext = host.field(READER, "isListenNext").apply { check(type == java.lang.Boolean.TYPE) }
        val resetView = host.method(READER, "resetView")
    }

    class NovelScroll(host: PopupHost) {
        val onScroll = host.callback(SCROLL, "init", "onScroll").method
        private val getter = HostCallbacks.unique(HostDexIndex.special("scroll.leaving"), "末章离开标记")
        val alreadyLeaving = host.method(SCROLL, getter, host.type(SCROLL)).apply {
            check(Modifier.isStatic(modifiers) && returnType == java.lang.Boolean.TYPE)
            check(host.field(SCROLL, "isGO").type == java.lang.Boolean.TYPE)
        }
        val loading = host.field(SCROLL, "isLoading").apply { check(type == java.lang.Boolean.TYPE) }
    }

    fun horizontalComic(host: PopupHost) = ComicIdle(
        host, host.callback(COMIC, "initView", "onPageScrollStateChanged", Integer.TYPE), "pagerIsScrolled",
    )

    fun verticalComic(host: PopupHost) = ComicIdle(
        host,
        host.callback(COMIC, "initView", "onScrollStateChanged", host.type(CiweiMaoViewClasses.RECYCLER_VIEW), Integer.TYPE),
        "isend",
    )

    class ComicIdle(host: PopupHost, target: HostCallbacks.Binding, flagName: String) {
        val callback = target.method
        private val activity = target.owner
        private val flag = host.field(COMIC, flagName).apply { check(type == java.lang.Boolean.TYPE) }

        fun setFlag(listener: Any?, value: Boolean) = flag.setBoolean(activity.get(listener), value)
    }

    fun askedAboutOverlay(host: PopupHost): Method =
        host.method(CiweiMaoClasses.SETTINGS_MY, "IsaskXuanfu", Context::class.java)
            .apply { check(returnType == java.lang.Boolean.TYPE) }

    fun exitPlayer(host: PopupHost): Method = host.method(PLAYER, "showFloatWindow")
    fun exitPersonPlayer(host: PopupHost): Method = host.method(PERSON_PLAYER, "showFloatWindow")
    fun returnToBook(host: PopupHost): Method = host.method(PLAYER, "tobook")
}

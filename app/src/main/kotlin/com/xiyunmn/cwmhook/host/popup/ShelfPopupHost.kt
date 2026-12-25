package com.xiyunmn.cwmhook.host.popup

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import java.lang.reflect.Method

internal object ShelfPopupHost {
    private const val NOVEL = CiweiMaoPackages.NOVEL
    private const val SHELF = CiweiMaoClasses.BOOK_SHELF_FRAGMENT
    private const val RESULT_CALLBACK = "$SHELF\$35"
    private const val GUIDE_KEY = "shownewshelf"
    private const val TITLE = "$NOVEL.activity.frame.recomwndData.TitleData"

    class Poster(host: PopupHost) {
        val show = host.method(SHELF, "showAct", host.type("$NOVEL.task.data.bookshelf.NewUserData"))
            .apply { check(returnType == Void.TYPE) }
        private val layer = host.field(SHELF, "avtivityRL")

        fun layer(fragment: Any?): View? = layer.get(fragment) as? View
    }

    fun activityIcon(host: PopupHost) = Entry(host, "activityImg2")
    fun activityDot(host: PopupHost) = Entry(host, "redPointImg")
    fun newbie(host: PopupHost) = Entry(host, "newLay")

    class Entry(host: PopupHost, fieldName: String) {
        val success = host.method(RESULT_CALLBACK, "successCallback", host.type("$NOVEL.task.newtask.Result"))
            .apply { check(returnType == Void.TYPE) }
        private val shelf = host.field(RESULT_CALLBACK, "this\$0").apply { check(type.name == SHELF) }
        private val view = host.field(SHELF, fieldName).apply { check(View::class.java.isAssignableFrom(type)) }

        fun view(callback: Any?): View? = view.get(shelf.get(callback)) as? View
    }

    fun newUserSelection(host: PopupHost): Method =
        host.method(SHELF, "showmsg").apply { check(returnType == Void.TYPE) }

    class Guide(host: PopupHost) {
        val create = host.method(
            SHELF, "onCreateView", LayoutInflater::class.java, ViewGroup::class.java, Bundle::class.java,
        ).apply { check(returnType == View::class.java) }
        private val root = host.field(SHELF, "v").apply { check(type == View::class.java) }
        private val layer = host.field(SHELF, "guideRl").apply { check(ViewGroup::class.java.isAssignableFrom(type)) }

        fun layer(fragment: Any?): View? = layer.get(fragment) as? View

        // 371 只在新建根视图时提交首次标记。保留原键缺失和显式 false 的区别。
        fun pendingRestore(fragment: Any?, inflater: LayoutInflater): SharedPreferences.Editor? {
            if (root.get(fragment) != null) return null
            val app = checkNotNull(inflater.context.applicationContext)
            val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
            if (prefs.getBoolean(GUIDE_KEY, false)) return null
            return if (prefs.contains(GUIDE_KEY)) {
                prefs.edit().putBoolean(GUIDE_KEY, false)
            } else {
                prefs.edit().remove(GUIDE_KEY)
            }
        }
    }

    class StoreNotice(host: PopupHost) {
        val load = host.method(
            "$NOVEL.widgets.bookcity.CarouselTextLayout",
            "loadTextfromCarouselData",
            host.type("[L$NOVEL.task.data.common.TrumpetInfo;"),
            Boolean::class.javaPrimitiveType!!,
        ).apply { check(returnType == Void.TYPE) }
        private val rowId = host.field("$NOVEL.R\$id", "labaLay").getInt(null)
        private val mainFrame = host.type(CiweiMaoClasses.MAIN_FRAME_ACTIVITY)

        // recommend_carouse_item 也用于分类详情。书城内的两处调用都从主界面加载该布局。
        fun row(widget: View): View? {
            val row = widget.parent?.parent as? LinearLayout ?: return null
            if (row.id != rowId) return null
            var context = row.context
            while (context is ContextWrapper && context !is Activity) context = context.baseContext
            return row.takeIf { mainFrame.isInstance(context) }
        }
    }

    class StoreTitles(host: PopupHost) {
        val bind = host.method(CiweiMaoClasses.RECOMMEND_FRAGMENT, "inititle", List::class.java)
            .apply { check(returnType == Void.TYPE) }
        private val route = host.field(TITLE, "inner_app")
        private val selected = host.field(TITLE, "is_select")

        fun isActivity(title: Any?): Boolean = route.get(title) == "activity_now"

        // inititle 直接取 fragmentList[0]。只有这五种非活动路由会创建对应页面。
        fun isEnabledPage(title: Any?): Boolean = selected.get(title) == "on" && when (route.get(title)) {
            "bookcity/get_index_list", "bookcity/get_category_recommend", "bookcity/get_book_lists",
            "bookcity/get_discount_list", "bookcity/get_comic_recommend" -> true
            else -> false
        }
    }
}

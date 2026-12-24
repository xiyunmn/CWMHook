package com.xiyunmn.cwmhook.host.statusbar

import android.app.Activity
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal object StatusBarHost {
    const val FRAGMENT = "androidx.fragment.app.Fragment"
    const val TAB_HOST = "androidx.fragment.app.FragmentTabHost"
    const val TAB_HOST_ID = "tabhost"
    const val SKIN_LOAD_LISTENER = "${CiweiMaoClasses.SKIN_CHANGE_HELPER}\$MyLoadSkinListener"
    private const val SCROLL_VIEW = "com.kuangxiangciweimao.novel.view.ObserveScrollView"
    private const val SCROLL_LISTENER = "$SCROLL_VIEW\$OnScrollListener"

    // MainFrameActivity.initFragment() order, indexed by DGFrameActivity's numeric tab tags.
    val mainFragments = listOf(
        CiweiMaoClasses.RECOMMEND_FRAGMENT,
        CiweiMaoClasses.RANK_FRAGMENT,
        CiweiMaoClasses.BOOK_SHELF_FRAGMENT,
        CiweiMaoClasses.FIND_FRAGMENT,
        CiweiMaoClasses.MINE_FRAGMENT,
    )

    class DetailScroll(val method: Method, val owner: Field)

    /** BookDetailActivity.init() assigns scrollView and installs its own listener before onResume. */
    class DetailScrollBinding(private val page: Class<*>) {
        private val scroll = page.getDeclaredField("scrollView").apply { isAccessible = true }
        private val listener = scroll.type.getDeclaredField("listener").apply { isAccessible = true }

        init {
            check(scroll.type.name == SCROLL_VIEW && listener.type.name == SCROLL_LISTENER)
        }

        fun resolve(activity: Activity): DetailScroll {
            val instance = checkNotNull(listener.get(scroll.get(activity)))
            val type = instance.javaClass
            val owner = type.declaredFields.single { it.type == page && !Modifier.isStatic(it.modifiers) }
            owner.isAccessible = true
            check(owner.get(instance) === activity)
            val method = type.getDeclaredMethod("onScroll", Int::class.javaPrimitiveType!!)
            check(method.returnType == Void.TYPE && !Modifier.isStatic(method.modifiers))
            method.isAccessible = true
            return DetailScroll(method, owner)
        }
    }
}

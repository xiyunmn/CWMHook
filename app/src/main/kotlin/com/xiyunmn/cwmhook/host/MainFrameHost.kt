package com.xiyunmn.cwmhook.host

import android.app.Activity
import android.view.View
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.WeakHashMap

/** The startup tab writes pos before initWidgets; bottom-bar ordering runs after it. */
internal object MainFrameHost {
    // 发现页使用宿主加载器中的 RecyclerView，模块不能直接按自身的 AndroidX 类型转换。
    class Recycler(loader: ClassLoader) {
        private val type = loader.loadClass(CiweiMaoViewClasses.RECYCLER_VIEW)
        private val scroll = type.getMethod("scrollToPosition", Integer.TYPE)
        fun matches(view: View) = type.isInstance(view)
        fun toTop(view: View) { scroll.invoke(view, 0) }
    }

    private val roles = listOf(
        CiweiMaoClasses.RECOMMEND_FRAGMENT, CiweiMaoClasses.RANK_FRAGMENT,
        CiweiMaoClasses.BOOK_SHELF_FRAGMENT, CiweiMaoClasses.FIND_FRAGMENT, CiweiMaoClasses.MINE_FRAGMENT,
    )

    class Tabs(val classes: List<Class<*>>, val order: List<Int>) {
        fun slot(role: Int) = order.indexOf(role)
    }

    // DGFrameActivity 在 initWidgets 之前保存 initFragment 的返回值。
    // 只缓存成功的映射。页面构建初期可能尚未赋值，热重载后则可直接重新读取。
    private val known = WeakHashMap<Activity, Tabs>()

    fun tabs(activity: Activity): Tabs? {
        if (activity.javaClass.name != CiweiMaoClasses.MAIN_FRAME_ACTIVITY) return null
        known[activity]?.let { return it }
        return runCatching {
            val host = HostSymbols(activity.classLoader)
            val field = host.field(CiweiMaoClasses.DG_FRAME_ACTIVITY, "fragments")
            val raw = field.get(activity) as? Array<*> ?: return null
            if (raw.size != roles.size) return null
            val fragment = host.type("androidx.fragment.app.Fragment")
            val classes = raw.map { it as Class<*> }
            val order = classes.map { type ->
                if (!fragment.isAssignableFrom(type) || !type.name.startsWith("${CiweiMaoPackages.NOVEL}.activity.")) {
                    return null
                }
                roles.indexOfFirst { it.substringAfterLast('.') == type.simpleName }.takeIf { it >= 0 } ?: return null
            }
            if (order.distinct().size != roles.size) return null
            Tabs(classes, order).also { known[activity] = it }
        }.getOrNull()
    }

    fun widgets(loader: ClassLoader): Method? {
        val page = XposedCompat.findClassOrNull(CiweiMaoClasses.DG_FRAME_ACTIVITY, loader) ?: return null
        val name = CiweiMaoMembers.DG_FRAME_INIT_WIDGETS
        return runCatching {
            val method = page.getDeclaredMethod(name)
            check(Activity::class.java.isAssignableFrom(page))
            check(method.returnType == Void.TYPE && !Modifier.isStatic(method.modifiers))
            method.apply { isAccessible = true }
        }.onSuccess { HookDiagnostics.resolved(name) }
            .onFailure { HookDiagnostics.unavailable(name, it.javaClass.simpleName) }
            .getOrNull()
    }

    fun startPosition(page: Class<*>): Field? {
        val name = CiweiMaoMembers.DG_FRAME_START_POS
        return runCatching {
            val field = page.getDeclaredField(name)
            check(field.type == Int::class.javaPrimitiveType && !Modifier.isStatic(field.modifiers))
            field.apply { isAccessible = true }
        }.onSuccess { HookDiagnostics.resolved(name) }
            .onFailure { HookDiagnostics.unavailable(name, it.javaClass.simpleName) }
            .getOrNull()
    }
}

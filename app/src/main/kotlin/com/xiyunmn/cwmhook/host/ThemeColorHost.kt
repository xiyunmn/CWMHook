package com.xiyunmn.cwmhook.host

import android.app.Activity
import android.content.Context
import android.view.View
import android.widget.AdapterView
import java.lang.reflect.Modifier
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL

internal class ThemeColorHost(loader: ClassLoader) : HostSymbols(loader) {
    val setFollowNight = method(CiweiMaoClasses.SETTINGS_MY, "setFollowNight", java.lang.Boolean.TYPE, Context::class.java)
    val isNight = method(CiweiMaoClasses.SETTINGS_MY, "isNight", Context::class.java)
    val exitNotice = method("$NOVEL.widgets.dialog.MyDialogAll", "showChange", Activity::class.java)

    class Listener(
        val page: Class<*>,
        private val event: String,
        private val parameters: Array<Class<*>>,
        private val lookup: (Any) -> Any?,
    ) {
        val resume = page.getDeclaredMethod("onResume")

        fun resolve(instance: Any): HostCallbacks.Binding {
            val listener = checkNotNull(lookup(instance))
            val method = listener.javaClass.getDeclaredMethod(event, *parameters)
            check(!Modifier.isStatic(method.modifiers) && method.returnType == Void.TYPE)
            val owner = HostCallbacks.outer(listener.javaClass, page)
            check(owner.get(listener) === instance)
            return HostCallbacks.Binding(method, owner)
        }

        fun matches(binding: HostCallbacks.Binding, target: Any?) =
            binding.receiver(target)?.let { lookup(it) === target } == true
    }

    fun themeClick(): Listener {
        val page = "$NOVEL.activity.my.person.DecporateActivity"
        val list = field(page, "lv")
        return Listener(type(page), "onItemClick",
            arrayOf(AdapterView::class.java, View::class.java, Integer.TYPE, java.lang.Long.TYPE),
        ) { (list.get(it) as? AdapterView<*>)?.onItemClickListener }
    }

    private fun mode(page: String, name: String, click: String): Listener {
        val field = field(page, name)
        return Listener(type(page), click, arrayOf(View::class.java), field::get)
    }

    fun shelfMode() = mode(CiweiMaoClasses.BOOK_SHELF_FRAGMENT, "itemListener_night", "onClick")
    fun readerMode() = mode(CiweiMaoClasses.READER_ACTIVITY, "changeNightListener", "onMultiClick")

    fun colors(): List<java.lang.reflect.Method> {
        val names = HostDexIndex.special("reader.color")
        val reader = type(CiweiMaoClasses.READER_ACTIVITY)
        val candidates = HostCallbacks.candidates(reader, "setTypeFace", "onClick", View::class.java)
        return candidates.filter {
            it.returnType == Void.TYPE && it.declaringClass.name in names &&
                View.OnClickListener::class.java.isAssignableFrom(it.declaringClass)
        }.also { check(it.isNotEmpty()) }
    }

    companion object {
        val colorViews = setOf(
            "btn_color_white", "btn_color_protect_eye", "btn_color_night", "btn_color_green", "btn_color_pink",
        )
    }

    fun isColorButton(view: Any?): Boolean {
        if (view !is View || view.id == View.NO_ID) return false
        return runCatching {
            view.resources.getResourcePackageName(view.id) == NOVEL &&
                view.resources.getResourceEntryName(view.id) in colorViews
        }.getOrDefault(false)
    }
}

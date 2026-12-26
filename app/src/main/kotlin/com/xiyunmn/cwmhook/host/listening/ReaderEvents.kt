package com.xiyunmn.cwmhook.host.listening

import android.app.Activity
import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.SeekBar
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoViewClasses
import com.xiyunmn.cwmhook.host.HostCallbacks
import java.lang.reflect.Modifier

internal class ReaderEvents(private val loader: ClassLoader) {
    private val reader = loader.loadClass(CiweiMaoClasses.READER_ACTIVITY)
    private val listener by lazy { reader.readerField("readTitleListener") }
    val resume = reader.getDeclaredMethod("onResume")
    val pause = reader.getDeclaredMethod("onPause")
    val destroy = reader.getDeclaredMethod("onDestroy")

    fun entry(activity: Activity): HostCallbacks.Binding {
        val instance = checkNotNull(listener.get(activity))
        val method = instance.javaClass.getDeclaredMethod("onMultiClick", View::class.java)
        check(method.returnType == Void.TYPE && !Modifier.isStatic(method.modifiers))
        val owner = HostCallbacks.outer(instance.javaClass, reader)
        check(owner.get(instance) === activity)
        return HostCallbacks.Binding(method.apply { isAccessible = true }, owner)
    }

    fun owner(binding: HostCallbacks.Binding, target: Any): Activity? =
        (binding.receiver(target) as? Activity)?.takeIf { listener.get(it) === target }

    val portrait by lazy { HostCallbacks.resolve(reader, "onCreate", "run", accepts = Runnable::class.java::isAssignableFrom) }
    val order by lazy {
        reader.getDeclaredMethod(
            "autoBuyAndRead", Context::class.java, String::class.java, String::class.java, String::class.java,
        ).apply { check(returnType == Void.TYPE && !Modifier.isStatic(modifiers)) }
    }
    val chapter by lazy { reader.getDeclaredMethod("getNewChapter", String::class.java, Integer.TYPE) }
    val button by lazy { reader.getDeclaredMethod("onClick", View::class.java) }
    val key by lazy {
        reader.getDeclaredMethod("setKeydown", Integer.TYPE, KeyEvent::class.java).apply {
            check(returnType == java.lang.Boolean.TYPE)
        }
    }
    val seek by lazy { HostCallbacks.resolve(reader, "setReadProgress", "onStopTrackingTouch", SeekBar::class.java) }

    class Touch(page: Class<*>) {
        val method = page.getDeclaredMethod("onTouchEvent", MotionEvent::class.java)
        private val owner = page.readerField("act")
        fun reader(view: Any) = owner.get(view) as? Activity
    }

    class Scroll(page: Class<*>, recycler: Class<*>) {
        val observer = HostCallbacks.resolve(page, "init", "onScrollStateChanged", recycler, Integer.TYPE)
        private val owner = page.readerField("act")
        fun reader(callback: Any) = observer.receiver(callback)?.let { owner.get(it) as? Activity }
    }

    val touch by lazy { Touch(reader.readerField("pageView").type) }
    val scroll by lazy {
        Scroll(reader.readerField("pageScrollView").type, loader.loadClass(CiweiMaoViewClasses.RECYCLER_VIEW))
    }

    fun portraitReturn(task: Runnable): Activity? {
        val activity = portrait.receiver(task) as? Activity ?: return null
        return activity.takeIf { it.javaClass == reader && it.intent?.getStringExtra("from") == "切换横竖屏" }
    }
}

package com.xiyunmn.cwmhook.host.listening

import android.app.Activity
import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.SeekBar
import com.xiyunmn.cwmhook.host.CiweiMaoClasses

/** 371 的 findView 将 readTitleListener 传给 ReaderTitleBar.configDown。 */
internal class ReaderEvents(loader: ClassLoader) {
    private val reader = loader.loadClass(CiweiMaoClasses.READER_ACTIVITY)
    private val listener = reader.readerField("readTitleListener")
    private val click = loader.loadClass("${reader.name}\$84")
    private val owner = click.readerField("this\$0")
    val entry = click.getDeclaredMethod("onMultiClick", View::class.java).apply { isAccessible = true }
    val resume = reader.getDeclaredMethod("onResume")
    val pause = reader.getDeclaredMethod("onPause")
    val destroy = reader.getDeclaredMethod("onDestroy")
    private val initialize = loader.loadClass("${reader.name}\$3")
    private val initOwner = initialize.readerField("this\$0")
    val initializePage = initialize.getDeclaredMethod("run")
    val order = reader.getDeclaredMethod(
        "autoBuyAndRead", Context::class.java, String::class.java, String::class.java, String::class.java,
    )
    val chapter = reader.getDeclaredMethod("getNewChapter", String::class.java, Integer.TYPE)
    val button = reader.getDeclaredMethod("onClick", View::class.java)
    val key = reader.getDeclaredMethod("setKeydown", Integer.TYPE, KeyEvent::class.java)
    private val seek = loader.loadClass("${reader.name}\$88")
    val seekStop = seek.getDeclaredMethod("onStopTrackingTouch", SeekBar::class.java)
    private val seekReader = seek.readerField("this\$0")
    private val page = reader.readerField("pageView").type
    val touch = page.getDeclaredMethod("onTouchEvent", MotionEvent::class.java)
    private val pageReader = page.readerField("act")
    private val scroll = reader.readerField("pageScrollView").type
    private val observer = loader.loadClass("${scroll.name}\$2")
    private val observerView = observer.readerField("this\$0")
    private val scrollReader = scroll.readerField("act")
    val scrollState = observer.getDeclaredMethod(
        "onScrollStateChanged", loader.loadClass("androidx.recyclerview.widget.RecyclerView"), Integer.TYPE,
    )

    fun entryOwner(target: Any): Activity? {
        val activity = owner.get(target) as? Activity ?: return null
        return activity.takeIf { listener.get(it) === target }
    }

    fun portraitReturn(task: Runnable): Activity? {
        val activity = initOwner.get(task) as? Activity ?: return null
        return activity.takeIf { it.javaClass == reader && it.intent?.getStringExtra("from") == "切换横竖屏" }
    }

    fun seekOwner(target: Any) = seekReader.get(target) as? Activity
    fun pageOwner(view: Any) = pageReader.get(view) as? Activity
    fun scrollOwner(target: Any) = scrollReader.get(observerView.get(target)) as? Activity
}

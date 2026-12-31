package com.xiyunmn.cwmhook.feature.readtime

import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Looper
import android.os.PowerManager
import android.view.View
import android.view.ViewTreeObserver
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.host.readtime.ReadingWindowComic
import com.xiyunmn.cwmhook.host.readtime.ReadingWindowHost
import com.xiyunmn.cwmhook.host.readtime.ReadingWindowNovel
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method
import java.util.IdentityHashMap

/** 只交付可见性变化，区间及宿主提交由 ReadTimeFeature 统一处理。 */
internal object ReadingWindows {
    private const val TAG = "CWMHook.ReadingWindows"
    private val readers = mutableMapOf<ReadKind, ReadingWindowHost>()
    private val windows = IdentityHashMap<Activity, Window>()
    private var diagnostics: HookDiagnostics.Scope? = null
    private var imagesReady = false

    fun install(module: XposedModule, loader: ClassLoader) {
        diagnostics = HookDiagnostics.scope()
        install(module, ReadKind.NOVEL, "小说正文计时") { ReadingWindowNovel(loader) }
        install(module, ReadKind.COMIC, "漫画计时") { ReadingWindowComic(loader) }
    }

    private fun install(module: XposedModule, kind: ReadKind, label: String, resolve: () -> ReadingWindowHost) {
        if (kind in readers) return
        runCatching {
            val host = resolve()
            fun after(method: Method, action: (Activity) -> Unit) {
                check(XposedCompat.hookAfter(module, method, TAG) {
                    if (Looper.myLooper() === Looper.getMainLooper()) action(it.thisObject as Activity)
                })
            }
            after(host.pause, ::release)
            after(host.destroy, ::release)
            for (method in host.changes) after(method) { windows[it]?.schedule() }
            if (host is ReadingWindowNovel) {
                for (method in host.rebuild) after(method) { windows[it]?.awaitPage() }
                after(host.showPage) { windows[it]?.pageReady() }
            }
            // 横屏阅读器会调用父类方法，只在父类接收一次生命周期。
            after(host.resume, ::refresh)
            readers[kind] = host
            HookDiagnostics.resolved(label)
        }.onFailure { HookDiagnostics.unavailable(label, HookDiagnostics.failure(it)) }
    }

    // Glide 的回调也会收到书架等页面的封面，只在首次进入启用计时的漫画页时绑定。
    private fun installImages(host: ReadingWindowComic) {
        val module = checkNotNull(XposedCompat.module)
        check(XposedCompat.hookAfter(module, host.pageChanged, TAG) { chain ->
            val decor = (chain.getArg(0) as View).rootView
            windows.values.firstOrNull { it.decor === decor }?.schedule()
        })
        check(XposedCompat.hookAfter(module, host.imageReady, TAG) { chain ->
            if (Looper.myLooper() !== Looper.getMainLooper() || windows.isEmpty() || !ReadTimeFeature.enabled) return@hookAfter
            for (window in windows.values) {
                val comic = window.body as? ReadingWindowComic.Comic ?: continue
                val image = host.delivered(chain.thisObject) ?: return@hookAfter
                if (comic.owns(image)) {
                    window.schedule()
                    return@hookAfter
                }
            }
        })
        imagesReady = true
    }

    fun refresh(activity: Activity?) {
        if (!ReadTimeFeature.enabled) return close()
        if (activity == null || activity.isDestroyed || activity.isFinishing) return
        val (kind, host) = readers.entries.firstOrNull { it.value.type.isInstance(activity) } ?: return
        val previous = windows[activity]
        if (previous != null && previous.decor === activity.window.decorView) {
            previous.refresh()
            return
        }
        release(activity)
        runCatching {
            if (host is ReadingWindowComic && !imagesReady) diagnostics?.run { installImages(host) }
            val window = Window(kind, host.bind(activity))
            windows[activity] = window
            window.attach()
        }.onFailure { failure(activity, kind, it) }
    }

    private fun release(activity: Activity) {
        windows.remove(activity)?.close()
    }

    private fun failure(activity: Activity, kind: ReadKind, error: Throwable) {
        release(activity)
        diagnostics?.run { HookDiagnostics.unavailable(target(kind), HookDiagnostics.failure(error)) }
    }

    private fun target(kind: ReadKind) = if (kind == ReadKind.NOVEL) "小说正文窗口" else "漫画窗口"

    fun close() {
        windows.keys.toList().forEach(::release)
    }

    private class Window(val kind: ReadKind, val body: ReadingWindowHost.Body) :
        BroadcastReceiver(), View.OnAttachStateChangeListener, ViewTreeObserver.OnGlobalLayoutListener,
        ViewTreeObserver.OnScrollChangedListener, ViewTreeObserver.OnWindowFocusChangeListener {

        private val owner = body.owner
        val decor: View = owner.window.decorView
        private var observer: ViewTreeObserver? = null
        private var drawer: AutoCloseable? = null
        private var popup: View? = null
        private var book: ReadingBook? = null
        private var unlocked = false
        private var waiting = false
        private var posted = false
        private val checkPage = Runnable {
            posted = false
            update()
        }

        fun attach() {
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            if (Build.VERSION.SDK_INT >= 33) owner.registerReceiver(this, filter, Context.RECEIVER_NOT_EXPORTED)
            else owner.registerReceiver(this, filter)
            decor.addOnAttachStateChangeListener(this)
            if (decor.isAttachedToWindow) onViewAttachedToWindow(decor)
        }

        override fun onViewAttachedToWindow(v: View) {
            if (v !== decor || windows[owner] !== this) return
            runCatching {
                observer = decor.viewTreeObserver.also {
                    it.addOnWindowFocusChangeListener(this)
                    it.addOnGlobalLayoutListener(this)
                    it.addOnScrollChangedListener(this)
                }
                drawer = body.observe { update() }
                diagnostics?.run { HookDiagnostics.resolved(target(kind)) }
                refresh()
            }.onFailure { failure(owner, kind, it) }
        }

        override fun onViewDetachedFromWindow(v: View) {
            if (windows[owner] !== this) return
            if (v === decor) release(owner) else schedule()
        }

        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                unlocked = false
                publish(null)
            } else refresh()
        }

        // 全屏搜索 Dialog 会抢占焦点，原文高亮和搜索浮条仍在阅读器自己的窗口内。
        override fun onWindowFocusChanged(hasFocus: Boolean) {
            if (hasFocus) refresh() else publish(null)
        }

        fun refresh() {
            unlocked = owner.getSystemService(PowerManager::class.java)?.isInteractive == true &&
                owner.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false
            update(recheckAccount = true)
        }

        fun awaitPage() {
            waiting = true
            publish(null)
        }

        fun pageReady() {
            waiting = false
            schedule()
        }

        // getCurchapter 返回时，取消翻页的调用者还在恢复页面列表。
        fun schedule() {
            if (!posted && decor.isAttachedToWindow && windows[owner] === this) posted = decor.post(checkPage)
        }

        override fun onGlobalLayout() = update()

        override fun onScrollChanged() {
            if (body.scrolled()) update()
        }

        private fun update(recheckAccount: Boolean = false) {
            if (windows[owner] !== this) return
            if (!ReadTimeFeature.enabled || owner.isDestroyed || owner.isFinishing) return release(owner)
            if (!unlocked || waiting || !decor.hasWindowFocus() || !decor.isShown ||
                decor.windowVisibility != View.VISIBLE
            ) return publish(null)
            runCatching {
                // 漫画弹幕列表不获取焦点，点击外部关闭时依靠内容视图脱离通知。
                val panel = body.popup()
                if (panel !== popup) {
                    popup?.removeOnAttachStateChangeListener(this)
                    popup = panel
                    panel?.addOnAttachStateChangeListener(this)
                }
                if (panel != null) return publish(null)
                val id = body.visibleId() ?: return publish(null)
                if (!recheckAccount && book?.id == id) return
                val account = ReadTimeFeature.account() ?: return publish(null)
                publish(ReadingBook(account, id, body.title()))
            }.onFailure { failure(owner, kind, it) }
        }

        private fun publish(next: ReadingBook?) {
            if (next == book) return
            book = next
            ReadTimeFeature.visible(owner, kind, next)
        }

        fun close() {
            decor.removeCallbacks(checkPage)
            decor.removeOnAttachStateChangeListener(this)
            popup?.removeOnAttachStateChangeListener(this)
            observer?.takeIf { it.isAlive }?.let {
                it.removeOnWindowFocusChangeListener(this)
                it.removeOnGlobalLayoutListener(this)
                it.removeOnScrollChangedListener(this)
            }
            runCatching { drawer?.close() }
            runCatching { owner.unregisterReceiver(this) }
            publish(null)
        }
    }
}

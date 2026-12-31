package com.xiyunmn.cwmhook.feature.listening.reader

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.FeatureHooks
import com.xiyunmn.cwmhook.host.HostCallbacks
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.host.listening.ReaderCatalogHost
import com.xiyunmn.cwmhook.host.listening.ReaderEvents
import com.xiyunmn.cwmhook.host.listening.ReaderPageHost
import com.xiyunmn.cwmhook.host.listening.ReaderPageHost.PageState
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal object ListeningReader {
    private const val TAG = "CWMHook.Listening.Reader"
    private var enabled: () -> Boolean = { false }
    private var sessionFollowing: () -> Boolean = { false }
    private var entry: ((Activity, () -> Unit) -> Unit)? = null
    private var browse: ((Activity) -> Unit)? = null
    @Volatile private var books: ReaderBooks? = null
    private var pages: ReaderPageHost? = null
    private var following: ReaderFollow? = null
    private var foreground = WeakReference<Activity>(null)
    private val owners = WeakHashMap<Activity, String>()
    private val pendingPortrait = WeakHashMap<Runnable, Long>()
    private var bindTitle: ((Activity) -> Unit)? = null
    private var invoking: Any? = null
    private var gesture: Pair<String?, Int>? = null
    private var launchReady = false
    private const val RETURN_TO_TEXT = "com.xiyunmn.cwmhook.listening.returnToText"

    fun install(
        module: XposedModule,
        loader: ClassLoader,
        enabled: () -> Boolean,
        onEntry: (Activity, () -> Unit) -> Unit,
        onBrowse: (Activity) -> Unit,
        hasSession: () -> Boolean,
        isFollowing: () -> Boolean,
    ) {
        this.enabled = enabled
        sessionFollowing = isFollowing
        entry = onEntry
        browse = onBrowse
        val host = runCatching {
            val data = books ?: ReaderBooks(loader, ReaderCatalogHost(loader)).also { books = it }
            pages ?: ReaderPageHost(loader, data.host).also {
                pages = it
                following = ReaderFollow(it, data)
            }
        }.getOrElse {
            HookDiagnostics.unavailable("朗读·正文", it.javaClass.simpleName)
            return
        }
        HookDiagnostics.resolved("朗读·正文")
        val events = runCatching { ReaderEvents(loader) }.getOrElse {
            HookDiagnostics.unavailable("朗读·阅读器入口", it.javaClass.simpleName)
            return
        }
        HookDiagnostics.resolved("朗读·阅读器入口")
        val hooks = FeatureHooks(module, TAG)
        val scope = HookDiagnostics.scope()
        if (bindTitle == null) {
            HookDiagnostics.source("听书按钮", "等待阅读页")
            bindTitle = { activity ->
                scope?.run {
                    hooks.target("听书按钮") {
                        val binding = events.entry(activity)
                        check(hooks.intercept(binding.method, "entry") { chain ->
                            val listener = chain.thisObject
                            val view = chain.getArg(0) as? View
                            if (listener == null || view == null || listener === invoking || !enabled() ||
                                !offerEntry(events, binding, listener, view)
                            ) chain.proceed() else null
                        })
                        HookDiagnostics.source("听书按钮", "运行时绑定 · ${binding.type.name.substringAfterLast('.')}")
                    }
                }
            }
        }
        hooks.target("朗读·横竖屏切换") {
            hooks.intercept(events.portrait.method, "portrait") { chain ->
                val task = chain.thisObject as? Runnable ?: return@intercept chain.proceed()
                val activity = if (enabled()) events.portraitReturn(task) else null
                if (activity != null && waitForPortrait(activity, task)) null else chain.proceed()
            }
        }
        XposedCompat.hookAfter(module, events.resume, "$TAG.resume") { chain ->
            (chain.thisObject as? Activity)?.let(::attach)
        }
        XposedCompat.hookAfter(module, events.pause, "$TAG.pause") { chain ->
            if (foreground.get() === chain.thisObject) detach()
        }
        XposedCompat.hookAfter(module, events.destroy, "$TAG.destroy") { chain ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            owners.remove(activity)
            if (foreground.get() === activity) detach()
        }
        // 371 的自动订阅和用户点购买共用入口。只拦住模块发起的首次定位期间的自动订单。
        var guarded = false
        hooks.target("朗读·订阅保护") {
            guarded = hooks.intercept(events.order, "openGuard") { chain ->
                val activity = chain.thisObject as? Activity
                if (activity == null || !host.automaticOrder(activity, chain.getArg(3))) {
                    return@intercept chain.proceed()
                }
                runCatching { Toast.makeText(activity, "本章需要订阅，已停止定位", Toast.LENGTH_SHORT).show() }
                runCatching { activity.finish() }
                null
            }
        }
        val laidOut = XposedCompat.hookAfter(module, host.showPage, "$TAG.layout") { chain ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            host.completeLaunch(activity)
            if (foreground.get() === activity && enabled()) {
                pages?.forget()
                following?.refresh(activity)
            }
        }
        launchReady = guarded && laidOut
        observeBrowsing(module, events, host, hasSession)
    }

    // 371 的竖屏 PageView 在构造时固定翻页位图大小。横转竖时 Display 可能比窗口晚数帧更新。
    @Suppress("DEPRECATION")
    private fun waitForPortrait(activity: Activity, task: Runnable): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return true
        if (activity.isInMultiWindowMode || activity.isInPictureInPictureMode) return false
        val root = activity.window.decorView
        val metrics = DisplayMetrics()
        activity.windowManager.defaultDisplay.getRealMetrics(metrics)
        val ready = root.width > 0 && root.width <= root.height && metrics.widthPixels <= metrics.heightPixels
        val now = SystemClock.uptimeMillis()
        val start = pendingPortrait[task] ?: now
        if (ready || now - start >= 1500L) {
            pendingPortrait.remove(task)
            return false
        }
        pendingPortrait[task] = start
        root.postOnAnimation(task)
        return true
    }

    private fun offerEntry(events: ReaderEvents, binding: HostCallbacks.Binding, listener: Any, view: View): Boolean {
        val activity = events.owner(binding, listener) ?: return false
        if (activity.isFinishing || activity.isDestroyed) return false
        val show = entry ?: return false
        attach(activity)
        var used = false
        // 弹窗可能稍后才给出选择，不能保留 libxposed 的 Chain 或再次经过宿主防连点计时。
        return runCatching {
            show(activity) {
                if (!used && !XposedCompat.isRetiring() && foreground.get() === activity &&
                    !activity.isFinishing && !activity.isDestroyed && events.owner(binding, listener) === activity
                ) {
                    used = true
                    invoking = listener
                    try {
                        runCatching { binding.method.invoke(listener, view) }.onFailure {
                            Toast.makeText(activity, "无法打开原生听书，请稍后重试", Toast.LENGTH_SHORT).show()
                        }
                    } finally {
                        invoking = null
                    }
                }
            }
            true
        }.getOrDefault(used)
    }

    private fun observeBrowsing(module: XposedModule, events: ReaderEvents, host: ReaderPageHost, hasSession: () -> Boolean) {
        // 换章加载会暂时清除高亮，但这段时间内的手动浏览也要解除会话跟读。
        fun watching() = enabled() && (sessionFollowing() || following?.hasTarget == true)
        fun position(activity: Activity) = host.chapterId(activity) to host.pageIndex(activity)
        // 宿主拖动预览会先改页码，取消时再恢复。只比较按下和松开时的位置。
        val hooks = FeatureHooks(module, TAG)
        hooks.target("朗读·触摸翻页") {
            val touch = events.touch
            XposedCompat.interceptProtective(module, touch.method, "$TAG.touch") { chain ->
                if (!watching()) return@interceptProtective chain.proceed()
                val action = (chain.getArg(0) as MotionEvent).actionMasked
                if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_UP &&
                    action != MotionEvent.ACTION_CANCEL
                ) return@interceptProtective chain.proceed()
                val activity = chain.thisObject?.let(touch::reader)
                if (activity == null || foreground.get() !== activity) return@interceptProtective chain.proceed()
                if (action == MotionEvent.ACTION_DOWN) gesture = position(activity)
                val result = chain.proceed()
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    val before = gesture
                    gesture = null
                    if (before != null && before != position(activity)) onBrowse(activity)
                }
                result
            }
        }
        fun observe(target: java.lang.reflect.Method, key: Boolean = false, seek: HostCallbacks.Binding? = null) {
            XposedCompat.interceptProtective(module, target, "$TAG.navigate") { chain ->
                // 371 开启音量键翻页时会连同媒体键的 DOWN 一起消费。交给系统分派到当前媒体会话。
                if (key && hasSession() && enabled() && chain.thisObject === foreground.get()) {
                    when (chain.getArg(0)) {
                        KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                        KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP,
                        KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> return@interceptProtective false
                    }
                }
                if (!watching()) return@interceptProtective chain.proceed()
                val activity = if (seek != null) {
                    seek.receiver(chain.thisObject) as? Activity
                } else {
                    chain.thisObject as? Activity
                }
                if (activity == null || foreground.get() !== activity) return@interceptProtective chain.proceed()
                val before = position(activity)
                val result = chain.proceed()
                if (before != position(activity)) onBrowse(activity)
                result
            }
        }
        hooks.target("朗读·阅读点击") { observe(events.button) }
        hooks.target("朗读·切章") { observe(events.chapter) }
        hooks.target("朗读·按键") { observe(events.key, key = true) }
        hooks.target("朗读·拖动进度") { observe(events.seek.method, seek = events.seek) }
        hooks.target("朗读·滚动翻页") {
            val scroll = events.scroll
            XposedCompat.hookAfter(module, scroll.observer.method, "$TAG.scroll") { chain ->
                // RecyclerView.SCROLL_STATE_DRAGGING 只在手动拖动时进入。
                if (!watching() || chain.getArg(1) != 1) return@hookAfter
                val activity = chain.thisObject?.let(scroll::reader) ?: return@hookAfter
                if (foreground.get() === activity) onBrowse(activity)
            }
        }
    }

    fun onBrowse(activity: Activity) {
        if (foreground.get() !== activity) return
        gesture = null
        following?.browse()
        browse?.invoke(activity)
    }

    fun attach(activity: Activity) {
        if (pages?.reader?.isInstance(activity) != true || activity.isFinishing || activity.isDestroyed) return
        if (foreground.get() !== activity) {
            detach()
            foreground = WeakReference(activity)
            bindTitle?.invoke(activity)
        }
        owners.getOrPut(activity) { accountId() }
    }

    private fun detach() {
        foreground.clear()
        gesture = null
        following?.hide()
        pages?.forget()
    }

    fun anchor(activity: Activity): ReaderAnchor? = runCatching {
        val host = pages ?: return null
        if (!host.reader.isInstance(activity) || activity.isDestroyed || activity.isFinishing) return null
        val account = accountId()
        if (account.isBlank() || owners[activity] != account) return null
        val position = host.position(activity, account) ?: return null
        ReaderAnchor(
            account, position.bookId, position.title, position.cover,
            position.chapter.id, position.chapter.title, position.offset,
        )
    }.getOrNull()

    fun accountId(): String = runCatching { books?.host?.accountId() }.getOrNull().orEmpty()

    fun closeMenu(activity: Activity) {
        if (foreground.get() === activity) runCatching { pages?.closeMenu?.invoke(activity) }
    }

    fun catalog(anchor: ReaderAnchor): ReaderCatalog? = books?.catalog(anchor)

    fun load(
        context: Context,
        anchor: ReaderAnchor,
        chapterId: String,
        callback: (Result<ReaderText>) -> Unit,
    ): () -> Unit {
        val data = books
        if (data == null) {
            callback(Result.failure(IllegalStateException("阅读器尚未就绪")))
            return {}
        }
        val host = pages
        val activity = foreground.get()?.takeIf {
            owners[it] == anchor.readerId && host?.bookId(it) == anchor.bookId
        }
        val info = activity?.let { host?.bookInfo(it) }
        val locked = runCatching {
            activity != null && host != null && host.chapterId(activity) == chapterId &&
                host.layout(activity, chapterId) === PageState.Locked
        }.getOrDefault(false)
        if (locked) {
            callback(Result.failure(IllegalStateException("章节未订阅或没有阅读权限")))
            return {}
        }
        val displayed = runCatching {
            if (activity == null || host == null) return@runCatching null
            if (!host.scrolling(activity) && host.chapterId(activity) != chapterId) return@runCatching null
            val position = host.position(activity, anchor.readerId) ?: return@runCatching null
            if (position.chapter.id != chapterId) return@runCatching null
            ReaderBooks.Displayed(position.layout.text, host.currentContent(activity))
        }.getOrNull()
        return data.load(context, anchor, chapterId, info, displayed, callback)
    }

    fun openReader(activity: Activity, anchor: ReaderAnchor, chapterId: String): Boolean {
        if (!launchReady || !enabled() || activity.isFinishing || activity.isDestroyed ||
            XposedCompat.isRetiring() || Looper.myLooper() != Looper.getMainLooper()
        ) return false
        val host = pages ?: return false
        val book = books?.loaded(anchor, chapterId)?.book ?: return false
        return runCatching {
            if (anchor.readerId != accountId()) return false
            if (host.reader.isInstance(activity) && host.bookId(activity) == anchor.bookId &&
                host.layout(activity, chapterId) === PageState.Locked
            ) return false
            activity.startActivity(host.readerIntent(activity, book, anchor.bookId, chapterId) ?: return false)
            true
        }.getOrDefault(false)
    }

    // 直接由系统打开宿主阅读器。与播放页复用已加载的书籍、章节和自动订阅保护。
    fun notificationIntent(context: Context, anchor: ReaderAnchor, chapterId: String, token: String): PendingIntent? {
        if (!launchReady || !enabled() || anchor.readerId != accountId()) return null
        val book = books?.loaded(anchor, chapterId)?.book ?: return null
        return runCatching {
            val intent = pages?.readerIntent(context, book, anchor.bookId, chapterId) ?: return null
            intent.putExtra(RETURN_TO_TEXT, token)
            PendingIntent.getActivity(context, 0x43574d54, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }.getOrNull()
    }

    fun consumeReturn(activity: Activity, token: String): Boolean {
        val intent = activity.intent ?: return false
        if (intent.getStringExtra(RETURN_TO_TEXT) != token) return false
        intent.removeExtra(RETURN_TO_TEXT)
        return true
    }

    fun follow(
        activity: Activity,
        anchor: ReaderAnchor,
        chapterId: String,
        start: Int,
        end: Int,
        force: Boolean,
    ): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper() || !enabled() || foreground.get() !== activity ||
            gesture != null || owners[activity] != anchor.readerId || accountId() != anchor.readerId
        ) return false
        return following?.follow(activity, anchor, chapterId, start, end, force) == true
    }

    fun highlightedBounds() = following?.highlighted

    fun clearFollow() {
        if (!sessionFollowing()) gesture = null
        following?.clear()
    }

    fun release() {
        launchReady = false
        bindTitle = null
        enabled = { false }
        sessionFollowing = { false }
        entry = null
        browse = null
        detach()
        owners.clear()
        pendingPortrait.clear()
        following = null
        pages = null
        books?.release()
        books = null
    }
}

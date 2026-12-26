package com.xiyunmn.cwmhook.feature.statusbar

import android.app.Activity
import android.graphics.Rect
import android.view.View
import android.view.ViewTreeObserver
import android.widget.RadioGroup
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.feature.bookdetail.BookDetailEnhanceFeature
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoIds

/** A session owns one Activity window, its baseline, draw callbacks and derived presentation. */
internal class StatusBarSession(
    val activity: Activity,
    private val enabled: () -> Boolean,
    private val resolveScene: (Activity) -> StatusBarSceneResolver.Scene = StatusBarSceneResolver::resolve,
    private val resolveSkin: (Activity) -> String = StatusBarSceneResolver::skin,
) : AutoCloseable {
    val window = activity.window
    val decor = window.decorView
    val reader = StatusBarSceneResolver.reader(activity)
    private val detail = activity.javaClass.name == CiweiMaoClasses.BOOK_DETAIL_ACTIVITY
    val overlays = StatusBarOverlayStack()
    private val renderer = StatusBarWindowController(window)
    private val hero = StatusBarBookDetailHeroController()
    private val frames = StatusBarFrameScheduler(decor)
    private val memory = LinkedHashMap<String, Int>()
    private var scene: StatusBarSceneResolver.Scene? = null
    private var skin = ""
    private var generation = 0L
    private var fingerprint = ""
    private var presentedBase = false
    private var tabGroup: RadioGroup? = null
    private var selectedTab = View.NO_ID
    private var layoutChanged = true
    private var readerTitle: View? = null
    private var readerTitleBackground: View? = null
    private val readerBackground = if (reader) StatusBarReaderBackground(activity, decor) else null
    val hasReaderBackdrop: Boolean get() = renderer.readerBackdrop != null
    private var readerDrawer: StatusBarReaderDrawer? = null
    private var detailScrollOverride: Int? = null
    private var detailTitleView: View? = null
    private var detailScrollView: View? = null
    private var detailOverscroll: StatusBarOwnedValue<Int>? = null
    private var lastDetailScrollY: Int? = null
    private var detailImageVisible = false
    private var detailImageLightIcons = false
    private var applying = false
    var resumed = false
    var active = false
        private set
    var closed = false
        private set
    private var observing = true
    private val observer = decor.viewTreeObserver
    private val layout = ViewTreeObserver.OnGlobalLayoutListener { layoutChanged = true }
    private val draw = ViewTreeObserver.OnPreDrawListener {
        runCatching { if (active && !closed && enabled()) {
            if (reader) {
                renderer.refreshReaderIcons()
                if (readerDrawer != null) return@runCatching
                val title = readerTitle ?: return@runCatching
                val current = fingerprint(title)
                if (current != fingerprint) {
                    fingerprint = current
                    showReader(title)
                }
                return@runCatching
            }
            if (tabGroup?.checkedRadioButtonId?.let { it != selectedTab } == true) {
                refresh(calibrate = false)
                return@runCatching
            }
            if (layoutChanged) {
                layoutChanged = false
                val current = resolveScene(activity)
                if (current.key != scene?.key || StatusBarSceneResolver.fingerprint(current) != fingerprint) {
                    refresh(calibrate = false)
                    return@runCatching
                }
            }
            val page = scene ?: return@runCatching
            if ((page.target != null || detail) && StatusBarSceneResolver.fingerprint(page) != fingerprint) {
                refresh(calibrate = false)
            }
        } }.onFailure { ModuleFileLogger.w("CWMHook.StatusBar", "Page observation failed", it) }
        true
    }

    init { observer.addOnPreDrawListener(draw); observer.addOnGlobalLayoutListener(layout) }

    fun setActive(value: Boolean) {
        if (active == value) return
        active = value
        invalidatePending()
    }

    fun refresh(calibrate: Boolean = true) {
        if (closed || !enabled() || !active || reader || applying || StatusBarSamplingGuard.active) return
        invalidatePending()
        detailScrollOverride = null
        if (activity.javaClass.name == CiweiMaoClasses.MAIN_FRAME_ACTIVITY) {
            tabGroup = StatusBarSceneResolver.find(decor, CiweiMaoIds.MAIN_TAB_GROUP) as? RadioGroup
            selectedTab = tabGroup?.checkedRadioButtonId ?: View.NO_ID
        }
        if (detail) {
            detailTitleView = StatusBarSceneResolver.find(decor, "titleLayout")
            val scroll = StatusBarSceneResolver.find(decor, CiweiMaoIds.BOOK_DETAIL_SCROLL)
            if (scroll !== detailScrollView) {
                detailOverscroll?.close()
                detailScrollView = scroll
                detailOverscroll = scroll?.let { view ->
                    StatusBarOwnedValue({ view.overScrollMode }, { view.overScrollMode = it }).apply {
                        set(View.OVER_SCROLL_NEVER)
                    }
                }
            }
        }
        applyBase()
        if (!calibrate) return
        val ticket = generation
        val key = scene?.key
        val currentSkin = skin
        frames.schedule(
            valid = { !closed && enabled() && active && generation == ticket &&
                resolveScene(activity).key == key && resolveSkin(activity) == currentSkin },
            action = { applyBase() },
        )
    }

    private fun applyBase() {
        if (closed || !enabled() || applying || StatusBarSamplingGuard.active) return
        applying = true
        try { applyBaseUnchecked() } finally {
            applying = false
            recordObservation()
        }
    }

    private fun applyBaseUnchecked() {
        scene = resolveScene(activity)
        skin = resolveSkin(activity)
        if (scene?.ready != true) return
        if (detail) {
            val source = scene?.backingViews?.firstOrNull()
            val scroll = detailScrollOverride ?: detailScrollView?.scrollY ?: 0
            lastDetailScrollY = scroll
            val image = source?.let { hero.capture(activity, it, decor, scroll) }
            detailImageVisible = image != null
            detailImageLightIcons = image?.lightIcons == true
            if (image != null) {
                renderer.render(image)
                presentedBase = true
                return
            }
        }
        val current = scene ?: return
        val key = "$skin|${current.key}"
        val sampled = StatusBarSceneResolver.sample(current)
        if (sampled != null) {
            memory.remove(key)
            memory[key] = sampled
            while (memory.size > 64) memory.remove(memory.keys.first())
        }
        // A new tab/skin can become selected before its view is attached or skinned. Keep the
        // already displayed surface until that scene has a result; never flash or cache a
        // transient fallback between two valid presentations.
        val color = sampled ?: memory[key] ?: if (presentedBase) return else StatusBarSceneResolver.fallback(activity, skin)
        renderer.render(StatusBarSurface.Solid(color))
        if (sampled != null || memory.containsKey(key)) presentedBase = true
        ModuleFileLogger.throttled("status-scene:${System.identityHashCode(window)}", 500L,
            android.util.Log.DEBUG, "CWMHook.StatusBar",
            "Page scene=${current.key} skin=$skin generation=$generation sampled=${sampled != null} color=#%08X".format(color))
    }

    private fun recordObservation() {
        fingerprint = scene?.let(StatusBarSceneResolver::fingerprint).orEmpty()
        layoutChanged = false
    }

    fun captureHero(view: View) {
        if (!detail || closed || !enabled() || !active || applying || StatusBarSamplingGuard.active) return
        invalidatePending()
        val scroll = detailScrollView?.scrollY ?: 0
        lastDetailScrollY = scroll
        val image = hero.capture(activity, view, decor, scroll)
        if (image == null) {
            // 缓存封面可能早于第一次测量。保留旧指纹，让布局完成后的首帧重新取图。
            layoutChanged = true
            return
        }
        detailImageVisible = true
        detailImageLightIcons = image.lightIcons
        presentedBase = true
        renderer.render(image)
        recordObservation()
    }

    fun invalidateDetailHeader() {
        if (!detail || closed || !enabled()) return
        hero.invalidateHeader()
    }

    fun detailScrolled(scrollY: Int) {
        if (closed || !enabled() || !active || applying || StatusBarSamplingGuard.active || lastDetailScrollY == scrollY) return
        invalidatePending()
        detailScrollOverride = scrollY
        lastDetailScrollY = scrollY
        // Scroll callbacks also run during host/glass drawing. Move the existing header strip,
        // or read the already-resolved toolbar color; never sample or traverse the page here.
        val image = hero.frame(activity, decor, scrollY)
        if (image != null) {
            if (!detailImageVisible || detailImageLightIcons != image.lightIcons) {
                renderer.render(image)
            }
            detailImageVisible = true
            detailImageLightIcons = image.lightIcons
        } else {
            if (BookDetailEnhanceFeature.topBarBackdropFor(activity) != null) return
            val color = detailTitleView?.let(StatusBarSceneResolver::solidColor)
            if (color != null && android.graphics.Color.alpha(color) == 255) {
                renderer.render(StatusBarSurface.Solid(color))
                detailImageVisible = false
                detailImageLightIcons = false
            }
        }
    }

    fun setReaderBackground(backdrop: StatusBarReaderBackdrop?) {
        if (closed || !reader || renderer.readerBackdrop === backdrop) return
        renderer.setReaderBackground(backdrop)
        readerDrawer?.let { renderer.render(StatusBarSurface.LiveReaderDrawer(it)) }
    }

    fun showReader(title: View) {
        if (closed || !enabled()) return
        readerTitle = title
        if (readerDrawer != null) { renderer.readerDrawerChanged(); return }
        if (title.visibility != View.VISIBLE) { hideReader(); return }
        val colorView = StatusBarSceneResolver.find(title, "title") ?: title
        readerTitleBackground = colorView
        val color = StatusBarSceneResolver.solidColor(colorView)
        if (color != null && (!hasReaderBackdrop || android.graphics.Color.alpha(color) > 0)) {
            renderer.render(StatusBarSurface.Solid(color, reader = true, readerTitle = title))
        } else if (hasReaderBackdrop) {
            renderer.hideReader()
        } else return
        fingerprint = fingerprint(title)
    }

    fun hideReader() {
        if (closed || !enabled()) return
        readerTitle = null
        readerTitleBackground = null
        frames.close()
        if (readerDrawer != null) { renderer.readerDrawerChanged(); return }
        renderer.hideReader(renderer.readerBackdrop?.color ?: readerBackground?.color())
    }

    fun readerDrawerChanged(view: View, progress: Float, opening: Boolean = false, settled: Boolean = false) {
        if (!reader || closed || !enabled() || StatusBarSamplingGuard.active) return
        if (progress <= 0f && !opening && settled) {
            if (readerDrawer?.view !== view) return
            readerDrawer = null
            val title = readerTitle
            if (title?.visibility == View.VISIBLE) showReader(title) else hideReader()
            return
        }
        if (readerDrawer?.view !== view) {
            if (progress <= 0f && !opening) return
            if (StatusBarSceneResolver.resourceName(view) != CiweiMaoIds.READER_CATALOG) return
            val source = StatusBarReaderDrawer(view, decor, { renderer.readerBackdrop?.color ?: readerBackground?.color() })
            readerDrawer = source
            renderer.render(StatusBarSurface.LiveReaderDrawer(source))
        } else {
            renderer.readerDrawerChanged()
        }
    }

    val darkStatusIcons get() = renderer.darkStatusIcons

    fun composeOverlays() {
        if (!closed && enabled()) renderer.setMask(overlays.composite(), overlays.composite(forIcons = true))
    }

    fun pageBounds(): Rect {
        val root = activity.findViewById<View>(android.R.id.content) ?: decor
        val position = IntArray(2)
        root.getLocationOnScreen(position)
        return Rect(position[0], position[1], position[0] + root.width, position[1] + root.height)
    }

    fun statusBounds(): Rect {
        val position = IntArray(2)
        decor.getLocationOnScreen(position)
        val height = renderer.readerBackdrop?.gap?.takeIf { it > 0 } ?: StatusBarWindowController.statusBarHeight(decor)
        return Rect(position[0], position[1], position[0] + decor.width, position[1] + height)
    }

    fun invalidatePending() { generation++; frames.close() }
    fun clearCache() { memory.clear(); refresh() }

    /** Freeze a leaving window until Android has finished displaying its exit surface. */
    fun stopObserving() {
        active = false
        invalidatePending()
        if (observing) {
            val current = if (observer.isAlive) observer else decor.viewTreeObserver
            current.removeOnPreDrawListener(draw)
            current.removeOnGlobalLayoutListener(layout)
        }
        observing = false
    }

    override fun close() {
        if (closed) return
        closed = true
        stopObserving()
        overlays.clear()
        renderer.close()
        hero.close()
        memory.clear()
        scene = null
        readerTitle = null
        readerTitleBackground = null
        readerDrawer = null
        tabGroup = null
        detailTitleView = null
        detailOverscroll?.close()
        detailOverscroll = null
        detailScrollView = null
    }

    private fun fingerprint(view: View): String {
        val title = readerTitleBackground ?: view
        return "${view.width}:${view.height}:${view.top}:${view.visibility}:${view.alpha}:" +
            "${System.identityHashCode(title.background)}:${StatusBarSceneResolver.solidColor(title)}"
    }
}

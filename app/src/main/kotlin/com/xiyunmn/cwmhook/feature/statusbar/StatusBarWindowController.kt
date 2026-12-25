package com.xiyunmn.cwmhook.feature.statusbar

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.WindowInsetsController
import android.view.WindowManager

internal sealed interface StatusBarSurface {
    data class Solid(val color: Int, val reader: Boolean = false, val readerTitle: View? = null) : StatusBarSurface
    data class Image(val drawable: Drawable, val lightIcons: Boolean = false) : StatusBarSurface
    data class ReaderBody(val backdrop: StatusBarReaderBackdrop) : StatusBarSurface
    data class ReaderDrawer(
        val left: Int,
        val right: Int,
        val catalogColor: Int,
        val bodyColor: Int,
        val scrim: Int,
        val titleTop: Int? = null,
    ) : StatusBarSurface
    data class LiveReaderDrawer(val source: StatusBarReaderDrawer) : StatusBarSurface
}

/** The only writer of status-bar properties. Content geometry and navigation bars stay host-owned. */
@Suppress("DEPRECATION")
internal class StatusBarWindowController(private val window: Window) : AutoCloseable {
    private val decor = window.decorView
    private val owned = mutableListOf<AutoCloseable>()
    private fun <T> own(read: () -> T, write: (T) -> Unit) = StatusBarOwnedValue(read, write).also(owned::add)
    private val color = own({ window.statusBarColor }, { window.statusBarColor = it })
    private val drawFlag = flag(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
    private val translucentFlag = flag(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS)
    private val legacyIcons = own(
        { decor.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR },
        { decor.systemUiVisibility = (decor.systemUiVisibility and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()) or it },
    )
    private val contrast = if (Build.VERSION.SDK_INT >= 29) {
        own({ window.isStatusBarContrastEnforced }, { window.isStatusBarContrastEnforced = it })
    } else null
    private val modernIcons = if (Build.VERSION.SDK_INT >= 30) own(
        { window.insetsController?.systemBarsAppearance?.and(WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS) ?: 0 },
        { window.insetsController?.setSystemBarsAppearance(it, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS) },
    ) else null
    private var surface: StatusBarSurface? = null
    private var mask = Color.TRANSPARENT
    private var iconMask = Color.TRANSPARENT
    var darkStatusIcons: Boolean? = null
        private set
    private var overlay: SurfaceDrawable? = null
    private val decorLayout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        // Initial layout and rotation can happen after a reader surface was registered.
        // Resize the existing strip; installing it again would also rewrite Window state.
        updateOverlayBounds()
        if (surface is StatusBarSurface.LiveReaderDrawer) drawerDrawable.invalidateSelf()
    }
    private val drawerDrawable = ReaderDrawerDrawable()
    private val handler = Handler(Looper.getMainLooper())
    private var exitTask: Runnable? = null
    private var animationEndTask: Runnable? = null
    private var readerObserver: View? = null
    private val readerAnimations = java.util.IdentityHashMap<WindowInsetsAnimation, Long>()
    private var readerStatusBarsVisible = true
    private var readerOverlayOnly = false
    private var readerGeneration = 0L
    private val titlePosition = IntArray(2)
    var readerBackdrop: StatusBarReaderBackdrop? = null
        private set
    private var closed = false

    private fun flag(bit: Int) = own(
        { window.attributes.flags and bit },
        { if (it == 0) window.clearFlags(bit) else window.addFlags(bit) },
    )

    fun render(next: StatusBarSurface) {
        if (closed) return
        cancelReaderExit()
        surface = next
        readerOverlayOnly = next is StatusBarSurface.ReaderDrawer || next is StatusBarSurface.LiveReaderDrawer
        if (isReader(next) && readerBackdrop == null) installReaderObserver()
        present()
    }

    fun setReaderBackground(next: StatusBarReaderBackdrop?) {
        if (closed || readerBackdrop === next) return
        readerBackdrop = next
        cancelReaderExit()
        if (next == null) {
            // Release the custom window values before the normal reader session takes over.
            clearReaderSurface()
        }
    }

    /** Called inside DrawerLayout.computeScroll: do not request another Window traversal here. */
    fun readerDrawerChanged() {
        if (!closed && surface is StatusBarSurface.LiveReaderDrawer) drawerDrawable.invalidateSelf()
    }

    fun setMask(next: Int, appearance: Int = next) {
        if (closed || mask == next && iconMask == appearance) return
        mask = next
        iconMask = appearance
        val current = surface ?: return
        if (isReader(current)) {
            present()
        } else {
            // Window color changes are committed separately from the popup's rendered frame.
            // Keep its transparent status-bar window stable and update only the existing strip.
            overlay?.setMask(mask)
            updateIcons(current)
        }
    }

    private fun present() {
        val current = surface ?: return
        val reader = isReader(current)
        if (!reader) {
            drawFlag.set(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            translucentFlag.set(0)
        }
        if (!reader || readerBackdrop != null) {
            contrast?.set(false)
        }
        val solid = (current as? StatusBarSurface.Solid)?.color
        val combined = solid?.let { StatusBarComposition.over(mask, it) }
        color.set(if (!reader || readerOverlayOnly || readerBackdrop != null) Color.TRANSPARENT else combined ?: Color.TRANSPARENT)
        updateIcons(current)
        val layer = overlay ?: SurfaceDrawable().also {
            overlay = it
            decor.overlay.add(it)
            decor.addOnLayoutChangeListener(decorLayout)
        }
        val drawable = when (current) {
            is StatusBarSurface.Image -> current.drawable
            is StatusBarSurface.ReaderBody -> {
                drawerDrawable.release()
                current.backdrop
            }
            is StatusBarSurface.ReaderDrawer -> drawerDrawable.apply { update(current) }
            is StatusBarSurface.LiveReaderDrawer -> drawerDrawable.apply { bind(current.source, readerBackdrop, mask) }
            else -> { drawerDrawable.release(); null }
        }
        // A custom drawer masks its two reserved areas separately, inside their own clips.
        val drawerMasks = current is StatusBarSurface.LiveReaderDrawer && readerBackdrop != null
        layer.update(drawable, solid ?: Color.TRANSPARENT, if (drawerMasks) Color.TRANSPARENT else mask)
        updateOverlayBounds()
    }

    private fun updateIcons(current: StatusBarSurface) {
        val reader = isReader(current)
        val combined = (current as? StatusBarSurface.Solid)?.color?.let { StatusBarComposition.over(iconMask, it) }
        val drawer = when (current) {
            is StatusBarSurface.ReaderDrawer -> current
            is StatusBarSurface.LiveReaderDrawer -> current.source.frame()
            else -> null
        }
        val backdrop = readerBackdrop
        val base = when {
            drawer != null && backdrop != null &&
                minOf(drawer.right, decor.width) - maxOf(drawer.left, 0) < decor.width / 2 ->
                StatusBarComposition.over(drawer.scrim, backdrop.iconBackground)
            drawer != null -> drawer.catalogColor
            current is StatusBarSurface.ReaderBody -> current.backdrop.iconBackground
            else -> null
        }
        val iconColor = base?.let { StatusBarComposition.over(iconMask, it) } ?: combined
        val darkIcons = when {
            current is StatusBarSurface.Image -> current.lightIcons && Color.alpha(iconMask) < 120
            iconColor == null -> false
            // Pick the higher contrast of black and white for custom reader surfaces.
            backdrop != null -> Color.luminance(iconColor) > 0.179f
            else -> Color.luminance(iconColor) > 0.55f
        }
        darkStatusIcons = darkIcons
        // Change only the icon bit on legacy readers. Fullscreen and navigation stay host-owned.
        if (!reader || (backdrop != null && Build.VERSION.SDK_INT < 30)) {
            legacyIcons.set(if (darkIcons) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0)
        }
        modernIcons?.set(if (darkIcons) WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS else 0)
    }

    fun refreshReaderIcons() {
        if (readerBackdrop == null) return
        val current = surface ?: return
        // cancelTop rewrites legacy systemUiVisibility after the title visibility callback.
        if (current is StatusBarSurface.LiveReaderDrawer || Build.VERSION.SDK_INT < 30) updateIcons(current)
    }

    fun hideReader(backgroundColor: Int? = null) {
        if (closed || exitTask != null) return
        readerBackdrop?.let {
            render(StatusBarSurface.ReaderBody(it))
            return
        }
        val previousColor = when (val previous = surface) {
            is StatusBarSurface.Solid -> if (previous.reader) previous.color else return
            is StatusBarSurface.ReaderDrawer -> previous.bodyColor
            is StatusBarSurface.LiveReaderDrawer -> previous.source.frame()?.bodyColor ?: backgroundColor ?: return
            else -> return
        }
        // Never draw the reader's complete view tree inside a visibility/Insets callback.
        surface = StatusBarSurface.Solid(backgroundColor ?: previousColor, reader = true)
        present()
        val generation = ++readerGeneration
        if (Build.VERSION.SDK_INT >= 30) {
            readerAnimations.keys.toList().forEach { readerAnimations[it] = generation }
        }
        val task = Runnable { finishReaderExit(generation) }
        exitTask = task
        handler.postDelayed(task, if (Build.VERSION.SDK_INT >= 30) 500L else 350L)
        // A catalogue may close long after the fullscreen transition has already finished.
        // In that case use the actual hidden state instead of retaining its strip for 500 ms.
        if (Build.VERSION.SDK_INT >= 30) {
            readerStatusBarsVisible = decor.rootWindowInsets?.isVisible(WindowInsets.Type.statusBars()) ?: true
            if (!readerStatusBarsVisible) queueReaderExit(generation, requireHidden = true)
        }
    }

    private fun installReaderObserver() {
        if (Build.VERSION.SDK_INT < 30 || readerObserver != null) return
        val parent = decor as? ViewGroup ?: return
        val observer = View(decor.context).apply {
            tag = "cwmhook_status_bar_insets_observer"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isClickable = false
            isFocusable = false
        }
        observer.setWindowInsetsAnimationCallback(object : WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
            override fun onPrepare(animation: WindowInsetsAnimation) {
                if (animation.typeMask and WindowInsets.Type.statusBars() != 0) readerAnimations[animation] = readerGeneration
            }
            override fun onProgress(insets: WindowInsets, runningAnimations: MutableList<WindowInsetsAnimation>): WindowInsets {
                readerStatusBarsVisible = insets.isVisible(WindowInsets.Type.statusBars())
                return insets
            }
            override fun onEnd(animation: WindowInsetsAnimation) {
                val generation = readerAnimations.remove(animation) ?: return
                if (readerAnimations.isEmpty()) queueReaderExit(generation)
            }
        })
        observer.setOnApplyWindowInsetsListener { _, insets ->
            readerStatusBarsVisible = insets.isVisible(WindowInsets.Type.statusBars())
            if (!readerStatusBarsVisible && readerAnimations.isEmpty()) queueReaderExit(readerGeneration, requireHidden = true)
            insets
        }
        parent.addView(observer, ViewGroup.LayoutParams(0, 0))
        readerObserver = observer
    }

    private fun queueReaderExit(generation: Long, requireHidden: Boolean = false) {
        if (closed || generation != readerGeneration || exitTask == null || animationEndTask != null) return
        // ViewGroup is iterating its child array in dispatchWindowInsetsAnimationEnd. Removing
        // our observer here shifts a later child to null and crashes the framework traversal.
        val task = object : Runnable {
            override fun run() {
                if (animationEndTask !== this) return
                animationEndTask = null
                if (requireHidden && (readerStatusBarsVisible || readerAnimations.isNotEmpty())) return
                finishReaderExit(generation)
            }
        }
        animationEndTask = task
        handler.post(task)
    }

    private fun finishReaderExit(generation: Long) {
        if (generation != readerGeneration || exitTask == null || closed) return
        cancelReaderExit()
        clearReaderSurface()
    }

    private fun clearReaderSurface() {
        surface = null
        darkStatusIcons = null
        readerOverlayOnly = false
        removeOverlay()
        removeReaderObserver()
        owned.asReversed().forEach(AutoCloseable::close)
    }

    private fun cancelReaderExit() {
        readerGeneration++
        exitTask?.let(handler::removeCallbacks)
        exitTask = null
        animationEndTask?.let(handler::removeCallbacks)
        animationEndTask = null
    }

    private fun removeOverlay() {
        decor.removeOnLayoutChangeListener(decorLayout)
        overlay?.let { decor.overlay.remove(it); it.release() }
        overlay = null
        drawerDrawable.release()
    }

    private fun updateOverlayBounds() {
        val height = when (val current = surface) {
            is StatusBarSurface.ReaderBody -> current.backdrop.gap
            is StatusBarSurface.LiveReaderDrawer -> maxOf(readerBackdrop?.gap ?: 0, statusBarHeight(decor))
            is StatusBarSurface.Solid -> {
                val title = current.readerTitle
                if (title != null && title.isLaidOut && readerBackdrop != null) {
                    title.getLocationInWindow(titlePosition)
                    titlePosition[1].coerceIn(0, statusBarHeight(decor))
                } else statusBarHeight(decor)
            }
            else -> statusBarHeight(decor)
        }
        overlay?.setBounds(0, 0, decor.width, height)
    }

    private fun removeReaderObserver() {
        readerObserver?.let { observer ->
            if (Build.VERSION.SDK_INT >= 30) observer.setWindowInsetsAnimationCallback(null)
            observer.setOnApplyWindowInsetsListener(null)
            (observer.parent as? ViewGroup)?.removeView(observer)
        }
        readerObserver = null
        readerAnimations.clear()
    }

    override fun close() {
        if (closed) return
        closed = true
        cancelReaderExit()
        removeReaderObserver()
        removeOverlay()
        surface = null
        readerBackdrop = null
        owned.asReversed().forEach { runCatching { it.close() } }
    }

    /** 全屏透明弹窗自身也能取得系统栏控制权。透出底层已合成的状态栏，退出时按属性归属恢复。 */
    internal class TransparentOverlay(private val window: Window) : AutoCloseable {
        private val decor = window.decorView
        private val color = StatusBarOwnedValue({ window.statusBarColor }, { window.statusBarColor = it })
        private val contrast = if (Build.VERSION.SDK_INT >= 29) {
            StatusBarOwnedValue({ window.isStatusBarContrastEnforced }, { window.isStatusBarContrastEnforced = it })
        } else null
        private val legacy = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        private val icons = StatusBarOwnedValue(
            read = {
                if (Build.VERSION.SDK_INT >= 30) {
                    (window.insetsController?.systemBarsAppearance ?: 0) and WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS != 0
                } else decor.systemUiVisibility and legacy != 0
            },
            write = { dark ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val bit = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    window.insetsController?.setSystemBarsAppearance(if (dark) bit else 0, bit)
                } else {
                    decor.systemUiVisibility = (decor.systemUiVisibility and legacy.inv()) or (if (dark) legacy else 0)
                }
            },
        )

        fun sync(dark: Boolean?) {
            color.set(Color.TRANSPARENT)
            contrast?.set(false)
            if (dark != null) icons.set(dark)
        }

        override fun close() {
            icons.close()
            contrast?.close()
            color.close()
        }
    }

    internal class SurfaceDrawable : Drawable(), Drawable.Callback {
        private var source: Drawable? = null
        private var color = Color.TRANSPARENT
        private var mask = Color.TRANSPARENT
        fun update(source: Drawable?, color: Int, mask: Int) {
            if (this.source === source && this.color == color && this.mask == mask) return
            release()
            this.source = source
            source?.callback = this
            this.color = color
            this.mask = mask
            invalidateSelf()
        }
        fun setMask(next: Int) {
            if (mask == next) return
            mask = next
            invalidateSelf()
        }
        fun release() {
            if (source?.callback === this) source?.callback = null
            source = null
        }
        override fun draw(canvas: Canvas) {
            val saved = canvas.save()
            canvas.clipRect(bounds)
            source?.let { it.bounds = bounds; it.draw(canvas) } ?: canvas.drawColor(color)
            canvas.drawColor(mask)
            canvas.restoreToCount(saved)
        }
        override fun invalidateDrawable(who: Drawable) = invalidateSelf()
        override fun scheduleDrawable(who: Drawable, what: Runnable, at: Long) = scheduleSelf(what, at)
        override fun unscheduleDrawable(who: Drawable, what: Runnable) = unscheduleSelf(what)
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Android") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    internal class ReaderDrawerDrawable : Drawable() {
        private val paint = Paint()
        private var frame: StatusBarSurface.ReaderDrawer? = null
        private var source: StatusBarReaderDrawer? = null
        private var backdrop: StatusBarReaderBackdrop? = null
        private var overlayMask = Color.TRANSPARENT
        fun update(next: StatusBarSurface.ReaderDrawer) {
            if (source == null && frame == next) return
            source = null
            backdrop = null
            frame = next
            invalidateSelf()
        }
        fun bind(next: StatusBarReaderDrawer, background: StatusBarReaderBackdrop? = null, mask: Int = Color.TRANSPARENT) {
            if (source === next && backdrop === background && overlayMask == mask) return
            source = next
            backdrop = background
            overlayMask = mask
            frame = null
            invalidateSelf()
        }
        fun release() {
            source = null
            frame = null
            backdrop = null
        }
        override fun draw(canvas: Canvas) {
            val current = source?.frame() ?: frame ?: return
            val bottom = minOf(bounds.bottom, current.titleTop ?: bounds.bottom)
            val background = backdrop
            if (background != null) {
                // The drawer and the page can have different top insets. Never cover a
                // fullscreen title, or dim the part of the page already drawn by DrawerLayout.
                val save = canvas.save()
                canvas.clipRect(bounds.left, bounds.top, bounds.right, background.gap)
                canvas.clipOutRect(current.left, bounds.top, current.right, bounds.bottom)
                background.bounds = bounds
                background.draw(canvas)
                canvas.drawColor(current.scrim)
                canvas.drawColor(overlayMask)
                canvas.restoreToCount(save)
                if (bottom <= bounds.top) return
                paint.color = StatusBarComposition.over(overlayMask, current.catalogColor)
                canvas.drawRect(current.left.toFloat(), bounds.top.toFloat(), current.right.toFloat(), bottom.toFloat(), paint)
                return
            }
            if (bottom <= bounds.top) return
            val save = canvas.save()
            canvas.clipRect(bounds.left, bounds.top, bounds.right, bottom)
            canvas.drawColor(StatusBarComposition.over(current.scrim, current.bodyColor))
            paint.color = current.catalogColor
            canvas.drawRect(current.left.toFloat(), bounds.top.toFloat(), current.right.toFloat(), bounds.bottom.toFloat(), paint)
            canvas.restoreToCount(save)
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Suppress("DEPRECATION") @Deprecated("Deprecated in Android") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    companion object {
        private fun isReader(surface: StatusBarSurface): Boolean =
            surface is StatusBarSurface.Solid && surface.reader || surface is StatusBarSurface.ReaderBody ||
                surface is StatusBarSurface.ReaderDrawer ||
                surface is StatusBarSurface.LiveReaderDrawer

        fun statusBarHeight(view: View): Int {
            if (Build.VERSION.SDK_INT >= 30) {
                val top = view.rootWindowInsets?.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())?.top ?: 0
                if (top > 0) return top
            }
            val id = view.resources.getIdentifier("status_bar_height", "dimen", "android")
            return if (id != 0) view.resources.getDimensionPixelSize(id) else 0
        }
    }
}

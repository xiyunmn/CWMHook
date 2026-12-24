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
    data class Solid(val color: Int, val reader: Boolean = false) : StatusBarSurface
    data class Image(val drawable: Drawable, val lightIcons: Boolean = false) : StatusBarSurface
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
        if (isReader(next)) installReaderObserver()
        present()
    }

    /** Called inside DrawerLayout.computeScroll: do not request another Window traversal here. */
    fun readerDrawerChanged() {
        if (!closed && surface is StatusBarSurface.LiveReaderDrawer) drawerDrawable.invalidateSelf()
    }

    fun setMask(next: Int) {
        if (closed || mask == next) return
        mask = next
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
            contrast?.set(false)
        }
        val solid = (current as? StatusBarSurface.Solid)?.color
        val combined = solid?.let { StatusBarComposition.over(mask, it) }
        color.set(if (!reader || readerOverlayOnly) Color.TRANSPARENT else combined ?: Color.TRANSPARENT)
        updateIcons(current)
        val layer = overlay ?: SurfaceDrawable().also {
            overlay = it
            decor.overlay.add(it)
            decor.addOnLayoutChangeListener(decorLayout)
        }
        val drawable = when (current) {
            is StatusBarSurface.Image -> current.drawable
            is StatusBarSurface.ReaderDrawer -> drawerDrawable.apply { update(current) }
            is StatusBarSurface.LiveReaderDrawer -> drawerDrawable.apply { bind(current.source) }
            else -> { drawerDrawable.release(); null }
        }
        layer.update(drawable, solid ?: Color.TRANSPARENT, mask)
        updateOverlayBounds()
    }

    private fun updateIcons(current: StatusBarSurface) {
        val reader = isReader(current)
        val combined = (current as? StatusBarSurface.Solid)?.color?.let { StatusBarComposition.over(mask, it) }
        val catalogColor = when (current) {
            is StatusBarSurface.ReaderDrawer -> current.catalogColor
            is StatusBarSurface.LiveReaderDrawer -> current.source.frame()?.catalogColor
            else -> null
        }
        val iconColor = catalogColor?.let { StatusBarComposition.over(mask, it) } ?: combined
        val light = when (current) {
            is StatusBarSurface.Image -> current.lightIcons && Color.alpha(mask) < 120
            else -> iconColor != null && Color.luminance(iconColor) > 0.55
        }
        // ReaderActivity owns legacy systemUiVisibility and all fullscreen flags.
        if (!reader) legacyIcons.set(if (light) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0)
        modernIcons?.set(if (light) WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS else 0)
    }

    fun hideReader(backgroundColor: Int? = null) {
        if (closed || exitTask != null) return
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
        surface = null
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
        overlay?.setBounds(0, 0, decor.width, statusBarHeight(decor))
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
        owned.asReversed().forEach { runCatching { it.close() } }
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
        fun update(next: StatusBarSurface.ReaderDrawer) {
            if (source == null && frame == next) return
            source = null
            frame = next
            invalidateSelf()
        }
        fun bind(next: StatusBarReaderDrawer) {
            if (source === next) return
            source = next
            frame = null
            invalidateSelf()
        }
        fun release() {
            source = null
            frame = null
        }
        override fun draw(canvas: Canvas) {
            val current = source?.frame() ?: frame ?: return
            val bottom = minOf(bounds.bottom, current.titleTop ?: bounds.bottom)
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
            surface is StatusBarSurface.Solid && surface.reader || surface is StatusBarSurface.ReaderDrawer ||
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

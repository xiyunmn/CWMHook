package com.xiyunmn.cwmhook.feature.glassbar

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.TextView
import android.widget.RelativeLayout
import com.xiyunmn.cwmhook.config.glassbar.GlassBarDimensions
import com.xiyunmn.cwmhook.config.glassbar.GlassBarsConfig
import com.xiyunmn.cwmhook.core.glass.GlassBackdropView
import com.xiyunmn.cwmhook.core.glass.GlassEffectsSpec
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.core.hostui.HostSkinResolver
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.ModuleViewTaskRegistry
import kotlin.math.min

/** A reversible background sibling: no host control is replaced or reparented. Main thread only. */
internal class GlassBarSession(
    val binding: GlassBarBinding,
    private val failure: (Throwable) -> Unit,
) : AutoCloseable {
    private val bar = binding.bar
    private val parent = binding.parent
    private val ownership = GlassViewOwnership()
    private val background = ownership.background(bar)
    private val safeArea = GlassBarSafeArea(binding, ownership)
    private val bottomTranslation = ownership.own({ bar.translationY }, { bar.translationY = it })
    private val reserve = ownership.aboveRule(binding.source)
    private val decorations = binding.decorations.map(ownership::alpha)
    private val sizing = GlassBarSizing(binding)
    private var dimensions = GlassBarDimensions()
    private var previewLayout: ((GlassBarDimensions, Int) -> Unit)? = null
    private var feedback: GlassActionFeedback? = null
    private val primaryBackground = binding.primaryAction?.let(ownership::background)
    private val primaryTexts = (binding.primaryAction as? ViewGroup)?.let { action ->
        (0 until action.childCount).map(action::getChildAt).filterIsInstance<TextView>().map { text ->
            ownership.own({ text.textColors }, { text.setTextColor(it) })
        }
    }.orEmpty()
    private val content = GlassContentInsets(binding)
    internal val glass = GlassBackdropView(bar.context, binding.source, binding.tabs) { error ->
        ModuleFileLogger.w(TAG, "Glass material fallback: kind=${binding.kind}", error)
    }
    private val front = glass.foreground
    private val selection = binding.tabs?.let { GlassTabSelection(it, glass) }
    private val parentLocation = IntArray(2)
    private val barLocation = IntArray(2)
    private val visibleBar = Rect()
    private val reportedBounds = Rect()
    private var reportedViewport = -1
    private var observer: ViewTreeObserver? = null
    private var effects = GlassEffectsSpec()
    private var skinKey: String? = null
    private var night = false
    private var primaryTint: InsetDrawable? = null
    private var primaryTextColor: ColorStateList? = null
    private var applying = false
    private var active = false
    var closed = false
        private set
    private val cleanupHandler = Handler(Looper.getMainLooper())
    private val removeLayer = object : Runnable {
        override fun run() {
            ModuleViewTaskRegistry.untrack(this)
            front?.let { (it.parent as? ViewGroup)?.removeView(it) }
            (glass.parent as? ViewGroup)?.removeView(glass)
        }
    }

    private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener { refreshLayout() }
    private val drawListener = ViewTreeObserver.OnPreDrawListener {
        if (!closed) {
            runCatching {
                applyAppearance(checkSkin = false)
                mirrorBar()
            }.onFailure(failure)
        }
        true
    }
    private val detachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) {
            if (closed) return
            release()
            // ViewGroup is still iterating its child array. Remove the sibling after it returns.
            ModuleViewTaskRegistry.track(cleanupHandler, removeLayer)
            cleanupHandler.post(removeLayer)
        }
    }

    init {
        require(!bar.isWithin(binding.source) && !binding.source.isWithin(bar)) { "Cyclic glass source" }
    }

    fun attach(
        config: GlassBarsConfig,
        active: Boolean,
        previewLayout: ((GlassBarDimensions, Int) -> Unit)? = null,
    ) {
        check(!closed)
        this.previewLayout = previewLayout
        glass.tag = "cwmhook_glass_bottom_bar"
        parent.addView(glass, parent.indexOfChild(bar), RelativeLayout.LayoutParams(0, 0))
        front?.let { layer ->
            layer.tag = "cwmhook_glass_tab_highlight"
            parent.addView(layer, parent.indexOfChild(bar) + 1, RelativeLayout.LayoutParams(0, 0))
        }
        if (selection == null) glass.onInteractionProgress = ::updateControlFeedback
        observer = parent.viewTreeObserver.also {
            it.addOnGlobalLayoutListener(layoutListener)
            it.addOnPreDrawListener(drawListener)
        }
        // The preview owns its entire hierarchy and closes the session on container detach.
        if (previewLayout == null) bar.addOnAttachStateChangeListener(detachListener)
        if (binding.kind == GlassBarKind.MAIN) {
            // Native tab icons grow into the RadioGroup's 5dp top padding at 1.2x scale.
            // The glass draws its own capsule; its mask must not also crop the host controls.
            ownership.own({ bar.clipToPadding }, { bar.clipToPadding = it }).set(false)
            ownership.own({ bar.clipChildren }, { bar.clipChildren = it }).set(false)
            ownership.own({ bar.clipToOutline }, { bar.clipToOutline = it }).set(false)
        } else {
            ownership.own({ bar.outlineProvider }, { bar.outlineProvider = it }).set(object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, min(view.width, view.height) / 2f)
                }
            })
            ownership.own({ bar.clipToOutline }, { bar.clipToOutline = it }).set(true)
        }
        update(config)
        setActive(active)
    }

    fun update(config: GlassBarsConfig) {
        if (closed) return
        selection?.cancelTouch()
        clearControlFeedback()
        selection?.hapticsEnabled = config.haptics
        dimensions = when (binding.kind) {
            GlassBarKind.MAIN -> config.main
            GlassBarKind.DETAIL -> config.detail
            GlassBarKind.CATALOG -> config.catalog
        }.normalized()
        effects = GlassEffectsSpec(
            // 主栏常覆盖书架标题与章节行，增加采样半径避免底层文字穿透。
            blurRadiusDp = config.blurRadiusDp * if (binding.tabs != null) 1.4f else 1f,
            refractionScale = config.refractionPercent / 100f,
            surfaceOpacity = config.surfacePercent / 100f,
            highlightOpacity = config.highlightPercent / 100f * 0.75f,
            shadowScale = config.shadowPercent / 100f,
            dragStrength = config.dragPercent / 100f,
            capsuleScale = config.capsulePercent / 100f,
            clickSpeed = config.speedPercent / 100f * 0.6f,
            press = config.press,
            tilt = config.tilt,
        )
        if (previewLayout == null) skinKey = null
        refreshLayout()
    }

    fun setActive(value: Boolean) {
        if (closed || active == value) return
        active = value
        if (value) {
            skinKey = null
            refreshLayout()
        } else {
            selection?.cancelTouch()
            clearControlFeedback()
            glass.setActive(false)
        }
    }

    fun dispatchTouch(event: MotionEvent, dispatchNative: (MotionEvent) -> Boolean): Boolean {
        if (closed || !active) return dispatchNative(event)
        if (selection != null) return selection.dispatchTouch(event, dispatchNative)
        val action = event.actionMasked
        val x = event.rawX
        val y = event.rawY
        val result = dispatchNative(event)
        if (closed || !active || !bar.isShown || !effects.press) return result
        if (action == MotionEvent.ACTION_DOWN) {
            clearControlFeedback()
            if (!bar.getGlobalVisibleRect(visibleBar)) return result
            bar.getLocationOnScreen(barLocation)
            if (x < barLocation[0] || y < barLocation[1] || x >= barLocation[0] + bar.width || y >= barLocation[1] + bar.height) {
                return result
            }
            val target = findControl(bar, x, y)
            if (target != null) {
                feedback = GlassActionFeedback(target)
                target.getLocationOnScreen(parentLocation)
                val left = (parentLocation[0] - barLocation[0]).toFloat()
                val top = (parentLocation[1] - barLocation[1]).toFloat()
                glass.motion.setControlBounds(RectF(left, top, left + target.width, top + target.height))
            }
        }
        glass.observeTouch(action, x, y)
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
            feedback?.released = true
            updateControlFeedback(glass.motion.progress)
        }
        return result
    }

    private fun findControl(view: View, x: Float, y: Float): View? {
        if (!view.isShown || !view.isEnabled || view.alpha <= 0f) return null
        if (view is ViewGroup) {
            for (i in view.childCount - 1 downTo 0) findControl(view.getChildAt(i), x, y)?.let { return it }
        }
        if (view === bar || !view.isClickable || !view.hasOnClickListeners()) return null
        view.getLocationOnScreen(parentLocation)
        val extra = ((bar.dp(48) - view.height) / 2).coerceAtLeast(0)
        return view.takeIf {
            x >= parentLocation[0] && x < parentLocation[0] + view.width &&
                y >= parentLocation[1] - extra && y < parentLocation[1] + view.height + extra
        }
    }

    private fun updateControlFeedback(progress: Float) {
        val current = feedback ?: return
        if (!current.view.isShown || !current.view.isEnabled || (current.released && progress <= 0.001f)) {
            clearControlFeedback()
        } else current.scale(progress)
    }

    private fun clearControlFeedback() {
        feedback?.close()
        feedback = null
        glass.motion.setControlBounds(null)
    }

    private fun refreshLayout() {
        if (closed || applying || bar.parent !== parent) return
        applying = true
        try {
            applyAppearance()
            sizing.update(dimensions)
            val layout = previewLayout
            if (layout != null) {
                // A settings card has its own viewport, independent of the dialog and IME.
                layout(dimensions, sizing.minimumWidth())
            } else {
                safeArea.update(dimensions, sizing.minimumWidth())
                reserve.set(0)
                correctBottomPosition()
                bar.getLocationOnScreen(barLocation)
                content.update(barLocation[1], safeArea.viewportBottom, bar.isShown)
                reportGeometry(safeArea.viewportBottom, safeArea.navigationInset)
            }
            mirrorBar()
        } catch (error: Exception) {
            failure(error)
        } finally {
            applying = false
        }
    }

    private fun applyAppearance(checkSkin: Boolean = true) {
        val key = if (checkSkin || skinKey == null || bar.background != null) {
            HostSkinResolver.currentSkinKey(bar.context)
        } else skinKey
        if (skinKey != key || bar.background != null) {
            skinKey = key
            val palette = HostSkinPalette.from(bar.context)
            night = palette.night
            val accent = palette.accent
            primaryTint = InsetDrawable(GradientDrawable().apply {
                cornerRadius = bar.dp(32).toFloat()
                setColor(Color.argb(if (night) 72 else 48, Color.red(accent), Color.green(accent), Color.blue(accent)))
            }, bar.dp(5))
            primaryTextColor = ColorStateList.valueOf(palette.primaryText)
        }
        // Rebase ownership if a host skin update wrote new backgrounds or text colors.
        background.set(null)
        decorations.forEach { it.set(0f) }
        primaryTint?.let { primaryBackground?.set(it) }
        primaryTextColor?.let { color -> primaryTexts.forEach { it.set(color) } }
    }

    private fun mirrorBar() {
        correctBottomPosition()
        val visibility = if (bar.visibility == View.VISIBLE) View.VISIBLE else View.INVISIBLE
        glass.visibility = visibility
        front?.visibility = visibility
        val visible = active && bar.isShown && bar.alpha > 0f && bar.getGlobalVisibleRect(visibleBar)
        glass.setActive(visible)
        if (!visible && feedback != null) clearControlFeedback()
        if (bar.width <= 0 || bar.height <= 0) return
        if (selection != null) {
            val inset = bar.dp(4)
            glass.motion.setSelectionViewport(parent.paddingLeft - bar.x + inset,
                parent.width - parent.paddingRight - bar.x - inset)
        }
        glass.configure(bar.width, bar.height, effects, night)
        mirrorLayer(glass)
        front?.let(::mirrorLayer)
        selection?.update()
    }

    private fun mirrorLayer(layer: View) {
        val params = layer.layoutParams as RelativeLayout.LayoutParams
        val halo = glass.halo
        val width = bar.width + 2 * halo
        val height = bar.height + 2 * halo
        if (params.width != width || params.height != height || params.leftMargin != -halo) {
            params.width = width
            params.height = height
            // RelativeLayout 测量子项时会扣除边距，给外扩阴影和胶囊留足空间。
            params.setMargins(-halo, -halo, -halo, -halo)
            layer.layoutParams = params
        }
        layer.translationX = bar.x - layer.left - halo
        layer.translationY = bar.y - layer.top - halo
        layer.elevation = bar.elevation
        layer.translationZ = bar.translationZ
        layer.alpha = bar.alpha
    }

    private fun correctBottomPosition() {
        val margin = (bar.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin
        val expectedBottom = parent.height - parent.paddingBottom - margin
        // In a wrap_content RelativeLayout (book detail), the bottom-alignment pass can ignore
        // bottomMargin. Correct only the missing lift and preserve the host's own animation.
        bottomTranslation.update { original -> original + min(0, expectedBottom - bar.bottom) }
    }

    private fun reportGeometry(viewportBottom: Int, navigation: Int) {
        if (!ModuleFileLogger.recording || bar.width <= 0 || bar.height <= 0) return
        val x = barLocation[0]
        val y = barLocation[1]
        if (reportedBounds.left == x && reportedBounds.top == y && reportedBounds.width() == bar.width &&
            reportedBounds.height() == bar.height && reportedViewport == viewportBottom) return
        reportedBounds.set(x, y, x + bar.width, y + bar.height)
        reportedViewport = viewportBottom
        ModuleFileLogger.throttledDebug(TAG, bar, 500L) {
            "Glass geometry: kind=${binding.kind}, bar=$reportedBounds, " +
                "viewportBottom=$viewportBottom, nav=$navigation, parent=${parent.width}x${parent.height}, " +
                "bottomMargin=${(bar.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin}, " +
                "translationY=${bar.translationY}, glass=${glass.width}x${glass.height}"
        }
    }

    override fun close() {
        release()
        cleanupHandler.removeCallbacks(removeLayer)
        removeLayer.run()
    }

    private fun release() {
        if (closed) return
        closed = true
        observer?.let { previous ->
            val current = if (previous.isAlive) previous else parent.viewTreeObserver
            current.removeOnGlobalLayoutListener(layoutListener)
            current.removeOnPreDrawListener(drawListener)
        }
        observer = null
        previewLayout = null
        bar.removeOnAttachStateChangeListener(detachListener)
        selection?.close()
        clearControlFeedback()
        glass.close()
        sizing.close()
        content.close()
        ownership.close()
    }

    private companion object { const val TAG = "CWMHook.GlassBars" }
}

/** 详情、目录只缩放实际命中的控件，保留宿主原本的变换和点击。 */
private class GlassActionFeedback(val view: View) : AutoCloseable {
    private val scaleX = OwnedProperty({ view.scaleX }, { view.scaleX = it })
    private val scaleY = OwnedProperty({ view.scaleY }, { view.scaleY = it })
    private val clip = (view.parent as? ViewGroup)?.let { parent ->
        OwnedProperty({ parent.clipChildren }, { parent.clipChildren = it }).apply { set(false) }
    }
    var released = false

    fun scale(progress: Float) {
        val factor = 1f + 0.02f * progress
        scaleX.update { it * factor }
        scaleY.update { it * factor }
    }

    override fun close() {
        scaleX.close()
        scaleY.close()
        clip?.close()
    }
}

package com.xiyunmn.cwmhook.feature.statusbar

import android.content.Context
import android.graphics.Color
import android.view.View
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoIds
import java.lang.reflect.Field

/** Read the host's resolved page paint, without drawing text, bitmaps or the reader view hierarchy. */
internal class StatusBarReaderBackground(private val context: Context, private val decor: View) {
    private var resolved = false
    private var pageUtil: Any? = null
    private var backgroundField: Field? = null
    private var fallbackResolved = false
    private var fallbackViews = emptyList<View>()

    fun color(): Int? {
        if (!resolved) {
            resolved = true
            runCatching {
                val type = Class.forName(CiweiMaoClasses.READER_PAGE_UTIL, false, context.classLoader)
                pageUtil = type.getMethod("getIns").invoke(null)
                backgroundField = type.getField("backgroundColor")
            }
        }
        val actual = runCatching { backgroundField?.getInt(pageUtil) }.getOrNull()
        if (actual != null && Color.alpha(actual) == 255) return actual
        if (!fallbackResolved) {
            fallbackResolved = true
            val parents = mutableListOf<View>()
            var view = StatusBarSceneResolver.find(decor, CiweiMaoIds.READER_CONTENT)
            repeat(5) {
                view?.let { current -> parents += current; view = current.parent as? View }
            }
            fallbackViews = parents
        }
        return fallbackViews.firstNotNullOfOrNull { current ->
            StatusBarSceneResolver.solidColor(current)?.takeIf { Color.alpha(it) == 255 }
        }
    }
}

/** The catalogue and the dimmed reading area occupy different portions of the status-bar strip. */
internal class StatusBarReaderDrawer(
    val view: View,
    private val decor: View,
    private val bodyColor: () -> Int?,
    find: (View, String) -> View? = { root, id -> StatusBarSceneResolver.find(root, id) },
) {
    private val fill = find(view, CiweiMaoIds.CATALOG_STATUS_FILL)
    private val title = find(view, CiweiMaoIds.CATALOG_TITLE)
    private val parent = view.parent as? View
    private val scrimField = field(parent?.javaClass, "mScrimColor")
    private val scrimOpacityField = field(parent?.javaClass, "mScrimOpacity")
    private val drawerPosition = IntArray(2)
    private val windowPosition = IntArray(2)
    private val titlePosition = IntArray(2)

    /**
     * DrawerLayout moves its children in computeScroll, after the window's pre-draw listeners.
     * Its scrim opacity is resolved BEFORE that movement. Read both values when our strip is
     * drawn, after the host content, so we paint exactly the same frame as DrawerLayout.
     */
    fun frame(): StatusBarSurface.ReaderDrawer? {
        val opacity = runCatching { scrimOpacityField?.getFloat(parent) }.getOrNull()
            ?: visibleOffset(view)
        return frame(opacity)
    }

    fun frame(progress: Float): StatusBarSurface.ReaderDrawer? {
        if (view.width <= 0 || decor.width <= 0) return null
        val catalogColor = listOfNotNull(fill?.takeIf { it.visibility == View.VISIBLE }, title, view)
            .firstNotNullOfOrNull { StatusBarSceneResolver.solidColor(it)?.takeIf { c -> Color.alpha(c) == 255 } }
            ?: return null
        val background = bodyColor() ?: return null
        view.getLocationOnScreen(drawerPosition)
        decor.getLocationOnScreen(windowPosition)
        // Fullscreen 371 can place the actual title buttons at y=0 with no cutout filler.
        // The nominal status bar height still exists while hidden. Only use the reserved gap.
        val titleTop = if (title != null && title.visibility == View.VISIBLE && title.isLaidOut) {
            title.getLocationOnScreen(titlePosition)
            (titlePosition[1] - windowPosition[1]).coerceAtLeast(0)
        } else null
        val left = drawerPosition[0] - windowPosition[0]
        val scrim = runCatching { scrimField?.getInt(parent) }.getOrNull() ?: 0x99000000.toInt()
        // Match DrawerLayout.drawChild's integer alpha truncation exactly.
        val alpha = (Color.alpha(scrim) * progress.coerceIn(0f, 1f)).toInt()
        val mask = (scrim and 0x00ffffff) or (alpha shl 24)
        return StatusBarSurface.ReaderDrawer(left, left + view.width, catalogColor, background, mask, titleTop)
    }

    companion object {
        /** Zero visible width alone also describes the first frame of an opening animation. */
        fun idleClosed(view: View): Boolean {
            val parent = view.parent as? View ?: return false
            val params = view.layoutParams ?: return false
            val state = runCatching { field(parent.javaClass, "mDrawerState")?.getInt(parent) }.getOrNull() ?: return false
            val offset = runCatching { field(params.javaClass, "onScreen")?.getFloat(params) }.getOrNull() ?: return false
            return state == 0 && offset == 0f
        }

        private fun field(initial: Class<*>?, name: String): Field? {
            var type = initial
            while (type != null) {
                val current = type
                runCatching { current.getDeclaredField(name).also { it.isAccessible = true } }.getOrNull()?.let { return it }
                type = current.superclass
            }
            return null
        }

        fun visibleOffset(view: View): Float {
            if (view.visibility != View.VISIBLE || view.width <= 0) return 0f
            val parent = view.parent as? View ?: return 0f
            return runCatching {
                parent.javaClass.getDeclaredMethod("getDrawerViewOffset", View::class.java).also { it.isAccessible = true }
                    .invoke(parent, view) as Float
            }.getOrElse { ((minOf(parent.width, view.right) - maxOf(0, view.left)).toFloat() / view.width).coerceIn(0f, 1f) }
        }
    }
}

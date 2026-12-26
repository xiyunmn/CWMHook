package com.xiyunmn.cwmhook.feature.statusbar

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.RadioGroup
import android.widget.ImageView
import android.util.TypedValue
import com.xiyunmn.cwmhook.core.hostui.HostSkinResolver
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.MainFrameHost
import com.xiyunmn.cwmhook.host.CiweiMaoIds

internal object StatusBarSceneResolver {
    data class Scene(
        val key: String,
        val target: View?,
        val root: View,
        val localHeader: Boolean = false,
        val backingImage: ImageView? = null,
        val backingViews: List<View> = emptyList(),
        val ready: Boolean = true,
    )
    private val titles = listOf("titleLayout", "titleLayout2", "title_layout", "titleLay", "layout_title_bar")
    private val sampler = StatusBarRenderedColorSampler(32, 3)

    fun reader(activity: Activity): Boolean = activity.javaClass.name == CiweiMaoClasses.READER_ACTIVITY ||
        activity.javaClass.name == CiweiMaoClasses.READER_LANDSCAPE

    fun floating(activity: Activity): Boolean {
        val value = TypedValue()
        return listOf(android.R.attr.windowIsFloating, android.R.attr.windowIsTranslucent).any { attribute ->
            activity.theme.resolveAttribute(attribute, value, true) && value.data != 0
        }
    }

    fun resolve(activity: Activity): Scene {
        val root = activity.findViewById<ViewGroup>(android.R.id.content)?.let { content ->
            (0 until content.childCount).map(content::getChildAt).firstOrNull { !moduleView(it) }
        } ?: activity.window.decorView
        val name = activity.javaClass.name
        if (name == CiweiMaoClasses.MAIN_FRAME_ACTIVITY) {
            val group = find(root, CiweiMaoIds.MAIN_TAB_GROUP) as? RadioGroup
            val checked = group?.checkedRadioButtonId?.let { id -> group.findViewById<View>(id) }
            val tabs = MainFrameHost.tabs(activity)
            val slot = checked?.let(::resourceName)?.takeIf { it.startsWith("tabbtn") }
                ?.removePrefix("tabbtn")?.toIntOrNull()
            if (tabs == null || slot == null || slot !in tabs.classes.indices) {
                return Scene("main-tab:pending", null, root, ready = false)
            }
            return mainTabScene(root, tabs.order[slot], mainTabRoot(activity, slot, tabs.classes[slot]))
        }
        if (name == CiweiMaoClasses.RECHARGE_ACTIVITY) return Scene("$name|recharge", root, root)
        if (name == CiweiMaoClasses.BOOK_DETAIL_ACTIVITY) {
            val title = find(root, "titleLayout", visibleOnly = true)
            // Before measurement the host can set mainlay's bitmap directly without blurBitmap.
            return Scene("$name|detail", title?.takeIf { solidColor(it)?.let(Color::alpha) == 255 }
                ?: find(root, "bookInfoTop", visibleOnly = true), root, backingViews = listOfNotNull(find(root, "mainlay")))
        }
        if (name == CiweiMaoClasses.AUTHOR_MAIN_ACTIVITY) {
            return Scene("$name|profile", find(root, "title_layout", visibleOnly = true), root,
                backingImage = find(root, "imageView1", visibleOnly = true) as? ImageView)
        }
        return Scene("$name|activity", titles.firstNotNullOfOrNull { find(root, it, visibleOnly = true) }, root)
    }

    private fun mainTabRoot(activity: Activity, index: Int, expected: Class<*>): View? = runCatching {
        val manager = activity.javaClass.getMethod("getSupportFragmentManager").invoke(activity) ?: return@runCatching null
        val fragment = manager.javaClass.getMethod("findFragmentByTag", String::class.java).invoke(manager, index.toString())
            ?: return@runCatching null
        if (fragment.javaClass !== expected ||
            fragment.javaClass.getMethod("isDetached").invoke(fragment) == true) return@runCatching null
        fragment.javaClass.getMethod("getView").invoke(fragment) as? View
    }.getOrNull()

    /** The selected RadioButton can change while the old Fragment is still attached. */
    fun mainTabScene(appRoot: View, index: Int, pageRoot: View?,
        findView: (View, String) -> View? = { view, id -> find(view, id, visibleOnly = true) },
    ): Scene {
        val (key, id) = when (index) {
            1 -> "rank" to "titleLay"
            2 -> "shelf" to "layout_title_bar"
            3 -> "find" to "titleLay"
            4 -> "mine" to "mypersoninfo"
            else -> "store" to "toplay"
        }
        // Never resolve a pending scene's title from the Activity's outgoing Fragment tree.
        val root = pageRoot ?: return Scene("main-tab:$key", null, appRoot, ready = false)
        val outerStoreTitle = if (key == "store") (findView(root, "animation_view")?.parent as? View)
            ?.takeIf { resourceName(it) == "toplay" } else null
        val target = outerStoreTitle ?: findView(root, id)
        val header = if (key == "mine") target?.let { findView(it, "pson_info")?.parent as? View } else target
        val backing = if (key == "store" && target != null && solidColor(target)?.let(Color::alpha) != 255) {
            val pager = (target.parent as? View)?.let { findView(it, "viewPage") }
            val cycle = pager?.let { findView(it, "cyclePage") } as? ViewGroup
            buildList {
                pager?.let { findView(it, "toplay") }?.let(::add)
                if (cycle != null) {
                    add(cycle)
                    for (i in 0 until cycle.childCount) (cycle.getChildAt(i) as? ImageView)?.let(::add)
                }
            }
        } else emptyList()
        return Scene("main-tab:$key", header, root, localHeader = key == "mine", backingViews = backing,
            ready = root.parent != null && root.isShown && root.alpha > 0f)
    }

    private fun composedTitleColor(scene: Scene): Int? {
        var view = scene.target
        var composite = Color.TRANSPARENT
        repeat(12) {
            val current = view ?: return null
            val background = solidColor(current) ?: if (current.background == null) Color.TRANSPARENT else return null
            composite = StatusBarComposition.over(composite, background)
            composite = StatusBarComposition.opacity(composite, current.alpha)
            if (Color.alpha(composite) == 255) return composite
            if (current === scene.root) return null
            view = current.parent as? View
        }
        return null
    }

    fun sample(scene: Scene): Int? {
        val target = scene.target ?: return null
        if (!scene.ready || !target.isShown) return null
        // Most title bars have a resolved solid background. Do not redraw the page to read it:
        // ObserveScrollView.computeScroll() calls the detail hook even while drawing a bitmap.
        if (target.alpha == 1f) {
            solidColor(target)?.takeIf { Color.alpha(it) == 255 }?.let { return it }
        }
        if (scene.key == "main-tab:rank" || scene.key == "main-tab:find") {
            composedTitleColor(scene)?.let { return it }
        }
        // The profile title is transparent while XListView inserts/moves its refresh header.
        // Read the actual image's top, independently of that temporary white viewport. Glide
        // clears the drawable during reload; that is unavailable data, not a white sample.
        if (scene.key.endsWith("|profile")) {
            val image = scene.backingImage ?: return null
            if (image.drawable == null || image.width <= 0 || image.height <= 0) return null
            val titlePosition = IntArray(2)
            val imagePosition = IntArray(2)
            target.getLocationOnScreen(titlePosition)
            image.getLocationOnScreen(imagePosition)
            val y = (titlePosition[1] - imagePosition[1] + 1).coerceAtLeast(0)
            val color = if (y < image.height) runCatching { sampler.sample(image, y) }.getOrNull()
            else {
                // After scrolling beyond the picture, the same author header contains the
                // information panel. Keep its true composition without drawing XListView.
                val header = image.parent as? View ?: return null
                val headerPosition = IntArray(2)
                header.getLocationOnScreen(headerPosition)
                val headerY = titlePosition[1] - headerPosition[1] + 1
                if (headerY !in 0 until header.height) return null
                runCatching { sampler.sample(header, headerY) }.getOrNull()
            } ?: return null
            return StatusBarComposition.over(solidColor(target) ?: Color.TRANSPARENT, color)
        }
        if (target.width <= 0 || target.height <= 0) return null
        if (scene.localHeader) {
            return runCatching { sampler.sampleBackground(target) }.getOrNull()
        }
        if (scene.root.width <= 0 || scene.root.height <= 0 || target.isLayoutRequested || scene.root.isLayoutRequested) return null
        // The detail header is self-contained; drawing its ScrollView ancestor is reentrant.
        if (scene.key.endsWith("|detail")) {
            return runCatching { sampler.sample(target, minOf(1, target.height - 1)) }.getOrNull()
        }
        val position = IntArray(2)
        val origin = IntArray(2)
        target.getLocationOnScreen(position)
        scene.root.getLocationOnScreen(origin)
        val y = (position[1] - origin[1] + minOf(1, target.height - 1)).coerceIn(0, scene.root.height - 1)
        return runCatching { sampler.sample(scene.root, y) }.getOrNull()
            ?: solidColor(target)?.takeIf { Color.alpha(it) == 255 }
    }

    fun skin(context: Context): String = HostSkinResolver.currentSkinKey(context)

    /** Only relevant sources are observed. Animated buttons/content dirtiness are not colors. */
    fun fingerprint(scene: Scene): String = buildString {
        append(scene.ready).append(':').append(scene.root.alpha > 0f).append(':')
        val target = scene.target
        val direct = target?.takeIf { it.alpha == 1f }?.let(::solidColor)?.takeIf { Color.alpha(it) == 255 }
            ?: if (scene.key == "main-tab:rank" || scene.key == "main-tab:find") composedTitleColor(scene) else null
        // 详情占位标题可能暂时不透明，下面的 mainlay 仍会独立换成封面。
        if (direct != null && !scene.key.endsWith("|detail")) {
            // Layout requests and scrolling below an opaque title cannot change its color.
            // Including them caused a fresh generation on every Lottie/scroll frame.
            append(System.identityHashCode(target)).append(':').append(target?.isShown).append(':').append(direct)
            return@buildString
        }
        fun viewState(view: View?) {
            if (view == null) { append("missing;"); return }
            append(System.identityHashCode(view)).append(':')
            append(view.isShown).append(':').append(view.width).append(':').append(view.height).append(':').append(view.alpha)
            append(':').append(view.isLayoutRequested)
            append(':').append(view.left).append(':').append(view.top).append(':').append(view.translationX).append(':').append(view.translationY)
            append(':').append(view.scrollX).append(':').append(view.scrollY)
            val background = view.background
            append(':').append(System.identityHashCode(background)).append(':').append(background?.alpha)
            append(':').append(solidColor(view))
            if (background is BitmapDrawable) append(':').append(background.bitmap.generationId)
            if (background is GradientDrawable) append(':').append(background.colors?.contentHashCode())
            if (view is ImageView) {
                val image = view.drawable
                append(':').append(System.identityHashCode(image)).append(':').append(image?.alpha).append(':').append(image?.level)
                if (image is BitmapDrawable) append(':').append(image.bitmap.generationId)
            }
            append(';')
        }
        viewState(scene.target)
        scene.backingViews.forEach(::viewState)
        if (scene.key.endsWith("|profile")) {
            viewState(scene.backingImage)
            val position = IntArray(2)
            scene.backingImage?.getLocationOnScreen(position)
            append(position[1])
        } else if (!scene.localHeader && !scene.key.endsWith("|detail")) {
            // The detail listener moves the shared strip. Observing its scrolling ancestors
            // would restart sampling on every pre-draw.
            var parent = scene.target?.parent as? View
            repeat(12) {
                val current = parent ?: return@repeat
                viewState(current)
                append(current.scrollY).append(':').append(current.top).append(':').append(current.translationY)
                parent = if (current === scene.root) null else current.parent as? View
            }
        }
    }
    fun fallback(context: Context, skin: String): Int = HostSkinResolver.skinnedColor(
        context, "color_bg_1", skin, if (skin == "night") Color.rgb(34, 34, 34) else Color.WHITE,
    )

    fun find(root: View, name: String, visibleOnly: Boolean = false): View? {
        val id = root.resources.getIdentifier(name, "id", root.context.packageName)
        (if (id != 0) root.findViewById<View>(id) else null)?.let {
            if (!visibleOnly || it.isShown) return it
        }
        val queue = ArrayDeque<View>()
        queue.add(root)
        var count = 0
        while (queue.isNotEmpty() && count++ < 256) {
            val view = queue.removeFirst()
            if (moduleView(view)) continue
            if ((!visibleOnly || view.isShown) && resourceName(view) == name) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) queue.add(view.getChildAt(i))
        }
        return null
    }

    fun solidColor(view: View): Int? = when (val background = view.background) {
        is ColorDrawable -> background.color
        is GradientDrawable -> background.color?.getColorForState(view.drawableState, background.color!!.defaultColor)
        else -> null
    }

    fun resourceName(view: View): String = if (view.id == View.NO_ID) "" else
        runCatching { view.resources.getResourceEntryName(view.id) }.getOrDefault("")

    fun activity(context: Context?): Activity? {
        var current = context
        repeat(12) {
            when (val candidate = current) {
                is Activity -> return candidate
                is ContextWrapper -> current = candidate.baseContext.takeUnless { it === candidate }
                else -> return null
            }
        }
        return null
    }

    fun moduleView(view: View): Boolean = (view.tag as? String)?.startsWith("cwmhook_") == true
}

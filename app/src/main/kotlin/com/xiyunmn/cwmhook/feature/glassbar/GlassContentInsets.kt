package com.xiyunmn.cwmhook.feature.glassbar

import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import com.xiyunmn.cwmhook.host.CiweiMaoViewClasses
import java.util.IdentityHashMap

/** Add trailing scroll space, rather than padding the entire page away from the glass source. */
internal class GlassContentInsets(private val binding: GlassBarBinding) : AutoCloseable {
    private class Target(view: View) : AutoCloseable {
        private val ownership = GlassViewOwnership()
        private val padding = ownership.bottomPadding(view)
        private val clipping = (view as? ViewGroup)?.let { group ->
            ownership.own({ group.clipToPadding }, { group.clipToPadding = it })
        }

        fun apply(extra: Int) {
            if (extra == 0) {
                clipping?.close()
                padding.close()
                return
            }
            padding.update { it + extra }
            clipping?.set(false)
        }

        override fun close() = ownership.close()
    }

    private class Branch(val view: ViewGroup) {
        private val visibility = view.visibility
        private val children = Array(view.childCount) { view.getChildAt(it) }
        private val childVisibility = IntArray(children.size) { children[it].visibility }
        fun changed(): Boolean = view.visibility != visibility || view.childCount != children.size ||
            children.indices.any { view.getChildAt(it) !== children[it] || children[it].visibility != childVisibility[it] }
    }

    private val targets = IdentityHashMap<View, Target>()
    private val branches = mutableListOf<Branch>()
    private val readerDrawer = if (binding.kind == GlassBarKind.CATALOG) {
        generateSequence<View>(binding.parent) { it.parent as? View }.firstOrNull {
            (it.parent as? View)?.hasType(CiweiMaoViewClasses.DRAWER_LAYOUT) == true
        }
    } else null
    private val location = IntArray(2)
    private var discovery: ArrayDeque<View>? = null
    private var found = linkedSetOf<View>()
    private var discovered = false
    private var closed = false
    private var barTop = 0
    private var viewportBottom = 0
    private var visible = false
    private val continueDiscovery = Runnable {
        discoverChunk()
        if (!closed && discovery == null) applyInsets()
    }

    fun update(barTop: Int, viewportBottom: Int, visible: Boolean) {
        if (closed) return
        this.barTop = barTop
        this.viewportBottom = viewportBottom
        // DrawerLayout slides an INVISIBLE catalog back into view without necessarily laying it
        // out again. Prepare the list tail while closed, unless the bar itself has been hidden.
        val parked = readerDrawer?.visibility == View.INVISIBLE && binding.bar.visibility == View.VISIBLE
        this.visible = (visible || parked) && binding.bar.height > 0
        // Detail and both catalogs have a known scroll view, including while a drawer is hidden.
        val explicit = binding.nativeScroll
        if (explicit != null) {
            if (explicit.isWithin(binding.source)) targets.getOrPut(explicit) { Target(explicit) }
            applyInsets()
            return
        }
        if (discovery == null && (!discovered || branches.any { it.changed() })) {
            found = linkedSetOf()
            branches.clear()
            discovery = ArrayDeque<View>().apply { add(binding.source) }
            discoverChunk()
        }
        applyInsets()
    }

    private fun discoverChunk() {
        val queue = discovery ?: return
        if (closed) return
        var visited = 0
        while (queue.isNotEmpty() && visited++ < 96) {
            val view = queue.removeFirst()
            if (!view.isWithin(binding.source)) continue
            val group = view as? ViewGroup ?: continue
            if (view.visibility == View.GONE) {
                branches += Branch(group)
                continue
            }
            if (view is ScrollView || view is AbsListView || view.hasType(CiweiMaoViewClasses.NESTED_SCROLL_VIEW)) {
                found += view
                continue
            }
            if (view is HorizontalScrollView) continue
            if (view.hasType(CiweiMaoViewClasses.RECYCLER_VIEW)) {
                // A newly attached page can receive its LayoutManager after the first layout.
                // Watch that empty container until its children arrive, never traverse adapter cells.
                val manager = runCatching { view.javaClass.getMethod("getLayoutManager").invoke(view) }.getOrNull()
                if (manager == null) branches += Branch(group)
                else if (runCatching { manager.javaClass.getMethod("canScrollVertically").invoke(manager) }.getOrNull() == true) {
                    found += view
                }
                continue
            }
            branches += Branch(group)
            for (index in 0 until group.childCount) {
                val child = group.getChildAt(index)
                if (child is ViewGroup) queue.add(child)
            }
        }
        if (queue.isNotEmpty()) {
            binding.source.post(continueDiscovery)
            return
        }
        targets.keys.toList().filter { it !in found }.forEach { targets.remove(it)?.close() }
        found.forEach { view -> if (view !in targets) targets[view] = Target(view) }
        discovery = null
        discovered = true
    }

    private fun applyInsets() {
        val iterator = targets.entries.iterator()
        while (iterator.hasNext()) {
            val (view, target) = iterator.next()
            if (!view.isWithin(binding.source)) {
                target.close()
                iterator.remove()
            } else {
                view.getLocationOnScreen(location)
                val shown = visible && view.visibility != View.GONE && view.height > 0
                target.apply(GlassGeometry.occlusion(location[1] + view.height, viewportBottom, barTop, shown))
            }
        }
    }

    private fun View.hasType(name: String): Boolean {
        var type: Class<*>? = javaClass
        while (type != null) {
            if (type.name == name) return true
            type = type.superclass
        }
        return false
    }

    override fun close() {
        if (closed) return
        closed = true
        binding.source.removeCallbacks(continueDiscovery)
        discovery = null
        targets.values.forEach(Target::close)
        targets.clear()
        branches.clear()
        found.clear()
    }
}

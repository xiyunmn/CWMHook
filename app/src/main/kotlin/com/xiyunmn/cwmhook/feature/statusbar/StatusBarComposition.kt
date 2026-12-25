package com.xiyunmn.cwmhook.feature.statusbar

import android.graphics.Color
import java.util.IdentityHashMap
import kotlin.math.roundToInt

/** Straight-alpha source-over. The inputs are masks, never already-darkened page samples. */
internal object StatusBarComposition {
    fun over(foreground: Int, background: Int): Int {
        val fa = Color.alpha(foreground) / 255f
        val ba = Color.alpha(background) / 255f
        val alpha = fa + ba * (1f - fa)
        if (alpha <= 0f) return Color.TRANSPARENT
        fun channel(f: Int, b: Int) = ((f * fa + b * ba * (1f - fa)) / alpha).roundToInt().coerceIn(0, 255)
        return Color.argb((alpha * 255f).roundToInt(), channel(Color.red(foreground), Color.red(background)),
            channel(Color.green(foreground), Color.green(background)), channel(Color.blue(foreground), Color.blue(background)))
    }

    fun opacity(color: Int, opacity: Float): Int = (color and 0x00ffffff) or
        ((Color.alpha(color) * opacity.coerceIn(0f, 1f)).roundToInt() shl 24)
}

/** Tokens distinguish separate show episodes of the same Dialog/PopupWindow. */
internal class StatusBarOverlayStack {
    class Token internal constructor(internal val source: Any, internal val serial: Long)
    private class Entry(val token: Token, var color: Int, var appearance: Int)
    private val entries = IdentityHashMap<Any, Entry>()
    private var serial = 0L

    // A new show episode replaces its token in one step. Keep the previous contribution only
    // while the new window has no usable geometry; its first measured frame supplies the truth.
    fun open(source: Any, initialColor: Int? = null): Token = Token(source, ++serial).also {
        val prior = entries[source]
        val color = initialColor ?: prior?.color ?: Color.TRANSPARENT
        entries[source] = Entry(it, color, initialColor ?: prior?.appearance ?: color)
    }
    fun update(token: Token, color: Int, appearance: Int = color): Boolean {
        val entry = entries[token.source]?.takeIf { it.token === token } ?: return false
        if (entry.color == color && entry.appearance == appearance) return false
        entry.color = color
        entry.appearance = appearance
        return true
    }
    fun close(token: Token): Boolean {
        if (entries[token.source]?.token !== token) return false
        entries.remove(token.source)
        return true
    }
    fun composite(forIcons: Boolean = false): Int = entries.values.sortedBy { it.token.serial }
        .fold(Color.TRANSPARENT) { color, entry ->
            StatusBarComposition.over(if (forIcons) entry.appearance else entry.color, color)
        }
    fun clear() = entries.clear()
    val size: Int get() = entries.size
}

/** Rebase on host writes; restore only properties whose last value is still ours. */
internal class StatusBarOwnedValue<T>(private val read: () -> T, private val write: (T) -> Unit) : AutoCloseable {
    private data class Value<T>(val original: T, val applied: T)
    private var value: Value<T>? = null
    fun set(next: T) {
        val current = read()
        val old = value
        if (old != null && current == next && old.applied == next) return
        val original = if (old != null && current == old.applied) old.original else current
        if (current != next) write(next)
        value = Value(original, next)
    }
    override fun close() {
        val old = value ?: return
        value = null
        if (read() == old.applied && old.original != old.applied) write(old.original)
    }
}

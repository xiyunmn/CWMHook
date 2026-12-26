package com.xiyunmn.cwmhook.feature.listening

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.Window
import android.view.WindowInsetsController
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.xiyunmn.cwmhook.core.compose.ModuleCompositionOwner
import com.xiyunmn.cwmhook.core.compose.bindModuleWindow
import com.xiyunmn.cwmhook.core.compose.moduleComposeView
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarFrame
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarWindows
import com.xiyunmn.cwmhook.feature.statusbar.StatusBarSceneResolver
import java.util.Locale

internal data class PlayerCaption(
    val text: String,
    val highlight: IntRange? = null,
)

internal data class PlayerTimeline(val duration: Long, val position: Long)

internal enum class PlayerPhase(val icon: PlayerIcon) {
    LOADING(PlayerIcon.PAUSE),
    GENERATING(PlayerIcon.PAUSE),
    READING(PlayerIcon.PAUSE),
    PAUSED(PlayerIcon.PLAY),
    FAILED(PlayerIcon.RETRY),
}

internal data class PlayerState(
    val chapterId: String,
    val chapter: String,
    val phase: PlayerPhase,
    val error: String?,
    val fromHere: Boolean,
    val caption: PlayerCaption,
    val voice: String,
    val rate: String,
    val timer: String,
    val previous: Boolean,
    val next: Boolean,
    val previousPart: Boolean,
    val nextPart: Boolean,
)

/** 窗口负责转场和系统栏，播放回调把会话快照交给 Compose。 */
internal class ListeningPlayer(
    val activity: Activity,
    val session: ListeningSession,
    val onToggle: () -> Unit,
    val onStop: () -> Unit,
    val onVoice: () -> Unit,
    val onRepair: () -> Unit,
    val onOriginal: () -> Unit,
    private val onHere: () -> Unit,
    private val onDismiss: (ListeningPlayer) -> Unit,
) {
    var theme by mutableStateOf(ListeningTheme(activity))
        private set
    private val dialog = object : Dialog(activity, if (theme.night) android.R.style.Theme_Material_NoActionBar
        else android.R.style.Theme_Material_Light_NoActionBar) {
        override fun cancel() = collapse()

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (closing) return true
            return super.dispatchTouchEvent(event)
        }
    }
    private val root = ModuleSystemBarFrame(activity)
    var state by mutableStateOf(snapshot(null))
        private set
    val options = ListeningOptions(activity, session) { state.chapterId }
    var timeline by mutableStateOf(readTimeline())
        private set
    private val updateTime = Runnable { refreshTimeline() }
    private var closed = false
    private var entering = false
    private var closing = false
    private var showingHostStatus = false

    fun show(animate: Boolean = true) {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val window = checkNotNull(dialog.window)
        ModuleSystemBarWindows.mark(window)
        // 透明窗口仅承载播放器。底层的书架或阅读器在整个转场期间保持静止。
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.setWindowAnimations(0)
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        dialog.setOnDismissListener { release() }
        dialog.setContentView(root)
        root.isClickable = true
        root.verticalBack = { progress ->
            if (!closed && !closing && dialog.isShowing) {
                root.translationY = progress * root.height
                syncStatusIcons()
            }
        }
        root.addView(moduleComposeView(activity) { ListeningPage(this) }, MATCH_PARENT, MATCH_PARENT)
        dialog.bindModuleWindow(activity, previewBack = { !entering && !closing && !closed }) {
            if (root.backFinishing) dismiss() else collapse()
        }
        if (animate) slideIn(activity.resources.displayMetrics.heightPixels)
        root.configure(window, theme.top, theme.page)
        dialog.show()
        root.requestApplyInsets()
        syncStatusIcons()
        update()
    }

    private fun slideIn(displayHeight: Int) {
        entering = true
        root.translationY = displayHeight.toFloat()
        root.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(view: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                if (b <= t) return
                view.removeOnLayoutChangeListener(this)
                if (closed || closing) return
                view.translationY = view.height.toFloat()
                view.animate().translationY(0f).setDuration(SLIDE_MS).setUpdateListener { syncStatusIcons() }
                    .setInterpolator(AccelerateDecelerateInterpolator()).withEndAction { entering = false }.start()
            }
        })
    }

    fun readFromHere() = collapse(onHere)

    fun openErrorAction(error: String, action: () -> Unit) {
        if (!closed && !closing && session.error == error) action()
    }

    fun refreshTheme() {
        if (closed || activity.isFinishing || activity.isDestroyed) return
        val next = ListeningTheme(activity)
        if (theme.host == next.host && theme.skin == next.skin) return
        val window = dialog.window ?: return
        theme = next
        (root.findViewTreeLifecycleOwner() as? ModuleCompositionOwner)?.refreshSkin()
        root.configure(window, next.top, next.page)
        // 换肤时可能仍在进出动画中，状态栏应跟随当前露出的窗口。
        syncStatusIcons(force = true)
    }

    fun update() {
        if (closed || closing) return
        state = snapshot(state.caption.takeIf { state.chapterId == session.chapter.id })
        refreshTimeline()
    }

    private fun snapshot(previousCaption: PlayerCaption?): PlayerState {
        val error = session.error
        val chapterIndex = session.chapterIndex
        val next = chapterIndex in 0 until session.chapters.lastIndex
        return PlayerState(
            chapterId = session.chapter.id,
            chapter = session.chapter.title.ifBlank { "正在加载章节" },
            phase = when {
                error != null -> PlayerPhase.FAILED
                !session.playing -> PlayerPhase.PAUSED
                session.loading -> PlayerPhase.LOADING
                session.generating -> PlayerPhase.GENERATING
                else -> PlayerPhase.READING
            },
            error = error,
            fromHere = !session.following && StatusBarSceneResolver.reader(activity),
            caption = caption(previousCaption),
            voice = session.voice.label,
            rate = formatRate(session.speed),
            timer = session.timerLabel,
            previous = chapterIndex > 0,
            next = next,
            previousPart = session.count > 0,
            nextPart = session.count > 0 && (session.index < session.count - 1 || next),
        )
    }

    private fun caption(previous: PlayerCaption?): PlayerCaption {
        if (session.loading) return previous ?: PlayerCaption("正在读取章节…")
        val text = session.captionAt(session.index)
        if (text.isBlank()) return previous ?: PlayerCaption("")
        val part = session.part ?: return PlayerCaption(text)
        val first = session.start - part.start
        val end = session.end - part.start
        val highlight = if (first in 0 until end && end <= text.length && (first > 0 || end < text.length)) {
            first until end
        } else null
        return PlayerCaption(text, highlight)
    }

    private fun readTimeline(): PlayerTimeline {
        val duration = session.durationMs.coerceIn(0L, Int.MAX_VALUE.toLong())
        return PlayerTimeline(duration, session.positionMs.coerceIn(0L, duration))
    }

    private fun refreshTimeline() {
        root.removeCallbacks(updateTime)
        if (closed || closing) return
        timeline = readTimeline()
        val remaining = session.timerLabel
        if (state.timer != remaining) state = state.copy(timer = remaining)
        if (session.playing && timeline.duration > 0 && root.windowVisibility == View.VISIBLE) {
            root.postDelayed(updateTime, 500L)
        }
    }

    fun seek(chapterId: String, position: Long) {
        if (closed || closing || session.chapter.id != chapterId || session.durationMs <= 0) return
        session.seekTime(position)
        update()
    }

    // 平移期间状态栏实际露出的是宿主页。只有分界线经过状态栏时才切换一次图标明暗。
    @Suppress("DEPRECATION")
    private fun syncStatusIcons(force: Boolean = false) {
        val showingHost = root.translationY > root.contentInsets.top / 2f
        if (closed || (!force && showingHost == showingHostStatus)) return
        val window = dialog.window ?: return
        showingHostStatus = showingHost
        if (Build.VERSION.SDK_INT >= 30) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            val appearance = if (showingHost) activity.window.insetsController?.systemBarsAppearance ?: 0
                else if (theme.night) 0 else mask
            window.insetsController?.setSystemBarsAppearance(appearance and mask, mask)
        } else {
            val mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            val source = if (showingHost) activity.window.decorView.systemUiVisibility else if (theme.night) 0 else mask
            val decor = window.decorView
            decor.systemUiVisibility = (decor.systemUiVisibility and mask.inv()) or (source and mask)
        }
    }

    fun collapse(after: (() -> Unit)? = null) {
        if (closing || closed) return
        closing = true
        val height = root.height
        fun finishExit() {
            if (closed) return
            dismiss()
            if (!activity.isDestroyed && !activity.isFinishing) after?.invoke()
        }
        if (height <= 0 || !root.isAttachedToWindow) return finishExit()
        root.animate().cancel()
        val remaining = 1f - (root.translationY / height).coerceIn(0f, 1f)
        root.animate().translationY(height.toFloat()).setDuration((SLIDE_MS * remaining).toLong())
            .setInterpolator(AccelerateDecelerateInterpolator()).setUpdateListener { syncStatusIcons() }
            .withEndAction { finishExit() }.start()
    }

    fun dismiss() {
        root.animate().cancel()
        runCatching { dialog.dismiss() }
        release()
    }

    private fun release() {
        if (closed) return
        closed = true
        root.verticalBack = null
        root.removeCallbacks(updateTime)
        root.animate().setUpdateListener(null)
        root.animate().cancel()
        options.dismiss()
        onDismiss(this)
    }

    private companion object {
        const val SLIDE_MS = 400L
    }
}

internal fun formatRate(value: Float) = String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.') + "×"

internal fun formatListeningTime(ms: Long): String {
    val seconds = ms / 1_000L
    return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)
}

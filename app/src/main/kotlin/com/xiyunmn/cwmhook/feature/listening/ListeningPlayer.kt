package com.xiyunmn.cwmhook.feature.listening

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable.Orientation
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Spannable
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowInsetsController
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.ScrollingSeekBar
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarFrame
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarWindows
import com.xiyunmn.cwmhook.feature.statusbar.StatusBarSceneResolver
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/** 居中封面与正文共用宿主日夜配色。播放回调仅更新文字和控制状态。 */
internal class ListeningPlayer(
    val activity: Activity,
    private val session: ListeningSession,
    private val onToggle: () -> Unit,
    private val onStop: () -> Unit,
    private val onVoice: () -> Unit,
    private val onOriginal: () -> Unit,
    private val onHere: () -> Unit,
    private val onDismiss: (ListeningPlayer) -> Unit,
) {
    val theme = ListeningTheme(activity)
    private val dialog = object : Dialog(activity, if (theme.night) android.R.style.Theme_Material_NoActionBar
        else android.R.style.Theme_Material_Light_NoActionBar) {
        @Deprecated("Dialog back dispatch")
        override fun onBackPressed() = collapse()

        override fun cancel() = collapse()

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (closing) return true
            return super.dispatchTouchEvent(event)
        }
    }
    private val root = ModuleSystemBarFrame(activity)
    private val cover = ListeningCover(activity, session.book.bookTitle, 10)
    private val status = label("", 13).apply {
        gravity = Gravity.CENTER
        setSingleLine()
    }
    private val options = ListeningOptions(activity, session)
    private val name = label("", 20, theme.text).apply {
        gravity = Gravity.CENTER
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    private val book = label(session.book.bookTitle, 13).apply {
        gravity = Gravity.CENTER
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
    }
    private val line = label("", 16, theme.link).apply {
        gravity = Gravity.CENTER
        setPadding(dp(5), 0, dp(5), 0)
        setLineSpacing(dp(3).toFloat(), 1f)
    }
    private val captionView = ScrollView(activity).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(dp(9))
        addView(line, MATCH_PARENT, WRAP_CONTENT)
    }
    private val spoken = ForegroundColorSpan(theme.link)
    private val elapsed = timeLabel()
    private val total = timeLabel()
    private val speed = label("", 12)
    private val timer = label("", 12)
    private val voice = label("音色", 12)
    private val play = ListeningIcon(activity, PlayerIcon.PAUSE, theme.onAccent, 27)
    private val fromHere = label("从这里读", 14, theme.link).apply {
        gravity = Gravity.CENTER
        background = rounded(theme.soft, 18)
        setOnClickListener { collapse(onHere) }
    }
    private val slider = ScrollingSeekBar(activity)
    private val previous = transport(PlayerIcon.PREVIOUS, "上一章") { session.stepChapter(-1) }
    private val next = transport(PlayerIcon.NEXT, "下一章") { session.stepChapter(1) }
    private val previousPart = transport(PlayerIcon.BACK, "上一段") { session.stepParagraph(-1) }
    private val nextPart = transport(PlayerIcon.FORWARD, "下一段") { session.stepParagraph(1) }
    private var seeking: String? = null
    private val updateTime = Runnable { refreshTimeline() }
    private var cancelledSeek = false
    private var closed = false
    private var closing = false
    private var showingHostStatus = false

    private fun dp(value: Int) = activity.listenDp(value)
    private fun label(value: String, size: Int, color: Int = theme.sub) = TextView(activity).apply {
        text = value
        textSize = size.toFloat()
        includeFontPadding = false
        setTextColor(color)
    }
    private fun timeLabel() = label("00:00", 12).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        gravity = Gravity.CENTER
        setSingleLine()
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun rounded(fill: Int, radius: Int) = HostActionUi.ripplePillDrawable(fill, theme.ripple, dp(radius).toFloat())
    private fun square(dp: Int) = LayoutParams(this.dp(dp), this.dp(dp))
    private fun weight() = LayoutParams(0, WRAP_CONTENT, 1f)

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
        val metrics = activity.resources.displayMetrics
        val landscape = metrics.widthPixels > metrics.heightPixels
        val short = activity.resources.configuration.screenHeightDp < 635
        root.addView(View(activity).apply {
            background = GradientDrawable(Orientation.TOP_BOTTOM, intArrayOf(theme.top, theme.page, theme.page))
        }, MATCH_PARENT, MATCH_PARENT)
        val body = column().apply { setPadding(dp(16), dp(4), dp(16), dp(if (short) 9 else 18)) }
        val info = column().apply {
            setPadding(dp(7), dp(6), dp(7), dp(if (short) 6 else 13))
            addView(name, MATCH_PARENT, WRAP_CONTENT)
            addView(book, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(5) })
        }
        val poster = FrameLayout(activity).apply {
            var downX = 0f
            var downY = 0f
            var tracking = false
            // 只在封面区域接受下拉，字幕滚动、进度拖动和底部按钮各自处理手势。
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        tracking = true
                        downX = event.rawX
                        downY = event.rawY
                    }
                    MotionEvent.ACTION_MOVE -> if (tracking) {
                        val dy = event.rawY - downY
                        if (dy > min(dp(130).toFloat(), height * .42f) && dy > kotlin.math.abs(event.rawX - downX)) collapse()
                    }
                    else -> tracking = false
                }
                true
            }
            // Glide 的目标尺寸取自布局参数，不能用 1×1 的临时尺寸发起请求。
            addView(cover, FrameLayout.LayoutParams(dp(156), dp(208), Gravity.CENTER))
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                val w = min(dp(248), min(v.width * .47f, (v.height - dp(28)) * .75f).roundToInt()).coerceAtLeast(1)
                if (cover.layoutParams.width != w) {
                    cover.layoutParams = FrameLayout.LayoutParams(w, w * 4 / 3, Gravity.CENTER)
                }
            }
        }
        val compactLandscape = landscape && activity.resources.configuration.screenHeightDp < 380
        val controls = controls(short, compactLandscape)
        if (landscape) {
            name.textSize = 17f
            val left = column().apply {
                setPadding(0, 0, dp(20), 0)
                addView(header(), MATCH_PARENT, dp(44))
                addView(poster, LayoutParams(MATCH_PARENT, 0, 1f))
                addView(info, MATCH_PARENT, WRAP_CONTENT)
            }
            val horizontal = row().apply {
                addView(left, LayoutParams(0, MATCH_PARENT, .83f))
                addView(controls, LayoutParams(0, if (compactLandscape) MATCH_PARENT else WRAP_CONTENT, 1f))
            }
            body.addView(horizontal, LayoutParams(MATCH_PARENT, 0, 1f))
        } else {
            body.addView(header(), MATCH_PARENT, dp(44))
            body.addView(poster, LayoutParams(MATCH_PARENT, 0, 1f))
            body.addView(info, MATCH_PARENT, WRAP_CONTENT)
            body.addView(controls, MATCH_PARENT, WRAP_CONTENT)
        }
        root.addView(body, MATCH_PARENT, MATCH_PARENT)
        if (animate) slideIn(metrics.heightPixels)
        dialog.show()
        root.configure(window, theme.top, theme.page)
        syncStatusIcons()
        cover.elevation = dp(9).toFloat()
        cover.post { if (!closed) cover.load(session.book.coverUrl) }
        update()
    }

    private fun slideIn(displayHeight: Int) {
        root.translationY = displayHeight.toFloat()
        root.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(view: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                if (b <= t) return
                view.removeOnLayoutChangeListener(this)
                if (closed || closing) return
                view.translationY = view.height.toFloat()
                view.animate().translationY(0f).setDuration(SLIDE_MS).setUpdateListener { syncStatusIcons() }
                    .setInterpolator(AccelerateDecelerateInterpolator()).start()
            }
        })
    }

    private fun header() = row().apply {
        val side = dp(if (activity.resources.configuration.screenWidthDp < 330) 65 else 76)
        addView(FrameLayout(activity).apply {
            addView(ListeningIcon(activity, PlayerIcon.DOWN, theme.text, 23).apply {
                contentDescription = "收起听书页"
                background = rounded(Color.TRANSPARENT, 22)
                setOnClickListener { collapse() }
            }, FrameLayout.LayoutParams(dp(44), MATCH_PARENT, Gravity.START))
        }, side, MATCH_PARENT)
        addView(FrameLayout(activity).apply {
            addView(status, MATCH_PARENT, MATCH_PARENT)
            addView(fromHere, MATCH_PARENT, MATCH_PARENT)
        }, LayoutParams(0, MATCH_PARENT, 1f))
        addView(label("结束朗读", 13).apply {
            gravity = Gravity.CENTER
            background = rounded(Color.TRANSPARENT, 20)
            setOnClickListener { onStop() }
        }, side, MATCH_PARENT)
    }

    private fun shortcut(glyph: PlayerIcon, title: TextView, action: () -> Unit) = column().apply {
        gravity = Gravity.CENTER
        background = rounded(Color.TRANSPARENT, 12)
        addView(ListeningIcon(activity, glyph, theme.sub, 21), square(25))
        title.gravity = Gravity.CENTER
        title.setSingleLine()
        title.ellipsize = TextUtils.TruncateAt.END
        addView(title, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })
        setOnClickListener { action() }
    }

    private fun transport(glyph: PlayerIcon, action: String, click: () -> Unit) = ListeningIcon(activity, glyph, theme.text, 24).apply {
        contentDescription = action
        background = rounded(Color.TRANSPARENT, 25)
        setOnClickListener { click() }
    }

    private fun controls(short: Boolean, compactLandscape: Boolean) = column().apply {
        if (compactLandscape) addView(captionView, LayoutParams(MATCH_PARENT, 0, 1f))
        else addView(captionView, MATCH_PARENT, dp(if (short) 66 else 82))
        configureSlider()
        addView(row().apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            addView(elapsed, WRAP_CONTENT, MATCH_PARENT)
            addView(slider, LayoutParams(0, MATCH_PARENT, 1f))
            addView(total, WRAP_CONTENT, MATCH_PARENT)
        }, MATCH_PARENT, dp(44))
        play.background = rounded(theme.accent, 40)
        play.setOnClickListener { onToggle() }
        addView(row().apply {
            val slot = { LayoutParams(0, dp(48), 1f) }
            addView(previous, slot())
            addView(previousPart, slot())
            addView(play, square(if (short) 54 else 64).apply { marginStart = dp(5); marginEnd = dp(5) })
            addView(nextPart, slot())
            addView(next, slot())
        }, MATCH_PARENT, WRAP_CONTENT)
        addView(row().apply {
            addView(shortcut(PlayerIcon.LIST, label("目录", 12), options::catalog), weight())
            addView(shortcut(PlayerIcon.SPEED, speed, options::speed), weight())
            addView(shortcut(PlayerIcon.VOICE, voice, onVoice), weight())
            addView(shortcut(PlayerIcon.CLOCK, timer, options::timer), weight())
            addView(shortcut(PlayerIcon.BOOK, label("回原文", 12), onOriginal), weight())
        }, LayoutParams(MATCH_PARENT, dp(if (short) 54 else 62)).apply { topMargin = dp(if (short) 6 else 14) })
    }

    private fun configureSlider() = with(slider) {
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        progressTintList = ColorStateList.valueOf(theme.accent)
        thumb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(theme.accent)
            setSize(dp(16), dp(16))
            setStroke(dp(2), theme.page)
        }
        thumbOffset = dp(8)
        setPadding(dp(13), 0, dp(13), 0)
        background = null
        progressBackgroundTintList = ColorStateList.valueOf(HostActionUi.withAlpha(theme.text, 36))
        splitTrack = false
        setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> cancelledSeek = false
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> cancelledSeek = seeking != null
            }
            false
        }
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) {
                if (!user || cancelledSeek || closed) return
                if (seeking == null) {
                    // 方向键和无障碍定位不经过触摸拖动。
                    session.seekTime(value.toLong())
                } else if (seeking == session.chapter.id) {
                    showPosition(value)
                    showCaption(session.previewTime(value.toLong()), preview = true)
                }
            }
            override fun onStartTrackingTouch(bar: SeekBar) {
                seeking = session.chapter.id
                elapsed.setTextColor(theme.link)
            }
            override fun onStopTrackingTouch(bar: SeekBar) {
                val commit = !cancelledSeek && session.chapter.id == seeking
                seeking = null
                elapsed.setTextColor(theme.sub)
                cancelledSeek = false
                if (closed) return
                if (commit) session.seekTime(bar.progress.toLong()) else update()
            }
        })
    }

    private fun refreshTimeline() {
        root.removeCallbacks(updateTime)
        if (closed || closing || seeking != null) return
        val duration = session.durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        slider.max = duration.coerceAtLeast(1)
        slider.progress = session.positionMs.coerceAtMost(duration.toLong()).toInt()
        slider.isEnabled = duration > 0
        showPosition(slider.progress)
        if (session.playing && duration > 0 && root.windowVisibility == View.VISIBLE) {
            root.postDelayed(updateTime, 500L)
        }
    }

    private fun showPosition(positionMs: Int) {
        val length = session.durationMs
        val current = formatListeningTime(positionMs.toLong())
        val duration = if (length > 0) formatListeningTime(length) else "--:--"
        if (elapsed.text == current && total.text == duration) return
        elapsed.text = current
        total.text = duration
        slider.contentDescription = "本章朗读进度，已播 $current，预计总时长 $duration"
    }

    private fun showCaption(message: String, preview: Boolean = false) {
        if (message.isBlank()) return
        if (!TextUtils.equals(line.text, message)) {
            val soften = !preview && line.text.isNotEmpty() && !closing
            line.animate().cancel()
            line.setText(message, TextView.BufferType.SPANNABLE)
            captionView.scrollTo(0, 0)
            line.alpha = if (soften) .74f else 1f
            if (soften) line.animate().alpha(1f).setDuration(160L).start()
        }
        val text = line.text as? Spannable ?: return
        val part = session.part
        val accent = preview || session.error != null
        val color = if (accent || part == null || session.start == part.start && session.end == part.end) theme.link else theme.sub
        if (line.currentTextColor != color) line.setTextColor(color)
        if (accent || part == null) {
            text.removeSpan(spoken)
            return
        }
        val first = session.start - part.start
        val last = session.end - part.start
        if (first !in 0 until last || last > text.length || first == 0 && last == text.length) {
            text.removeSpan(spoken)
            return
        }
        if (text.getSpanStart(spoken) == first && text.getSpanEnd(spoken) == last) return
        text.setSpan(spoken, first, last, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        line.post {
            if (closed || text !== line.text || text.getSpanStart(spoken) != first) return@post
            val layout = line.layout ?: return@post
            val row = layout.getLineForOffset(first)
            val top = layout.getLineTop(row)
            if (top < captionView.scrollY || layout.getLineBottom(row) > captionView.scrollY + captionView.height) {
                captionView.scrollTo(0, top - captionView.height / 3)
            }
        }
    }

    fun update() {
        if (closed || closing) return
        val title = session.chapter.title.ifBlank { "正在加载章节" }
        if (name.text != title) name.text = title
        val error = session.error
        if (seeking == null && (!session.loading || line.text.isEmpty() || error != null)) {
            val repair = error != null && session.voice.remote
            if (repair != line.isClickable) {
                if (repair) line.setOnClickListener { onVoice() } else line.setOnClickListener(null)
                line.isClickable = repair
            }
            val message = when {
                repair -> "$error · 检查朗读源 ›"
                error != null -> error
                session.loading -> "正在读取章节…"
                else -> session.captionAt(session.index)
            }
            showCaption(message)
        }
        play.icon = when {
            error != null -> PlayerIcon.RETRY
            session.playing -> PlayerIcon.PAUSE
            else -> PlayerIcon.PLAY
        }
        play.contentDescription = when (play.icon) {
            PlayerIcon.RETRY -> "重试朗读"
            PlayerIcon.PAUSE -> "暂停朗读"
            else -> "继续朗读"
        }
        val state = when {
            error != null -> "朗读暂停"
            session.loading -> "正在加载"
            session.playing -> "正在朗读"
            else -> "已暂停"
        }
        if (status.text != state) status.text = state
        voice.contentDescription = "朗读音色，" + session.voice.label
        val rate = formatRate(session.speed)
        if (speed.text != rate) speed.text = rate
        val remaining = session.timerLabel
        if (timer.text != remaining) timer.text = remaining
        fromHere.visibility = if (!session.following && StatusBarSceneResolver.reader(activity)) View.VISIBLE else View.GONE
        status.visibility = if (fromHere.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        refreshTimeline()
        val at = session.chapterIndex
        previous.available(at > 0)
        next.available(at in 0 until session.chapters.lastIndex)
        previousPart.available(session.count > 0)
        nextPart.available(session.count > 0 && (session.index < session.count - 1 || next.isEnabled))
    }

    private fun View.available(value: Boolean) {
        isEnabled = value
        alpha = if (value) 1f else .35f
    }

    // 平移期间状态栏实际露出的是宿主页。只有分界线经过状态栏时才切换一次图标明暗。
    @Suppress("DEPRECATION")
    private fun syncStatusIcons() {
        val showingHost = root.translationY > root.paddingTop / 2f
        if (showingHost == showingHostStatus || closed) return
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
        root.removeCallbacks(updateTime)
        root.animate().setUpdateListener(null)
        root.animate().cancel()
        options.dismiss()
        line.animate().cancel()
        cover.release()
        onDismiss(this)
    }

    private companion object {
        const val SLIDE_MS = 400L
    }
}

internal fun formatRate(value: Float) = String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.') + "×"

private fun formatListeningTime(ms: Long): String {
    val seconds = ms / 1_000L
    return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)
}

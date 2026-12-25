package com.xiyunmn.cwmhook.feature.listening

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.ScrollingSeekBar
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarFrame
import com.xiyunmn.cwmhook.core.runtime.ModuleSystemBarWindows
import com.xiyunmn.cwmhook.feature.bookdetail.BookDetailHeroBlur
import com.xiyunmn.cwmhook.feature.statusbar.StatusBarSceneResolver
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/** 背景只随书籍封面改变。朗读回调就地更新段落和进度，不重建布局。 */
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
    private val dialog = object : Dialog(activity, android.R.style.Theme_Material_NoActionBar) {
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
    private val art = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val options = ListeningOptions(activity, session)
    private val name = label("", 21, Color.WHITE).apply {
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    private val book = label(session.book.bookTitle, 14).apply {
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
    }
    private val line = label("", 16, Color.WHITE).apply {
        gravity = Gravity.CENTER_VERTICAL
        setLineSpacing(dp(3).toFloat(), 1f)
    }
    private val captionView = ScrollView(activity).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(dp(9))
        addView(line, MATCH_PARENT, WRAP_CONTENT)
    }
    private val spoken = ForegroundColorSpan(GOLD)
    private val position = label("", 12, 0xff30240f.toInt()).apply {
        gravity = Gravity.CENTER
        setPadding(dp(10), 0, dp(10), 0)
        setSingleLine()
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        background = HostActionUi.pillDrawable(GOLD, radiusPx = dp(14).toFloat())
    }
    private val speed = label("", 12)
    private val timer = label("", 12)
    private val source = label("", 14, Color.WHITE).apply {
        gravity = Gravity.CENTER_VERTICAL
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
    }
    private val play = ListeningIcon(activity, PlayerIcon.PAUSE, 0xff30240f.toInt(), 27)
    private val fromHere = label("从这里读", 14, GOLD).apply {
        gravity = Gravity.CENTER
        setPadding(dp(13), 0, dp(13), 0)
        background = rounded(0x25ffcf70, 13)
        setOnClickListener { collapse(onHere) }
    }
    private val slider = ScrollingSeekBar(activity)
    private val previous = transport(PlayerIcon.PREVIOUS, "上一章") { session.stepChapter(-1) }
    private val next = transport(PlayerIcon.NEXT, "下一章") { session.stepChapter(1) }
    private val previousPart = transport(PlayerIcon.BACK, "上一段") { session.stepParagraph(-1) }
    private val nextPart = transport(PlayerIcon.FORWARD, "下一段") { session.stepParagraph(1) }
    private var seeking: String? = null
    private var cancelledSeek = false
    private var closed = false
    private var closing = false
    private var showingHostStatus = false

    private fun dp(value: Int) = activity.listenDp(value)
    private fun label(value: String, size: Int, color: Int = SECONDARY) = TextView(activity).apply {
        text = value
        textSize = size.toFloat()
        includeFontPadding = false
        setTextColor(color)
    }
    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun rounded(fill: Int, radius: Int) = HostActionUi.ripplePillDrawable(fill, 0x32ffffff, dp(radius).toFloat())
    private fun square(dp: Int) = LayoutParams(this.dp(dp), this.dp(dp))
    private fun weight() = LayoutParams(0, WRAP_CONTENT, 1f)

    fun show() {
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
        root.addView(art, MATCH_PARENT, MATCH_PARENT)
        root.addView(View(activity).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(BASE, 0x81111b22.toInt(), 0x8615191d.toInt(), 0xc610181c.toInt(), BASE))
        }, MATCH_PARENT, MATCH_PARENT)
        val body = column().apply { setPadding(dp(20), dp(5), dp(20), dp(if (short) 10 else 19)) }
        val info = column().apply {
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
                        if (dy > dp(200) && dy > kotlin.math.abs(event.rawX - downX)) collapse()
                    }
                    else -> tracking = false
                }
                true
            }
            // Glide 的目标尺寸取自布局参数，不能用 1×1 的临时尺寸发起请求。
            addView(cover, FrameLayout.LayoutParams(dp(156), dp(208), Gravity.CENTER))
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                val w = min(dp(248), min(v.width * .48f, (v.height - dp(24)) * .75f).roundToInt()).coerceAtLeast(1)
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
                addView(info, MATCH_PARENT, WRAP_CONTENT)
                addView(poster, LayoutParams(MATCH_PARENT, 0, 1f))
            }
            val horizontal = row().apply {
                addView(left, LayoutParams(0, MATCH_PARENT, .83f))
                addView(controls, LayoutParams(0, if (compactLandscape) MATCH_PARENT else WRAP_CONTENT, 1f))
            }
            body.addView(horizontal, LayoutParams(MATCH_PARENT, 0, 1f))
        } else {
            body.addView(header(), MATCH_PARENT, dp(44))
            body.addView(info, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(7) })
            body.addView(poster, LayoutParams(MATCH_PARENT, 0, 1f))
            body.addView(controls, MATCH_PARENT, WRAP_CONTENT)
        }
        root.addView(body, MATCH_PARENT, MATCH_PARENT)
        root.translationY = metrics.heightPixels.toFloat()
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
        dialog.show()
        root.configure(window, BASE, BASE)
        syncStatusIcons()
        cover.onLoaded = { drawable ->
            val image = (drawable as? BitmapDrawable)?.bitmap
            if (image != null && !image.isRecycled && image.width > 1 && image.height > 1) backdrop(image)
        }
        cover.elevation = dp(7).toFloat()
        cover.post { if (!closed) cover.load(session.book.coverUrl) }
        update()
    }

    private fun backdrop(bitmap: Bitmap) {
        // 复用详情页封面取色与降采样，只在封面到达时创建一张小底图。
        val backdrop = runCatching {
            if (bitmap.config == Bitmap.Config.HARDWARE) return@runCatching Bitmap.createScaledBitmap(bitmap, 8, 12, true)
            BookDetailHeroBlur.build(activity.resources, bitmap, 72, 108, 0)?.bitmap
        }.getOrNull()
        if (backdrop != null) art.setImageBitmap(backdrop)
    }

    private fun header() = row().apply {
        addView(ListeningIcon(activity, PlayerIcon.DOWN, Color.WHITE, 24).apply {
            contentDescription = "收起听书页"
            background = rounded(Color.TRANSPARENT, 24)
            setOnClickListener { collapse() }
        }, square(44).apply { marginStart = -dp(10) })
        addView(View(activity), weight())
        addView(label("结束朗读", 13).apply {
            gravity = Gravity.CENTER
            setPadding(dp(10), 0, dp(10), 0)
            background = rounded(0x13ffffff, 18)
            setOnClickListener { onStop() }
        }, WRAP_CONTENT, dp(35))
    }

    private fun shortcut(glyph: PlayerIcon, title: TextView, action: () -> Unit) = column().apply {
        gravity = Gravity.CENTER
        background = rounded(Color.TRANSPARENT, 12)
        addView(ListeningIcon(activity, glyph, SECONDARY, 22), square(25))
        title.gravity = Gravity.CENTER
        title.setSingleLine()
        addView(title, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(5) })
        setOnClickListener { action() }
    }

    private fun transport(glyph: PlayerIcon, action: String, click: () -> Unit) = ListeningIcon(activity, glyph, Color.WHITE, 25).apply {
        contentDescription = action
        background = rounded(Color.TRANSPARENT, 25)
        setOnClickListener { click() }
    }

    private fun controls(short: Boolean, compactLandscape: Boolean) = column().apply {
        // 短竖屏给三行正文留足高度。横屏则让字幕使用控制键之外的空间，长段落可滚动。
        if (compactLandscape) addView(captionView, LayoutParams(MATCH_PARENT, 0, 1f))
        else addView(captionView, MATCH_PARENT, dp(if (short) 68 else 78))
        val buttons = row().apply {
            addView(shortcut(PlayerIcon.CLOCK, timer, options::timer), weight())
            addView(shortcut(PlayerIcon.SPEED, speed, options::speed), weight())
            addView(shortcut(PlayerIcon.LIST, label("目录", 12), options::catalog), weight())
            addView(shortcut(PlayerIcon.TEXT, label("回到原文", 12), onOriginal), weight())
        }
        addView(buttons, MATCH_PARENT, dp(if (short) 54 else 66))
        configureSlider()
        val timeline = FrameLayout(activity).apply {
            addView(slider, MATCH_PARENT, MATCH_PARENT)
            addView(position, FrameLayout.LayoutParams(WRAP_CONTENT, dp(23), Gravity.LEFT or Gravity.CENTER_VERTICAL))
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> alignPosition() }
        }
        addView(timeline, MATCH_PARENT, dp(if (short) 40 else 48))
        play.background = rounded(GOLD, 40)
        play.setOnClickListener { onToggle() }
        val transport = row().apply {
            val slot = { LayoutParams(0, dp(48), 1f) }
            addView(previous, slot())
            addView(previousPart, slot())
            addView(play, square(if (short) 54 else 65).apply { marginStart = dp(6); marginEnd = dp(6) })
            addView(nextPart, slot())
            addView(next, slot())
        }
        addView(transport, MATCH_PARENT, WRAP_CONTENT)
        val voices = row().apply {
            val chip = row().apply {
                background = rounded(0x20ffffff, 13)
                setPadding(dp(13), 0, dp(11), 0)
                addView(ListeningIcon(activity, PlayerIcon.VOICE, SECONDARY, 18), square(21))
                addView(source, weight().apply { marginStart = dp(8) })
                addView(ListeningIcon(activity, PlayerIcon.CHEVRON, SECONDARY, 16), square(18))
                setOnClickListener { onVoice() }
            }
            addView(chip, LayoutParams(0, MATCH_PARENT, 1f))
            addView(fromHere, LayoutParams(WRAP_CONTENT, MATCH_PARENT).apply { marginStart = dp(9) })
        }
        addView(voices, LayoutParams(MATCH_PARENT, dp(46)).apply { topMargin = dp(if (short) 10 else 21) })
    }

    private fun configureSlider() = with(slider) {
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        progressTintList = ColorStateList.valueOf(GOLD)
        thumb = null
        thumbOffset = 0
        background = null
        progressBackgroundTintList = ColorStateList.valueOf(0x75ffffff)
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
                    session.seek(value)
                } else if (seeking == session.chapter.id) {
                    showPosition(value)
                    showCaption(session.captionAt(value), preview = true)
                }
            }
            override fun onStartTrackingTouch(bar: SeekBar) {
                seeking = session.chapter.id
                position.alpha = .9f
            }
            override fun onStopTrackingTouch(bar: SeekBar) {
                val commit = !cancelledSeek && session.chapter.id == seeking
                seeking = null
                position.alpha = 1f
                cancelledSeek = false
                if (closed) return
                if (commit && bar.progress != session.index) session.seek(bar.progress) else update()
            }
        })
    }

    private fun alignPosition() {
        val half = position.width / 2
        if (slider.paddingLeft != half) {
            slider.setPadding(half, 0, half, 0)
            // 系统进度条只在控件尺寸改变时计算轨道。换章后数字宽度也会改变可拖动距离。
            slider.progressDrawable?.let { track ->
                track.setBounds(0, track.bounds.top, (slider.width - 2 * half).coerceAtLeast(0), track.bounds.bottom)
            }
        }
        position.translationX = (slider.width - position.width).coerceAtLeast(0) *
            (slider.progress.toFloat() / slider.max.coerceAtLeast(1))
    }

    private fun showPosition(index: Int) {
        val total = session.count
        val value = if (total > 0) "${index + 1} / $total" else "—"
        if (position.text != value) {
            position.minWidth = maxOf(dp(60), position.paint.measureText("$total / $total").roundToInt() + dp(20))
            position.text = value
            slider.contentDescription = "本章朗读进度，$value"
        }
        alignPosition()
    }

    private fun showCaption(message: String, preview: Boolean = false) {
        if (!TextUtils.equals(line.text, message)) {
            line.setText(message, TextView.BufferType.SPANNABLE)
            captionView.scrollTo(0, 0)
        }
        val text = line.text as? Spannable ?: return
        val part = session.part
        val accent = preview || session.error != null
        val color = if (accent) GOLD else Color.WHITE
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
        if (seeking == null) {
            val message = error ?: if (session.loading) "正在读取章节…" else session.captionAt(session.index)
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
        if (source.text != session.voice.label) source.text = session.voice.label
        val rate = "语速 ${formatRate(session.speed)}"
        if (speed.text != rate) speed.text = rate
        val remaining = session.timerLabel
        if (timer.text != remaining) timer.text = remaining
        fromHere.visibility = if (!session.following && StatusBarSceneResolver.reader(activity)) View.VISIBLE else View.GONE
        if (seeking == null) {
            slider.max = (session.count - 1).coerceAtLeast(1)
            slider.progress = session.index
            slider.isEnabled = session.count > 1
            showPosition(session.index)
        }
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
            val appearance = if (showingHost) activity.window.insetsController?.systemBarsAppearance ?: 0 else 0
            window.insetsController?.setSystemBarsAppearance(appearance and mask, mask)
        } else {
            val mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            val source = if (showingHost) activity.window.decorView.systemUiVisibility else 0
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
        root.animate().setUpdateListener(null)
        root.animate().cancel()
        options.dismiss()
        art.setImageDrawable(null)
        cover.release()
        onDismiss(this)
    }

    private companion object {
        const val SLIDE_MS = 400L
        const val BASE = 0xff141d22.toInt()
        const val GOLD = PLAYER_GOLD
        const val SECONDARY = 0xffd7dddf.toInt()
    }
}

internal fun formatRate(value: Float) = String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.') + "×"

package com.xiyunmn.cwmhook.feature.listening

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.xiyunmn.cwmhook.core.hostui.HostActionUi
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import com.xiyunmn.cwmhook.feature.listening.reader.ListeningReader
import com.xiyunmn.cwmhook.feature.statusbar.StatusBarSceneResolver
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoIds
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 只占用胶囊本身的触摸区域。拖动暂时跟手，松手后水平回左，纵向按可用高度记忆。 */
internal class ListeningMiniPlayer(
    val activity: Activity,
    private val session: ListeningSession,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onStop: () -> Unit,
) {
    private val root = activity.window.decorView as FrameLayout
    private val history = ListeningHistory(activity)
    private val preferences = activity.getSharedPreferences(CiweiMaoPackages.DEFAULT_PREF, Context.MODE_PRIVATE)
    private val themeChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "isNight") refreshTheme()
    }
    private val reading = StatusBarSceneResolver.reader(activity)
    private val footer = when (activity.javaClass.name) {
        CiweiMaoClasses.MAIN_FRAME_ACTIVITY -> CiweiMaoIds.MAIN_TAB_GROUP
        CiweiMaoClasses.BOOK_DETAIL_ACTIVITY -> CiweiMaoIds.BOOK_DETAIL_BOTTOM_BAR
        CiweiMaoClasses.CATALOG_ACTIVITY, CiweiMaoClasses.CATALOG_ACTIVITY_LANDSCAPE -> CiweiMaoIds.CATALOG_BOTTOM_BAR
        else -> if (reading) CiweiMaoIds.READER_FOOTER else null
    }?.let { StatusBarSceneResolver.find(root, it) }
    private val header = if (reading) StatusBarSceneResolver.find(root, CiweiMaoIds.READER_HEADER) else null
    private val addBook = if (reading) StatusBarSceneResolver.find(root, CiweiMaoIds.READER_ADD_BOOK) else null
    private val comment = if (reading) StatusBarSceneResolver.find(root, CiweiMaoIds.READER_COMMENT) else null
    private val drawer = if (reading) StatusBarSceneResolver.find(root, CiweiMaoIds.READER_CATALOG) else null
    private val bounds = Rect()
    private val rootOrigin = IntArray(2)
    private val slop = ViewConfiguration.get(activity).scaledTouchSlop
    private val cover = ListeningCover(activity, session.book.bookTitle, 30)
    private val play = ListeningIcon(activity, PlayerIcon.PAUSE, Color.BLACK, 33)
    private val exit = ListeningIcon(activity, PlayerIcon.EXIT, Color.GRAY, 18)
    private val size = activity.listenDp(50)
    private val width = activity.listenDp(134)
    private var vertical = history.height
    private var minY = 0f
    private var maxY = 0f
    private var freeHeight = 1f
    private var left = 0f
    private var moving = false
    private var downX = 0f
    private var downY = 0f
    private var startX = 0f
    private var startY = 0f
    private var settling = false
    private var closed = false
    private val rotate = ObjectAnimator.ofFloat(cover, View.ROTATION, 0f, 360f).apply {
        duration = 6000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
    }
    private val position = ViewTreeObserver.OnPreDrawListener {
        if (!closed) place()
        true
    }

    private val capsule = object : LinearLayout(activity) {
        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                animate().cancel()
                settling = false
                moving = false
                downX = event.rawX
                downY = event.rawY
                startX = x
                startY = y
            } else if (event.actionMasked == MotionEvent.ACTION_MOVE &&
                max(abs(event.rawX - downX), abs(event.rawY - downY)) > slop
            ) {
                moving = true
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            return false
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!moving) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    x = (startX + event.rawX - downX).coerceIn(0f, max(0, root.width - width).toFloat())
                    y = (startY + event.rawY - downY).coerceIn(minY, maxY)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    moving = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (event.actionMasked == MotionEvent.ACTION_UP && maxY > minY) {
                        vertical = if (y >= maxY - slop) 0f else ((freeHeight - y) / freeHeight).coerceIn(0f, 1f)
                        history.height = vertical
                    }
                    settling = true
                    animate().x(this@ListeningMiniPlayer.left).y(targetY()).setDuration(200)
                        .setInterpolator(DecelerateInterpolator()).withEndAction { settling = false }.start()
                }
            }
            return true
        }
    }

    init {
        capsule.apply {
            tag = "cwmhook_listening_mini"
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            elevation = activity.listenDp(5).toFloat()
            visibility = View.INVISIBLE
            val gap = activity.listenDp(4)
            setPadding(gap, 0, 0, 0)
            cover.contentDescription = "打开听书页"
            cover.setOnClickListener { onOpen() }
            addView(cover, size - gap * 2, size - gap * 2)
            play.setOnClickListener { onToggle() }
            exit.contentDescription = "结束朗读"
            exit.setOnClickListener { onStop() }
            for (button in listOf(play, exit)) {
                addView(button, LinearLayout.LayoutParams(0, size, if (button === play) 1.2f else 1f))
            }
        }
        root.addView(capsule, FrameLayout.LayoutParams(width, size, Gravity.TOP or Gravity.LEFT))
        root.viewTreeObserver.addOnPreDrawListener(position)
        preferences.registerOnSharedPreferenceChangeListener(themeChanged)
        applyPalette()
        cover.load(session.book.coverUrl)
    }

    private val themeTask = Runnable { if (!closed) applyPalette() }

    fun refreshTheme() {
        capsule.removeCallbacks(themeTask)
        capsule.postOnAnimation(themeTask)
    }

    private fun applyPalette() {
        val palette = HostSkinPalette.from(activity)
        val surface = if (palette.night) 0xff292929.toInt() else palette.rowBackground
        val foreground = if (palette.night) 0xffe3e3e3.toInt() else palette.primaryText
        capsule.background = HostActionUi.pillDrawable(surface, HostActionUi.withAlpha(foreground, 22), 1, size / 2f)
        play.color = foreground
        exit.color = if (palette.night) 0xffacacac.toInt() else palette.secondaryText
        for (button in listOf(play, exit)) {
            button.background = HostActionUi.ripplePillDrawable(Color.TRANSPARENT, HostActionUi.withAlpha(foreground, 26), size / 2f)
        }
    }

    // 只在挡住当前朗读行时临时让位。高亮离开后恢复读者拖到的高度。
    private fun targetY(): Float {
        val preferred = (freeHeight * (1f - vertical)).coerceIn(minY, maxY)
        if (!reading) return preferred
        val text = ListeningReader.highlightedBounds() ?: return preferred
        if (text.isEmpty || text.left >= rootOrigin[0] + left + width) return preferred
        val gap = activity.listenDp(6)
        val above = (text.top - rootOrigin[1] - gap - size).toFloat()
        val below = (text.bottom - rootOrigin[1] + gap).toFloat()
        return when {
            preferred <= above || preferred >= below -> preferred
            above >= minY && (below > maxY || preferred - above <= below - preferred) -> above
            below <= maxY -> below
            else -> preferred
        }
    }

    @Suppress("DEPRECATION")
    private fun place() {
        if (!capsule.isAttachedToWindow || root.height == 0) return
        // ReaderActivity4.closeTitle 会隐藏上下两栏。只在阅读菜单可见期间占用正文区域。
        if (reading && !menuVisible(header) && !menuVisible(footer)) {
            setShown(false)
            return
        }
        val insets = root.rootWindowInsets
        val safe = if (Build.VERSION.SDK_INT >= 30) insets?.getInsets(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime(),
        ) else null
        val cutout = if (safe == null) insets?.displayCutout else null
        val top = safe?.top ?: max(insets?.systemWindowInsetTop ?: 0, cutout?.safeInsetTop ?: 0)
        val bottom = safe?.bottom ?: max(insets?.systemWindowInsetBottom ?: 0, cutout?.safeInsetBottom ?: 0)
        val startInset = safe?.left ?: max(insets?.systemWindowInsetLeft ?: 0, cutout?.safeInsetLeft ?: 0)
        root.getLocationOnScreen(rootOrigin)
        val gap = activity.listenDp(8)
        left = (startInset + activity.listenDp(12)).toFloat()
        var start = top + gap
        var limit = root.height - bottom - if (reading) activity.listenDp(32) else gap
        if (header?.isShown == true && header.getGlobalVisibleRect(bounds)) start = max(start, bounds.bottom - rootOrigin[1] + gap)
        if (footer?.isShown == true && footer.getGlobalVisibleRect(bounds)) limit = min(limit, bounds.top - rootOrigin[1] - gap)
        if (addBook?.isShown == true && addBook.getGlobalVisibleRect(bounds)) limit = min(limit, bounds.top - rootOrigin[1] - gap)
        val hidden = limit - start < size || (comment?.isShown == true && comment.getGlobalVisibleRect(bounds)) ||
            (drawer?.isShown == true && drawer.getGlobalVisibleRect(bounds) && bounds.width() > gap)
        setShown(!hidden)
        if (hidden) return
        freeHeight = (root.height - size).coerceAtLeast(1).toFloat()
        minY = start.toFloat()
        maxY = (limit - size).toFloat()
        if (!moving && !settling) {
            if (capsule.x != left) capsule.x = left
            val y = targetY()
            if (capsule.y != y) capsule.y = y
        }
    }

    private fun menuVisible(bar: View?): Boolean =
        bar != null && bar.isShown && bar.alpha > 0f && bar.getGlobalVisibleRect(bounds) && !bounds.isEmpty

    private fun setShown(shown: Boolean) {
        val visibility = if (shown) View.VISIBLE else View.INVISIBLE
        if (capsule.visibility == visibility) return
        if (!shown) {
            capsule.animate().cancel()
            capsule.cancelPendingInputEvents()
            if (moving) capsule.parent?.requestDisallowInterceptTouchEvent(false)
            moving = false
            settling = false
        }
        capsule.visibility = visibility
        update()
    }

    fun update() {
        play.icon = when {
            session.error != null -> PlayerIcon.RETRY
            session.playing -> PlayerIcon.PAUSE
            else -> PlayerIcon.PLAY
        }
        play.contentDescription = when (play.icon) {
            PlayerIcon.RETRY -> "重试朗读"
            PlayerIcon.PAUSE -> "暂停朗读"
            else -> "继续朗读"
        }
        play.progress = session.progress
        val spin = session.playing && !session.loading && capsule.visibility == View.VISIBLE
        when {
            !spin && rotate.isRunning && !rotate.isPaused -> rotate.pause()
            spin && rotate.isPaused -> rotate.resume()
            spin && !rotate.isStarted -> rotate.start()
        }
    }

    fun close() {
        if (closed) return
        closed = true
        preferences.unregisterOnSharedPreferenceChangeListener(themeChanged)
        capsule.removeCallbacks(themeTask)
        if (root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnPreDrawListener(position)
        rotate.cancel()
        capsule.animate().cancel()
        cover.release()
        root.removeView(capsule)
    }
}

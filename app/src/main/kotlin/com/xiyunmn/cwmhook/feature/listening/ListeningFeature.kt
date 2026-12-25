package com.xiyunmn.cwmhook.feature.listening

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.xiyunmn.cwmhook.config.library.LibraryToolsConfigStore
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HostProcessInspector
import com.xiyunmn.cwmhook.core.runtime.ModuleFilePicker
import com.xiyunmn.cwmhook.feature.listening.playback.ListeningPlayback
import com.xiyunmn.cwmhook.feature.listening.playback.PlaybackCommand
import com.xiyunmn.cwmhook.feature.listening.reader.ListeningReader
import com.xiyunmn.cwmhook.feature.listening.reader.ReaderAnchor
import com.xiyunmn.cwmhook.feature.listening.voice.ListeningVoice
import com.xiyunmn.cwmhook.feature.listening.voice.ListeningVoices
import com.xiyunmn.cwmhook.feature.listening.voice.SheetTile
import com.xiyunmn.cwmhook.feature.listening.voice.VoiceHost
import com.xiyunmn.cwmhook.feature.listening.voice.VoiceLibraryState
import com.xiyunmn.cwmhook.feature.listening.voice.VoiceSheet
import com.xiyunmn.cwmhook.feature.statusbar.StatusBarSceneResolver
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference

/** 悬浮播放器跟随当前宿主页，后台朗读会话独立于页面生命周期。 */
object ListeningFeature {
    private const val TAG = "CWMHook.Listening"
    private val main = Handler(Looper.getMainLooper())
    private var foreground = WeakReference<Activity>(null)
    private var playback: ListeningPlayback? = null
    private var session: ListeningSession? = null
    private var mini: ListeningMiniPlayer? = null
    private var player: ListeningPlayer? = null
    private var entry: VoiceSheet? = null
    private var enabled = false
    private var previewing = false
    private var resumeAfterPreview = false
    private var returning = false
    private var leavingReader: String? = null
    private var startId = 0L

    fun install(module: XposedModule, classLoader: ClassLoader) {
        ModuleFilePicker.install(module)
        HostProcessInspector.currentApplication()?.let { enabled = LibraryToolsConfigStore.readLocal(it).listening }
        ListeningReader.install(module, classLoader, { enabled && !XposedCompat.isRetiring() }, ::choose, ::onBrowse,
            hasSession = { session != null || previewing }, isFollowing = { session?.following == true })
        XposedCompat.hookAfter(module, Activity::class.java.getDeclaredMethod("onPostResume"), "$TAG.resume") { chain ->
            (chain.thisObject as? Activity)?.let(::resumePage)
        }
        XposedCompat.hookAfter(module, Activity::class.java.getDeclaredMethod("onPause"), "$TAG.pause") { chain ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            if (activity === foreground.get()) {
                foreground.clear()
                mini?.close()
                mini = null
                // 371 切换横竖屏会结束当前 Activity，再打开另一种阅读器。
                if (activity.isReader() && activity.isFinishing && session?.following == true && !returning) {
                    leavingReader = activity.javaClass.name
                }
            }
        }
        XposedCompat.hookAfter(module, Activity::class.java.getDeclaredMethod("onDestroy"), "$TAG.destroy") { chain ->
            val activity = chain.thisObject as? Activity ?: return@hookAfter
            if (foreground.get() === activity) foreground.clear()
            if (entry?.activity === activity) entry?.close()
            if (player?.activity === activity) player?.dismiss()
            if (mini?.activity === activity) {
                mini?.close()
                mini = null
            }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun retryDeferredHooks(module: XposedModule, classLoader: ClassLoader, reason: String) {
        install(module, classLoader)
    }

    internal fun attachReader(activity: Activity) {
        ListeningReader.attach(activity)
        if (activity.hasWindowFocus()) resumePage(activity)
    }

    internal fun refreshTheme() {
        playback?.refreshTheme()
        ListeningVoices.refreshTheme()
        mini?.refreshTheme()
        val shown = player ?: return
        val activity = shown.activity
        if (activity.isFinishing || activity.isDestroyed || activity !== foreground.get()) return
        shown.refreshTheme()
    }

    internal fun applyRuntimeConfig(activity: Activity) {
        enabled = LibraryToolsConfigStore.readLocal(activity).listening
        if (enabled) {
            if (activity.isReader()) ListeningReader.attach(activity)
            resumePage(activity)
        } else {
            stop()
            entry?.close()
            ListeningVoices.release()
        }
    }

    private fun Activity.isReader() = StatusBarSceneResolver.reader(this)

    private fun resumePage(activity: Activity) {
        if (activity.isDestroyed || activity.isFinishing || XposedCompat.isRetiring()) return
        val reading = activity.isReader()
        leavingReader?.let { previous ->
            leavingReader = null
            if (reading && activity.javaClass.name != previous) returning = true else session?.browse()
        }
        if (!reading && activity.javaClass.name != CiweiMaoClasses.MAIN_FRAME_ACTIVITY) {
            // 普通宿主页只在有朗读会话时接管小窗，跳过第三方窗口和透明弹层。
            if (session == null || !activity.javaClass.name.startsWith("${CiweiMaoPackages.NOVEL}.") ||
                StatusBarSceneResolver.floating(activity)
            ) return
        }
        foreground = WeakReference(activity)
        enabled = LibraryToolsConfigStore.readLocal(activity).listening
        if (!enabled) return
        if (reading) ListeningReader.attach(activity)
        val current = session ?: return
        if (current.book.readerId != ListeningReader.accountId()) return stop("阅读账号已切换，已结束朗读")
        if (reading && ListeningReader.consumeReturn(activity, current.returnToken)) {
            returning = true
            player?.dismiss()
        }
        if (reading && returning) returnWhenReady(activity, current, 0)
        if (player?.activity === activity) refreshTheme()
        update()
    }

    private fun returnWhenReady(activity: Activity, current: ListeningSession, attempt: Int) {
        if (!returning || current !== session || foreground.get() !== activity || activity.isDestroyed) return
        // 371 可能先恢复 Activity 再异步建立正文页。桥接层会在 showPage 之后补画。
        if (follow(activity, current, true)) {
            current.resumeFollow()
            returning = false
            update()
        } else if (attempt < 25) {
            main.postDelayed({ returnWhenReady(activity, current, attempt + 1) }, 200L)
        } else {
            returning = false
            notice(activity, "未能定位到朗读段落，请打开对应章节后重试")
        }
    }

    private fun onBrowse(activity: Activity) {
        if (foreground.get() === activity) {
            returning = false
            session?.browse()
        }
    }

    private fun choose(activity: Activity, native: () -> Unit) {
        if (!enabled || activity.isDestroyed || activity.isFinishing) return native()
        entry?.close()
        val anchor = ListeningReader.anchor(activity)
        val saved = anchor?.let { ListeningHistory(activity).latest(it) }?.takeUnless {
            it.chapter == anchor.chapterId && it.offset == anchor.offset
        }
        val sheet = VoiceSheet(activity, "选择听书方式")
        entry = sheet
        sheet.onClose = { if (entry === sheet) entry = null }
        var original = false
        var resume = false
        fun render() {
            if (!sheet.alive) return
            sheet.clearRows()
            sheet.tabs("CWMHook", "刺猬猫原生", !original) {
                original = !it
                render()
            }
            if (original) {
                sheet.primary("打开刺猬猫听书") {
                    sheet.close()
                    stop()
                    runCatching { native() }.onFailure { notice(activity, "无法打开原生听书") }
                }
                return
            }
            val current = session
            if (current != null) {
                sheet.item(PlayerIcon.HEADPHONES, "打开播放页", current.book.bookTitle) {
                    sheet.close()
                    openPlayer(activity)
                }
            }
            val canResume = anchor != null && saved != null && current?.book?.bookId != anchor.bookId
            if (canResume) {
                sheet.tiles(listOf(
                    SheetTile("当前页", PlayerIcon.BOOK, anchor.chapterTitle, !resume) {
                        resume = false
                        render()
                    },
                    SheetTile("上次进度", PlayerIcon.HISTORY, saved.title, resume) {
                        resume = true
                        render()
                    },
                ))
            }
            sheet.item(PlayerIcon.AUDIO, "朗读音色", ListeningVoices.current(activity, anchor?.bookId).label) {
                manageVoices(activity, anchor?.bookId, sheet, refresh = ::render)
            }
            if (anchor != null) {
                val position = saved.takeIf { canResume && resume }
                sheet.primary(if (position == null) "从当前页开始" else "继续上次朗读") {
                    sheet.close()
                    start(activity, anchor, position)
                }
            } else sheet.note("正文加载完成后即可朗读")
        }
        render()
        if (!sheet.open()) native()
    }

    private fun start(activity: Activity, anchor: ReaderAnchor, saved: ListeningPosition?) {
        val id = ++startId
        val voice = ListeningVoices.current(activity, anchor.bookId)
        ListeningVoices.confirmOnline(activity, voice) { allowed ->
            if (!allowed || id != startId || !enabled || activity.isDestroyed || activity.isFinishing ||
                anchor.readerId != ListeningReader.accountId() || ListeningVoices.current(activity, anchor.bookId) != voice
            ) return@confirmOnline
            stop(keepPlayback = true)
            foreground = WeakReference(activity)
            val current = ListeningSession(activity.applicationContext, anchor, output(activity), ListeningHistory(activity),
                ::update, { reason -> stop(reason) })
            session = current
            if (saved == null) ListeningReader.closeMenu(activity)
            current.start(saved ?: ListeningPosition(anchor.chapterId, anchor.chapterTitle, anchor.offset))
            if (saved != null && current === session) openPlayer(activity)
        }
    }

    private fun output(context: Context): ListeningPlayback = playback ?: ListeningPlayback(
        context.applicationContext,
        seek = { position ->
            if (previewing) endPreview(false)
            session?.seekTime(position)
        },
    ) { key ->
        when {
            key == PlaybackCommand.STOP -> stop()
            previewing -> endPreview(key == PlaybackCommand.PLAY)
            else -> session?.command(key)
        }
    }.also { playback = it }

    internal fun prepareVoiceLibrary(context: Context) = ListeningVoices.prepareLibrary(context)

    internal fun captureVoiceLibrary(activity: Activity): VoiceLibraryState? = ListeningVoices.captureLibrary(activity)

    internal fun manageVoices(
        activity: Activity,
        bookId: String? = null,
        owner: VoiceSheet? = null,
        refresh: (() -> Unit)? = null,
        repair: String? = null,
        restore: VoiceLibraryState? = null,
        settingsHost: VoiceHost? = null,
    ) {
        val active = session?.takeIf { it.book.bookId == bookId }
        ListeningVoices.show(activity, bookId, owner, repair, active?.usingFallback == true, restore, settingsHost, { voice ->
            if (voice != null) preview(activity, voice) else if (previewing) endPreview(resumeAfterPreview)
        }) { explicitlySelected ->
            refresh?.invoke()
            val current = session
            val resume = previewing && resumeAfterPreview
            if (previewing) endPreview(false)
            if (current != null) {
                val selected = ListeningVoices.current(activity, current.book.bookId)
                current.changeVoice(selected, explicitlySelected && current === active)
                if (resume) current.resume()
            }
            current === active && current?.usingFallback == true
        }
    }

    private fun preview(activity: Activity, voice: ListeningVoice) {
        val app = activity.applicationContext
        val output = output(app)
        if (!previewing) resumeAfterPreview = session?.playing == true
        session?.pause()
        if (!output.start()) {
            endPreview(resumeAfterPreview, output.startError)
            return notice(activity, output.startError)
        }
        previewing = true
        val english = voice.previewLanguage == "en" || voice.previewLanguage.isEmpty() &&
            (voice.language.startsWith("en", true) || voice.language.contains("英语"))
        val phrase = if (english) "The morning sun lights up the distant lighthouse." else "清晨的第一缕阳光，照亮了远处的灯塔。"
        output.speak(phrase, voice, session?.speed ?: 1f,
            onRange = { _, _ -> },
            onFinish = { reason ->
                if (reason != null) notice(app, reason)
                endPreview(resumeAfterPreview, reason)
            },
        )
    }

    private fun endPreview(resume: Boolean, failure: String? = null) {
        previewing = false
        resumeAfterPreview = false
        ListeningVoices.previewEnded(failure)
        if (session == null) {
            playback?.close()
            playback = null
        } else {
            playback?.endPreview()
            if (resume) session?.resume()
        }
    }

    private fun update() {
        val activity = foreground.get() ?: return
        val current = session ?: return
        if (!enabled || activity.isDestroyed || activity.isFinishing) return
        runCatching {
            // 小窗留在宿主窗口内，播放页进出时由上层窗口自然覆盖，避免重复加载封面和重置动画。
            var view = mini
            if (view == null || view.activity !== activity) {
                view?.close()
                view = ListeningMiniPlayer(activity, current,
                    onOpen = { openPlayer(activity) }, onToggle = ::toggle, onStop = { stop() })
                mini = view
            }
            view.update()
            if (player?.activity === activity) {
                player?.update()
                return
            }
            if (current.following && !returning && activity.isReader() && !activity.isInPictureInPictureMode) {
                follow(activity, current, false)
            }
        }.onFailure { ModuleFileLogger.w(TAG, "Unable to refresh listening controls", it) }
    }

    private fun follow(activity: Activity, current: ListeningSession, force: Boolean): Boolean {
        if (current.part == null) return false
        return ListeningReader.follow(activity, current.book, current.chapter.id, current.start, current.end, force)
    }

    private fun openPlayer(activity: Activity, animate: Boolean = true) {
        val current = session ?: return
        if (activity.isFinishing || activity.isDestroyed || player?.activity === activity) return
        player?.dismiss()
        val dialog = ListeningPlayer(activity, current, onToggle = ::toggle, onStop = { stop(animate = true) },
            onVoice = { manageVoices(activity, current.book.bookId) },
            onRepair = { manageVoices(activity, current.book.bookId, repair = current.error) },
            onOriginal = { backToText(activity, current) }, onHere = {
                val anchor = ListeningReader.anchor(activity)
                if (anchor != null) start(activity, anchor, null) else notice(activity, "请先打开要朗读的章节")
            }, onDismiss = { closing ->
                if (player === closing) {
                    player = null
                    update()
                }
            })
        player = dialog
        runCatching { dialog.show(animate) }.onFailure {
            ModuleFileLogger.w(TAG, "Unable to show player", it)
            player = null
            dialog.dismiss()
            update()
        }
    }

    private fun backToText(activity: Activity, current: ListeningSession) {
        if (session !== current) return
        if (current.part == null) return notice(activity, current.error ?: "正在读取章节，请稍候")
        val dialog = player ?: return
        returning = true
        if (activity.isReader() && ListeningReader.anchor(activity)?.bookId == current.book.bookId) {
            ListeningReader.closeMenu(activity)
            returnWhenReady(activity, current, 0)
            dialog.collapse()
        } else {
            dialog.collapse {
                if (session !== current) return@collapse
                if (!ListeningReader.openReader(activity, current.book, current.chapter.id)) {
                    returning = false
                    notice(activity, "请先在阅读器中打开这本书")
                }
            }
        }
    }

    private fun toggle() {
        val current = session ?: return
        if (previewing) endPreview(false)
        if (current.playing) current.pause() else current.resume()
    }

    private fun stop(reason: String? = null, keepPlayback: Boolean = false, animate: Boolean = false) {
        startId++
        returning = false
        leavingReader = null
        previewing = false
        resumeAfterPreview = false
        val old = session
        session = null
        old?.close()
        if (!keepPlayback) {
            playback?.close()
            playback = null
        }
        if (animate) player?.collapse() else player?.dismiss()
        mini?.close()
        mini = null
        if (reason != null) foreground.get()?.let { notice(it, reason) }
    }

    private fun notice(context: Context, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    fun prepareForHotReload() {
        enabled = false
        stop()
        main.removeCallbacksAndMessages(null)
        entry?.close()
        foreground.clear()
        ListeningVoices.release()
        ListeningReader.release()
    }
}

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
import com.xiyunmn.cwmhook.feature.listening.playback.SpeechChannel
import com.xiyunmn.cwmhook.feature.listening.playback.SpeechClient
import com.xiyunmn.cwmhook.feature.listening.reader.ListeningReader
import com.xiyunmn.cwmhook.feature.listening.reader.ReaderAnchor
import com.xiyunmn.cwmhook.feature.listening.voice.ListeningVoice
import com.xiyunmn.cwmhook.feature.listening.voice.ListeningVoices
import com.xiyunmn.cwmhook.feature.listening.voice.VoiceSheet
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference

/** 只有阅读器与书架持有界面。后台播放状态不依赖正在显示的 Activity。 */
object ListeningFeature {
    private const val TAG = "CWMHook.Listening"
    private val main = Handler(Looper.getMainLooper())
    private var foreground = WeakReference<Activity>(null)
    private var client: SpeechClient? = null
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

    internal fun refreshTheme() = mini?.refreshTheme()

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

    private fun Activity.isReader() = javaClass.name == CiweiMaoClasses.READER_ACTIVITY ||
        javaClass.name == CiweiMaoClasses.READER_LANDSCAPE

    private fun resumePage(activity: Activity) {
        if (activity.isDestroyed || activity.isFinishing || XposedCompat.isRetiring()) return
        val reading = activity.isReader()
        leavingReader?.let { previous ->
            leavingReader = null
            if (reading && activity.javaClass.name != previous) returning = true else session?.browse()
        }
        if (!reading && activity.javaClass.name != CiweiMaoClasses.MAIN_FRAME_ACTIVITY) return
        foreground = WeakReference(activity)
        enabled = LibraryToolsConfigStore.readLocal(activity).listening
        if (!enabled) return
        if (reading) ListeningReader.attach(activity)
        val current = session ?: return
        if (current.book.readerId != ListeningReader.accountId()) return stop("阅读账号已切换，已结束朗读")
        if (reading && returning) returnWhenReady(activity, current, 0)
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
        val current = session
        val history = ListeningHistory(activity)
        val saved = anchor?.let(history::latest)
        val sheet = VoiceSheet(activity, "听书")
        entry = sheet
        sheet.onClose = { if (entry === sheet) entry = null }
        if (current != null) {
            sheet.row("正在收听 · ${current.book.bookTitle}") {
                sheet.close()
                openPlayer(activity)
            }
        }
        if (anchor != null) {
            sheet.primary("从当前页朗读") {
                sheet.close()
                start(activity, anchor, null)
            }
            if (saved != null && current?.book?.bookId != anchor.bookId) {
                sheet.row("继续上次朗读 · ${saved.title}") {
                    sheet.close()
                    start(activity, anchor, saved)
                }
            }
        } else {
            sheet.note("当前页还没有可朗读的正文，请等章节加载完成后再试")
        }
        sheet.row("语音来源 · ${ListeningVoices.current(activity, anchor?.bookId).label}") {
            sheet.close()
            manageVoices(activity, anchor?.bookId)
        }
        sheet.row("刺猬猫原生听书") {
            sheet.close()
            stop()
            runCatching { native() }.onFailure { notice(activity, "无法打开原生听书") }
        }
        if (!sheet.open()) native()
    }

    private fun start(activity: Activity, anchor: ReaderAnchor, saved: ListeningPosition?) {
        val id = ++startId
        val voice = ListeningVoices.current(activity, anchor.bookId)
        ListeningVoices.confirmOnline(activity, voice) { allowed ->
            if (!allowed || id != startId || !enabled || activity.isDestroyed || activity.isFinishing ||
                anchor.readerId != ListeningReader.accountId() || ListeningVoices.current(activity, anchor.bookId) != voice
            ) return@confirmOnline
            stop(keepConnection = true)
            foreground = WeakReference(activity)
            val service = connection(activity.applicationContext)
            val current = ListeningSession(activity.applicationContext, anchor, service, ListeningHistory(activity),
                ::update, { reason -> stop(reason) })
            session = current
            if (saved == null) ListeningReader.closeMenu(activity)
            current.start(saved ?: ListeningPosition(anchor.chapterId, anchor.chapterTitle, anchor.offset))
            if (saved != null && current === session) openPlayer(activity)
        }
    }

    private fun connection(app: Context): SpeechClient = client ?: SpeechClient(
        app,
        foreground = { foreground.get() ?: HostProcessInspector.currentActivity() },
        transport = { key ->
            if (key == SpeechChannel.STOP) {
                stop()
            } else if (previewing) {
                if (key != SpeechChannel.PLAY) endPreview(false)
            } else session?.command(key)
        },
        disconnected = { message ->
            if (previewing) endPreview(false)
            val current = session
            if (current != null) current.connectionLost(message) else notice(app, message)
        },
    ).also { client = it }

    internal fun manageVoices(activity: Activity, bookId: String? = null) {
        ListeningVoices.show(activity, bookId, player?.activity === activity, { voice -> preview(activity, voice) }) {
            val current = session
            val resume = previewing && resumeAfterPreview
            if (previewing) endPreview(false)
            if (current != null) {
                val selected = ListeningVoices.current(activity, current.book.bookId)
                current.changeVoice(selected)
                if (resume) current.resume()
            }
        }
    }

    private fun preview(activity: Activity, voice: ListeningVoice) {
        val app = activity.applicationContext
        val service = connection(activity)
        if (!previewing) resumeAfterPreview = session?.playing == true
        session?.pause()
        if (!service.start()) {
            endPreview(false)
            return notice(activity, service.startError)
        }
        previewing = true
        service.speak("语音试听", voice.label, "清晨的第一缕阳光，照亮了远处的灯塔。", voice, session?.speed ?: 1f,
            onRange = { _, _ -> },
            onFinish = { reason ->
                if (reason != null) notice(app, reason)
                endPreview(resumeAfterPreview)
            },
        )
    }

    private fun endPreview(resume: Boolean) {
        previewing = false
        resumeAfterPreview = false
        if (session == null) {
            client?.close()
            client = null
        } else {
            client?.silence()
            if (resume) session?.resume()
        }
    }

    private fun update() {
        val activity = foreground.get() ?: return
        val current = session ?: return
        if (!enabled || activity.isDestroyed || activity.isFinishing) return
        runCatching {
            if (player?.activity === activity) {
                player?.update()
                return
            }
            var view = mini
            if (view == null || view.activity !== activity) {
                view?.close()
                view = ListeningMiniPlayer(activity, current,
                    onOpen = { openPlayer(activity) }, onToggle = ::toggle, onStop = { stop() })
                mini = view
            }
            view.update()
            if (current.following && !returning && activity.isReader() && !activity.isInPictureInPictureMode) {
                follow(activity, current, false)
            }
        }.onFailure { ModuleFileLogger.w(TAG, "Unable to refresh listening controls", it) }
    }

    private fun follow(activity: Activity, current: ListeningSession, force: Boolean): Boolean {
        if (current.part == null) return false
        return ListeningReader.follow(activity, current.book, current.chapter.id, current.start, current.end, force)
    }

    private fun openPlayer(activity: Activity) {
        val current = session ?: return
        if (activity.isFinishing || activity.isDestroyed || player?.activity === activity) return
        player?.dismiss()
        mini?.close()
        mini = null
        val dialog = ListeningPlayer(activity, current, onToggle = ::toggle, onStop = { stop(animate = true) },
            onVoice = { manageVoices(activity, current.book.bookId) },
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
        runCatching { dialog.show() }.onFailure {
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

    private fun stop(reason: String? = null, keepConnection: Boolean = false, animate: Boolean = false) {
        startId++
        returning = false
        leavingReader = null
        previewing = false
        resumeAfterPreview = false
        val old = session
        session = null
        old?.close()
        if (!keepConnection) {
            client?.close()
            client = null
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

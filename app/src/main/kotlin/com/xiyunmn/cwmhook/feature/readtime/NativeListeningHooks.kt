package com.xiyunmn.cwmhook.feature.readtime

import android.app.Service
import android.content.Intent
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import com.xiyunmn.cwmhook.core.FeatureHooks
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.host.readtime.NativeListeningHost
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference

internal object NativeListeningHooks {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var current: Output? = null

    private class Output(owner: Service, source: Any, callback: Any?, val book: ReadingBook) {
        private val service = WeakReference(owner)
        private val listener = WeakReference(callback)
        val player = WeakReference(source)
        var hasSource = false
        private var counting = false

        fun owns(sender: Any) = sender === service.get() || sender === player.get() || sender === listener.get()

        fun stop(clearSource: Boolean = true) {
            if (clearSource) hasSource = false
            if (!counting) return
            counting = false
            ReadTimeFeature.playback(ReadKind.NATIVE_AUDIO, null)
        }

        fun update(host: NativeListeningHost, playing: (Service) -> Boolean) {
            val owner = service.get() ?: return stop()
            val active = runCatching {
                hasSource && ReadTimeFeature.enabled && playing(owner) &&
                    ReadTimeFeature.account() == book.account && host.isChapter(owner, book.id)
            }.getOrDefault(false)
            if (!active) return stop(clearSource = false)
            if (counting) return
            ReadTimeFeature.playback(ReadKind.NATIVE_AUDIO, book)
            counting = true
        }
    }

    fun install(module: XposedModule, loader: ClassLoader) {
        val hooks = FeatureHooks(module, "CWMHook.NativeListening")
        hooks.target("原生听书·服务") {
            val host = NativeListeningHost(loader)
            check(hooks.intercept(host.command, "command") { chain ->
                if (host.starting(chain.getArg(0) as? Intent)) close()
                chain.proceed()
            })
            // 371 的 MediaPlayer.onError 返回 false，错误和正常播完都会进入服务的 oncomplete。
            for (method in listOf(host.pause, host.stop, host.complete, host.exit, host.destroy)) {
                check(hooks.intercept(method, "end") { chain ->
                    withOutput(chain.thisObject) {
                        if (method == host.exit || method == host.destroy) close()
                        else stop(clearSource = method != host.pause)
                    }
                    chain.proceed()
                })
            }
            hooks.target("原生听书·MediaPlayer") { installLocal(hooks, host) }
            hooks.target("原生听书·ExoPlayer") { installStream(hooks, host) }
        }
    }

    private fun bind(host: NativeListeningHost, owner: Service, source: Any, listener: Any? = null) {
        if (!ReadTimeFeature.enabled) return
        val info = host.book(owner) ?: return
        val account = ReadTimeFeature.account() ?: return
        current = Output(owner, source, listener, ReadingBook(account, info.id, info.title))
    }

    private fun installLocal(hooks: FeatureHooks, host: NativeListeningHost) {
        val local = host.Local()
        check(hooks.intercept(local.reset, "reset") { chain ->
            withOutput(chain.thisObject) { stop() }
            chain.proceed()
        })
        for (method in listOf(local.start, local.resume, local.speed)) {
            check(hooks.intercept(method, "media") { chain ->
                val owner = chain.thisObject as? Service ?: return@intercept chain.proceed()
                if (method == local.start) withOutput(owner) {
                    if (player.get() is MediaPlayer) stop()
                }
                val result = chain.proceed()
                withOutput(owner) {
                    val media = player.get() as? MediaPlayer ?: return@withOutput
                    if (method == local.start) hasSource = true
                    update(host) { media === local.player(it) && media.isPlaying }
                }
                result
            })
        }
        check(hooks.after(local.init, "mediaInit") { chain ->
            val owner = chain.thisObject as? Service ?: return@after
            local.player(owner)?.let { bind(host, owner, it) }
        })
    }

    private fun installStream(hooks: FeatureHooks, host: NativeListeningHost) {
        val stream = host.Stream()
        val scope = HookDiagnostics.scope() ?: HookDiagnostics.Scope { it() }
        check(hooks.intercept(stream.prepare, "prepare") { chain ->
            withOutput(chain.thisObject) {
                stop()
                hasSource = true
            }
            chain.proceed()
        })
        check(hooks.after(stream.init, "streamInit") { chain ->
            val owner = chain.thisObject as? Service ?: return@after
            if (!ReadTimeFeature.enabled) return@after
            scope.run {
                hooks.target("原生听书·播放监听") {
                    val events = stream.events(owner)
                    check(hooks.after(events.error, "error") { error ->
                        withOutput(error.thisObject) { stop() }
                    })
                    check(hooks.after(events.changed, "playing") { event ->
                        val playing = event.getArg(0) == true
                        withOutput(event.thisObject) {
                            update(host) { playing && stream.isPlaying(it) }
                        }
                    })
                    bind(host, owner, stream.manager(owner), events.listener)
                    val name = events.changed.declaringClass.name.substringAfterLast('.')
                    HookDiagnostics.source("原生听书·播放监听", "运行时绑定 · $name")
                }
            }
        })
    }

    // 宿主的试听结束和错误路径也可能从进度线程调用 stop。只允许对应代次的事件落到主线程。
    private fun withOutput(sender: Any?, action: Output.() -> Unit) {
        val output = current ?: return
        if (sender == null || !output.owns(sender)) return
        if (Looper.myLooper() == main.looper) output.action()
        else main.post {
            if (current === output && !XposedCompat.isRetiring()) output.action()
        }
    }

    fun close() {
        val old = current
        current = null
        main.removeCallbacksAndMessages(null)
        old?.stop()
    }
}

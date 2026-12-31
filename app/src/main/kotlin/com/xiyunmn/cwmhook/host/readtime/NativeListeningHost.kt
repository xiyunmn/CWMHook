package com.xiyunmn.cwmhook.host.readtime

import android.app.Service
import android.content.Intent
import android.media.MediaPlayer
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import com.xiyunmn.cwmhook.host.HostCallbacks
import com.xiyunmn.cwmhook.host.HostSymbols
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.CopyOnWriteArrayList

internal class NativeListeningHost(loader: ClassLoader) : HostSymbols(loader) {
    private val service = type(SERVICE).asSubclass(Service::class.java)
    private val book = field(SERVICE, "bookInfo")
    private val id = book.type.getMethod("getBook_id")
    private val title = book.type.getMethod("getBook_name")
    private val kind = book.type.getMethod("getBook_type")
    private val chapter = field(SERVICE, "curChapterInfo")
    private val chapterId = chapter.type.getMethod("getChapter_id")
    private val chapterBook = chapter.type.getMethod("getBook_id")
    private val currentId = field(SERVICE, "curChaperid")
    private val access = chapter.type.getMethod("getAuth_access")
    private val stat = method("$LISTEN.set.ListenStat", "getInstance")
    private val trial = stat.returnType.getMethod("isTest")

    val command = service.getDeclaredMethod("onStartCommand", Intent::class.java, Integer.TYPE, Integer.TYPE)
        .apply { check(returnType == Integer.TYPE) }
    val pause = serviceMethod("pause")
    val stop = serviceMethod("stop")
    val complete = serviceMethod("oncomplete")
    val exit = serviceMethod("exit", Integer.TYPE)
    val destroy = serviceMethod("onDestroy")

    private fun serviceMethod(name: String, vararg args: Class<*>) =
        method(SERVICE, name, *args).apply { check(returnType == Void.TYPE && !Modifier.isStatic(modifiers)) }

    fun starting(intent: Intent?) = intent?.getStringExtra("stat") == "start"

    data class Book(val id: String, val title: String)

    fun book(owner: Service): Book? {
        val info = book.get(owner) ?: return null
        val key = (id.invoke(info) as? String)?.takeIf { it.isNotBlank() && it != "0" } ?: return null
        return Book(key, (title.invoke(info) as? String).orEmpty())
    }

    fun isChapter(owner: Service, bookId: String): Boolean {
        val info = book.get(owner) ?: return false
        val item = chapter.get(owner) ?: return false
        val key = currentId.get(owner) as? String ?: return false
        if (id.invoke(info) != bookId || key.isBlank() || chapterId.invoke(item) != key) return false
        val parent = chapterBook.invoke(item) as? String
        if (!parent.isNullOrBlank() && parent != bookId) return false
        // 371 真人书的试听标志在发起播放后写入。oncomplete 另以本章权限判定试听结束。
        return kind.invoke(info) != "4" || (access.invoke(item) == 1 && trial.invoke(stat.invoke(null)) == false)
    }

    inner class Local {
        val init = serviceMethod("initMedia")
        val reset = serviceMethod("resetPlay")
        val start = serviceMethod("startPlay", String::class.java)
        val resume = serviceMethod("resume")
        val speed = serviceMethod("changeReadSpeed")
        private val player = field(SERVICE, "mMediaPlayer").apply { check(type == MediaPlayer::class.java) }

        fun player(owner: Service) = player.get(owner) as? MediaPlayer
    }

    class Events(val listener: Any, val changed: Method, val error: Method)

    inner class Stream {
        val init = serviceMethod("initIJKPlayer")
        private val manager = field(SERVICE, "audioManager")
        private val context = field(manager.type.name, "mContext")
        private val player = field(manager.type.name, "mMediaPlayer")
        private val factory = method(manager.type.name, "initPlayer")
        private val playing = method(manager.type.name, "isPlaying").apply { check(returnType == java.lang.Boolean.TYPE) }
        val prepare = method(manager.type.name, "prepareAsync", Integer.TYPE, String::class.java)
            .apply { check(returnType == Void.TYPE) }

        fun manager(owner: Service): Any = checkNotNull(manager.get(owner)).also { check(context.get(it) === owner) }
        fun isPlaying(owner: Service) = playing.invoke(manager(owner)) == true

        // 371 的播放器把监听器包装后放进内部播放器的列表。只在服务绑定时核对创建方法和外层实例。
        fun events(owner: Service): Events {
            val audio = manager(owner)
            val wrapper = checkNotNull(player.get(audio))
            val delegate = wrapper.member(player.type)
            val entries = delegate.member(CopyOnWriteArrayList::class.java) as List<*>
            val candidates = entries.filterNotNull().mapNotNull { entry ->
                val listener = entry.member(Any::class.java)
                if (listener.javaClass.enclosingMethod != factory) return@mapNotNull null
                listener.takeIf { HostCallbacks.outer(it.javaClass, manager.type).get(it) === audio }
            }
            val listener = HostCallbacks.unique(candidates, "原生听书播放监听")
            val type = listener.javaClass
            val changed = type.getDeclaredMethod("onIsPlayingChanged", java.lang.Boolean.TYPE)
            val error = HostCallbacks.unique(type.declaredMethods.filter {
                it.name == "onPlayerError" && it.parameterCount == 1 && !it.parameterTypes[0].isPrimitive
            }, "原生听书播放错误")
            check(changed.returnType == Void.TYPE && error.returnType == Void.TYPE)
            return Events(listener, changed, error)
        }

        private fun Any.member(type: Class<*>): Any {
            val fields = this.javaClass.declaredFields.filter {
                !Modifier.isStatic(it.modifiers) && type.isAssignableFrom(it.type)
            }
            val field = HostCallbacks.unique(fields, "原生听书监听字段")
            field.isAccessible = true
            return checkNotNull(field.get(this))
        }
    }

    private companion object {
        const val LISTEN = "$NOVEL.activity.bookshelf.reader.listen"
        const val SERVICE = "$LISTEN.ListenServiceApi"
    }
}

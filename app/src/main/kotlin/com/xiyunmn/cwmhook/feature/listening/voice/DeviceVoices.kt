package com.xiyunmn.cwmhook.feature.listening.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 先展示每个应用的默认项，再逐个读取具体音色。界面状态和 refresh 都归主线程。 */
internal class DeviceVoices(private val app: Context, private val defaultsOnly: Boolean, refresh: () -> Unit) {
    private val main = VoiceTasks.main
    private var notifyUi: (() -> Unit)? = refresh
    private val problems = mutableMapOf<String, String>()
    private var generation = 0L
    private var scanning = false
    private var scanError: String? = null
    private var probe: Probe? = null
    private val timeout = Runnable {
        val pending = probe
        if (pending == null) {
            generation++
            scanning = false
            scanError = "读取语音应用超时，请刷新"
            notifyUi?.invoke()
        } else {
            pending.cancel()
            complete(pending, emptyList(), "读取音色超时，可尝试应用默认音色")
        }
    }

    val engines = mutableListOf<ListeningVoice>()
    val voices = mutableListOf<ListeningVoice>()
    val loading: Boolean get() = scanning || probe != null
    val error: String? get() = scanError

    fun problem(pkg: String): String? = problems[pkg]

    fun load() {
        if (generation == 0L) reload()
    }

    fun reload() {
        if (notifyUi == null) return
        cancel()
        val request = ++generation
        scanning = true
        scanError = null
        problems.clear()
        engines.clear()
        voices.clear()
        main.postDelayed(timeout, TIMEOUT_MS)
        VoiceTasks.run({
            val pm = app.packageManager
            DeviceEngine.services(app).map { service ->
                val pkg = service.packageName
                val name = runCatching { service.applicationInfo.loadLabel(pm).toString().trim() }
                    .getOrNull().orEmpty().ifBlank { pkg }
                engineVoice(pkg, name).copy(engineName = name)
            }.sortedBy { it.label }
        }) { result ->
            if (request != generation) return@run
            main.removeCallbacks(timeout)
            scanning = false
            engines.addAll(result.getOrDefault(emptyList()))
            if (result.isFailure) scanError = "读取语音应用失败，请刷新"
            if (defaultsOnly) notifyUi?.invoke() else advance(0)
        }
        main.post { if (request == generation && scanning) notifyUi?.invoke() }
    }

    private fun advance(index: Int) {
        val engine = engines.getOrNull(index)
        if (engine == null) {
            notifyUi?.invoke()
            return
        }
        val next = Probe(index, engine)
        probe = next
        main.postDelayed(timeout, TIMEOUT_MS)
        VoiceTasks.fetch({ next.read(app) }) { result ->
            if (probe !== next) return@fetch
            val found = result.getOrDefault(emptyList())
            val message = when {
                result.isFailure -> (result.exceptionOrNull() as? VoiceProblem)?.message
                    ?: "读取音色失败，可尝试应用默认音色"
                found.isEmpty() -> "应用未提供音色列表，可尝试默认音色"
                else -> null
            }
            complete(next, found, message)
        }
        notifyUi?.invoke()
    }

    private fun complete(done: Probe, found: List<ListeningVoice>, message: String?) {
        main.removeCallbacks(timeout)
        probe = null
        if (message != null) problems[done.pkg] = message
        voices.addAll(found)
        advance(done.index + 1)
    }

    private fun cancel() {
        main.removeCallbacks(timeout)
        probe?.cancel()
        probe = null
    }

    fun close() {
        generation++
        notifyUi = null
        scanning = false
        cancel()
    }

    // 初始化回调可能早于构造函数返回。读取和 shutdown 都可能等 Binder，始终在工作线程执行。
    private class Probe(val index: Int, private val engine: ListeningVoice) {
        val pkg = checkNotNull(engine.enginePackage)
        private val initialized = CountDownLatch(1)
        private var ready = false
        @Volatile private var cancelled = false

        fun cancel() {
            cancelled = true
            initialized.countDown()
        }

        fun read(app: Context): List<ListeningVoice> {
            if (cancelled) return emptyList()
            val connection = DeviceEngine.Connection(app, pkg) { status ->
                ready = status == TextToSpeech.SUCCESS
                initialized.countDown()
            }
            connection.use {
                if (!initialized.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)) invalid("语音应用连接超时")
                if (cancelled) return emptyList()
                if (!ready) invalid("语音应用连接失败，请刷新")
                val tts = connection.tts
                DeviceEngine.problem(tts, pkg)?.let { invalid(it) }
                return DeviceEngine.voices(tts).map { voice ->
                    val language = voice.locale.displayName.takeIf { it.isNotBlank() }
                    val network = if (voice.isNetworkConnectionRequired) "需联网" else null
                    engineVoice(pkg, voice.name, voice.name).copy(
                        engineName = engine.label,
                        language = listOfNotNull(language, network).joinToString(" · "),
                    )
                }
            }
        }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}

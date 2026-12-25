package com.xiyunmn.cwmhook.feature.listening.voice

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.speech.tts.TextToSpeech
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 只复用进程内的本机音色目录。每次打开都重新核对引擎，旧请求不能覆盖新一轮结果。 */
internal class DeviceVoices(private val app: Context, private val defaultsOnly: Boolean) {
    private val main = VoiceTasks.main
    private var notifyUi: (() -> Unit)? = null
    private val problems = mutableMapOf<String, String>()
    private var generation = 0L
    private var scanning = false
    private var scanError: String? = null
    private val pending = mutableMapOf<Probe, Runnable>()
    private var nextIndex = 0
    private val scanTimeout = Runnable {
        generation++
        scanning = false
        scanError = "读取语音应用超时，请刷新"
        notifyUi?.invoke()
    }

    var icons = lastIcons
        private set
    var engines = lastEngines
        private set
    var voices = if (defaultsOnly) emptyList() else lastVoices
        private set
    val loading: Boolean get() = scanning || pending.isNotEmpty()
    val error: String? get() = scanError

    fun problem(pkg: String): String? = problems[pkg]

    fun attach(refresh: () -> Unit) {
        notifyUi = refresh
        if (generation == 0L) reload()
    }

    fun reload() {
        if (notifyUi == null) return
        cancel()
        val request = ++generation
        scanning = true
        scanError = null
        problems.clear()
        nextIndex = 0
        main.postDelayed(scanTimeout, TIMEOUT_MS)
        VoiceTasks.run({
            val pm = app.packageManager
            val size = (app.resources.displayMetrics.density * 26).toInt().coerceIn(26, 128)
            val images = mutableMapOf<String, ImageBitmap>()
            val found = DeviceEngine.services(app).map { service ->
                val pkg = service.packageName
                val name = runCatching { service.applicationInfo.loadLabel(pm).toString().trim() }
                    .getOrNull().orEmpty().ifBlank { pkg }
                val engine = engineVoice(pkg, name).copy(engineName = name)
                if (engine.sourceId == DeviceEngine.ACCESSIBILITY_SOURCE) return@map engine
                // 在扫描线程一次性栅格化自适应图标。每个引擎的所有音色共用一张小图。
                runCatching {
                    val icon = service.applicationInfo.loadIcon(pm)
                    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                    icon.setBounds(0, 0, size, size)
                    icon.draw(Canvas(bitmap))
                    images[engine.sourceId] = bitmap.asImageBitmap()
                }
                engine
            }.sortedBy { it.label }
            found to images
        }) { result ->
            if (request != generation) return@run
            main.removeCallbacks(scanTimeout)
            scanning = false
            result.onSuccess { (found, images) ->
                icons = images
                lastIcons = images
                engines = found
                lastEngines = found
                val packages = found.mapTo(hashSetOf()) { it.enginePackage }
                lastVoices = lastVoices.filter { it.enginePackage in packages }
                if (!defaultsOnly) {
                    voices = lastVoices
                    startProbes()
                }
            }.onFailure { scanError = "读取语音应用失败，请刷新" }
            notifyUi?.invoke()
        }
    }

    private fun startProbes() {
        // 复用目录线程池，慢引擎不会挡住下一个应用。每个连接单独计时、取消和释放。
        while (pending.size < 2 && nextIndex < engines.size) {
            val probe = Probe(engines[nextIndex++])
            val timeout = Runnable {
                probe.cancel()
                complete(probe, emptyList(), "读取音色超时，可尝试应用默认音色")
            }
            pending[probe] = timeout
            main.postDelayed(timeout, TIMEOUT_MS)
            VoiceTasks.fetch({ probe.read(app) }) { result ->
                val found = result.getOrDefault(emptyList())
                val message = when {
                    result.isFailure -> (result.exceptionOrNull() as? VoiceProblem)?.message
                        ?: "读取音色失败，可尝试应用默认音色"
                    found.isEmpty() -> "应用未提供音色列表，可尝试默认音色"
                    else -> null
                }
                complete(probe, found, message)
            }
        }
    }

    private fun complete(probe: Probe, found: List<ListeningVoice>, message: String?) {
        val timeout = pending.remove(probe) ?: return
        main.removeCallbacks(timeout)
        if (message != null) problems[probe.pkg] = message
        val byPackage = voices.groupBy { it.enginePackage }
        val changed = found != byPackage[probe.pkg].orEmpty()
        if (changed) {
            voices = engines.flatMap { engine ->
                if (engine.enginePackage == probe.pkg) found else byPackage[engine.enginePackage].orEmpty()
            }
            lastVoices = voices
        }
        startProbes()
        if (changed || message != null || !loading) notifyUi?.invoke()
    }

    private fun cancel() {
        main.removeCallbacks(scanTimeout)
        pending.forEach { (probe, timeout) ->
            main.removeCallbacks(timeout)
            probe.cancel()
        }
        pending.clear()
    }

    fun close() {
        generation++
        notifyUi = null
        scanning = false
        cancel()
    }

    // 初始化回调可能早于构造函数返回。读取和 shutdown 都可能等 Binder，始终在工作线程执行。
    private class Probe(private val engine: ListeningVoice) {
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

    companion object {
        private const val TIMEOUT_MS = 10_000L
        private var lastIcons = emptyMap<String, ImageBitmap>()
        private var lastEngines = emptyList<ListeningVoice>()
        private var lastVoices = emptyList<ListeningVoice>()
        val hasCachedVoices get() = lastVoices.isNotEmpty()
    }
}

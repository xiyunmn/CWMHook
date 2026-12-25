package com.xiyunmn.cwmhook.feature.listening.voice

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpRetryException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLException

internal fun speechHttpFailure(status: Int): String = when (status) {
    in 300..399 -> "已阻止朗读源重定向"
    401 -> "认证失败，请检查凭据（401）"
    403 -> "访问被拒绝，请检查认证和权限（403）"
    404 -> "未找到朗读接口（404）"
    407 -> "朗读源禁止使用代理"
    429 -> "请求过于频繁，请稍后重试（429）"
    in 500..599 -> "朗读服务暂时不可用（$status）"
    in 400..499 -> "朗读请求失败（$status）"
    else -> "朗读服务响应无效"
}

/** 连接只属于本次朗读；网络异常不能携带请求地址、凭据或正文传回宿主。 */
internal class OnlineSpeechRequest {
    private val cancelled = CountDownLatch(1)
    @Volatile private var transfer: FutureTask<*>? = null
    @Volatile private var active: HttpURLConnection? = null

    fun cancel() {
        cancelled.countDown()
        if (transfer?.cancel(true) != true) return
        val connection = active ?: return
        // 部分 TLS 实现的 disconnect 会等待阻塞的 read。不能在音频线程上等待它。
        Thread({ runCatching { connection.disconnect() } }, "CWMHook-SpeechClose").apply {
            isDaemon = true
            start()
        }
    }

    /** 返回文件播放倍率。请求已传递语速时，由服务端完成调速。 */
    fun download(configJson: String, text: String, speed: Float, destination: File): Float =
        execute(configJson, text, speed, destination)

    /** 与朗读共用请求和音频校验，连接测试只读固定短句的响应，不写入播放缓存。 */
    fun testConnection(configJson: String) {
        execute(configJson, "连接测试。", 1f, null)
    }

    fun readDirectory(directory: LocalTtsDirectory, engine: String?): String = guarded(local = true) {
        exchange(directory.url(engine)) { connection ->
            connection.setRequestProperty("Accept", "application/json")
            val status = connection.responseCode
            if (status !in 200..299) invalid(speechHttpFailure(status))
            directory.read(connection)
        }
    }

    private fun execute(configJson: String, text: String, speed: Float, destination: File?): Float {
        checkActive()
        if (text.isBlank() || text.length > 8192) invalid("朗读片段为空或过长")
        if (speed !in 0.5f..3f) invalid("语速需在 0.5～3 倍之间")
        val payload = try {
            OnlineSource.render(configJson, text, speed)
        } catch (problem: VoiceProblem) {
            throw problem
        } catch (_: Exception) {
            invalid("朗读源配置无效")
        }
        return guarded(local = payload.url.protocol == "http") {
            waitForSlot(payload, testing = destination == null)
            checkActive()
            val temp = destination?.let { File.createTempFile("speech-", ".part", it.absoluteFile.parentFile) }
            try {
                exchange(payload.url) { receive(it, payload, temp) }
                if (destination != null && temp != null) {
                    Files.move(temp.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                }
                if (payload.usesSpeed) 1f else speed
            } finally {
                runCatching { temp?.delete() }
            }
        }
    }

    private fun <T> guarded(local: Boolean, action: () -> T): T {
        try {
            checkActive()
            return action()
        } catch (_: TimeoutException) {
            cancel()
            invalid("朗读请求超时")
        } catch (_: InterruptedException) {
            cancel()
            Thread.currentThread().interrupt()
            invalid("已取消朗读请求")
        } catch (failure: Exception) {
            checkActive()
            when (val reason = if (failure is ExecutionException) failure.cause else failure) {
                is VoiceProblem -> invalid(reason.message ?: "在线朗读失败")
                is SocketTimeoutException -> invalid("朗读请求超时")
                is SSLException -> invalid("朗读源安全连接失败")
                is UnknownHostException -> invalid("无法解析服务地址")
                is ConnectException -> invalid(if (local) "本机连接失败，请检查服务和端口" else "无法连接朗读服务")
                is HttpRetryException -> invalid(speechHttpFailure(reason.responseCode()))
                is IOException -> {
                    if (local && reason.message.orEmpty().contains("cleartext", ignoreCase = true)) {
                        invalid("宿主禁止本机 HTTP 明文连接")
                    }
                    invalid("传输失败，请检查连接或存储空间")
                }
                is RejectedExecutionException -> invalid("上次连接正在关闭，请稍后重试")
                else -> invalid("在线朗读失败，请检查网络、配置和存储空间")
            }
        } finally {
            transfer = null
        }
    }

    private fun <T> exchange(url: URL, action: (HttpURLConnection) -> T): T {
        val task = FutureTask {
            checkActive()
            val connection = url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
            active = connection
            try {
                checkActive()
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.allowUserInteraction = false
                connection.connectTimeout = 8000
                connection.readTimeout = 12000
                connection.setRequestProperty("Accept-Encoding", "identity")
                action(connection)
            } finally {
                active = null
                runCatching { connection.disconnect() }
            }
        }
        transfer = task
        checkActive()
        network.execute(task)
        val result = task.get(30, TimeUnit.SECONDS)
        checkActive()
        return result
    }

    private fun receive(connection: HttpURLConnection, payload: SpeechPayload, pending: File?) {
        connection.requestMethod = if (payload.body == null) "GET" else "POST"
        for ((key, value) in payload.headers) connection.setRequestProperty(key, value)
        payload.body?.let { body ->
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(body.size)
            checkActive()
            connection.outputStream.use { it.write(body) }
        }
        checkActive()
        val status = connection.responseCode
        if (status !in 200..299) invalid(speechHttpFailure(status))
        val type = connection.contentType.orEmpty().substringBefore(';').trim().lowercase()
        if (type.isNotEmpty() && !type.startsWith("audio/") && type != "application/octet-stream") {
            invalid("服务未直接返回音频")
        }
        val expected = payload.responseType
        if (expected.startsWith("audio/") && expected != "audio/*" && type.startsWith("audio/") &&
            canonicalMime(type) != canonicalMime(expected)
        ) invalid("返回音频与配置的类型不符")
        val length = connection.contentLengthLong
        if (length > MAX_AUDIO) invalid("音频超过 8 MB")
        connection.inputStream.use { copyAudio(it, pending, length) }
    }

    private fun checkActive() {
        if (cancelled.count == 0L || Thread.currentThread().isInterrupted) invalid("已取消朗读请求")
    }

    private fun waitForSlot(payload: SpeechPayload, testing: Boolean) {
        val interval = payload.intervalMillis
        if (interval == 0L) return
        val key = payload.url.protocol + "://" + payload.url.authority.lowercase()
        while (true) {
            checkActive()
            val remaining = synchronized(nextAllowed) {
                val now = System.nanoTime() / 1_000_000
                nextAllowed.entries.removeAll { it.value <= now }
                val wait = (nextAllowed[key] ?: now) - now
                if (wait <= 0) nextAllowed[key] = now + interval
                wait
            }
            if (remaining <= 0) return
            if (testing) invalid("尚未到请求间隔，请稍后测试")
            cancelled.await(remaining, TimeUnit.MILLISECONDS)
        }
    }

    private fun copyAudio(input: InputStream, destination: File?, length: Long) {
        val buffer = ByteArray(16384)
        val prefix = ByteArray(12)
        var total = 0
        // 若取消已经删除了临时文件，迟到的网络回调不能重新创建它。
        destination?.let { Files.newOutputStream(it.toPath(), StandardOpenOption.WRITE) }.use { output ->
            while (true) {
                checkActive()
                val count = input.read(buffer)
                if (count < 0) break
                if (total + count > MAX_AUDIO) invalid("音频超过 8 MB")
                if (total < prefix.size) buffer.copyInto(prefix, total, 0, minOf(count, prefix.size - total))
                output?.write(buffer, 0, count)
                total += count
            }
        }
        if (total < 12 || length >= 0 && total.toLong() != length) invalid("音频为空或下载不完整")
        val start = String(prefix, Charsets.ISO_8859_1)
        val mpeg = prefix[0].toInt() == -1 && prefix[1].toInt() and 0xe0 == 0xe0
        if (!mpeg && !start.startsWith("ID3") && !start.startsWith("OggS") &&
            !start.startsWith("fLaC") && !start.startsWith("#!AMR") && !start.startsWith("ftyp", 4) &&
            !(start.startsWith("RIFF") && start.endsWith("WAVE")) && !start.startsWith("\u001a\u0045\u00df\u00a3")
        ) invalid("无法识别返回的音频格式")
    }

    private fun canonicalMime(type: String) = when (type) {
        "audio/mp3" -> "audio/mpeg"
        "audio/x-wav", "audio/wave" -> "audio/wav"
        else -> type
    }

    companion object {
        // 正常播放只占一个位置，第二个留给已取消但底层尚未退出的连接。
        private val network = ThreadPoolExecutor(0, 2, 15L, TimeUnit.SECONDS, SynchronousQueue()) { task ->
            Thread(task, "CWMHook-SpeechHTTP").apply { isDaemon = true }
        }
        private const val MAX_AUDIO = 8 * 1024 * 1024
        private val nextAllowed = mutableMapOf<String, Long>()
    }
}

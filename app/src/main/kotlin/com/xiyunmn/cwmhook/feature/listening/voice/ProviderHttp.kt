package com.xiyunmn.cwmhook.feature.listening.voice

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException

/** 明文只用于手工配置的本机或内网服务，拒绝 DNS 名称、缩写 IP 和其他地址表示。 */
private fun privateAddress(host: String): Boolean {
    if (host == "[::1]") return true
    val parts = host.split('.')
    if (parts.size != 4) return false
    val octets = parts.map { part ->
        val number = part.toIntOrNull() ?: return false
        if (number !in 0..255 || number.toString() != part) return false
        number
    }
    return octets[0] == 10 || octets[0] == 127 ||
        octets[0] == 172 && octets[1] in 16..31 || octets[0] == 192 && octets[1] == 168
}

private fun checkedUri(address: String, allowLocal: Boolean): URI {
    val uri = runCatching { URI(address) }.getOrNull() ?: invalid("服务地址格式有误")
    if (uri.host.isNullOrBlank() || uri.rawUserInfo != null || uri.rawFragment != null ||
        uri.rawAuthority.endsWith(':') || uri.port !in -1..65535 || uri.port == 0
    ) invalid("服务地址格式有误")
    if (uri.scheme.equals("https", true)) return uri
    if (allowLocal && uri.scheme.equals("http", true) && privateAddress(uri.host)) return uri
    invalid(if (allowLocal) "请使用 HTTPS 地址或本机、局域网 IP 地址" else "平台接口需要 HTTPS 地址")
}

internal fun serverUri(address: String): URI {
    val uri = checkedUri(address.trim(), allowLocal = true)
    if (uri.rawQuery != null) invalid("服务地址请移除查询参数，密钥请填入 API Key")
    return uri
}

/** 单次目录、样音或合成操作的连接。密钥只随调用方指定的请求发送。 */
internal class ProviderHttp {
    companion object {
        const val UNREACHABLE = "无法连接语音服务，请检查网络和地址"
        const val TIMEOUT = "语音服务连接超时，请稍后再试"
    }

    var status: Int? = null
        private set
    var failure: ProviderFailure? = null
        private set
    var bodySize = 0
        private set

    private val cancelled = AtomicBoolean()
    private val disconnect = AtomicReference<(() -> Unit)?>(null)
    /** 仅 HTTP 429 设置。没有有效提示时由正文队列决定退避时间。 */
    var retryAfterMs: Long? = null
        private set

    fun cancel() {
        if (!cancelled.compareAndSet(false, true)) return
        val close = disconnect.getAndSet(null) ?: return
        Thread({ runCatching(close) }, "CWMHook-VoiceClose").apply { isDaemon = true }.start()
    }

    fun checkActive() {
        if (cancelled.get() || Thread.currentThread().isInterrupted) invalid("已取消语音请求")
    }

    fun onCancel(action: (() -> Unit)?) {
        disconnect.set(action)
        if (action != null && cancelled.get()) {
            disconnect.getAndSet(null)?.let { runCatching(it) }
            invalid("已取消语音请求")
        }
    }

    fun request(
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        maxBytes: Int = 1024 * 1024,
        allowLocal: Boolean = false,
    ): ByteArray {
        checkActive()
        retryAfterMs = null
        status = null
        failure = null
        bodySize = body?.size ?: 0
        val uri = checkedUri(url, allowLocal)
        val connection = uri.toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
        val started = System.nanoTime()
        try {
            onCancel { connection.disconnect() }
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.allowUserInteraction = false
            connection.connectTimeout = 8_000
            val longRequest = body != null && allowLocal
            connection.readTimeout = if (longRequest) 45_000 else 20_000
            val deadline = started + if (longRequest) 55_000_000_000L else 30_000_000_000L
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            for ((key, value) in headers) {
                if (value.any(Char::isISOControl)) invalid("请求头格式有误")
                connection.setRequestProperty(key, value)
            }
            checkActive()
            if (body != null) connection.outputStream.use { it.write(body) }
            checkActive()
            val code = connection.responseCode
            status = code
            if (code !in 200..299) responseError(connection, code)
            val length = connection.contentLengthLong
            if (length > maxBytes) invalid("服务返回的数据过大")
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(16384)
            connection.inputStream.use { input ->
                while (true) {
                    checkActive()
                    if (System.nanoTime() > deadline) invalid(TIMEOUT)
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count > maxBytes - output.size()) invalid("服务返回的数据过大")
                    output.write(buffer, 0, count)
                }
            }
            if (length >= 0 && length != output.size().toLong()) invalid("语音服务响应不完整")
            return output.toByteArray()
        } catch (_: SocketTimeoutException) {
            invalid(TIMEOUT)
        } catch (_: SSLException) {
            invalid("无法验证语音服务的安全连接")
        } catch (_: java.io.IOException) {
            checkActive()
            invalid(UNREACHABLE)
        } finally {
            onCancel(null)
            runCatching { connection.disconnect() }
        }
    }

    private fun responseError(connection: HttpURLConnection, code: Int): Nothing {
        // Do not reclassify an HTTP rejection as a network outage if the diagnostic body is cut short.
        val diagnostic = runCatching {
            connection.errorStream?.use { input ->
                val bytes = ByteArray(4096)
                var count = 0
                while (count < bytes.size) {
                    val size = input.read(bytes, count, bytes.size - count)
                    if (size <= 0) break
                    count += size
                }
                String(bytes, 0, count, Charsets.UTF_8)
            }
        }.getOrNull().orEmpty()
        checkActive()
        val reason = ProviderFailure.classify(
            code, connection.getHeaderField("x-fish-error-code"),
            connection.getHeaderField("x-fish-required-scope"), diagnostic,
        )
        failure = reason
        if (code == 429 && (reason == ProviderFailure.RATE || reason == ProviderFailure.CONCURRENCY)) {
            val seconds = connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull()
            retryAfterMs = if (seconds != null) {
                seconds.coerceIn(0L, Long.MAX_VALUE / 1000L) * 1000L
            } else {
                val date = connection.getHeaderFieldDate("Retry-After", 0L)
                (date - System.currentTimeMillis()).coerceAtLeast(0L)
            }
        }
        invalid("${reason.hint}（HTTP $code）")
    }
}

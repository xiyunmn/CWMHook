package com.xiyunmn.cwmhook.host.reader

import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import java.util.UUID

internal class ReaderAccount(loader: ClassLoader) {
    private val user = loader.loadClass(CiweiMaoClasses.LOGINED_USER).getMethod("getLoginedUser")
    private val reader = user.returnType.getMethod("getReaderInfo")
    private val id = reader.returnType.getMethod("getReader_id")
    private val accountName = reader.returnType.getMethod("getAccount")
    private val token = user.returnType.getMethod("getLoginToken")

    fun accountId(): String {
        val current = user.invoke(null) ?: return GUEST
        val info = reader.invoke(current) ?: return GUEST
        val readerId = (id.invoke(info) as? String).orEmpty()
        if (readerId.isNotBlank() && readerId != "0" && !(token.invoke(current) as? String).isNullOrBlank()) {
            return readerId
        }
        // 游客断点区分宿主已有的身份。账号原文和凭据都不写入偏好键。
        val name = (accountName.invoke(info) as? String).orEmpty()
        if (readerId.isBlank() && name.isBlank()) return GUEST
        return "$GUEST:" + UUID.nameUUIDFromBytes("$readerId\u0000$name".toByteArray())
    }

    // 公开的 guest 只标识会话。缓存和下载需要宿主真实的 reader_id，包括宿主给出的 "0"。
    fun storageId(): String? {
        val current = user.invoke(null) ?: return null
        val info = reader.invoke(current) ?: return null
        return (id.invoke(info) as? String)?.takeIf { it.isNotBlank() }
    }

    fun canDownload(readerId: String): Boolean {
        val current = user.invoke(null) ?: return false
        val info = reader.invoke(current) ?: return false
        return id.invoke(info) == readerId && accountName.invoke(info) != null
    }

    companion object {
        private const val GUEST = "guest"
        fun signedIn(key: String) = key.isNotBlank() && key != GUEST && !key.startsWith("$GUEST:")
    }
}

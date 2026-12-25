package com.xiyunmn.cwmhook.host

import java.lang.reflect.Field
import java.lang.reflect.Method

/** 只从本次安装对应的宿主加载器解析，所有查找均使用完整签名。 */
internal open class HostSymbols(private val loader: ClassLoader) {
    fun type(name: String): Class<*> = Class.forName(name, false, loader)

    fun method(owner: String, name: String, vararg parameters: Class<*>): Method =
        type(owner).getDeclaredMethod(name, *parameters).apply { isAccessible = true }

    fun field(owner: String, name: String): Field =
        type(owner).getDeclaredField(name).apply { isAccessible = true }
}

package com.xiyunmn.cwmhook.host

import java.lang.reflect.Field
import java.lang.reflect.Method

/** 只从本次安装对应的宿主加载器解析，所有查找均使用完整签名。 */
internal open class HostSymbols(private val loader: ClassLoader) {
    val resultClass get() = type("${CiweiMaoPackages.NOVEL}.task.newtask.Result")

    fun success(owner: String, factory: String) = HostCallbacks.task(type(owner), factory, "successCallback")
    fun failure(owner: String, factory: String) = HostCallbacks.task(type(owner), factory, "failCallback")
    fun empty(owner: String, factory: String) = HostCallbacks.task(type(owner), factory, "resultNullCallback")

    fun callback(owner: String, factory: String, name: String, vararg args: Class<*>) =
        HostCallbacks.resolve(type(owner), factory, name, *args)

    fun type(name: String): Class<*> = Class.forName(name, false, loader)

    fun method(owner: String, name: String, vararg parameters: Class<*>): Method =
        type(owner).getDeclaredMethod(name, *parameters).apply { isAccessible = true }

    fun field(owner: String, name: String): Field =
        type(owner).getDeclaredField(name).apply { isAccessible = true }
}

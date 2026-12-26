package com.xiyunmn.cwmhook.host

import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics.ResolutionFailure
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/** DexKit 确认创建位置，反射只恢复已定位的类并验证契约及归属。 */
internal object HostCallbacks {
    private val tasks = ConcurrentHashMap<TaskKey, Binding>()
    private data class TaskKey(val owner: Class<*>, val factory: String, val callback: String)

    class Binding(val method: Method, val owner: Field) {
        val type: Class<*> get() = method.declaringClass
        fun receiver(callback: Any?): Any? = if (type.isInstance(callback)) owner.get(callback) else null
    }

    fun outer(type: Class<*>, owner: Class<*>): Field {
        val fields = type.declaredFields.filter { it.type == owner && !Modifier.isStatic(it.modifiers) }
        return unique(fields, type.name.substringAfterLast('.') + " 所属对象").apply { isAccessible = true }
    }

    fun <T> unique(values: List<T>, label: String): T = values.singleOrNull()
        ?: throw ResolutionFailure("$label · 候选 ${values.size} 个")

    fun candidates(owner: Class<*>, factory: String, name: String, vararg args: Class<*>): List<Method> =
        HostDexIndex.names(owner, factory).mapNotNull { candidate ->
            val child = Class.forName(candidate, false, owner.classLoader)
            val method = try {
                child.getDeclaredMethod(name, *args)
            } catch (_: NoSuchMethodException) {
                return@mapNotNull null
            }
            if (Modifier.isStatic(method.modifiers) || method.isBridge) return@mapNotNull null
            val enclosing = child.enclosingMethod
            val expected = HostDexIndex.factory(owner.name, factory)
            if (enclosing != null && (enclosing.declaringClass !== owner || enclosing.name != expected)) {
                return@mapNotNull null
            }
            method.apply { isAccessible = true }
        }

    fun role(owner: Class<*>, factory: String, role: String, name: String, vararg args: Class<*>): Binding {
        val types = HostDexIndex.special(role)
        return resolve(owner, factory, name, *args, role = role) { it.name in types }
    }

    fun resolve(
        owner: Class<*>, factory: String, name: String, vararg args: Class<*>,
        returns: Class<*> = Void.TYPE,
        role: String = name,
        accepts: (Class<*>) -> Boolean = { true },
    ): Binding {
        val label = "${owner.name}.$factory → $role"
        val options = candidates(owner, factory, name, *args).filter {
            it.returnType == returns && accepts(it.declaringClass)
        }
        val method = unique(options, label)
        val binding = Binding(method, outer(method.declaringClass, owner))
        HookDiagnostics.source(label, "${HostDexIndex.source()} · ${binding.type.name.substringAfterLast('.')}")
        return binding
    }

    fun task(owner: Class<*>, factory: String, callback: String): Binding {
        val key = TaskKey(owner, factory, callback)
        val binding = tasks.computeIfAbsent(key) {
            val host = HostSymbols(checkNotNull(owner.classLoader))
            val contract = when (callback) {
                "successCallback" -> "Success"
                "failCallback" -> "Fail"
                "resultNullCallback" -> "ResultNull"
                else -> error(callback)
            }
            val api = host.type("${CiweiMaoClasses.BASE_TASK_NEW}\$AsyncTask${contract}Callback")
            val args = if (contract == "ResultNull") emptyArray() else arrayOf(host.resultClass)
            check(api.isInterface && api.getMethod(callback, *args).returnType == Void.TYPE)
            resolve(owner, factory, callback, *args, accepts = api::isAssignableFrom)
        }
        HookDiagnostics.source("${owner.name}.$factory → $callback", "${HostDexIndex.source()} · ${binding.type.name.substringAfterLast('.')}")
        return binding
    }
}

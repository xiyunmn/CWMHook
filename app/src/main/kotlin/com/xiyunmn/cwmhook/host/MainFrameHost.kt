package com.xiyunmn.cwmhook.host

import android.app.Activity
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** The startup tab writes pos before initWidgets; bottom-bar ordering runs after it. */
internal object MainFrameHost {
    fun widgets(loader: ClassLoader): Method? {
        val page = XposedCompat.findClassOrNull(CiweiMaoClasses.DG_FRAME_ACTIVITY, loader) ?: return null
        val name = CiweiMaoMembers.DG_FRAME_INIT_WIDGETS
        return runCatching {
            val method = page.getDeclaredMethod(name)
            check(Activity::class.java.isAssignableFrom(page))
            check(method.returnType == Void.TYPE && !Modifier.isStatic(method.modifiers))
            method.apply { isAccessible = true }
        }.onSuccess { HookDiagnostics.resolved(name) }
            .onFailure { HookDiagnostics.unavailable(name, it.javaClass.simpleName) }
            .getOrNull()
    }

    fun startPosition(page: Class<*>): Field? {
        val name = CiweiMaoMembers.DG_FRAME_START_POS
        return runCatching {
            val field = page.getDeclaredField(name)
            check(field.type == Int::class.javaPrimitiveType && !Modifier.isStatic(field.modifiers))
            field.apply { isAccessible = true }
        }.onSuccess { HookDiagnostics.resolved(name) }
            .onFailure { HookDiagnostics.unavailable(name, it.javaClass.simpleName) }
            .getOrNull()
    }
}

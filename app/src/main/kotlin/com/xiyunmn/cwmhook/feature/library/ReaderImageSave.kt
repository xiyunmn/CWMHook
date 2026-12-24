package com.xiyunmn.cwmhook.feature.library

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import android.view.View
import android.widget.Button
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.host.library.LibraryActionsHost as Host
import io.github.libxposed.api.XposedModule
import java.util.Collections
import java.util.IdentityHashMap

internal object ReaderImageSave {
    // Only the host's save thread reads this map off the main thread.
    private val revealed = Collections.synchronizedMap(IdentityHashMap<Activity, Button>())

    fun refresh(activity: Activity, enabled: Boolean) {
        if (!enabled || !Host.isReaderImage(activity)) {
            restore(activity)
            return
        }
        val save = activity.findViewById<View>(Host.id(activity, Host.SAVE)) as? Button ?: return
        if (revealed[activity] === save) return
        restore(activity)
        // initView hides this button but still installs the native permission and save action.
        if (save.visibility != View.GONE || !save.hasOnClickListeners()) return
        revealed[activity] = save
        save.visibility = View.VISIBLE
    }

    fun restore(activity: Activity) {
        val save = revealed.remove(activity) ?: return
        if (save.visibility == View.VISIBLE) save.visibility = View.GONE
    }

    fun installMetadataHook(module: XposedModule, viewer: Class<*>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        // Optional. Other host features also call this static helper with unrelated contexts.
        val method = runCatching { viewer.getDeclaredMethod(Host.IMAGE_VALUES, Context::class.java) }
            .getOrNull()?.takeIf { it.returnType == ContentValues::class.java } ?: return
        XposedCompat.interceptProtective(module, method, "CWMHook.ReaderImageSave.metadata") { chain ->
            val result = chain.proceed()
            val activity = chain.getArg(0) as? Activity
            if (result is ContentValues && activity != null && revealed.containsKey(activity)) {
                // 371 writes a JPEG, but supplies image/* and millisecond timestamps for both seconds fields.
                result.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                val taken = result.getAsLong(MediaStore.MediaColumns.DATE_TAKEN)
                if (taken != null) {
                    result.put(MediaStore.MediaColumns.DATE_ADDED, taken / 1000L)
                    result.put(MediaStore.MediaColumns.DATE_MODIFIED, taken / 1000L)
                }
            }
            result
        }
    }
}

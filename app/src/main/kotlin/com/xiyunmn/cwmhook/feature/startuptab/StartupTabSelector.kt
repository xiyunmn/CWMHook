package com.xiyunmn.cwmhook.feature.startuptab

import android.app.Activity
import android.content.Intent
import com.xiyunmn.cwmhook.config.bottomtab.BottomTabConfigStore
import com.xiyunmn.cwmhook.config.startuptab.StartupTabConfigStore
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.MainFrameHost
import com.xiyunmn.cwmhook.host.CiweiMaoIntentExtras
import java.lang.reflect.Field

internal object StartupTabSelector {
    private const val TAG = "CWMHook.StartupTab"

    fun prepareBeforeInitWidgets(activity: Activity, position: Field) {
        if (activity.javaClass.name != CiweiMaoClasses.MAIN_FRAME_ACTIVITY) {
            return
        }
        val startupConfig = StartupTabConfigStore.readLocal(activity)
        if (!startupConfig.enabled) {
            return
        }
        val intent = activity.intent
        if (hasExplicitDestination(intent)) {
            ModuleFileLogger.i(TAG, "Startup tab skipped, explicit host destination exists")
            return
        }
        val bottomTabConfig = BottomTabConfigStore.readLocal(activity)
        val targetKey = StartupTabConfigStore.effectiveTabKey(startupConfig, bottomTabConfig) ?: return
        val targetTab = BottomTabConfigStore.tabByKey(targetKey) ?: return
        val slot = MainFrameHost.tabs(activity)?.slot(targetTab.index)?.takeIf { it >= 0 } ?: return
        position.setInt(activity, slot)
        ModuleFileLogger.i(TAG, "Startup tab applied: key=$targetKey, index=$slot")
    }

    private fun hasExplicitDestination(intent: Intent?): Boolean {
        if (intent == null) {
            return false
        }
        if (intent.hasExtra(CiweiMaoIntentExtras.POS)) {
            return true
        }
        if (!intent.getStringExtra(CiweiMaoIntentExtras.FROM).isNullOrBlank()) {
            return true
        }
        if (intent.data != null) {
            return true
        }
        return intent.action == Intent.ACTION_VIEW
    }
}

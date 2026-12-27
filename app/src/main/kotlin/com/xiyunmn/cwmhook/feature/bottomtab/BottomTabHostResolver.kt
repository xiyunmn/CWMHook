package com.xiyunmn.cwmhook.feature.bottomtab

import android.app.Activity
import android.view.ViewGroup
import android.widget.RadioButton
import android.widget.RadioGroup
import com.xiyunmn.cwmhook.config.bottomtab.BottomTabConfigStore
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.MainFrameHost
import com.xiyunmn.cwmhook.host.CiweiMaoIds
import com.xiyunmn.cwmhook.host.CiweiMaoPackages

object BottomTabHostResolver {
    fun isMainFrame(activity: Activity): Boolean {
        return activity.javaClass.name == CiweiMaoClasses.MAIN_FRAME_ACTIVITY
    }

    fun findMainTabGroup(activity: Activity): RadioGroup? {
        val id = resourceId(activity, CiweiMaoIds.MAIN_TAB_GROUP) ?: return null
        return activity.findViewById(id)
    }

    fun findTabContent(activity: Activity): ViewGroup? {
        val id = resourceId(activity, CiweiMaoIds.MAIN_TAB_CONTENT) ?: return null
        return activity.findViewById<android.view.View>(id) as? ViewGroup
    }

    fun resolveButtons(activity: Activity): Map<String, RadioButton>? {
        val group = findMainTabGroup(activity) ?: return null
        val tabs = MainFrameHost.tabs(activity) ?: return null
        val result = LinkedHashMap<String, RadioButton>()
        BottomTabConfigStore.TABS.forEach { spec ->
            val slot = tabs.slot(spec.index)
            val name = BottomTabConfigStore.TABS.getOrNull(slot)?.buttonName ?: return null
            val id = resourceId(activity, name) ?: return null
            val button = group.findViewById<android.view.View>(id) as? RadioButton ?: return null
            if (button.parent !== group) return null
            result[spec.key] = button
        }
        return result
    }

    private fun resourceId(activity: Activity, name: String): Int? {
        val id = activity.resources.getIdentifier(name, "id", CiweiMaoPackages.NOVEL)
        return id.takeIf { it != 0 }
    }
}

package com.xiyunmn.cwmhook.host

import android.view.View
import android.widget.RelativeLayout
import android.widget.TextView

/** Fragment5 的原生设置行，限定在个人中心列表内，避免命中其他布局中的 item6。 */
internal class ProfileSettingsHost(loader: ClassLoader) : HostSymbols(loader) {
    val resume = method(CiweiMaoClasses.MINE_FRAGMENT, "onResume")
    private val view = resume.declaringClass.getMethod("getView")
    private val profile = id("mypersonitems")
    private val settings = id("item6")
    private val title = id("item3_text")

    private fun id(name: String) = field("${CiweiMaoPackages.NOVEL}.R\$id", name).getInt(null).also { check(it != 0) }

    fun root(fragment: Any?) = view.invoke(fragment) as? View

    fun anchor(root: View): TextView? {
        val list = root.findViewById<View>(profile) ?: return null
        val item = list.findViewById<View>(settings) as? RelativeLayout ?: return null
        return (item.findViewById<View>(title) as? TextView)?.takeIf { it.parent === item }
    }
}

package com.xiyunmn.cwmhook.host

import android.app.Activity
import android.content.Context
import android.view.View
import android.widget.AdapterView
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL

internal class ThemeColorHost(loader: ClassLoader) : HostSymbols(loader) {
    val setFollowNight = method(CiweiMaoClasses.SETTINGS_MY, "setFollowNight", java.lang.Boolean.TYPE, Context::class.java)
    val isNight = method(CiweiMaoClasses.SETTINGS_MY, "isNight", Context::class.java)
    val exitNotice = method("$NOVEL.widgets.dialog.MyDialogAll", "showChange", Activity::class.java)

    // 371 的 initSkin 依次绑定黄、粉、绿和夜间模式。
    fun themeClick() = method(
        "$NOVEL.activity.my.person.DecporateActivity\$7", "onItemClick",
        AdapterView::class.java, View::class.java, Integer.TYPE, java.lang.Long.TYPE,
    )

    fun shelfModeClick() = method("${CiweiMaoClasses.BOOK_SHELF_FRAGMENT}\$52", "onClick", View::class.java)

    fun readerModeClick() = method("${CiweiMaoClasses.READER_ACTIVITY}\$83", "onMultiClick", View::class.java)

    // 黑色直接切换皮肤，其余底色还会关闭跟随开关。
    val readerColors = mapOf("白色" to 32, "黄色" to 33, "黑色" to 34, "绿色" to 35, "粉色" to 36)

    fun readerClick(listener: Int) =
        method("${CiweiMaoClasses.READER_ACTIVITY}\$$listener", "onClick", View::class.java)
}

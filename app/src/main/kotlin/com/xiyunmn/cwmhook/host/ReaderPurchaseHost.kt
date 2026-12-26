package com.xiyunmn.cwmhook.host

import android.app.Activity
import android.view.View

/** 371 的固定购买层和列表购买项使用同名 id，必须先限定各自的根视图。 */
internal class ReaderPurchaseHost(loader: ClassLoader) : HostSymbols(loader) {
    private val reader = CiweiMaoClasses.READER_ACTIVITY
    private val holder = "${CiweiMaoPackages.NOVEL}.activity.bookshelf.reader.comic.base.adapter.base.BaseRecyclerHolder"

    class Fixed(host: ReaderPurchaseHost) {
        val setColors = host.method(host.reader, "setBuylayColor", Integer.TYPE)
        val show = host.method(host.reader, "showBuyLay")
        private val panel = host.field(host.reader, "buyLay")
        private val loading = host.field(host.reader, "isLoading")

        fun panel(activity: Activity) = panel.get(activity) as? View
        fun loading(activity: Activity) = loading.getBoolean(activity)
    }

    class Scrolling(host: ReaderPurchaseHost) {
        val bind = host.method(
            host.holder, "setBuy",
            host.type("${CiweiMaoPackages.NOVEL}.activity.bookshelf.reader.page.BuyItem"),
            host.type(host.reader), String::class.java,
        )
        private val item = host.type(host.holder).getField("itemView")

        fun root(holder: Any) = item.get(holder) as? View
    }

    class Ids(activity: Activity) {
        private fun Activity.id(name: String) = resources.getIdentifier(name, "id", packageName)

        val panel = activity.id("buyLay")
        val title = activity.id("contentTV1")
        val price = activity.id("moneyTV")
        val autoBuy = activity.id("autotext")
    }
}
